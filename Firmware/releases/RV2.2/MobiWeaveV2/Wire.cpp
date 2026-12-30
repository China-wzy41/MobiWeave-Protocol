#include "Wire.h"
namespace mw {
uint16_t crc16(const uint8_t* p, size_t n) {
  uint16_t crc = 0xffff;
  while (n--) {
    crc ^= uint16_t(*p++) << 8;
    for (int i = 0; i < 8; ++i)
      crc = uint16_t((crc << 1) ^ ((crc & 0x8000) ? 0x1021 : 0));
  }
  return crc;
}
bool validConfig(const uint8_t* p) {
  return get64(p) && nodeId(p[8]) && p[9] == (p[8] == 1 ? 1 : 2) && p[10] == 1 && p[11] == 0;
}
// RFC 3629: exclude overlong sequences, surrogates and code points above U+10FFFF.
bool validText(const uint8_t* p, size_t n) {
  if (!n)
    return false;
  for (size_t i = 0; i < n;) {
    uint8_t c = p[i++];
    if (c < 0x80)
      continue;
    if (c < 0xc2 || c > 0xf4)
      return false;
    unsigned m = c < 0xe0 ? 1 : c < 0xf0 ? 2 : 3;
    if (n - i < m)
      return false;
    if ((c == 0xe0 && p[i] < 0xa0) || (c == 0xed && p[i] >= 0xa0) || (c == 0xf0 && p[i] < 0x90) ||
        (c == 0xf4 && p[i] >= 0x90))
      return false;
    while (m--)
      if ((p[i++] & 0xc0) != 0x80)
        return false;
  }
  return true;
}
bool validPayload(uint16_t dest, uint8_t type, const uint8_t* p, size_t n) {
  if ((dest != All && !nodeId(dest)) || n > PayloadMax)
    return false;
  switch (type) {
  case 1:
    return validText(p, n);
  case 2:
  case 3: {
    if (n != 16 || (type == 3 && dest != All))
      return false;
    const int32_t lat = int32_t(get32(p)), lon = int32_t(get32(p + 4));
    // Bytes 8..15 are the original uint64 Unix ms, including zero (unknown).
    return lat >= -900000000 && lat <= 900000000 && lon >= -1800000000 && lon <= 1800000000;
  }
  case 4:
  case 5:
    return dest == All && n >= 9 && n <= 56 && get64(p) != 0 && validText(p + 8, n - 8);
  case 6:
    return nodeId(dest) && n >= 17 && uuid4(p) && validText(p + 16, n - 16);
  default:
    return false;
  }
}
bool Data::sameContent(const Data& b) const {
  return key == b.key && dest == b.dest && life == b.life && priority == b.priority &&
         limit == b.limit && type == b.type && terminal == b.terminal && size == b.size &&
         !memcmp(payload, b.payload, size);
}
void encodeKey(uint8_t* p, const Key& k) {
  put64(p, k.group);
  put16(p + 8, k.source);
  put32(p + 10, k.boot);
  put32(p + 14, k.seq);
}
static uint8_t* start(Frame& f, uint8_t kind, uint16_t len, const Key& key, uint16_t sender,
                      uint16_t receiver) {
  f.size = len + 8;
  auto p = f.bytes;
  p[0] = 0xa5;
  p[1] = 0x5a;
  p[2] = 2;
  p[3] = kind;
  put16(p + 4, len);
  p += 6;
  put64(p, key.group);
  put16(p + 8, sender);
  put16(p + 10, receiver);
  put16(p + 12, key.source);
  return p;
}
static void finish(Frame& f) { put16(f.bytes + f.size - 2, crc16(f.bytes + 2, f.size - 4)); }
void encode(const Data& d, Frame& f) {
  if (d.size > PayloadMax) {
    f.size = 0;
    return;
  }
  auto p = start(f, 1, 52 + d.size, d.key, d.sender, d.receiver);
  put16(p + 14, d.dest);
  put32(p + 16, d.key.boot);
  put32(p + 20, d.key.seq);
  p[24] = d.priority;
  put32(p + 25, d.age);
  put32(p + 29, d.life);
  p[33] = d.hops;
  p[34] = d.limit;
  p[35] = d.type;
  memcpy(p + 36, d.terminal.bytes, 16);
  memcpy(p + 52, d.payload, d.size);
  finish(f);
}
void encode(const Ack& a, Frame& f) {
  auto p = start(f, 2, 23, a.key, a.sender, a.receiver);
  put32(p + 14, a.key.boot);
  put32(p + 18, a.key.seq);
  p[22] = a.code;
  finish(f);
}
static Error header(const uint8_t* p) {
  if (p[0] != 0xa5 || p[1] != 0x5a || p[2] != 2 || (p[3] != 1 && p[3] != 2))
    return Error::Header;
  auto len = get16(p + 4);
  if (p[3] == 1 ? (len < 52 || len > 160) : len != 23)
    return Error::Length;
  return Error::None;
}
Error decode(const uint8_t* f, size_t n, Data& d, Ack& a) {
  if (n < 8 || n > FrameMax || size_t(get16(f + 4)) + 8 != n)
    return Error::Length;
  Error err = header(f);
  if (err != Error::None)
    return err;
  if (crc16(f + 2, n - 4) != get16(f + n - 2))
    return Error::Crc;
  const uint8_t* p = f + 6;
  auto sender = get16(p + 8), rcv = get16(p + 10);
  if (!nodeId(sender) || sender == rcv)
    return Error::Address;
  Key k;
  k.group = get64(p);
  k.source = get16(p + 12);
  if (f[3] == 2) {
    k.boot = get32(p + 14);
    k.seq = get32(p + 18);
    if (!nodeId(rcv))
      return Error::Address;
    if (!k.valid())
      return Error::Identity;
    if (p[22] > Expired)
      return Error::Status;
    a = {k, sender, rcv, AckCode(p[22])};
    return Error::None;
  }
  k.boot = get32(p + 16);
  k.seq = get32(p + 20);
  if (!k.valid() || !uuid4(p + 36))
    return Error::Identity;
  d.key = k;
  d.sender = sender;
  d.receiver = rcv;
  d.dest = get16(p + 14);
  if ((rcv != All && !nodeId(rcv)) || (d.dest == All && rcv != All) || d.dest == k.source)
    return Error::Address;
  d.priority = p[24];
  d.age = get32(p + 25);
  d.life = get32(p + 29);
  d.hops = p[33];
  d.limit = p[34];
  d.type = p[35];
  d.size = uint8_t(n - 60);
  if (d.priority > 2 || !d.life || !d.hops || d.hops > d.limit)
    return Error::Limit;
  if (leaderOnly(d.type) && k.source != 1)
    return Error::Permission;
  if (!validPayload(d.dest, d.type, p + 52, d.size))
    return Error::Payload;
  memcpy(d.terminal.bytes, p + 36, 16);
  memcpy(d.payload, p + 52, d.size);
  return Error::None;
}
// Slide one byte on a bad candidate. Even an incomplete false header can
// contain a complete following frame, recovered when the stream falls idle.
void Stream::scan(Time now, bool timeout, Handler fn, void* ctx) {
  size_t pos = 0;
  while (pos < used) {
    const auto p = buf + pos;
    const size_t left = used - pos;
    if (p[0] != 0xa5 || (left > 1 && p[1] != 0x5a)) {
      ++pos;
      continue;
    }
    Error e = left >= 6 ? header(p) : Error::None;
    size_t want = left >= 6 ? size_t(get16(p + 4)) + 8 : 6;
    if (e == Error::None && left < want) {
      if (!timeout)
        break;
      e = Error::Length;
    }
    if (e == Error::None && crc16(p + 2, want - 4) != get16(p + want - 2))
      e = Error::Crc;
    if (e == Error::None) {
      fn(ctx, p, want, e, now);
      pos += want;
    } else {
      fn(ctx, p, left, e, now);
      ++pos;
    }
  }
  used -= pos;
  if (used && pos)
    memmove(buf, buf + pos, used);
}
void Stream::idle(Time now, Handler fn, void* ctx) {
  if (used && now - last >= StreamTimeout)
    scan(now, true, fn, ctx);
}
void Stream::feed(uint8_t b, Time now, Handler fn, void* ctx) {
  idle(now, fn, ctx);
  // scan always leaves fewer than FrameMax bytes, including on bad CRC.
  buf[used++] = b;
  last = now;
  scan(now, false, fn, ctx);
}
} // namespace mw
