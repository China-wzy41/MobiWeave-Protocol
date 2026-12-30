#include "Network.h"

namespace mw {
void Routes::reset() {
  for (auto& n : peers)
    n = {};
  for (auto& p : paths)
    p = {};
}
void Routes::heard(uint16_t id, Time now) {
  auto& n = peers[id];
  if (n.known && now - n.heard >= PathLifetime)
    n = {};
  n.known = true;
  n.heard = now;
}
void Routes::observe(const Data& d, Time now) {
  // sender is one RF hop away. source may instead be several hops away.
  heard(d.sender, now);
  if (d.sender == d.key.source || d.hops < 2)
    return;
  Path* target = nullptr;
  for (auto& p : paths) {
    if (p.dest == d.key.source && p.via == d.sender) {
      target = &p;
      break;
    }
    if (!target || !p.dest || (target->dest && p.heard < target->heard))
      target = &p;
  }
  *target = {now, d.key.source, d.sender, d.hops};
}
void Routes::feedback(uint16_t via, bool success, Time now) {
  auto& n = peers[via];
  if (success) {
    heard(via, now);
    n.penalty = uint8_t(n.penalty / 2);
    n.blockedUntil = 0;
  } else {
    if (n.penalty < 6)
      ++n.penalty;
    if (n.penalty >= 3)
      n.blockedUntil = now + 30000;
  }
}
uint16_t Routes::best(uint16_t dest, uint16_t previous, uint16_t origin, uint8_t budget,
                      Time now, uint8_t* pathHops, uint16_t exclude) const {
  if (pathHops)
    *pathHops = 0;
  if (!nodeId(dest))
    return All;
  uint16_t pick = All;
  unsigned lowest = UINT32_MAX;
  auto consider = [&](uint16_t via, uint8_t hops, Time at) {
    const auto& n = peers[via];
    if (!n.known || via == exclude || via == previous || via == origin || hops > budget ||
        now - n.heard >= PathLifetime || now - at >= PathLifetime || now < n.blockedUntil)
      return;
    const unsigned cost = score(hops, n.penalty, now - at);
    if (cost < lowest || (cost == lowest && via < pick)) {
      pick = via;
      if (pathHops)
        *pathHops = hops;
      lowest = cost;
    }
  };
  consider(dest, 1, peers[dest].heard);
  for (const auto& p : paths)
    if (p.dest == dest)
      consider(p.via, p.hops, p.heard);
  return pick;
}
void Routes::confirmed(uint16_t via, Time elapsed, bool unique) {
  auto& n = peers[via];
  ++n.confirmed;
  // A retransmission to the same peer makes the original ACK ambiguous.
  if (unique) {
    ++n.samples;
    n.rttSum += elapsed;
  }
}
void Routes::report(Port& port, Time now) const {
  for (uint16_t i = 1; i <= 254; ++i) {
    if (peers[i].known && now - peers[i].heard < PathLifetime)
      port.event("NEIGHBOR", {}, i, peers[i].penalty);
    uint16_t hop = best(i, 0, 0, 8, now);
    if (hop != All)
      port.event("ROUTE", {}, i, hop);
  }
}
} // namespace mw
