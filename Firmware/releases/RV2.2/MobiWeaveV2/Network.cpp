#include "Network.h"
namespace mw {
void Network::start(uint32_t counter, uint64_t id, uint16_t node) {
  boot = counter;
  changeGroup(id, node);
}
void Network::changeGroup(uint64_t id, uint16_t node) {
  pause();
  // Retain both monotonic sequence counters across all group changes.
  group = id;
  me = node;
  for (auto& s : seen)
    s = {};
  for (auto& t : out)
    t = {};
  for (auto& m : inbox)
    m = {};
  head = count = 0;
  removed = mailSeq;
  routes.reset();
  for (auto& change : changes) change = {};
  changeHead = 0;
}
void Network::pause() {
  enabled = false;
  // Never emit an old link ACK on leaving maintenance.
  for (auto& r : replies)
    r = {};
}
void Network::resume(Time now) {
  enabled = boot && group && nodeId(me);
  expireMail(now);
}
void Network::pop() {
  removed = inbox[head].number;
  port.event("INBOX_REMOVED", inbox[head].data.key, removed);
  inbox[head] = {};
  head = (head + 1) % MailSlots;
  --count;
}
void Network::expireMail(Time now) {
  while (count && now - inbox[head].at >= MailLifetime)
    pop();
}
void Network::deliver(const Data& d, Time now) {
  expireMail(now);
  if (count == MailSlots)
    pop();
  Mail& m = inbox[(head + count++) % MailSlots];
  m = {now, ++mailSeq, d};
  port.event("INBOX_ADD", d.key, m.number, d.type);
}
const Mail* Network::nextMail(uint32_t after, const Id& phone, Time now) {
  expireMail(now);
  for (size_t i = 0; i < count; ++i) {
    const Mail& m = inbox[(head + i) % MailSlots];
    if (m.number > after && m.visible(phone))
      return &m;
  }
  return nullptr;
}
Network::Seen* Network::lookup(const Key& k, Time now) {
  Seen* freeSlot = nullptr;
  for (auto& s : seen) {
    if (s.until <= now) {
      if (!freeSlot)
        freeSlot = &s;
    } else if (s.data.key == k)
      return &s;
  }
  return freeSlot;
}
Network::Tx* Network::slot() {
  for (auto& t : out)
    if (!t.live())
      return &t;
  return nullptr;
}
size_t Network::queued() const {
  size_t n = 0;
  for (const auto& t : out)
    n += t.live();
  return n;
}
void Network::enqueue(Tx& t, const Data& d, Time now, bool forward) {
  t = {};
  t.data = d;
  t.order = ++order;
  t.since = now;
  auto& f = t.data;
  if (forward) {
    f.sender = me;
    ++f.hops;
  }
  // Flooded packets stay flooded. A directed unicast can switch to flood
  // when the reverse path has gone stale or points back at the previous hop.
  t.previous = forward ? d.sender : 0;
  t.canRoute = f.dest != All && (!forward || d.receiver != All);
  f.receiver =
      t.canRoute ? routes.best(f.dest, t.previous, d.key.source, uint8_t(f.limit - f.hops + 1), now)
                 : All;
  t.due = now + (forward && f.receiver == All ? jitter(200, 800) : 0);
  port.event(forward ? "FORWARD_QUEUE" : "SOURCE_QUEUE", d.key, f.dest, f.receiver);
}
Result Network::submit(const Id& phone, uint16_t dest, uint8_t type, const uint8_t* p, size_t n,
                       Key& key, Time now) {
  if (!group)
    return Result::NoGroup;
  if (!enabled)
    return Result::Config;
  if (!uuid4(phone.bytes))
    return Result::Unbound;
  if (!validPayload(dest, type, p, n) || (dest == me && type != 6))
    return Result::Invalid;
  if (leaderOnly(type) && me != 1)
    return Result::Forbidden;
  if (needsRestart())
    return Result::Full;
  const bool local = dest == me;
  const Key k{group, boot, sequence + 1, me};
  Tx* t = local ? nullptr : slot();
  Seen* s = lookup(k, now);
  if (!s || s->until > now || (!local && !t))
    return Result::Full;
  Data d;
  d.key = k;
  d.sender = me;
  d.dest = dest;
  d.receiver = local ? me : All;
  d.hops = local ? 0 : 1;
  d.terminal = phone;
  d.type = type;
  d.size = uint8_t(n);
  memcpy(d.payload, p, n);
  *s = {d, now + d.life};
  ++sequence;
  if (t)
    enqueue(*t, d, now, false);
  if (local || dest == All)
    deliver(d, now);
  key = k;
  return Result::Ok;
}
void Network::respond(const Data& d, AckCode code, Time now) {
  if (d.receiver == All)
    return;
  for (auto& r : replies) {
    if (r.deadline <= now || (r.ack.key == d.key && r.ack.receiver == d.sender)) {
      r = {{d.key, me, d.sender, code}, now + 60, now + AckTimeout};
      return;
    }
  }
  port.event("ACK_QUEUE_FULL", d.key, d.sender, code);
}
void Network::accept(const Data& d, Time now) {
  if (d.key.group != group || (d.receiver != All && d.receiver != me) || d.sender == me)
    return;
  if (d.age >= d.life) {
    port.event("RX_EXPIRED", d.key, d.age, d.life);
    respond(d, Expired, now);
    return;
  }
  const bool here = d.dest == me || d.dest == All;
  const bool forward = d.dest != me && d.hops < d.limit;
  if (!here && !forward) {
    port.event("HOP_LIMIT", d.key);
    return;
  }
  Seen* s = lookup(d.key, now);
  const Data* old = (s && s->until > now) ? &s->data : nullptr;
  // A delayed copy must not resurrect an item still in the longer lived mailbox.
  if (!old) {
    expireMail(now);
    for (size_t i = 0; i < count; ++i) {
      const auto& prior = inbox[(head + i) % MailSlots].data;
      if (prior.key == d.key) {
        old = &prior;
        break;
      }
    }
  }
  if (old && !old->sameContent(d)) {
    port.event("ID_CONFLICT", d.key);
    return;
  }
  if (d.key.source == me && !old)
    return; // stale loop after a restart
  if (d.key.source != me)
    routes.observe(d, now);
  else
    routes.reflection(d.sender, now); // hearing our own rebroadcast identifies a neighbor
  if (old) {
    respond(d, AlreadyHave, now);
    port.event("DUPLICATE", d.key);
    return;
  }
  Tx* t = forward ? slot() : nullptr;
  if (!s || (!here && !t) || (here && mailSeq == UINT32_MAX)) {
    respond(d, Busy, now);
    port.event("RX_BUSY", d.key);
    return;
  }
  // Reserve only after capacity and immutable content checks. Broadcast
  // delivery remains useful even when there is no forwarding slot.
  *s = {d, now + (d.life - d.age)};
  if (here)
    deliver(d, now);
  if (t)
    enqueue(*t, d, now, true);
  else if (forward)
    port.event("FORWARD_FULL", d.key);
  respond(d, Accepted, now);
  port.event("DATA_RX", d.key, d.sender, d.hops);
}
void Network::retry(Tx& t, Time now, bool busy) {
  t.waiting = false;
  if (!busy) {
    ++t.timeouts;
    routes.feedback(t.data.receiver, false, now);
  }
  if (t.tries >= Attempts) {
    port.event(busy ? "BUSY_LIMIT" : "TIMEOUT_LIMIT", t.data.key, t.data.receiver, t.tries);
    t.order = 0;
  } else {
    t.due = now + jitter(200, 1200);
    port.event(busy ? "RETRY_BUSY" : "RETRY_TIMEOUT", t.data.key, t.data.receiver, t.tries + 1);
  }
}
void Network::advance(Tx& t, Time now) {
  if (!t.live())
    return;
  if (now - t.since >= t.data.life - t.data.age) {
    port.event("TX_EXPIRED", t.data.key, t.data.receiver, t.tries);
    t.order = 0;
  } else if (t.waiting && now >= t.due)
    retry(t, now, false);
}
void Network::acknowledge(const Ack& a, Time now) {
  if (a.key.group != group || a.receiver != me)
    return;
  for (auto& t : out) {
    if (!t.live() || !t.tries || !(t.data.key == a.key) || t.data.receiver != a.sender)
      continue;
    advance(t, now);
    if (!t.live())
      return;
    if (a.code == Busy) {
      if (t.waiting)
        retry(t, now, true);
      return;
    }
    t.order = 0;
    if (a.code != Expired) {
      routes.feedback(a.sender, true, now);
      routes.confirmed(a.sender, now - t.lastSent, t.tries == 1 || t.switched);
    }
    port.event(a.code == Expired ? "PEER_EXPIRED" : "HOP_CONFIRMED", a.key, a.sender, a.code);
    return;
  }
  port.event("ACK_MISMATCH", a.key, a.sender, a.code);
}
void Network::receive(const uint8_t* p, size_t n, Time now) {
  if (!enabled)
    return;
  Data d;
  Ack a;
  Error err = decode(p, n, d, a);
  if (err != Error::None) {
    port.event("BAD_FRAME", {}, unsigned(err), uint32_t(n));
    return;
  }
  ++decoded;
  const bool data = p[3] == 1;
  const auto receiver = data ? d.receiver : a.receiver;
  if ((data ? d.key.group : a.key.group) != group)
    ++foreign;
  else if (receiver != me && receiver != All)
    ++otherHop;
  if (data)
    accept(d, now);
  else
    acknowledge(a, now);
}
// Conservative software spacing for the transparent 9600 8N1 module.
// This is pacing, not evidence of transmission or an RF acknowledgment.
static Time spacing(size_t bytes) { return 160 + 6 * bytes; }
void Network::transmit(Tx& t, Time now) {
  // Queued traffic can outlive a neighbor. Refresh before first send.
  if (!t.tries && t.canRoute) {
    auto& q = t.data;
    auto next = routes.best(q.dest, t.previous, q.key.source, uint8_t(q.limit - q.hops + 1), now);
    if (next != q.receiver) {
      q.receiver = next;
      port.event("ROUTE_CHANGED", q.key, q.dest, next);
      if (next == All && t.previous) {
        t.due = now + jitter(200, 800);
        return;
      }
    }
  }
  Data d = t.data;
  // Optional V2.2 local retry policy. Keep the original ACK match until the
  // UART actually accepts the alternate transmission. No extra attempts.
#ifndef MW_STRICT_V2
  if (t.canRoute && t.tries == 2 && t.timeouts == 2) {
    const auto alt = routes.best(d.dest, t.previous, d.key.source,
                                 uint8_t(d.limit - d.hops + 1), now, nullptr, d.receiver);
    if (alt != All) d.receiver = alt;
  }
#endif
  // advance() already bounded elapsed by the remaining lifetime.
  d.age += uint32_t(now - t.since);
  Frame f;
  encode(d, f);
  if (!port.radio(f)) {
    defer(now + 20);
    return;
  }
  defer(now + spacing(f.size));
  if (d.receiver != t.data.receiver) {
    port.event("ROUTE_SWITCH", d.key, t.data.receiver, d.receiver);
    changes[changeHead] = {now, d.dest, t.data.receiver, d.receiver};
    changeHead = (changeHead + 1) % 8;
    t.data.receiver = d.receiver;
    t.switched = true;
  }
  if (d.receiver != All) routes.sent(d.receiver);
  t.lastSent = now;
  ++t.tries;
  port.event("UART_DATA_TX", d.key, d.receiver, t.tries);
  if (d.receiver == All)
    t.order = 0;
  else {
    t.waiting = true;
    t.due = now + AckTimeout;
  }
}
void Network::tick(Time now) {
  expireMail(now);
  if (!enabled)
    return;
  Tx* pick = nullptr;
  Tx* inFlight = nullptr;
  for (auto& t : out) {
    advance(t, now);
    if (!t.live())
      continue;
    if (t.tries) {
      inFlight = &t;
      continue;
    }
    if (now < t.due)
      continue;
    if (!pick || t.data.priority > pick->data.priority ||
        (t.data.priority == pick->data.priority && t.order < pick->order))
      pick = &t;
  }
  if (now < radioFree)
    return;
  Reply* urgent = nullptr;
  for (auto& r : replies) {
    if (!r.deadline)
      continue;
    if (now >= r.deadline) {
      port.event("ACK_STALE", r.ack.key);
      r = {};
      continue;
    }
    if (!urgent || urgent->due > r.due)
      urgent = &r;
  }
  if (urgent) {
    if (now < urgent->due)
      return;
    Frame f;
    encode(urgent->ack, f);
    if (port.radio(f)) {
      defer(now + spacing(f.size));
      port.event("UART_ACK_TX", urgent->ack.key, urgent->ack.receiver, urgent->ack.code);
      *urgent = {};
    }
    return;
  }
  // Keep one unicast in flight, including its backoff. A new DATA must
  // not steal the retry window or lock in a route before feedback arrives.
  if (inFlight)
    pick = !inFlight->waiting && now >= inFlight->due ? inFlight : nullptr;
  if (pick)
    transmit(*pick, now);
}
void Network::report(Time now) {
  port.event("QUEUE_MAIL", {}, uint32_t(queued()), uint32_t(count));
  routes.report(port, now);
}
} // namespace mw
