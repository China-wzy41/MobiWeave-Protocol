#include "mw_wire.h"

#include <cstring>

namespace mw {

namespace {

constexpr uint8_t kMagic0 = 0xA5;
constexpr uint8_t kMagic1 = 0x5A;

void put16(uint8_t* buf, size_t& pos, uint16_t value) {
  buf[pos++] = static_cast<uint8_t>(value & 0xFF);
  buf[pos++] = static_cast<uint8_t>((value >> 8) & 0xFF);
}

void put32(uint8_t* buf, size_t& pos, uint32_t value) {
  for (int i = 0; i < 4; ++i) {
    buf[pos++] = static_cast<uint8_t>((value >> (8 * i)) & 0xFF);
  }
}

uint16_t get16(const uint8_t* buf) {
  return static_cast<uint16_t>(buf[0]) |
         static_cast<uint16_t>(static_cast<uint16_t>(buf[1]) << 8);
}

uint32_t get32(const uint8_t* buf) {
  return static_cast<uint32_t>(buf[0]) |
         (static_cast<uint32_t>(buf[1]) << 8) |
         (static_cast<uint32_t>(buf[2]) << 16) |
         (static_cast<uint32_t>(buf[3]) << 24);
}

}  // namespace

// ---------------------------------------------------------------- CRC
uint16_t crc16(const uint8_t* data, size_t length) {
  uint16_t crc = 0xFFFF;
  for (size_t i = 0; i < length; ++i) {
    crc ^= static_cast<uint16_t>(data[i]) << 8;
    for (uint8_t bit = 0; bit < 8; ++bit) {
      if (crc & 0x8000) {
        crc = static_cast<uint16_t>((crc << 1) ^ 0x1021);
      } else {
        crc = static_cast<uint16_t>(crc << 1);
      }
    }
  }
  return crc;
}

// ---------------------------------------------------------------- 编解码
size_t encodeData(const DataFrame& frame, uint8_t* out, size_t capacity) {
  if (out == nullptr || frame.payloadLen > kPayloadMax) {
    return 0;
  }
  const size_t bodyLength = kDataFixed + frame.payloadLen;
  const size_t total = kFrameOverhead + bodyLength;
  if (capacity < total) {
    return 0;
  }

  size_t pos = 0;
  out[pos++] = kMagic0;
  out[pos++] = kMagic1;
  out[pos++] = kVersion;
  out[pos++] = kTypeData;
  put16(out, pos, static_cast<uint16_t>(bodyLength));

  put16(out, pos, frame.sender);
  put16(out, pos, frame.receiver);
  put16(out, pos, frame.id.source);
  put16(out, pos, frame.destination);
  put32(out, pos, frame.id.boot);
  put32(out, pos, frame.id.seq);
  out[pos++] = frame.priority;
  put32(out, pos, frame.ageMs);
  put32(out, pos, frame.lifetimeMs);
  out[pos++] = frame.hopCount;
  out[pos++] = frame.hopLimit;
  out[pos++] = frame.payloadType;
  for (size_t i = 0; i < frame.payloadLen; ++i) {
    out[pos++] = frame.payload[i];
  }

  put16(out, pos, crc16(out + 2, pos - 2));
  return pos;
}

size_t encodeAck(const AckFrame& frame, uint8_t* out, size_t capacity) {
  if (out == nullptr) {
    return 0;
  }
  const size_t total = kFrameOverhead + kAckBodyLen;
  if (capacity < total) {
    return 0;
  }

  size_t pos = 0;
  out[pos++] = kMagic0;
  out[pos++] = kMagic1;
  out[pos++] = kVersion;
  out[pos++] = kTypeAck;
  put16(out, pos, static_cast<uint16_t>(kAckBodyLen));

  put16(out, pos, frame.sender);
  put16(out, pos, frame.receiver);
  put16(out, pos, frame.id.source);
  put32(out, pos, frame.id.boot);
  put32(out, pos, frame.id.seq);
  out[pos++] = static_cast<uint8_t>(frame.status);

  put16(out, pos, crc16(out + 2, pos - 2));
  return pos;
}

const char* parseResultName(ParseResult result) {
  switch (result) {
    case ParseResult::Ok: return "OK";
    case ParseResult::NeedMore: return "NEED_MORE";
    case ParseResult::BadMagic: return "BAD_MAGIC";
    case ParseResult::BadVersion: return "UNSUPPORTED_VERSION";
    case ParseResult::BadType: return "UNSUPPORTED_TYPE";
    case ParseResult::BadLength: return "BAD_LENGTH";
    case ParseResult::BadCrc: return "BAD_CRC";
  }
  return "UNKNOWN";
}

ParseResult decodeFrame(const uint8_t* buf, size_t length, Frame& out,
                        size_t& consumed) {
  consumed = 0;
  if (length < kFrameOverhead) {
    return ParseResult::NeedMore;
  }
  if (buf[0] != kMagic0 || buf[1] != kMagic1) {
    return ParseResult::BadMagic;
  }
  if (buf[2] != kVersion) {
    return ParseResult::BadVersion;
  }
  const uint8_t type = buf[3];
  if (type != kTypeData && type != kTypeAck) {
    return ParseResult::BadType;
  }
  const uint16_t bodyLength = get16(buf + 4);
  if (type == kTypeData) {
    if (bodyLength < kDataFixed || bodyLength > kDataBodyMax) {
      return ParseResult::BadLength;
    }
  } else {
    if (bodyLength != kAckBodyLen) {
      return ParseResult::BadLength;
    }
  }

  const size_t total = kFrameOverhead + bodyLength;
  if (length < total) {
    return ParseResult::NeedMore;
  }
  if (get16(buf + total - 2) != crc16(buf + 2, total - 4)) {
    return ParseResult::BadCrc;
  }

  const uint8_t* body = buf + 6;
  out.type = type;
  if (type == kTypeData) {
    DataFrame& d = out.data;
    d.sender = get16(body);
    d.receiver = get16(body + 2);
    d.id.source = get16(body + 4);
    d.destination = get16(body + 6);
    d.id.boot = get32(body + 8);
    d.id.seq = get32(body + 12);
    d.priority = body[16];
    d.ageMs = get32(body + 17);
    d.lifetimeMs = get32(body + 21);
    d.hopCount = body[25];
    d.hopLimit = body[26];
    d.payloadType = body[27];
    d.payloadLen = bodyLength - kDataFixed;
    if (d.payloadLen > kPayloadMax) {
      return ParseResult::BadLength;
    }
    std::memcpy(d.payload, body + kDataFixed, d.payloadLen);
  } else {
    AckFrame& a = out.ack;
    a.sender = get16(body);
    a.receiver = get16(body + 2);
    a.id.source = get16(body + 4);
    a.id.boot = get32(body + 6);
    a.id.seq = get32(body + 10);
    a.status = static_cast<AckStatus>(body[14]);
  }

  consumed = total;
  return ParseResult::Ok;
}

const char* submitParseName(SubmitParse result) {
  switch (result) {
    case SubmitParse::Ok: return "OK";
    case SubmitParse::BadMagic: return "BAD_MAGIC";
    case SubmitParse::BadVersion: return "UNSUPPORTED_VERSION";
    case SubmitParse::BadType: return "UNSUPPORTED_TYPE";
    case SubmitParse::BadLength: return "BAD_LENGTH";
    case SubmitParse::BadCrc: return "BAD_CRC";
  }
  return "UNKNOWN";
}

SubmitParse parseSubmitFrame(const uint8_t* buf, size_t length, uint16_t& destination,
                             uint8_t& payloadType, uint8_t* payloadOut, size_t payloadCap,
                             size_t& payloadLen) {
  // Separate from decodeFrame()+receiveData(). A submit frame's sender, source,
  // boot_counter and sequence are intentionally 0; the radio path would drop it.
  payloadLen = 0;
  if (buf == nullptr || !startsWithV1Magic(buf, length)) return SubmitParse::BadMagic;
  if (length < kFrameOverhead) return SubmitParse::BadLength;
  if (buf[2] != kVersion) return SubmitParse::BadVersion;
  if (buf[3] != kTypeData) return SubmitParse::BadType;
  const uint16_t bodyLength = get16(buf + 4);
  if (bodyLength < kDataFixed || bodyLength > kDataBodyMax) return SubmitParse::BadLength;
  const size_t total = kFrameOverhead + bodyLength;
  if (length != total) return SubmitParse::BadLength;
  if (get16(buf + total - 2) != crc16(buf + 2, total - 4)) return SubmitParse::BadCrc;

  const uint8_t* body = buf + 6;
  destination = get16(body + 6);
  payloadType = body[27];
  payloadLen = bodyLength - kDataFixed;
  if (payloadLen > payloadCap || (payloadLen && payloadOut == nullptr)) return SubmitParse::BadLength;
  if (payloadLen) std::memcpy(payloadOut, body + kDataFixed, payloadLen);
  return SubmitParse::Ok;
}

// ---------------------------------------------------------------- 流式分帧
size_t StreamParser::push(uint8_t byte, Frame& out) {
  if(used_==sizeof(buffer_)) { discard(1); ++stats_.overflow; }
  buffer_[used_++]=byte;
  return next(out);
}
size_t StreamParser::feed(const uint8_t* bytes, size_t length, Frame& out, size_t& inputConsumed) {
  inputConsumed = 0;
  if (const size_t ready = next(out)) return ready;
  for (size_t i = 0; i < length; ++i) {
    if (used_ == sizeof(buffer_)) {
      // 缓冲区满仍凑不齐，丢掉最早一字节重新同步
      discard(1);
      ++stats_.overflow;
      lastResult_ = ParseResult::BadLength;
    }
    buffer_[used_++] = bytes[i];
    ++inputConsumed;

    const size_t consumed = next(out);
    if (consumed) return consumed;
  }
  return 0;
}

size_t StreamParser::next(Frame& out, bool idle) {
  lastResult_ = ParseResult::NeedMore;
  while (true) {
    // 找帧头
    while (used_ > 0 && buffer_[0] != kMagic0) {
      discard(1);
    }
    if (used_ < 2) {
      if (idle && used_) { ++stats_.truncated; discard(used_); }
      break;
    }
    if (buffer_[1] != kMagic1) {
      discard(1);
      continue;
    }
    if (used_ < 6) {
      if (idle) { ++stats_.truncated; discard(used_); }
      break;
    }

    const uint8_t type = buffer_[3];
    const uint16_t bodyLength = get16(buffer_ + 4);
    const bool headerOk =
        buffer_[2] == kVersion &&
        ((type == kTypeData && bodyLength >= kDataFixed && bodyLength <= kDataBodyMax) ||
         (type == kTypeAck && bodyLength == kAckBodyLen));
    if (!headerOk) {
      lastResult_ = (buffer_[2] != kVersion) ? ParseResult::BadVersion
                    : (type != kTypeData && type != kTypeAck) ? ParseResult::BadType
                                                              : ParseResult::BadLength;
      if (lastResult_ == ParseResult::BadVersion) ++stats_.badVersion;
      else if (lastResult_ == ParseResult::BadType) ++stats_.badType;
      else ++stats_.badLength;
      discard(1);
      continue;
    }

    const size_t total = kFrameOverhead + bodyLength;
    if (used_ < total) {
      if (idle) {
        ++stats_.truncated;
        discard(1);
        continue;
      }
      break;   // 半帧，等后续字节
    }

    size_t consumed = 0;
    const ParseResult result = decodeFrame(buffer_, used_, out, consumed);
    if (result != ParseResult::Ok) {
      lastResult_ = result;
      if (result == ParseResult::BadCrc) ++stats_.badCrc;
      else ++stats_.badLength;
      discard(1);
      continue;
    }

    // 成功：吃掉这一帧，返回给调用方
    std::memmove(buffer_, buffer_ + consumed, used_ - consumed);
    used_ -= consumed;
    lastResult_ = ParseResult::Ok;
    ++stats_.frames;
    return consumed;
  }
  return 0;
}

}  // namespace mw
