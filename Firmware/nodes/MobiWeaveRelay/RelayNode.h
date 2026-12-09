#pragma once
#include "mw_wire.h"
#include "Routing.h"

namespace mw {
enum class PhoneResult { Queued, Disconnected, NotSubscribed, MtuTooSmall, NoMemory, StackError };
const char* phoneResultName(PhoneResult result);
const char* ackName(AckStatus status);
enum class SubmitResult { Accepted, NoIdentity, NoRoute, BadLength, BadText, BadPayload, Busy };
const char* submitResultName(SubmitResult result);

class NodePort {
 public:
  virtual ~NodePort() = default;
  virtual bool writeRadio(const uint8_t* bytes, size_t length) = 0;
  virtual bool radioIdle() const { return true; }
  virtual PhoneResult notifyPhone(const DataFrame& data) = 0;
  virtual void trace(const char* event, const DataFrame& data, unsigned attempt) = 0;
  virtual void traceAck(const char*, const AckFrame&) {}
};

class RelayNode {
 public:
  enum class State { Ready, WaitingAck, ForwardRetryWait, Phone, Retained, Expired };
  struct Stats {
    uint64_t rxData=0, rxAck=0, overheard=0, rejected=0, accepted=0, duplicates=0;
    uint64_t created=0, txData=0, retries=0, timeouts=0, confirmed=0, peerBusy=0;
    uint64_t retryLimit=0, expired=0, ioErrors=0, ackTx=0, ackOverflow=0, ackUnmatched=0;
    uint64_t phoneQueued=0, busy=0, cacheReclaimed=0;
    size_t cacheHigh=0, activeHigh=0;
  };
  struct Entry {
    DataFrame data;
    uint64_t storedAt=0, readyAt=0, phoneReportAt=0;
    State state=State::Ready;
    unsigned attempts=0;
    unsigned roundAttempts=0;
    int lastPhoneResult=-1;
  };
  RelayNode(NodeProfile local, RoutingTable routes, NodePort& port)
      : local_(local), routes_(routes), port_(port) {}
  void beginBoot(uint32_t boot) { boot_ = boot; }
  // payloadType 1 = UTF-8 text, 2 = 8-byte lat_e7/lon_e7. Other types are rejected.
  SubmitResult fromPhone(uint16_t destination, uint8_t payloadType,
                         const uint8_t* payload, size_t length, uint64_t now);
  void receive(const Frame& frame, uint64_t now);
  void poll(uint64_t now);
  const Stats& stats() const { return stats_; }
  void resetStats() { stats_ = Stats{}; highWater(); }
  size_t count() const { return count_; }
  size_t activeCount() const;
  size_t ackPending() const { return ackCount_; }
  const Entry* entry(size_t i) const { return i < count_ ? &entries_[i] : nullptr; }
  static const char* stateName(State state);

 private:
  struct PendingAck { AckFrame ack; uint64_t queuedAt=0; };
  void expire(uint64_t now);
  void highWater();
  void receiveData(const DataFrame& data, uint64_t now);
  void receiveAck(const AckFrame& ack, uint64_t now);
  void reply(const DataFrame& data, AckStatus status, uint64_t now);
  bool pumpAck(uint64_t now);
  void send(Entry& entry, uint64_t now);
  void reject(const char* reason, const DataFrame& data);
  uint32_t backoff(const Entry& entry) const;
  NodeProfile local_;
  RoutingTable routes_;
  NodePort& port_;
  uint32_t boot_=0, sequence_=0;
  Entry entries_[kCacheSlots];
  size_t count_=0;
  PendingAck acks_[kAckQueueSlots];
  size_t ackCount_=0;
  uint64_t radioReadyAt_=0;
  uint64_t dataReadyAt_=0;
  Stats stats_;
};
}  // namespace mw
