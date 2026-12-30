#pragma once
#include "Board.h"

// USB is the only consumer. No message text, coordinates, credentials or
// terminal identifiers cross from the protocol task to these reports.
namespace mw {
enum class Command : uint8_t {
  None, Studio, LinksReport, Paths, Changes, Legacy, Help, Status, Neighbors, Routes, Queue, Stats, Diag, Unknown, TooLong, BadPage
};
struct Query {
  Command command = Command::None;
  unsigned page = 1;
  uint16_t target = 0;
};

class CommandLine {
public:
  Query feed(char ch, Time now);
  Query idle(Time now);
private:
  Query finish();
  char line[40]{};
  size_t used = 0;
  bool overflow = false;
  Time last = 0;
};

struct Counters {
  uint32_t sent = 0, retry = 0, forwarded = 0, received = 0, duplicate = 0;
  uint32_t ackSent = 0, confirmed = 0, timeout = 0, busyLimit = 0, expired = 0;
  uint32_t rejected = 0, crc = 0, busy = 0, forwardFull = 0, ackLost = 0;
  uint32_t phoneItems = 0, saved = 0, paused = 0, bondFailed = 0;
  uint32_t rxBytes = 0, shortWrite = 0, logLost = 0, nvsFailures = 0;
  Time lastByte = 0;
  void event(const char* name, const Key& key, uint32_t a, uint32_t b, uint16_t node);
};

struct Fault {
  const char* step = nullptr;
  const char* error = nullptr;
  int32_t code = 0;
};
struct Health {
  const char* stopped = nullptr;
  const char* reset = nullptr;
  bool uart = false, ble = false, nvsChecked = false;
  Fault nvs{}, lastNvsFailure{};
  uint32_t heap = 0, minHeap = 0, stackFree = 0;
  unsigned flashMB = 0, psramMB = 0;
  Counters totals{};
};

constexpr unsigned PageRows = 8;
struct Snapshot {
  Query query{};
  Health hw{};
  Time now = 0;
  uint16_t node = 0;
  uint32_t boot = 0;
  bool configuring = false, active = false;
  Action prompt = Action::None;
  unsigned connected = 0, bound = 0, synced = 0, paused = 0;
  unsigned neighbors = 0, queued = 0, mail = 0, replies = 0;
  uint32_t decoded = 0, foreign = 0, otherHop = 0;
  struct Row {
    uint16_t id = 0, via = 0;
    unsigned ageSec = 0, penalty = 0, blockedSec = 0, hops = 0;
    uint16_t source = 0;
    uint32_t boot = 0, seq = 0;
    unsigned type = 0, tries = 0;
    bool waiting = false;
    uint32_t attempts = 0, confirmed = 0, samples = 0, rtt = 0, cost = 0;
    uint32_t ttl = 0;
  } rows[PageRows]{};
  unsigned total = 0, shown = 0;
  void capture(const Board& board, Query request, Time time, const Health& health);
private:
  Row* nextRow();
};

using PrintLine = void (*)(const char* line);
void render(const Snapshot& snapshot, PrintLine print);
void help(PrintLine print);
} // namespace mw
