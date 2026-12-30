#include "Board.h"
#include "Monitor.h"
#include "Storage.h"
#include <algorithm>
#include <array>
#include <cstdlib>
#include <cstdio>
#include <deque>
#include <map>
#include <random>
#include <string>
#include <vector>

using namespace mw;
using Bytes = std::vector<uint8_t>;
#include "vectors.h"
#define CHECK(condition)                                                                           \
  do {                                                                                             \
    if (!(condition)) {                                                                            \
      std::fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition);                            \
      std::abort();                                                                                \
    }                                                                                              \
  } while (0)
constexpr uint64_t G = 0x0102030405060708ULL;
Id phone(int i = 1) {
  Id id;
  memcpy(id.bytes, (i == 2 ? vChat.data() + 10 : vPrivate.data() + 42), 16);
  if (i > 2)
    id.bytes[0] = uint8_t(i);
  return id;
}
Id token(int i) {
  Id id{};
  id.bytes[0] = uint8_t(i + 42);
  return id;
}
Settings settings(uint8_t node = 1, uint64_t g = G) {
  Settings s{};
  if (node) {
    put64(s.config, g);
    s.config[8] = node;
    s.config[9] = node == 1 ? 1 : 2;
    s.config[10] = 1;
    s.owner = token(1);
  }
  return s;
}
Bytes wire(const Data& d) {
  Frame f;
  encode(d, f);
  return Bytes(f.bytes, f.bytes + f.size);
}
Bytes wire(const Ack& a) {
  Frame f;
  encode(a, f);
  return Bytes(f.bytes, f.bytes + f.size);
}
Data parseData(const Bytes& f) {
  Data d;
  Ack a;
  CHECK(f[3] == 1 && decode(f.data(), f.size(), d, a) == Error::None);
  return d;
}
Ack ack(const Bytes& f) {
  Data d;
  Ack a;
  CHECK(f[3] == 2 && decode(f.data(), f.size(), d, a) == Error::None);
  return a;
}
Error checkFrame(const Bytes& f) {
  Data d;
  Ack a;
  return decode(f.data(), f.size(), d, a);
}
Bytes make(uint16_t id, const Bytes& record, uint16_t offset = 0, uint16_t take = 0) {
  Bytes b(6);
  put16(b.data(), id);
  put16(b.data() + 2, uint16_t(record.size()));
  put16(b.data() + 4, offset);
  b.insert(b.end(), record.begin() + offset, take ? record.begin() + offset + take : record.end());
  return b;
}
Bytes cursor(uint8_t kind, uint32_t boot, uint32_t seq) {
  Bytes r(9);
  r[0] = kind;
  put32(r.data() + 1, boot);
  put32(r.data() + 5, seq);
  return make(51, r);
}
Bytes tail(const Bytes& b, size_t index) {
  CHECK(index <= b.size());
  return Bytes(b.begin() + index, b.end());
}
struct TestPort final : Platform {
  Board b;
  Settings saved;
  Time now = 10;
  bool failed = false, blockAir = false;
  unsigned savedCount = 0;
  int blockPhone = -1;
  std::vector<Bytes> air;
  struct Receiver {
    Bytes partial;
    uint16_t transfer = 0, total = 0;
    std::deque<Bytes> records;
    size_t fragments = 0;
  };
  std::map<int, Receiver> ble;
  std::vector<std::string> events;
  Health health;
  int acceptPair = -1, denyPair = -1;
  explicit TestPort(uint8_t node = 1, uint32_t boot = 7) : b(*this), saved(settings(node)) {
    CHECK(b.begin(boot, 0x4d57000000000001ULL, saved, now));
  }
  uint32_t randomWord() override { return 0; }
  void event(const char* e, const Key& key, uint32_t a, uint32_t n) override {
    health.totals.event(e, key, a, n, b.net.node());
    events.emplace_back(e);
  }
  bool logged(const char* e) const {
    return std::find(events.begin(), events.end(), e) != events.end();
  }
  bool radio(const Frame& f) override {
    CHECK(f.size > 0 && f.size <= FrameMax);
    if (blockAir)
      return false;
    air.emplace_back(f.bytes, f.bytes + f.size);
    CHECK(checkFrame(air.back()) == Error::None);
    return true;
  }
  void compare(uint16_t conn, bool allow) override { (allow ? acceptPair : denyPair) = conn; }
  void flushRx() override {}
  bool save(const Settings& next) override {
    if (failed)
      return false;
    CHECK(next.valid());
    saved = next;
    ++savedCount;
    return true;
  }
  bool notify(uint16_t conn, const uint8_t* p, size_t n) override {
    if (conn == blockPhone)
      return false;
    CHECK(n > 6 && n <= 183);
    auto& r = ble[conn];
    if (!get16(p + 4)) {
      r.transfer = get16(p);
      r.total = get16(p + 2);
      r.partial.clear();
    }
    CHECK(get16(p) == r.transfer && get16(p + 2) == r.total && get16(p + 4) == r.partial.size());
    r.partial.insert(r.partial.end(), p + 6, p + n);
    ++r.fragments;
    CHECK(r.partial.size() <= r.total);
    if (r.partial.size() == r.total) {
      r.records.push_back(r.partial);
      r.partial.clear();
    }
    return true;
  }
  Bytes pop(int h, uint8_t type) {
    auto& q = ble[h].records;
    CHECK(!q.empty());
    auto front = q.front();
    q.pop_front();
    CHECK(!front.empty() && front[0] == type);
    return front;
  }
  bool empty(int h) { return ble[h].records.empty(); }
  Att wr(int h, Attr attr, const uint8_t* p, size_t n) { return b.write(h, attr, p, n, now); }
  Att rx(int h, const Bytes& packet) { return wr(h, Attr::Rx, packet.data(), packet.size()); }
  Att bind(int h, int i) { return wr(h, Attr::Bind, phone(i).bytes, 16); }
  Bytes read(int h, Attr attr) {
    uint8_t out[16]{};
    size_t n = 0;
    CHECK(b.read(h, attr, out, n, now) == Att::Ok);
    return Bytes(out, out + n);
  }
  void connect(int h, int identity, uint16_t mtu = 247) {
    CHECK(b.open(h));
    CHECK(b.secure(h, token(identity)));
    b.mtu(h, mtu);
    CHECK(read(h, Attr::Capability) == Bytes{2});
    CHECK(read(h, Attr::Device).size() == 8);
    CHECK(read(h, Attr::Config).size() == 12);
  }
  void enroll(int h, int i, uint16_t mtu = 247) {
    connect(h, i, mtu);
    Att r = bind(h, i);
    if (r == Att::Denied) {
      CHECK(b.prompt() == Action::Register);
      b.shortPress(now);
      r = bind(h, i);
    }
    CHECK(r == Att::Ok);
    b.subscribe(h, true);
  }
  void sync(int h, uint32_t boot = 0, uint32_t number = 0) {
    CHECK(rx(h, cursor(4, boot, number)) == Att::Ok);
    tick();
    auto s = pop(h, 7);
    CHECK(s.size() == 9 && get32(s.data() + 1) == b.net.bootId());
  }
  void start(int h, int i, uint16_t mtu = 247) {
    enroll(h, i, mtu);
    sync(h);
  }
  void tick(Time delta = 0) {
    now += delta;
    b.tick(now);
  }
  void run(unsigned count) {
    for (unsigned i = 0; i < count; ++i)
      tick(10);
  }
  void inject(const Bytes& bytes) {
    health.totals.rxBytes += uint32_t(bytes.size());
    health.totals.lastByte = now;
    for (uint8_t v : bytes)
      b.byte(v, now);
  }
  void receive(const Bytes& bytes) { b.net.receive(bytes.data(), bytes.size(), now); }
  Result submit(uint16_t dest, uint8_t type, const Bytes& txt, int i = 1) {
    Key k;
    return b.net.submit(phone(i), dest, type, txt.data(), txt.size(), k, now);
  }
};
void vectors() {
  CHECK(crc16((const uint8_t*)"123456789", 9) == 0x29b1);
  for (const auto* f : {&vPosition, &vAck, &vRally, &vPrivate, &vForeignPosition, &vForeignAck}) {
    CHECK((*f == ((*f)[3] == 1 ? wire(parseData(*f)) : wire(ack(*f)))));
    for (size_t i = 0; i < f->size(); ++i) {
      Bytes bad = *f;
      bad[i] ^= 1;
      CHECK(checkFrame(bad) != Error::None);
      bad.resize(i);
      CHECK(checkFrame(bad) != Error::None);
    }
  }
  CHECK(get64(parseData(vPosition).payload + 8) == 1797386400000ULL);
  CHECK(get64(parseData(vRally).payload + 8) == 1797386700000ULL);
  TestPort t(2);
  t.inject(vForeignPosition);
  t.tick(100);
  CHECK(t.b.net.newest() == 0 && t.air.empty());
  t.inject(vPosition);
  t.tick(60);
  CHECK(t.air.size() == 1 && t.air[0] == vAck && t.b.net.newest() == 1);
  t.inject(vPosition);
  t.tick(400);
  CHECK(ack(t.air.back()).code == AlreadyHave && t.b.net.newest() == 1);
  Data d = parseData(vPosition);
  d.payload[8] ^= 1;
  t.inject(wire(d));
  t.tick(500);
  CHECK(t.air.size() == 2 && t.logged("ID_CONFLICT"));
  d.age = d.life;
  t.inject(wire(d));
  t.tick(60);
  CHECK(ack(t.air.back()).code == Expired);
  TestPort f;
  f.start(1, 1);
  CHECK(f.rx(1, vCoord0) == Att::Ok);
  f.tick();
  auto result = f.pop(1, 2);
  CHECK(result.size() == 22 && get16(&result[1]) == 50 && !result[3]);
  auto pos = parseData(f.air[0]);
  CHECK(pos.type == 2 && get64(pos.payload + 8) == 1797386400000ULL && pos.receiver == All);
  CHECK(f.rx(1, vCoord1) == Att::Ok);
  f.tick(800);
  CHECK(f.pop(1, 2)[3] == 0);
  CHECK(get64(parseData(f.air.back()).payload + 8) == 1797386700000ULL);
  f.tick();
  CHECK(get64(parseData(tail(f.pop(1, 5), 9)).payload + 8) == 1797386700000ULL);
}
void validator() {
  for (auto b :
       {Bytes{0}, Bytes{0xc2, 0x80}, Bytes{0xe9, 0x98, 0x9f}, Bytes{0xf4, 0x8f, 0xbf, 0xbf}})
    CHECK(validText(b.data(), b.size()));
  for (auto b :
       {Bytes{}, Bytes{0x80}, Bytes{0xc0, 0x80}, Bytes{0xe0, 0x80, 0x80}, Bytes{0xe2, 0x82},
        Bytes{0xed, 0xa0, 0x80}, Bytes{0xf4, 0x90, 0x80, 0x80}, Bytes{0xf5, 0x81, 0x81, 0x81}})
    CHECK(!validText(b.data(), b.size()));
  Bytes coords(16);
  put32(coords.data(), uint32_t(-900000000));
  put32(coords.data() + 4, 1800000000);
  CHECK(validPayload(All, 2, coords.data(), 16) && validPayload(All, 3, coords.data(), 16));
  CHECK(!validPayload(All, 2, coords.data(), 8) && !validPayload(All, 3, coords.data(), 8));
  put32(coords.data() + 4, 1800000001);
  CHECK(!validPayload(All, 3, coords.data(), 16));
  put32(coords.data() + 4, 0);
  put32(coords.data(), 900000001);
  CHECK(!validPayload(2, 2, coords.data(), 16));
  Bytes name(56, 'x');
  CHECK(validPayload(All, 4, name.data(), 56));
  put64(name.data(), 0);
  CHECK(!validPayload(All, 4, name.data(), 56));
  put64(name.data(), 1);
  CHECK(!validPayload(2, 5, name.data(), 9) && !validPayload(All, 5, name.data(), 8));
  CHECK(!validPayload(All, 5, name.data(), 57) && validPayload(All, 5, name.data(), 56));
  auto base = parseData(vRally);
  for (unsigned i = 0; i < 12; ++i) {
    Data d = base;
    switch (i) {
    case 0:
      d.hops = 0;
      break;
    case 1:
      d.limit = 0;
      break;
    case 2:
      d.priority = 3;
      break;
    case 3:
      d.key.boot = 0;
      break;
    case 4:
      d.key.seq = 0;
      break;
    case 5:
      d.key.source = 2;
      break;
    case 6:
      d.receiver = 3;
      break;
    case 7:
      d.type = 0;
      break;
    case 8:
      d.terminal.bytes[6] = 0;
      break;
    case 9:
      d.size = 8;
      break;
    case 10:
      d.life = 0;
      break;
    case 11:
      d.dest = 0;
      break;
    }
    CHECK(checkFrame(wire(d)) != Error::None);
  }
  auto chat = parseData(vPrivate);
  CHECK(chat.terminal == phone(1) && !memcmp(chat.payload, phone(2).bytes, 16));
  chat.payload[8] = 0;
  CHECK(checkFrame(wire(chat)) == Error::Payload);
  TestPort t(2);
  t.start(2, 2);
  CHECK(t.rx(2, vCoord1) == Att::Ok);
  t.tick();
  CHECK(t.pop(2, 2)[3] == 4);
  CHECK(t.submit(All, 5, name) == Result::Forbidden);
  CHECK(t.submit(All, 4, name) == Result::Ok);
  auto old = vCoord0;
  old.resize(18);
  old[2] = 12;
  CHECK(t.rx(2, old) == Att::Ok);
  t.tick();
  CHECK(t.pop(2, 2)[3] == 3);
  CHECK(t.submit(0, 1, {'a'}) == Result::Invalid);
  CHECK(t.submit(1, 1, Bytes(109, 'x')) == Result::Invalid);
  CHECK(t.submit(All, 6, tail(vChat, 10)) == Result::Invalid);
  CHECK(t.submit(All, 2, Bytes(16)) == Result::Ok);
}
void lifecycle() {
  TestPort t(0);
  auto& b = t.b;
  CHECK(b.configuring() && !b.net.active() && b.open(1));
  auto s = settings(1);
  auto invalid = s;
  CHECK(t.read(1, Attr::Config) == Bytes(12));
  CHECK(t.wr(1, Attr::Config, s.config, 12) == Att::Encryption);
  CHECK(b.requestPair(1, t.now));
  b.shortPress(t.now);
  CHECK(b.secure(1, token(1)));
  CHECK(t.wr(1, Attr::Config, s.config, 13) == Att::Length);
  for (unsigned i = 0; i < 6; ++i) {
    invalid = s;
    if (i == 0)
      memset(invalid.config, 0, 8);
    if (i == 1)
      invalid.config[8] = 0;
    if (i == 2)
      invalid.config[9] = 2;
    if (i == 3)
      invalid.config[10] = 2;
    if (i == 4)
      invalid.config[11] = 1;
    if (i == 5)
      invalid.config[8] = 255;
    CHECK(t.wr(1, Attr::Config, invalid.config, 12) == Att::Value);
  }
  t.failed = true;
  CHECK(t.wr(1, Attr::Config, s.config, 12) == Att::Io);
  CHECK(t.saved.group() == 0);
  t.failed = false;
  CHECK(t.wr(1, Attr::Config, s.config, 12) == Att::Ok);
  CHECK(t.wr(1, Attr::Config, s.config, 12) == Att::Ok && t.savedCount == 1);
  CHECK(t.read(1, Attr::Config) == Bytes(s.config, s.config + 12));
  CHECK(t.wr(1, Attr::Config, settings(2).config, 12) == Att::Value);
  t.tick(110000);
  t.read(1, Attr::Config);
  t.tick(119999);
  CHECK(b.configuring());
  t.tick(1);
  CHECK(!b.configuring() && b.net.active());
  CHECK(t.wr(1, Attr::Clear, s.config, 8) == Att::Denied);
  t.b.close(1);
  t.start(1, 1);
  CHECK(t.rx(1, vHi) == Att::Ok);
  t.tick();
  CHECK(t.pop(1, 2)[3] == 0);
  CHECK(t.rx(1, vSplit0) == Att::Ok);
  b.longPress(t.now);
  CHECK(t.rx(1, vSplit1) == Att::Value);
  CHECK(t.rx(1, vHi) == Att::Ok);
  t.tick();
  CHECK(t.pop(1, 2)[3] == 6);
  t.inject(vPrivate);
  auto diff = settings(1, G + 1);
  CHECK(t.wr(1, Attr::Clear, diff.config, 8) == Att::Value);
  t.failed = true;
  CHECK(t.wr(1, Attr::Clear, s.config, 8) == Att::Io);
  CHECK(t.saved.group() == G);
  t.failed = false;
  CHECK(t.wr(1, Attr::Clear, s.config, 8) == Att::Ok);
  CHECK(t.read(1, Attr::Config) == Bytes(12));
  CHECK(t.wr(1, Attr::Clear, s.config, 8) == Att::Ok && t.saved.registered[0].bond.empty());
  CHECK(!b.net.nextMail(0, phone(1), t.now) && !b.net.queued());
  CHECK(t.wr(1, Attr::Config, diff.config, 12) == Att::Denied);
  t.b.shortPress(t.now);
  CHECK(t.wr(1, Attr::Config, diff.config, 12) == Att::Ok);
  CHECK(t.wr(1, Attr::Clear, s.config, 8) == Att::Value);
  b.longPress(t.now);
  t.b.close(1);
  t.enroll(1, 1);
  t.sync(1);
  CHECK(t.rx(1, vHi) == Att::Ok);
  t.tick(1500);
  auto result = t.pop(1, 2);
  CHECK(get64(&result[4]) == G + 1 && get32(&result[14]) == 7 && get32(&result[18]) == 2);
  CHECK(t.b.net.newest() == 2 && t.b.net.discarded() == 1);
  t.tick();
  CHECK(get32(t.pop(1, 5).data() + 5) == 2);
  Storage blob;
  blob.pack(7, t.saved);
  uint32_t prior = 0;
  Settings restored;
  CHECK(blob.unpack(prior, restored) && prior == 7 && restored.group() == G + 1);
  for (auto& byte : blob.bytes) {
    byte ^= 1;
    CHECK(!blob.unpack(prior, restored));
    byte ^= 1;
  }
  TestPort reboot(0);
  CHECK(reboot.b.begin(prior + 1, 100, restored, 1));
  CHECK(reboot.b.net.bootId() == 8 && !reboot.b.net.newest());
  reboot.start(1, 1);
  CHECK(!reboot.savedCount);
  CHECK(!reboot.b.begin(0, 100, restored, 1));
}
void authorization() {
  TestPort t;
  CHECK(t.b.open(1) && t.b.open(2) && t.b.open(3) && !t.b.open(4));
  CHECK(t.b.requestPair(1, t.now));
  CHECK(!t.b.requestPair(2, t.now));
  t.tick(30000);
  CHECK(t.denyPair == 1);
  t.b.shortPress(t.now);
  CHECK(t.acceptPair == -1);
  CHECK(t.b.requestPair(2, t.now));
  t.b.shortPress(t.now);
  CHECK(t.acceptPair == 2);
  CHECK(t.bind(1, 1) == Att::Encryption);
  t.b.closeAll();
  t.connect(1, 1);
  t.connect(2, 2);
  auto invalid = phone(1);
  invalid.bytes[8] = 0;
  CHECK(t.wr(1, Attr::Bind, invalid.bytes, 16) == Att::Value);
  CHECK(t.wr(1, Attr::Bind, invalid.bytes, 15) == Att::Length);
  CHECK(t.bind(1, 1) == Att::Denied && t.b.prompt() == Action::Register);
  CHECK(t.bind(2, 2) == Att::Denied);
  t.tick(30000);
  t.b.shortPress(t.now);
  CHECK(!t.savedCount);
  CHECK(t.bind(1, 1) == Att::Denied);
  t.failed = true;
  t.b.shortPress(t.now);
  CHECK(t.bind(1, 1) == Att::Denied);
  t.failed = false;
  t.b.shortPress(t.now);
  CHECK(t.bind(1, 1) == Att::Ok && t.bind(1, 1) == Att::Ok);
  CHECK(t.bind(2, 1) == Att::Denied && t.bind(1, 2) == Att::Denied);
  CHECK(t.rx(1, vHi) == Att::Denied);
  t.b.subscribe(1, true);
  CHECK(t.rx(1, vHi) == Att::Ok);
  t.tick();
  CHECK(t.pop(1, 2)[3] == 2);
  t.sync(1);
  t.b.close(1);
  CHECK(t.bind(2, 1) == Att::Denied);
  t.connect(3, 1);
  CHECK(t.bind(3, 1) == Att::Ok);
  t.b.insecure(3);
  CHECK(t.rx(3, vHi) == Att::Encryption);
  t.b.longPress(t.now);
  CHECK(t.wr(2, Attr::Clear, settings().config, 8) == Att::Denied);
  CHECK(t.b.prompt() == Action::Manage);
  t.b.shortPress(t.now);
  CHECK(t.wr(2, Attr::Clear, settings().config, 8) == Att::Ok);
}
void bleFragments() {
  TestPort t;
  t.start(1, 1, 23);
  t.start(2, 2, 23);
  t.start(3, 3, 247);
  CHECK(t.rx(1, vSplit0) == Att::Ok);
  t.run(2);
  CHECK(t.air.empty() && t.empty(1) && t.empty(2));
  CHECK(t.rx(2, vSplit0) == Att::Ok);
  CHECK(t.rx(2, vSplit1) == Att::Ok && t.rx(1, vSplit1) == Att::Ok);
  CHECK(t.rx(1, vHi) == Att::Capacity);
  CHECK(t.rx(3, vHi) == Att::Ok);
  t.blockPhone = 1;
  t.run(12);
  CHECK(t.empty(1) && t.air.size() == 1);
  auto r2 = t.pop(2, 2);
  auto r3 = t.pop(3, 2);
  CHECK(get32(&r2[18]) == 1 && get32(&r3[18]) == 3);
  auto a = t.pop(2, 5);
  CHECK(t.pop(3, 5) == a);
  auto d = parseData(tail(a, 9));
  CHECK(d.key.seq == 1 && d.terminal == phone(2));
  CHECK(t.rx(2, vReceipt) == Att::Ok);
  t.run(8);
  auto second = t.pop(2, 5);
  CHECK(get32(second.data() + 5) == 2 && parseData(tail(second, 9)).terminal == phone(1));
  CHECK(t.rx(2, vReceipt) == Att::Value && t.empty(3));
  CHECK(t.rx(3, cursor(6, 7, 2)) == Att::Value);
  t.blockPhone = -1;
  t.run(12);
  auto r1 = t.pop(1, 2);
  CHECK(get32(&r1[18]) == 2 && get16(&r1[1]) == 43);
  CHECK(t.pop(1, 5) == a);
  CHECK(t.rx(1, vReceipt) == Att::Ok && t.rx(3, vReceipt) == Att::Ok);
  t.run(9);
  CHECK(t.pop(1, 5) == second && t.pop(3, 5) == second);
  CHECK(t.rx(3, cursor(6, 7, 2)) == Att::Ok);
  t.tick();
  CHECK(parseData(tail(t.pop(3, 5), 9)).terminal == phone(3));
  // Maximum 177-byte INBOX_ITEM split over 13 notifications at ATT MTU 23.
  TestPort m;
  m.start(5, 1, 23);
  Bytes big(112, 'z');
  big[0] = 1;
  big[1] = big[2] = 255;
  big[3] = 1;
  for (int i = 0; i < 112; i += 14)
    CHECK(m.rx(5, make(0xffff, big, i, 14)) == Att::Ok);
  size_t before = m.ble[5].fragments;
  m.run(15);
  CHECK(m.pop(5, 2)[3] == 0 && m.pop(5, 5).size() == 177);
  CHECK(m.ble[5].fragments == before + 15);
  CHECK(m.rx(5, vReceipt) == Att::Ok && m.rx(5, make(0, {1, 255, 255, 1, 88})) == Att::Ok);
  m.run(2);
  CHECK(get16(m.pop(5, 2).data() + 1) == 0);
}
void malformed() {
  TestPort t;
  t.start(1, 1, 23);
  CHECK(t.rx(1, vSplit1) == Att::Value);
  for (int i = 0; i < 7; ++i) {
    CHECK(t.rx(1, vSplit0) == Att::Ok);
    Bytes f = vSplit1;
    switch (i) {
    case 0:
      f[0]++;
      break;
    case 1:
      f[2]++;
      break;
    case 2:
      f[4]--;
      break;
    case 3:
      f.push_back(0);
      break;
    case 4:
      f.resize(6);
      break;
    case 5:
      t.now += 5000;
      break;
    case 6:
      f.resize(21);
      break;
    }
    CHECK(t.rx(1, f) != Att::Ok && t.rx(1, vSplit1) == Att::Value);
  }
  CHECK(t.rx(1, vSplit0) == Att::Ok);
  CHECK(t.bind(1, 1) == Att::Ok && t.rx(1, vSplit1) == Att::Value);
  t.sync(1);
  CHECK(t.rx(1, vSplit0) == Att::Ok);
  t.b.close(1);
  t.start(1, 1, 23);
  CHECK(t.rx(1, vSplit1) == Att::Value);
  CHECK(t.rx(1, {'h', 'i'}) != Att::Ok && t.rx(1, vPosition) != Att::Ok);
  CHECK(t.rx(1, make(6, {3, 7})) == Att::Value);
  CHECK(t.rx(1, make(6, {4, 7})) == Att::Length);
  CHECK(t.rx(1, make(6, {1, 2})) == Att::Length);
  CHECK(t.rx(1, vSplit0) == Att::Ok && t.rx(1, vHi) == Att::Ok);
  t.run(10);
  CHECK(t.air.size() == 1 && parseData(t.air[0]).size == 2);
  t.b.subscribe(1, false);
  CHECK(t.rx(1, vHi) == Att::Denied);
  t.b.subscribe(1, true);
  CHECK(t.rx(1, vReceipt) == Att::Value);
}
void privateMail() {
  TestPort dst(2);
  dst.start(3, 3);
  dst.start(4, 4);
  dst.inject(vPrivate);
  dst.tick(65);
  CHECK(dst.air.size() == 1 && ack(dst.air[0]).code == Accepted);
  CHECK(dst.empty(3) && dst.empty(4));
  dst.start(2, 2);
  dst.tick();
  CHECK(tail(dst.pop(2, 5), 9) == vPrivate && dst.empty(4));
  CHECK(dst.rx(4, vReceipt) == Att::Value);
  dst.b.close(2);
  dst.start(5, 2);
  dst.tick();
  CHECK(tail(dst.pop(5, 5), 9) == vPrivate && dst.rx(5, vReceipt) == Att::Ok);
  TestPort src;
  src.start(1, 1);
  src.start(3, 3);
  Bytes local = vChat;
  local[7] = 1;
  CHECK(src.rx(1, local) == Att::Ok);
  src.tick();
  auto result = src.pop(1, 2);
  CHECK(result[3] == 0 && src.air.empty() && src.empty(3));
  src.tick(90000);
  src.start(2, 2);
  src.tick();
  auto item = tail(src.pop(2, 5), 9);
  CHECK(item[39] == 0 && item[41] == 6 && get16(&item[14]) == 1 && get16(&item[16]) == 1 &&
        get16(&item[20]) == 1 &&
        get16(&item[item.size() - 2]) == crc16(item.data() + 2, item.size() - 4));
  CHECK(checkFrame(item) != Error::None);
  CHECK(src.empty(1) && src.empty(3) && src.air.empty());
  TestPort middle(3);
  auto incoming = parseData(vPrivate);
  incoming.receiver = 3;
  middle.start(2, 2);
  middle.inject(wire(incoming));
  middle.tick(60);
  middle.tick(400);
  CHECK(!middle.b.net.newest() && middle.empty(2));
  CHECK(middle.air.size() == 2 && ack(middle.air[0]).code == Accepted);
  auto pass = parseData(middle.air[1]);
  CHECK(pass.receiver == All && pass.hops == 2 && pass.sameContent(incoming));
}
void offline() {
  TestPort t(2);
  t.start(1, 1);
  t.inject(vPosition);
  t.tick();
  auto item = t.pop(1, 5);
  CHECK(tail(item, 9) == vPosition);
  t.tick(4999);
  CHECK(t.empty(1));
  t.tick(1);
  CHECK(t.pop(1, 5) == item);
  t.tick(5000);
  CHECK(t.pop(1, 5) == item);
  t.tick(5000);
  CHECK(t.empty(1) && t.logged("PHONE_PAUSED"));
  t.tick(50000);
  CHECK(t.empty(1));
  t.sync(1, 7, 0);
  t.tick();
  CHECK(t.pop(1, 5) == item); // after radio expiry
  CHECK(t.rx(1, cursor(6, 6, 1)) == Att::Value && t.rx(1, vReceipt) == Att::Ok);
  t.sync(1, 7, 1);
  t.tick();
  CHECK(t.empty(1));
  t.sync(1, 7, 999);
  t.tick();
  CHECK(t.pop(1, 5) == item);
  t.sync(1, 6, 500);
  t.tick();
  CHECK(t.pop(1, 5) == item);
  t.tick(535000);
  CHECK(!t.b.net.nextMail(0, phone(1), t.now) && t.b.net.discarded() == 1);
  CHECK(t.rx(1, vReceipt) == Att::Value && t.empty(1));
  TestPort u(2);
  u.start(1, 1);
  u.inject(vPosition);
  u.tick();
  CHECK(u.pop(1, 5)[0] == 5);
  Data d = parseData(vPosition);
  d.receiver = All;
  for (unsigned i = 1; i <= 32; ++i) {
    ++d.key.seq;
    u.inject(wire(d));
  }
  u.tick();
  CHECK(u.b.net.newest() == 33 && u.b.net.discarded() == 1);
  CHECK(get32(u.pop(1, 5).data() + 5) == 2 && u.rx(1, vReceipt) == Att::Value);
  CHECK(u.rx(1, vSync) == Att::Ok);
  u.tick();
  CHECK(get32(u.pop(1, 7).data() + 5) == 1);
  for (uint32_t i = 2; i <= 33; ++i) {
    u.tick();
    CHECK(get32(u.pop(1, 5).data() + 5) == i);
    CHECK(u.rx(1, cursor(6, 7, i)) == Att::Ok);
  }
  u.tick();
  CHECK(u.empty(1));
  // If a record expires between two fragments, abort it rather than sending stale bytes.
  TestPort e(2);
  e.inject(vPosition);
  e.tick(599998);
  e.start(1, 1, 23);
  e.tick(1);
  CHECK(!e.ble[1].partial.empty());
  e.run(20);
  CHECK(e.empty(1));
}
void learn(TestPort& t) {
  auto from = parseData(vPosition);
  from.sender = from.key.source = 2;
  from.dest = 1;
  from.receiver = All;
  t.inject(wire(from));
}
Ack response(const Data& d, AckCode code) { return Ack{d.key, d.receiver, d.sender, code}; }
void airAck() {
  TestPort src;
  learn(src);
  // Advance source sequence without radio traffic, matching the exact repository ACK.
  for (int i = 0; i < 102; ++i)
    CHECK(src.submit(1, 6, tail(vChat, 10)) == Result::Ok);
  CHECK(src.submit(2, 2, tail(vCoord0, 10)) == Result::Ok);
  src.tick();
  CHECK(parseData(src.air.back()).receiver == 2 && parseData(src.air.back()).key == ack(vAck).key);
  src.inject(vForeignAck);
  CHECK(src.b.net.queued() == 1);
  auto a = ack(vAck);
  a.sender = 3;
  src.inject(wire(a));
  CHECK(src.b.net.queued() == 1);
  a = ack(vAck);
  a.key.boot++;
  src.inject(wire(a));
  CHECK(src.b.net.queued() == 1);
  src.inject(vAck);
  CHECK(!src.b.net.queued() && src.logged("HOP_CONFIRMED"));
  auto announced = parseData(vPosition);
  announced.sender = announced.key.source = 2;
  announced.dest = 1;
  announced.receiver = All;
  ++announced.key.seq;
  src.inject(wire(announced));
  CHECK(src.submit(2, 6, tail(vChat, 10)) == Result::Ok);
  src.tick(1000);
  auto p = parseData(src.air.back());
  CHECK(p.key.seq == 104 && p.receiver == 2 && p.hops == 1 && p.age == 1000);
  p.age = 0;
  CHECK(wire(p) == vPrivate);
  src.inject(wire(response(p, AlreadyHave)));
  CHECK(!src.b.net.queued());
  CHECK(src.submit(2, 1, {'x'}) == Result::Ok);
  src.tick(1000);
  src.inject(wire(response(parseData(src.air.back()), Expired)));
  CHECK(!src.b.net.queued());
  CHECK(src.logged("PEER_EXPIRED"));
}
void retries() {
  TestPort t;
  learn(t);
  CHECK(t.submit(2, 2, tail(vCoord0, 10)) == Result::Ok);
  t.tick();
  auto first = parseData(t.air[0]);
  CHECK(first.age == 0);
  for (int i = 1; i < 3; ++i) {
    t.tick(2500);
    t.tick(199);
    CHECK(t.air.size() == size_t(i));
    t.tick(1);
    auto next = parseData(t.air[i]);
    CHECK(next.sameContent(first) && next.receiver == 2 && next.hops == 1 &&
          next.age == unsigned(2700 * i));
  }
  t.tick(2500);
  t.tick(1000);
  CHECK(t.air.size() == 3 && !t.b.net.queued() && t.logged("TIMEOUT_LIMIT"));
  CHECK(t.submit(2, 1, {'x'}) == Result::Ok);
  t.tick();
  CHECK(parseData(t.air.back()).receiver == All);
  TestPort b;
  learn(b);
  CHECK(b.submit(2, 6, tail(vChat, 10)) == Result::Ok);
  b.tick();
  for (int i = 0; i < 3; ++i) {
    auto busy = wire(response(parseData(b.air.back()), Busy));
    b.inject(busy);
    b.inject(busy);
    b.tick(1000);
  }
  CHECK(b.air.size() == 3 && b.logged("BUSY_LIMIT") && !b.b.net.queued());
  TestPort late;
  learn(late);
  CHECK(late.submit(2, 1, {'h'}) == Result::Ok);
  late.tick();
  late.tick(2500);
  late.inject(wire(response(parseData(late.air.back()), Accepted)));
  late.tick(2500);
  CHECK(late.air.size() == 1 && late.b.net.queued() == 0);
  TestPort q;
  q.blockAir = true;
  CHECK(q.submit(All, 1, {'f'}) == Result::Ok);
  q.tick(10);
  q.blockAir = false;
  q.tick(59990);
  CHECK(q.logged("TX_EXPIRED") && q.air.empty() && q.b.net.newest() == 1);
}
void routes() {
  Routes r;
  auto a = parseData(vPosition);
  a.sender = 4;
  a.hops = 3;
  r.observe(a, 10);
  a.sender = 3;
  a.hops = 2;
  r.observe(a, 20);
  CHECK(r.best(1, 0, 8, 8, 25) == 3 && r.best(1, 3, 8, 8, 25) == 4);
  CHECK(r.best(1, 3, 8, 2, 25) == All && r.best(1, 0, 3, 8, 25) == 4);
  r.feedback(3, false, 26);
  r.feedback(3, false, 27);
  CHECK(r.best(1, 0, 8, 8, 28) == 4);
  r.feedback(3, true, 29);
  CHECK(r.best(1, 0, 8, 8, 30) == 3);
  a.sender = 1;
  a.hops = 1;
  r.observe(a, 35);
  CHECK(r.best(1, 0, 8, 1, 36) == 1);
  CHECK(r.best(1, 0, 8, 8, 35 + PathLifetime) == All);
  CHECK(r.best(0, 0, 8, 8, 35) == All && r.best(All, 0, 8, 8, 35) == All);
  TestPort c(3);
  auto d = parseData(vPosition);
  d.receiver = All;
  d.limit = 1;
  c.inject(wire(d));
  c.tick(1000);
  CHECK(c.air.empty() && !c.b.net.newest() && c.logged("HOP_LIMIT"));
  d.dest = All;
  c.inject(wire(d));
  c.tick(1000);
  CHECK(c.air.empty() && c.b.net.newest() == 1);
  d.limit = 8;
  d.age = 59999;
  d.key.seq++;
  c.inject(wire(d));
  c.tick(200);
  CHECK(c.air.empty() && c.b.net.newest() == 2 && c.logged("TX_EXPIRED"));
  d.age = 0;
  d.key.seq++;
  d.dest = 1;
  d.key.source = 4;
  d.sender = 4;
  d.receiver = 2;
  c.inject(wire(d));
  c.tick(200);
  CHECK(!c.b.net.queued() && c.b.net.newest() == 2);
}
void threeBoards() {
  // A(1) and C(3) cannot hear each other. Every packet below crosses a wire
  // encoder, byte stream decoder, then the receiving board's full state machine.
  TestPort a(1), b(2), c(3);
  a.start(1, 1);
  b.start(4, 4);
  c.start(2, 2);
  c.start(3, 3);
  Bytes name{1, 255, 255, 4, 1, 0, 0, 0, 0, 0, 0, 0, 'C'};
  CHECK(c.rx(2, make(8, name)) == Att::Ok);
  c.tick();
  CHECK(c.pop(2, 2)[3] == 0);
  c.tick();
  auto echo = c.pop(2, 5);
  CHECK(echo == c.pop(3, 5));
  CHECK(c.rx(2, vReceipt) == Att::Ok && c.rx(3, vReceipt) == Att::Ok);
  auto first = parseData(c.air.front());
  CHECK(first.terminal == phone(2) && first.hops == 1);
  b.inject(c.air[0]);
  b.tick(199);
  CHECK(b.air.empty());
  CHECK(tail(b.pop(4, 5), 9) == c.air[0] && b.rx(4, vReceipt) == Att::Ok);
  b.tick(1);
  auto hop2 = parseData(b.air[0]);
  CHECK(hop2.sender == 2 && hop2.hops == 2 && hop2.sameContent(first) && hop2.age == 200);
  c.inject(b.air[0]);
  a.inject(b.air[0]);
  a.tick(200);
  CHECK(tail(a.pop(1, 5), 9) == b.air[0] && a.rx(1, vReceipt) == Att::Ok);
  b.inject(a.air[0]);
  b.tick(1800);
  a.tick(1800);
  c.tick(2000);
  CHECK(b.air.size() == 1 && c.air.size() == 1 && a.air.size() == 1);
  CHECK(b.b.net.newest() == 1 && c.b.net.newest() == 1 && c.empty(3));
  // A knows C via B, and B knows C directly. Route a private packet.
  auto priv = vChat;
  priv[7] = 3;
  CHECK(a.rx(1, priv) == Att::Ok);
  a.tick();
  CHECK(a.pop(1, 2)[3] == 0);
  auto p = parseData(a.air.back());
  CHECK(p.receiver == 2 && p.dest == 3 && p.type == 6);
  b.inject(a.air.back());
  b.tick(60);
  a.inject(b.air.back());
  CHECK(ack(b.air.back()).code == Accepted && !a.b.net.queued());
  b.tick(400);
  auto fwd = parseData(b.air.back());
  CHECK(fwd.sender == 2 && fwd.receiver == 3 && fwd.hops == 2 && fwd.sameContent(p));
  CHECK(b.empty(4) && b.b.net.newest() == 1);
  c.inject(b.air.back());
  c.tick(60);
  b.inject(c.air.back());
  CHECK(!b.b.net.queued() && c.empty(3));
  CHECK(tail(c.pop(2, 5), 9) == b.air.back() && c.rx(2, cursor(6, 7, 2)) == Att::Ok);
  CHECK(a.empty(1));
  // Opposite direction: original C's position timestamp through A's route and retries.
  Bytes position = vCoord0;
  position[7] = 1;
  CHECK(c.rx(2, position) == Att::Ok);
  c.tick(400);
  CHECK(c.pop(2, 2)[3] == 0);
  CHECK(parseData(c.air.back()).receiver == 2);
  b.inject(c.air.back());
  b.tick(1000);
  c.inject(b.air.back());
  b.tick(400);
  auto original = parseData(b.air.back());
  CHECK(original.type == 2 && original.receiver == 1);
  b.tick(2500);
  b.tick(200);
  auto repeated = parseData(b.air.back());
  CHECK(repeated.age == original.age + 2700 && repeated.sameContent(original));
  a.b.close(1);
  a.inject(b.air.back());
  a.tick(400);
  b.inject(a.air.back());
  a.tick(100000);
  a.enroll(1, 1);
  a.sync(1, 7, 1);
  a.tick();
  CHECK(get64(parseData(tail(a.pop(1, 5), 9)).payload + 8) == 1797386400000ULL);
}
void capacity() {
  TestPort t;
  for (unsigned i = 0; i < 32; ++i)
    CHECK(t.submit(All, 1, {'x'}) == Result::Ok);
  CHECK(t.submit(All, 1, {'x'}) == Result::Full && t.b.net.newest() == 32);
  auto d = parseData(vRally);
  d.type = 2;
  d.sender = d.key.source = 2;
  t.inject(wire(d));
  CHECK(t.logged("FORWARD_FULL") && t.b.net.newest() == 33);
  d.dest = 3;
  d.receiver = 1;
  ++d.key.seq;
  t.inject(wire(d));
  t.tick(60);
  CHECK(ack(t.air.back()).code == Busy);
  t.tick(500);
  CHECK(t.b.net.queued() == 31);
  t.inject(wire(d));
  t.tick(600);
  CHECK(ack(t.air.back()).code == Accepted && t.b.net.queued() == 32);
  TestPort u(2);
  auto p = parseData(vPosition);
  p.receiver = All;
  for (size_t i = 0; i < SeenSlots; ++i) {
    ++p.key.seq;
    u.receive(wire(p));
  }
  CHECK(u.b.net.newest() == 256);
  p.receiver = 2;
  ++p.key.seq;
  u.inject(wire(p));
  u.tick(60);
  CHECK(ack(u.air.back()).code == Busy);
  CHECK(u.submit(1, 1, {'x'}) == Result::Full);
  u.tick(60000);
  u.inject(wire(p));
  u.tick(60);
  CHECK(ack(u.air.back()).code == Accepted);
  CHECK(u.b.net.newest() == 257);
  TestPort v(3);
  auto q = parseData(vRally);
  q.priority = 0;
  v.inject(wire(q));
  q.key.seq++;
  q.priority = 2;
  v.inject(wire(q));
  v.tick(200);
  CHECK(parseData(v.air.front()).priority == 2);
}
void recovery() {
  TestPort t(2);
  t.inject({0, 1, 0xa5, 0xa5, 0x5a, 2, 1, 160, 0, 3});
  t.inject(vPosition);
  t.tick(999);
  CHECK(!t.b.net.newest());
  t.tick(1);
  CHECK(t.b.net.newest() == 1 && t.logged("STREAM_REJECT"));
  auto corrupt = vPrivate;
  corrupt[10] ^= 1;
  t.inject(corrupt);
  CHECK(t.b.net.newest() == 1);
  t.inject(vPrivate);
  CHECK(t.b.net.newest() == 2);
  // Burst, a split magic prefix, and 32-bit tick crossing.
  TestPort u(2);
  u.now = UINT32_MAX - 50;
  u.inject({0xa5});
  u.tick(80);
  u.inject(tail(vRally, 1));
  u.inject(vPrivate);
  u.tick(60);
  CHECK(u.b.net.newest() == 2 && ack(u.air.front()).code == Accepted);
  u.tick(400);
  CHECK(parseData(u.air.back()).age == 460);
  std::mt19937 rng(0x923);
  TestPort f(2);
  f.start(1, 1, 23);
  for (unsigned i = 0; i < 20000; ++i) {
    Bytes bytes(rng() % 230);
    for (auto& c : bytes)
      c = uint8_t(rng());
    if (i % 3 == 0 && bytes.size() >= 8) {
      bytes[0] = 0xa5;
      bytes[1] = 0x5a;
      bytes[2] = 2;
      bytes[3] = 1;
      put16(&bytes[4], uint16_t(bytes.size() - 8));
      put16(&bytes[bytes.size() - 2], crc16(&bytes[2], bytes.size() - 4));
    }
    (void)checkFrame(bytes);
    f.inject(bytes);
    (void)f.rx(1, bytes);
    if (i % 80 == 0)
      f.tick(1000);
    f.events.clear();
  }
  f.tick(1000);
  f.inject(vPosition);
  f.tick(100);
  CHECK(f.b.net.newest() == 1 && f.air.size() == 1);
}
void boundaries() {
  TestPort t;
  t.enroll(1, 1);
  CHECK(t.rx(1, vSync) == Att::Ok && t.rx(1, vHi) == Att::Ok);
  t.tick();
  CHECK(t.pop(1, 7)[0] == 7);
  t.tick();
  CHECK(t.pop(1, 2)[3] == 2);
  t.b.close(1);
  t.start(1, 1);
  CHECK(t.rx(1, vHi) == Att::Ok);
  t.tick();
  CHECK(t.pop(1, 2)[3] == 0);
  auto reflection = parseData(t.air.front());
  reflection.hops = 2;
  reflection.sender = 3;
  t.inject(wire(reflection));
  CHECK(t.submit(3, 1, {'x'}) == Result::Ok);
  t.tick(1000);
  CHECK(parseData(t.air.back()).receiver == 3);
  // A second queued packet must use fresher routing information when the
  // first one has exhausted its three unicast attempts.
  CHECK(t.submit(3, 1, {'y'}) == Result::Ok);
  for (int i = 0; i < 2; ++i) {
    t.tick(AckTimeout);
    t.tick(200);
  }
  t.tick(AckTimeout);
  CHECK(t.logged("ROUTE_CHANGED") && parseData(t.air.back()).receiver == All);
  CHECK(!t.b.forgetRegistrations());
  t.b.longPress(t.now);
  CHECK(t.b.forgetRegistrations());
  CHECK(t.saved.group() == G && t.saved.owner.empty() && t.saved.registered[0].phone.empty());
  t.b.longPress(t.now);
  CHECK(t.rx(1, vReceipt) != Att::Ok);
  TestPort b(0);
  b.tick(ConfigMs);
  b.connect(1, 1);
  b.b.subscribe(1, true);
  CHECK(b.rx(1, vHi) == Att::Ok);
  b.tick();
  CHECK(b.pop(1, 2)[3] == 1);
  CHECK(!b.b.configuring() && !b.b.net.active());
  b.inject(vPosition);
  CHECK(!b.b.net.newest());
  TestPort k(2);
  auto d = parseData(vPosition);
  d.life = UINT32_MAX;
  d.age = UINT32_MAX - 100;
  d.receiver = All;
  d.dest = All;
  k.inject(wire(d));
  k.tick(200);
  CHECK(k.air.empty() && k.logged("TX_EXPIRED"));
  // Unsent notification slices restart at offset zero after a 5s stall.
  TestPort m;
  m.start(1, 1, 23);
  CHECK(m.rx(1, vHi) == Att::Ok);
  m.tick();
  m.blockPhone = 1;
  m.tick(5100);
  m.blockPhone = -1;
  m.tick();
  m.tick();
  CHECK(m.pop(1, 2)[3] == 0 && m.air.size() == 1);
}

#include "monitor_cases.h"
#include "failover.h"

#define RUN(s)                                                                                     \
  do {                                                                                             \
    s();                                                                                           \
    std::puts("PASS " #s);                                                                         \
  } while (0)
int main() {
  RUN(vectors);
  RUN(validator);
  RUN(lifecycle);
  RUN(authorization);
  RUN(bleFragments);
  RUN(malformed);
  RUN(privateMail);
  RUN(offline);
  RUN(airAck);
  RUN(retries);
  RUN(routes);
  RUN(threeBoards);
  RUN(capacity);
  RUN(recovery);
  RUN(boundaries);
  RUN(consoleInput);
  RUN(consoleTables);
  RUN(consoleQueue);
  RUN(consoleStats);
  RUN(consoleFault);
  RUN(failover);
  RUN(consolePreview);
  std::printf("Board instance on host: %zu bytes\n", sizeof(Board));
}
