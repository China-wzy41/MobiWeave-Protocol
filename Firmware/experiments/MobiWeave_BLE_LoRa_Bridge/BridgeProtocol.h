#pragma once

// Experimental bench framing, NOT MobiWeave protocol-v1.
// @B1|A|00000001|<uppercase payload hex>|<CRC16>\n
// CRC-16/CCITT-FALSE covers everything before the final '|'.
#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace bridge {
constexpr size_t kMaxText = 20;
constexpr size_t kMaxLine = 20 + 2 * kMaxText;  // excludes LF
constexpr size_t kMaxWire = kMaxLine + 1;
constexpr uint32_t kRxTimeoutMs = 2000;

struct Frame {
  char source = 'A';
  uint32_t sequence = 0;
  uint8_t length = 0;
  char text[kMaxText + 1] = {};
};

inline bool validText(const char *text, size_t length) {
  if (length == 0 || length > kMaxText) return false;
  for (size_t i = 0; i < length; ++i) {
    const uint8_t c = static_cast<uint8_t>(text[i]);
    if (c < 0x20 || c > 0x7e) return false;
  }
  return true;
}

inline uint16_t crc16(const char *data, size_t length) {
  uint16_t crc = 0xffff;
  for (size_t i = 0; i < length; ++i) {
    crc ^= static_cast<uint16_t>(static_cast<uint8_t>(data[i])) << 8;
    for (unsigned bit = 0; bit < 8; ++bit) {
      crc = (crc & 0x8000) ? (crc << 1) ^ 0x1021 : crc << 1;
    }
  }
  return crc;
}

inline char hexDigit(unsigned value) { return "0123456789ABCDEF"[value & 15]; }

inline int unhex(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

// Returns byte count, including LF; no terminating NUL is needed on the wire.
inline size_t encode(const Frame &frame, char *out, size_t capacity) {
  if ((frame.source != 'A' && frame.source != 'B') ||
      !validText(frame.text, frame.length)) return 0;
  const size_t bodyEnd = 15 + frame.length * 2;
  if (capacity < bodyEnd + 6) return 0;
  memcpy(out, "@B1|", 4);
  out[4] = frame.source;
  out[5] = '|';
  for (unsigned i = 0; i < 8; ++i) {
    out[6 + i] = hexDigit(frame.sequence >> (28 - i * 4));
  }
  out[14] = '|';
  for (size_t i = 0; i < frame.length; ++i) {
    const uint8_t c = static_cast<uint8_t>(frame.text[i]);
    out[15 + 2 * i] = hexDigit(c >> 4);
    out[16 + 2 * i] = hexDigit(c);
  }
  const uint16_t crc = crc16(out, bodyEnd);
  out[bodyEnd] = '|';
  for (unsigned i = 0; i < 4; ++i) out[bodyEnd + 1 + i] = hexDigit(crc >> (12 - i * 4));
  out[bodyEnd + 5] = '\n';
  return bodyEnd + 6;
}

// Decodes one complete line WITHOUT LF, leaving output untouched on failure.
inline bool decode(const char *line, size_t length, Frame &out) {
  if (length < 22 || length > kMaxLine || (length - 20) % 2 != 0) return false;
  if (memcmp(line, "@B1|", 4) != 0 || (line[4] != 'A' && line[4] != 'B') ||
      line[5] != '|' || line[14] != '|' || line[length - 5] != '|') return false;
  uint16_t expected = 0;
  for (size_t i = length - 4; i < length; ++i) {
    const int digit = unhex(line[i]);
    if (digit < 0) return false;
    expected = static_cast<uint16_t>((expected << 4) | digit);
  }
  if (crc16(line, length - 5) != expected) return false;
  Frame frame;
  frame.source = line[4];
  for (size_t i = 6; i < 14; ++i) {
    const int digit = unhex(line[i]);
    if (digit < 0) return false;
    frame.sequence = (frame.sequence << 4) | static_cast<unsigned>(digit);
  }
  frame.length = static_cast<uint8_t>((length - 20) / 2);
  for (size_t i = 0; i < frame.length; ++i) {
    const int hi = unhex(line[15 + i * 2]);
    const int lo = unhex(line[16 + i * 2]);
    if (hi < 0 || lo < 0) return false;
    frame.text[i] = static_cast<char>((hi << 4) | lo);
  }
  if (!validText(frame.text, frame.length)) return false;
  out = frame;
  return true;
}

enum class ParseResult { None, Complete, Invalid, Overflow };

class Parser {
 public:
  // Call while idle too. Unsigned subtraction also works across millis() wrap.
  bool expire(uint32_t now) {
    if (used_ && static_cast<uint32_t>(now - lastByte_) >= kRxTimeoutMs) {
      used_ = 0;
      return true;
    }
    return false;
  }

  ParseResult push(uint8_t byte, uint32_t now, Frame &out) {
    expire(now);
    // '@' is never present in the encoded payload, so it always resynchronizes.
    if (byte == '@') {
      used_ = 0;
      line_[used_++] = '@';
      lastByte_ = now;
      return ParseResult::None;
    }
    if (!used_) return ParseResult::None;
    lastByte_ = now;
    if (byte == '\n') {
      const bool valid = decode(line_, used_, out);
      used_ = 0;
      return valid ? ParseResult::Complete : ParseResult::Invalid;
    }
    if (used_ == sizeof(line_)) {
      used_ = 0;
      return ParseResult::Overflow;
    }
    if (byte < 0x20 || byte > 0x7e) {
      used_ = 0;
      return ParseResult::Invalid;
    }
    line_[used_++] = static_cast<char>(byte);
    return ParseResult::None;
  }

 private:
  char line_[kMaxLine] = {};
  size_t used_ = 0;
  uint32_t lastByte_ = 0;
};
}  // namespace bridge
