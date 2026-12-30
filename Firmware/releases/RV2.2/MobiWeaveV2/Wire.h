#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace mw {
using Time = uint64_t; // monotonic milliseconds, never a phone's Unix timestamp
constexpr uint16_t All = 0xffff;
constexpr size_t PayloadMax = 108, FrameMax = 168, RecordMax = 177;
constexpr unsigned StreamTimeout = 1000;

inline uint16_t get16(const uint8_t* p) { return p[0] | (uint16_t(p[1]) << 8); }
inline uint32_t get32(const uint8_t* p) { return get16(p) | (uint32_t(get16(p + 2)) << 16); }
inline uint64_t get64(const uint8_t* p) { return get32(p) | (uint64_t(get32(p + 4)) << 32); }
inline void put16(uint8_t* p, uint16_t v) {
  p[0] = uint8_t(v);
  p[1] = uint8_t(v >> 8);
}
inline void put32(uint8_t* p, uint32_t v) {
  put16(p, uint16_t(v));
  put16(p + 2, uint16_t(v >> 16));
}
inline void put64(uint8_t* p, uint64_t v) {
  put32(p, uint32_t(v));
  put32(p + 4, uint32_t(v >> 32));
}
inline bool nodeId(uint16_t id) { return id >= 1 && id <= 254; }
inline bool uuid4(const uint8_t* p) { return (p[6] & 0xf0) == 0x40 && (p[8] & 0xc0) == 0x80; }

struct Id {
  uint8_t bytes[16]{};
  bool operator==(const Id& b) const { return !memcmp(bytes, b.bytes, 16); }
  bool empty() const { return *this == Id{}; }
};
struct Key {
  uint64_t group = 0;
  uint32_t boot = 0, seq = 0;
  uint16_t source = 0;
  bool valid() const { return group && nodeId(source) && boot && seq; }
  bool operator==(const Key& b) const {
    return group == b.group && source == b.source && boot == b.boot && seq == b.seq;
  }
};
struct Data {
  Key key;
  uint16_t sender = 0, receiver = 0, dest = 0;
  uint32_t age = 0, life = 60000;
  uint8_t priority = 0, hops = 1, limit = 8, type = 0;
  Id terminal;
  uint8_t size = 0, payload[PayloadMax]{};
  bool sameContent(const Data& b) const;
};
enum AckCode : uint8_t { Accepted, AlreadyHave, Busy, Expired };
struct Ack {
  Key key;
  uint16_t sender = 0, receiver = 0;
  AckCode code = Accepted;
};
struct Frame {
  uint8_t bytes[FrameMax]{};
  size_t size = 0;
};
enum class Error {
  None,
  Header,
  Length,
  Crc,
  Address,
  Identity,
  Payload,
  Permission,
  Limit,
  Status
};
uint16_t crc16(const uint8_t* p, size_t n);
bool validConfig(const uint8_t* p);
bool validText(const uint8_t* p, size_t n);
bool validPayload(uint16_t dest, uint8_t type, const uint8_t* p, size_t n);
inline bool leaderOnly(uint8_t type) { return type == 3 || type == 5; }
void encodeKey(uint8_t* p, const Key& k);
void encode(const Data& d, Frame& f);
void encode(const Ack& a, Frame& f);
// Only call with a complete air frame. hop_count=0 is never accepted here.
Error decode(const uint8_t* p, size_t n, Data& d, Ack& a);

class Stream {
public:
  using Handler = void (*)(void*, const uint8_t*, size_t, Error, Time);
  void reset() { used = 0; }
  void feed(uint8_t b, Time now, Handler fn, void* ctx);
  void idle(Time now, Handler fn, void* ctx);
  size_t pending() const { return used; }

private:
  void scan(Time now, bool timeout, Handler fn, void* ctx);
  uint8_t buf[FrameMax]{};
  size_t used = 0;
  Time last = 0;
};
} // namespace mw
