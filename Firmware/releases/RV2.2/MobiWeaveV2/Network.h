#pragma once
#include "Wire.h"

namespace mw {
constexpr size_t OutSlots = 32, SeenSlots = 256, MailSlots = 32, AckSlots = 16;
constexpr Time MailLifetime = 600000, AckTimeout = 2500, PathLifetime = 360000;
constexpr unsigned Attempts = 3;
enum class Result : uint8_t { Ok, NoGroup, Unbound, Invalid, Forbidden, Full, Config };

// All callbacks run on one event loop. Radio writes must accept a full frame
// without blocking, or return false to keep the frame queued.
struct Port {
  virtual uint32_t randomWord() = 0;
  virtual bool radio(const Frame& f) = 0;
  virtual void event(const char* name, const Key& key = {}, uint32_t a = 0, uint32_t b = 0) = 0;
};
struct Mail {
  Time at = 0;
  uint32_t number = 0;
  Data data;
  bool visible(const Id& phone) const {
    return data.type != 6 || memcmp(phone.bytes, data.payload, 16) == 0;
  }
};

class Routes {
  friend struct Snapshot;
public:
  void reset();
  void observe(const Data& d, Time now);
  void reflection(uint16_t via, Time now) { heard(via, now); }
  void feedback(uint16_t via, bool success, Time now);
  uint16_t best(uint16_t dest, uint16_t previous, uint16_t origin, uint8_t budget, Time now,
                uint8_t* pathHops = nullptr, uint16_t exclude = 0) const;
  void sent(uint16_t via) { ++peers[via].attempts; }
  void confirmed(uint16_t via, Time elapsed, bool unique);
  void report(Port& port, Time now) const;

private:
  struct Neighbor {
    Time heard = 0, blockedUntil = 0;
    uint8_t penalty = 0;
    uint32_t attempts = 0, confirmed = 0, samples = 0;
    uint64_t rttSum = 0;
    bool known = false;
  } peers[255]{};
  struct Path {
    Time heard = 0;
    uint16_t dest = 0, via = 0;
    uint8_t hops = 0;
  } paths[96]{};
  static unsigned score(unsigned hops, unsigned penalty, Time age) {
    return 100u * hops + 85u * penalty + unsigned(age / 3000);
  }
  void heard(uint16_t id, Time now);
};

class Network {
  friend struct Snapshot;
public:
  explicit Network(Port& p) : port(p) {}
  void start(uint32_t boot, uint64_t group, uint16_t me);
  void changeGroup(uint64_t group, uint16_t me);
  void pause();
  void resume(Time now);
  bool active() const { return enabled; }
  uint32_t bootId() const { return boot; }
  uint16_t node() const { return me; }
  uint32_t newest() const { return mailSeq; }
  uint32_t discarded() const { return removed; }
  bool needsRestart() const { return sequence == UINT32_MAX || mailSeq == UINT32_MAX; }
  Result submit(const Id& phone, uint16_t dest, uint8_t type, const uint8_t* p, size_t n, Key& key,
                Time now);
  void receive(const uint8_t* p, size_t n, Time now);
  void tick(Time now);
  const Mail* nextMail(uint32_t after, const Id& phone, Time now);
  void report(Time now);
  size_t queued() const;

private:
  struct Seen {
    Data data;
    Time until = 0;
  } seen[SeenSlots]{};
  struct Tx {
    Data data;
    Time since = 0, due = 0;
    uint64_t order = 0;
    uint8_t tries = 0, timeouts = 0;
    bool switched = false;
    Time lastSent = 0;
    uint16_t previous = 0;
    bool canRoute = false;
    bool waiting = false;
    bool live() const { return order != 0; }
  } out[OutSlots]{};
  struct Reply {
    Ack ack;
    Time due = 0;
    Time deadline = 0;
  } replies[AckSlots]{};
  Mail inbox[MailSlots]{};
  size_t head = 0, count = 0;
  Routes routes;
  Port& port;
  struct Change { Time at = 0; uint16_t dest = 0, from = 0, to = 0; };
  Change changes[8]{};
  unsigned changeHead = 0;
  uint64_t group = 0, order = 0;
  uint32_t boot = 0, sequence = 0, mailSeq = 0, removed = 0;
  uint16_t me = 0;
  bool enabled = false;
  Time radioFree = 0;
  // Boot totals, including packets filtered out before the normal event log.
  uint32_t decoded = 0, foreign = 0, otherHop = 0;
  uint32_t jitter(uint32_t lo, uint32_t hi) { return lo + port.randomWord() % (hi - lo + 1); }
  void expireMail(Time now);
  void pop();
  void deliver(const Data& d, Time now);
  Seen* lookup(const Key& k, Time now);
  Tx* slot();
  void enqueue(Tx& t, const Data& d, Time now, bool forward);
  void accept(const Data& d, Time now);
  void respond(const Data& d, AckCode code, Time now);
  void acknowledge(const Ack& a, Time now);
  void retry(Tx& t, Time now, bool busy);
  void advance(Tx& t, Time now);
  void transmit(Tx& t, Time now);
  void defer(Time until) {
    if (until > radioFree)
      radioFree = until;
  }
};
} // namespace mw
