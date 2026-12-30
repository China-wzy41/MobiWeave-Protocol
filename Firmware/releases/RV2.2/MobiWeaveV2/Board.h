#pragma once
#include "Network.h"

namespace mw {
constexpr unsigned Links = 3, GrantMs = 30000, ConfigMs = 120000, FragmentMs = 5000,
                   MailAckMs = 5000;
constexpr uint16_t NoLink = 0xffff;
enum class Att : uint8_t {
  Ok = 0,
  Denied = 0x08,
  Encryption = 0x0f,
  Length = 0x0d,
  Io = 0x0e,
  Capacity = 0x11,
  Value = 0x13
};
enum class Attr : uint8_t { Rx, Tx, Config, Device, Clear, Bind, Capability };

struct Registration {
  Id bond, phone;
};
struct Settings {
  uint8_t config[12]{};
  Id owner;
  Registration registered[Links]{};
  uint64_t group() const { return get64(config); }
  bool valid() const;
};
static_assert(sizeof(Settings) == 12 + 16 + 32 * Links, "Unexpected padding in NVS record");

struct Platform : Port {
  virtual bool save(const Settings& next) = 0;
  virtual bool notify(uint16_t conn, const uint8_t* p, size_t n) = 0;
  virtual void compare(uint16_t conn, bool allow) = 0;
  virtual void flushRx() = 0;
};

struct Fragment {
  Time last = 0;
  uint16_t id = 0, size = 0, used = 0;
  uint8_t record[RecordMax]{};
};
struct Push {
  uint32_t cursor = 0, pending = 0;
  Time deadline = 0;
  uint8_t attempts = 0;
  bool synced = false, sendStatus = false, paused = false;
};
struct Link {
  uint16_t conn = NoLink, mtu = 23, serial = 0;
  Id bond, phone;
  bool subscribed = false, readConfig = false, readDevice = false, manager = false;
  Fragment rx, tx;
  Push push;
  uint8_t result[22]{};
  uint8_t resultLen = 0;
  void stopTransfers();
  void invalidate();
};
enum class Action : uint8_t { None, Pair, Register, Manage };
struct Gate {
  Action action = Action::None;
  uint16_t conn = NoLink;
  Time until = 0;
  Id phone;
};

class Board {
  friend struct Snapshot;
public:
  explicit Board(Platform& p) : net(p), io(p) {}
  bool begin(uint32_t boot, uint64_t device, const Settings& saved, Time now);
  bool open(uint16_t conn);
  void close(uint16_t conn);
  void closeAll();
  bool secure(uint16_t conn, const Id& bond);
  void insecure(uint16_t conn);
  void mtu(uint16_t conn, uint16_t value);
  void subscribe(uint16_t conn, bool enabled);
  bool requestPair(uint16_t conn, Time now);
  void shortPress(Time now);
  void longPress(Time now);
  bool forgetRegistrations();
  Att read(uint16_t conn, Attr attr, uint8_t* out, size_t& n, Time now);
  Att write(uint16_t conn, Attr attr, const uint8_t* p, size_t n, Time now);
  void tick(Time now);
  void byte(uint8_t b, Time now);
  bool configuring() const { return configMode; }
  bool matchesStored(uint32_t counter, const Settings& saved) const {
    return counter == net.bootId() && !memcmp(&saved, &state, sizeof state);
  }
  Action prompt() const { return gate.action; }
  bool hasSpace() const;
  bool partial() const { return stream.pending() != 0; }
  void report(Time now);
  Network net;

private:
  Link* find(uint16_t conn);
  void setMode(bool config, Time now);
  void invalidate();
  void timeout(Time now);
  bool promptFor(Action what, uint16_t conn, Time now, Id phone = {});
  Att configure(Link& c, Attr attr, const uint8_t* p, size_t n, Time now);
  Att bind(Link& c, const uint8_t* p, size_t n, Time now);
  Att fragment(Link& c, const uint8_t* p, size_t n, Time now);
  Att record(Link& c, const Fragment& f, Time now);
  void send(Link& c, Time now);
  void startItem(Link& c, const Mail& item);
  static void frame(void* ctx, const uint8_t* p, size_t n, Error e, Time now);
  Link links[Links]{};
  Platform& io;
  Settings state;
  uint64_t device = 0;
  bool configMode = false;
  Time configUntil = 0;
  Gate gate;
  Stream stream;
};
} // namespace mw
