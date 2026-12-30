#include "Board.h"

namespace mw {
bool Settings::valid() const {
  if (!group()) {
    Settings zero{};
    return !memcmp(this, &zero, sizeof zero);
  }
  if (!validConfig(config))
    return false;
  for (size_t i = 0; i < Links; ++i) {
    const auto& r = registered[i];
    if (r.bond.empty()) {
      if (!r.phone.empty())
        return false;
      continue;
    }
    if (!uuid4(r.phone.bytes))
      return false;
    for (size_t j = 0; j < i; ++j)
      if (registered[j].bond == r.bond || registered[j].phone == r.phone)
        return false;
  }
  return true;
}
void Link::stopTransfers() {
  rx = {};
  tx = {};
  push = {};
  resultLen = 0;
  memset(result, 0, sizeof result);
}
void Link::invalidate() {
  stopTransfers();
  phone = {};
  readConfig = readDevice = manager = false;
}
bool Board::begin(uint32_t boot, uint64_t dev, const Settings& saved, Time now) {
  if (!boot || !dev || !saved.valid())
    return false;
  state = saved;
  device = dev;
  net.start(boot, state.group(), state.config[8]);
  setMode(!state.group(), now);
  io.event("BOOT", {}, boot, net.node());
  return true;
}
Link* Board::find(uint16_t conn) {
  if (conn != NoLink)
    for (auto& c : links)
      if (c.conn == conn)
        return &c;
  return nullptr;
}
bool Board::hasSpace() const {
  for (const auto& c : links)
    if (c.conn == NoLink)
      return true;
  return false;
}
bool Board::open(uint16_t conn) {
  if (conn == NoLink || find(conn))
    return false;
  for (auto& c : links)
    if (c.conn == NoLink) {
      c = {};
      c.conn = conn;
      io.event("BLE_UP", {}, conn);
      return true;
    }
  return false;
}
void Board::close(uint16_t conn) {
  if (gate.conn == conn)
    gate = {};
  if (auto c = find(conn)) {
    *c = {};
    io.event("BLE_DOWN", {}, conn);
  }
}
void Board::closeAll() {
  for (auto& c : links)
    c = {};
  gate = {};
}
bool Board::secure(uint16_t conn, const Id& bond) {
  auto c = find(conn);
  if (!c || bond.empty())
    return false;
  if (!(bond == c->bond)) {
    if (!c->bond.empty())
      insecure(conn);
    c->bond = bond;
  }
  return true;
}
void Board::insecure(uint16_t conn) {
  if (gate.conn == conn)
    gate = {};
  if (auto c = find(conn)) {
    c->invalidate();
    c->bond = {};
  }
}
void Board::mtu(uint16_t conn, uint16_t value) {
  if (auto c = find(conn))
    if (value >= 23 && value <= 517 && c->mtu != value) {
      c->mtu = value;
      io.event("CONN_MTU", {}, conn, value);
    }
}
void Board::subscribe(uint16_t conn, bool enabled) {
  if (auto c = find(conn)) {
    io.event("SUBSCRIBE", {}, conn, enabled);
    c->subscribed = enabled;
    if (!enabled)
      c->stopTransfers();
  }
}
void Board::invalidate() {
  const Gate old = gate;
  gate = {};
  for (auto& c : links)
    c.invalidate();
  if (old.action == Action::Pair)
    io.compare(old.conn, false);
  stream.reset();
  io.flushRx();
}
void Board::setMode(bool config, Time now) {
  configMode = config;
  configUntil = now + ConfigMs;
  net.pause();
  invalidate();
  if (!config)
    net.resume(now);
  io.event(config ? "CONFIG_OPEN" : "CONFIG_CLOSED", {}, net.node());
}
void Board::timeout(Time now) {
  if (configMode && now >= configUntil)
    setMode(false, now);
  if (gate.action != Action::None && now >= gate.until) {
    const Gate old = gate;
    gate = {};
    io.event("AUTH_TIMEOUT", {}, old.conn, unsigned(old.action));
    if (old.action == Action::Pair)
      io.compare(old.conn, false);
  }
}
bool Board::promptFor(Action what, uint16_t conn, Time now, Id phone) {
  if (gate.action != Action::None)
    return false; // don't extend a pending window
  gate = {what, conn, now + GrantMs, phone};
  io.event("SHORT_PRESS_REQUIRED", {}, conn, unsigned(what));
  return true;
}
bool Board::requestPair(uint16_t conn, Time now) {
  timeout(now);
  return find(conn) && promptFor(Action::Pair, conn, now);
}
void Board::shortPress(Time now) {
  timeout(now);
  const Gate g = gate;
  gate = {};
  Link* c = find(g.conn);
  if (!c)
    return;
  if (g.action == Action::Pair) {
    // Only a newly approved encrypted link may claim a blank board without
    // another button press. An old bond is not a new group's authority.
    if (configMode && !state.group())
      c->manager = true;
    io.compare(g.conn, true);
    return;
  }
  if (c->bond.empty())
    return;
  if (g.action == Action::Manage && configMode) {
    c->manager = true;
    configUntil = now + ConfigMs;
    io.event("MANAGER_GRANTED", {}, g.conn);
    return;
  }
  if (g.action != Action::Register || !net.active() || !c->phone.empty())
    return;
  // Persist the exact requested (bond, UUID) pair, not a wildcard permission.
  Settings next = state;
  Registration* target = nullptr;
  for (auto& r : next.registered) {
    if (r.phone == g.phone && !(r.bond == c->bond))
      return;
    if (r.bond == c->bond || (!target && r.bond.empty()))
      target = &r;
  }
  if (!target) {
    io.event("REGISTER_FULL", {}, g.conn);
    return;
  }
  *target = {c->bond, g.phone};
  if (!next.valid() || !io.save(next)) {
    io.event("NVS_ERROR");
    return;
  }
  state = next;
  io.event("REGISTERED_RETRY_BIND", {}, g.conn);
}
void Board::longPress(Time now) {
  timeout(now);
  setMode(!configMode, now);
}
bool Board::forgetRegistrations() {
  if (!configMode)
    return false;
  Settings next{};
  memcpy(next.config, state.config, 12);
  if (!io.save(next))
    return false;
  state = next;
  invalidate();
  return true;
}
Att Board::read(uint16_t conn, Attr attr, uint8_t* out, size_t& n, Time now) {
  timeout(now);
  n = 0;
  auto c = find(conn);
  if (!c)
    return Att::Denied;
  switch (attr) {
  case Attr::Capability:
    io.event("CAPABILITY_READ", {}, conn, 2);
    out[0] = 2;
    n = 1;
    break;
  case Attr::Device:
    put64(out, device);
    n = 8;
    c->readDevice = true;
    break;
  case Attr::Config:
    memcpy(out, state.config, 12);
    n = 12;
    c->readConfig = true;
    if (configMode)
      configUntil = now + ConfigMs;
    break;
  default:
    return Att::Denied;
  }
  return Att::Ok;
}
Att Board::configure(Link& c, Attr attr, const uint8_t* p, size_t n, Time now) {
  if (!configMode)
    return Att::Denied;
  const bool clear = attr == Attr::Clear;
  if (n != (clear ? 8u : 12u))
    return Att::Length;
  if (clear) {
    if (!get64(p) || (state.group() && state.group() != get64(p)))
      return Att::Value;
    if (!state.group()) {
      configUntil = now + ConfigMs;
      return Att::Ok;
    }
  } else {
    if (!validConfig(p) || (state.group() && memcmp(p, state.config, 12)))
      return Att::Value;
  }
  // The physical configuration window and an authenticated bond are both required.
  // Changing a configured board from a different manager needs an extra confirmation.
  if (!(state.owner == c.bond) && !c.manager) {
    promptFor(Action::Manage, c.conn, now);
    return Att::Denied;
  }
  configUntil = now + ConfigMs;
  if (!clear && state.group())
    return Att::Ok;
  Settings next{};
  if (!clear) {
    memcpy(next.config, p, 12);
    next.owner = c.bond;
  }
  if (!io.save(next)) {
    io.event("NVS_ERROR");
    return Att::Io;
  }
  // Commit one NVS blob before disturbing RAM, including all registrations.
  state = next;
  net.changeGroup(state.group(), state.config[8]);
  invalidate();
  io.event(clear ? "CLEARED" : "CONFIG_SAVED", {}, net.node(), state.config[9]);
  return Att::Ok;
}
Att Board::bind(Link& c, const uint8_t* p, size_t n, Time now) {
  if (n != 16)
    return Att::Length;
  if (!uuid4(p))
    return Att::Value;
  if (!net.active() || !c.readConfig || !c.readDevice)
    return Att::Denied;
  Id phone;
  memcpy(phone.bytes, p, 16);
  if (!c.phone.empty() && !(c.phone == phone))
    return Att::Denied;
  for (const auto& other : links)
    if (&other != &c && other.phone == phone)
      return Att::Denied;
  bool authorized = false;
  for (const auto& r : state.registered) {
    if (r.phone == phone && !(r.bond == c.bond))
      return Att::Denied;
    if (r.bond == c.bond && r.phone == phone)
      authorized = true;
  }
  if (!authorized) {
    promptFor(Action::Register, c.conn, now, phone);
    return Att::Denied;
  }
  if (gate.conn == c.conn && gate.action == Action::Register)
    gate = {};
  c.stopTransfers();
  c.phone = phone;
  io.event("BOUND", {}, c.conn);
  return Att::Ok;
}
Att Board::write(uint16_t conn, Attr attr, const uint8_t* p, size_t n, Time now) {
  timeout(now);
  Link* c = find(conn);
  if (!c || c->bond.empty())
    return Att::Encryption;
  switch (attr) {
  case Attr::Config:
  case Attr::Clear:
    return configure(*c, attr, p, n, now);
  case Attr::Bind:
    return bind(*c, p, n, now);
  case Attr::Rx:
    if (!c->subscribed)
      return Att::Denied;
    return fragment(*c, p, n, now);
  default:
    return Att::Denied;
  }
}
void Board::frame(void* ctx, const uint8_t* p, size_t n, Error e, Time now) {
  auto& b = *static_cast<Board*>(ctx);
  if (e == Error::None)
    b.net.receive(p, n, now);
  else
    b.io.event("STREAM_REJECT", {}, unsigned(e), uint32_t(n));
}
void Board::byte(uint8_t b, Time now) {
  if (net.active())
    stream.feed(b, now, frame, this);
}
void Board::tick(Time now) {
  timeout(now);
  if (net.active())
    stream.idle(now, frame, this);
  net.tick(now);
  for (auto& c : links) {
    if (c.conn == NoLink)
      continue;
    if (c.rx.used && now - c.rx.last >= FragmentMs)
      c.rx = {};
    if (c.subscribed && !c.bond.empty())
      send(c, now);
  }
}
void Board::report(Time now) {
  io.event("NODE_BOOT", {}, net.node(), net.bootId());
  io.event("MODE_PROMPT", {}, configMode, unsigned(gate.action));
  for (auto& c : links)
    if (c.conn != NoLink)
      io.event("CONN_MTU", {}, c.conn, c.mtu);
  net.report(now);
}
} // namespace mw
