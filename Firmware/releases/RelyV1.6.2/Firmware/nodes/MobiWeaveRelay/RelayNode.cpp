#include "RelayNode.h"
#include <cstring>

namespace mw {
namespace {
bool validText(const uint8_t* bytes, size_t length) {
  if (length && !bytes) return false;
  size_t i=0;
  while (i < length) {
    const uint8_t first=bytes[i++];
    if (first < 0x80) continue;
    if (first < 0xC2 || first > 0xF4) return false;
    unsigned tails=first < 0xE0 ? 1 : first < 0xF0 ? 2 : 3;
    if (length-i < tails) return false;
    if ((first==0xE0 && bytes[i]<0xA0) || (first==0xED && bytes[i]>=0xA0) ||
        (first==0xF0 && bytes[i]<0x90) || (first==0xF4 && bytes[i]>=0x90)) return false;
    while (tails--) if ((bytes[i++] & 0xC0)!=0x80) return false;
  }
  return true;
}
bool coordinate(const uint8_t* bytes, uint32_t limit) {
  uint32_t bits=0;
  for (unsigned i=0; i<4; ++i) bits |= uint32_t(bytes[i]) << (8*i);
  return bits<=limit || bits>=(0u-limit);
}
const char* payloadError(const DataFrame& d) {
  if (d.payloadLen>kPayloadMax) return "BAD_LENGTH";
  if (d.payloadType==1) return validText(d.payload,d.payloadLen) ? nullptr : "INVALID_UTF8";
  if (d.payloadType!=2) return "INVALID_PAYLOAD_TYPE";
  if (d.payloadLen!=8 || !coordinate(d.payload,900000000) ||
      !coordinate(d.payload+4,1800000000)) return "INVALID_POSITION";
  return nullptr;
}
bool sameContent(const DataFrame& a, const DataFrame& b) {
  return a.destination==b.destination && a.priority==b.priority &&
      a.lifetimeMs==b.lifetimeMs && a.hopLimit==b.hopLimit &&
      a.payloadType==b.payloadType && a.payloadLen==b.payloadLen &&
      std::memcmp(a.payload,b.payload,a.payloadLen)==0;
}
bool active(RelayNode::State s) {
  return s==RelayNode::State::Ready || s==RelayNode::State::WaitingAck ||
         s==RelayNode::State::ForwardRetryWait || s==RelayNode::State::Phone;
}
}  // namespace

const char* ackName(AckStatus s) {
  switch (s) {
    case AckStatus::Accepted: return "ACCEPTED";
    case AckStatus::AlreadyHave: return "ALREADY_HAVE";
    case AckStatus::Busy: return "BUSY";
    case AckStatus::Expired: return "EXPIRED";
  }
  return "UNKNOWN";
}
const char* phoneResultName(PhoneResult s) {
  switch(s) {
    case PhoneResult::Queued: return "QUEUED";
    case PhoneResult::Disconnected: return "DISCONNECTED";
    case PhoneResult::NotSubscribed: return "NOT_SUBSCRIBED";
    case PhoneResult::MtuTooSmall: return "MTU_TOO_SMALL";
    case PhoneResult::NoMemory: return "NO_MEMORY";
    case PhoneResult::StackError: return "STACK_ERROR";
  }
  return "UNKNOWN";
}
const char* submitResultName(SubmitResult s) {
  switch(s) {
    case SubmitResult::Accepted: return "ACCEPTED";
    case SubmitResult::NoIdentity: return "NO_IDENTITY";
    case SubmitResult::NoRoute: return "NO_ROUTE";
    case SubmitResult::BadLength: return "BAD_LENGTH";
    case SubmitResult::BadText: return "INVALID_UTF8";
    case SubmitResult::BadPayload: return "INVALID_PAYLOAD";
    case SubmitResult::Busy: return "BUSY";
  }
  return "UNKNOWN";
}
const char* RelayNode::stateName(State s) {
  switch(s) {
    case State::Ready: return "READY";
    case State::WaitingAck: return "WAIT_ACK";
    case State::ForwardRetryWait: return "FORWARD_RETRY_WAIT";
    case State::Phone: return "WAIT_PHONE";
    case State::Retained: return "RETAINED";
    case State::Expired: return "EXPIRED_RECORD";
  }
  return "UNKNOWN";
}
size_t RelayNode::activeCount() const {
  size_t n=0;
  for (size_t i=0;i<count_;++i) if(active(entries_[i].state)) ++n;
  return n;
}
void RelayNode::highWater() {
  if (count_>stats_.cacheHigh) stats_.cacheHigh=count_;
  const size_t n=activeCount();
  if(n>stats_.activeHigh) stats_.activeHigh=n;
}
void RelayNode::expire(uint64_t now) {
  size_t keep=0;
  for(size_t i=0;i<count_;++i) {
    Entry& e=entries_[i];
    const uint64_t elapsed=now-e.storedAt;
    if(e.state!=State::Expired && elapsed>=uint64_t(e.data.lifetimeMs-e.data.ageMs)) {
      if(active(e.state)) { ++stats_.expired; port_.trace("MESSAGE_EXPIRED",e.data,e.attempts); }
      e.state=State::Expired;
    }
    // Retain exact content for a full declared lifetime after first receipt.
    // An old duplicate with a smaller age cannot resurrect an expired item.
    if(elapsed>=e.data.lifetimeMs) { ++stats_.cacheReclaimed; continue; }
    if(keep!=i) entries_[keep]=e;
    ++keep;
  }
  count_=keep;
}
SubmitResult RelayNode::fromPhone(uint16_t dest,uint8_t payloadType,const uint8_t* payload,size_t len,uint64_t now) {
  if(!local_.bleName || !boot_ || sequence_==UINT32_MAX) return SubmitResult::NoIdentity;
  const Route* r=routes_.find(dest);
  if(!r || !r->distance || r->distance>UINT8_MAX) return SubmitResult::NoRoute;
  if(len>kPayloadMax) return SubmitResult::BadLength;
  if(payloadType==1) {
    if(!validText(payload,len)) return SubmitResult::BadText;
  } else if(payloadType==2) {
    // lat_e7 in [-9e8, 9e8], lon_e7 in [-1.8e9, 1.8e9]. (0,0) is a real position.
    if(len!=8 || !payload || !coordinate(payload,900000000u) || !coordinate(payload+4,1800000000u))
      return SubmitResult::BadPayload;
  } else {
    return SubmitResult::BadPayload;
  }
  expire(now);
  if(count_==kCacheSlots || activeCount()>=kActiveSlots) { ++stats_.busy; return SubmitResult::Busy; }
  Entry& e=entries_[count_++]; e=Entry{}; e.storedAt=now;
  e.data.id={local_.id,boot_,++sequence_}; e.data.destination=dest;
  e.data.lifetimeMs=kLifetimeMs; e.data.hopLimit=static_cast<uint8_t>(r->distance);
  e.data.payloadType=payloadType;
  e.data.payloadLen=len;
  if(len) std::memcpy(e.data.payload,payload,len);
  ++stats_.created; highWater(); port_.trace("MESSAGE_CREATED",e.data,0);
  return SubmitResult::Accepted;
}
void RelayNode::reject(const char* reason,const DataFrame& d) {
  ++stats_.rejected; port_.trace(reason,d,0);
}
void RelayNode::reply(const DataFrame& d,AckStatus status,uint64_t now) {
  AckFrame ack{local_.id,d.sender,d.id,status};
  for(size_t i=0;i<ackCount_;++i) {
    if(acks_[i].ack.receiver==ack.receiver && acks_[i].ack.id==ack.id) {
      acks_[i]={ack,now}; port_.traceAck("ACK_COALESCED",ack); return;
    }
  }
  if(ackCount_==kAckQueueSlots) { ++stats_.ackOverflow; port_.traceAck("ACK_QUEUE_FULL",ack); return; }
  acks_[ackCount_++]={ack,now}; port_.traceAck("ACK_QUEUED",ack);
  pumpAck(now);
}
bool RelayNode::pumpAck(uint64_t now) {
  if(!ackCount_) return false;
  if(now<radioReadyAt_ || !port_.radioIdle()) return true;
  PendingAck p=acks_[0];
  for(size_t i=1;i<ackCount_;++i) acks_[i-1]=acks_[i];
  --ackCount_;
  if(now-p.queuedAt>kAckTimeoutMs) { port_.traceAck("ACK_QUEUE_STALE",p.ack); return true; }
  if(p.ack.status==AckStatus::Accepted || p.ack.status==AckStatus::AlreadyHave) {
    bool stillValid=false;
    for(size_t i=0;i<count_;++i) if(entries_[i].data.id==p.ack.id && entries_[i].state!=State::Expired) stillValid=true;
    if(!stillValid) { p.ack.status=AckStatus::Expired; port_.traceAck("ACK_BECAME_EXPIRED",p.ack); }
  }
  uint8_t wire[kFrameOverhead+kAckBodyLen];
  const size_t len=encodeAck(p.ack,wire,sizeof(wire));
  if(len && port_.writeRadio(wire,len)) { ++stats_.ackTx; port_.traceAck("ACK_TX",p.ack); }
  else { ++stats_.ioErrors; port_.traceAck("ACK_IO_ERROR",p.ack); }
  radioReadyAt_=now+uartTimeMs(len)+kRadioTurnaroundMs;
  return true;
}
void RelayNode::receiveData(const DataFrame& d,uint64_t now) {
  ++stats_.rxData; port_.trace("DATA_RX",d,0);
  if(d.receiver!=local_.id) {
    ++stats_.overheard; port_.trace("DATA_NOT_FOR_US",d,0);
    // A valid overheard DATA predicts an ACK / relay exchange. Yield new
    // DATA transmissions, but never delay ACKs that this node owes.
    dataReadyAt_=now+kOverhearGuardMs;
    port_.trace("CHANNEL_DEFER",d,0); return;
  }
  if(!validAddress(d.sender) || d.sender==local_.id || routes_.nextHop(d.sender)!=d.sender)
    return reject("SENDER_NOT_NEIGHBOR",d);
  if(!d.id.valid()) return reject("INVALID_MESSAGE_ID",d);
  if(!validAddress(d.destination)) return reject("INVALID_DESTINATION",d);
  if(d.id.source==local_.id) return reject("SOURCE_LOOP",d);
  if(d.priority>2) return reject("INVALID_PRIORITY",d);
  if(const char* err=payloadError(d)) return reject(err,d);
  const bool local=d.destination==local_.id;
  const Route* route=routes_.find(d.destination);
  if((local && !local_.bleName) || (!local && (!route || !route->nextHop))) return reject("NO_ROUTE",d);
  if(!local && route->nextHop==d.sender) return reject("ROUTE_BACK_TO_SENDER",d);
  if(!d.hopCount || d.hopCount>d.hopLimit ||
     (!local && unsigned(d.hopCount)+route->distance>d.hopLimit)) return reject("HOP_LIMIT",d);
  if(d.ageMs>=d.lifetimeMs) { ++stats_.expired; port_.trace("RX_EXPIRED",d,0); reply(d,AckStatus::Expired,now); return; }
  for(size_t i=0;i<count_;++i) {
    const Entry& e=entries_[i];
    if(!(e.data.id==d.id)) continue;
    if(!sameContent(e.data,d)) return reject("ID_CONFLICT",d);
    if(e.state==State::Expired) { port_.trace("CACHED_EXPIRED",d,0); reply(d,AckStatus::Expired,now); }
    else { ++stats_.duplicates; port_.trace("DUPLICATE",d,0); reply(d,AckStatus::AlreadyHave,now); }
    return;
  }
  if(count_==kCacheSlots || activeCount()>=kActiveSlots) {
    ++stats_.busy; port_.trace(count_==kCacheSlots ? "CACHE_FULL" : "ACTIVE_QUEUE_FULL",d,0);
    reply(d,AckStatus::Busy,now); return;
  }
  Entry& e=entries_[count_++]; e=Entry{}; e.data=d; e.storedAt=now;
  e.state=local ? State::Phone : State::Ready;
  ++stats_.accepted; highWater(); port_.trace(local ? "QUEUED_FOR_PHONE" : "QUEUED_FOR_FORWARD",d,0);
  reply(d,AckStatus::Accepted,now);
}
void RelayNode::receiveAck(const AckFrame& ack,uint64_t now) {
  ++stats_.rxAck; port_.traceAck("ACK_RX",ack);
  if(ack.receiver!=local_.id) { ++stats_.overheard; port_.traceAck("ACK_NOT_FOR_US",ack); return; }
  if(!validAddress(ack.sender) || !ack.id.valid()) { ++stats_.rejected; port_.traceAck("INVALID_ACK",ack); return; }
  for(size_t i=0;i<count_;++i) {
    Entry& e=entries_[i];
    if(!(ack.id==e.data.id)) continue;
    if(ack.sender!=routes_.nextHop(e.data.destination)) {
      ++stats_.ackUnmatched; port_.traceAck("ACK_WRONG_SENDER",ack); return;
    }
    if(e.state!=State::WaitingAck) { ++stats_.ackUnmatched; port_.traceAck("ACK_NOT_WAITING",ack); return; }
    switch(ack.status) {
      case AckStatus::Accepted:
      case AckStatus::AlreadyHave:
        e.state=State::Retained; ++stats_.confirmed; port_.trace("HOP_CONFIRMED",e.data,e.attempts); break;
      case AckStatus::Busy:
        ++stats_.peerBusy; e.state=State::Ready; e.readyAt=now+kAckTimeoutMs+backoff(e);
        port_.trace("PEER_BUSY_BACKOFF",e.data,e.attempts); break;
      case AckStatus::Expired:
        e.state=State::Retained; port_.trace("PEER_EXPIRED",e.data,e.attempts); break;
      default:
        ++stats_.rejected; port_.traceAck("UNKNOWN_ACK_STATUS",ack); break;
    }
    return;
  }
  ++stats_.ackUnmatched; port_.traceAck("ACK_NO_MATCH",ack);
}
void RelayNode::receive(const Frame& frame,uint64_t now) {
  expire(now);
  if(frame.type==kTypeData) receiveData(frame.data,now);
  else if(frame.type==kTypeAck) receiveAck(frame.ack,now);
}
uint32_t RelayNode::backoff(const Entry& e) const {
  // Deterministic message/attempt jitter breaks simultaneous-source lockstep.
  uint32_t x=e.data.id.boot ^ (e.data.id.seq*2654435761u) ^
      (uint32_t(local_.id)*2246822519u) ^ (e.attempts*3266489917u);
  x^=x>>16;
  const uint32_t window=1000u*(e.roundAttempts ? e.roundAttempts : 1u);
  return kRetryBackoffMs+(x%window);
}
void RelayNode::send(Entry& e,uint64_t now) {
  DataFrame d=e.data; d.sender=local_.id; d.receiver=routes_.nextHop(d.destination);
  ++d.hopCount; d.ageMs+=static_cast<uint32_t>(now-e.storedAt);
  uint8_t wire[kFrameMax]; const size_t len=encodeData(d,wire,sizeof(wire));
  ++e.attempts;
  ++e.roundAttempts;
  if(e.attempts>1) ++stats_.retries;
  const bool sent=len && port_.writeRadio(wire,len);
  if(sent) ++stats_.txData; else ++stats_.ioErrors;
  port_.trace(sent ? "DATA_TX" : "DATA_IO_ERROR",d,e.attempts);
  e.state=sent ? State::WaitingAck : State::Ready;
  const uint64_t uartDone=now+uartTimeMs(len);
  e.readyAt=sent ? uartDone+kAckTimeoutMs : now+backoff(e);
  radioReadyAt_=uartDone+kRadioTurnaroundMs;
}
void RelayNode::poll(uint64_t now) {
  expire(now);
  bool waiting=false; Entry* next=nullptr;
  for(size_t i=0;i<count_;++i) {
    Entry& e=entries_[i];
    if(e.state==State::Phone && now>=e.readyAt) {
      const PhoneResult result=port_.notifyPhone(e.data);
      if(result==PhoneResult::Queued) {
        e.state=State::Retained; ++stats_.phoneQueued; port_.trace("BLE_NOTIFY_QUEUED",e.data,0);
      } else {
        if(e.lastPhoneResult!=int(result) || now>=e.phoneReportAt) {
          port_.trace(phoneResultName(result),e.data,0); e.phoneReportAt=now+kStatsPeriodMs;
          e.lastPhoneResult=int(result);
        }
        e.readyAt=now+kPhoneRetryMs;
      }
    }
    if(e.state==State::WaitingAck) {
      if(now<e.readyAt) { waiting=true; continue; }
      ++stats_.timeouts; port_.trace("ACK_TIMEOUT",e.data,e.attempts);
      e.state=State::Ready; e.readyAt=now+backoff(e);
    }
    if(e.state==State::ForwardRetryWait && now>=e.readyAt) {
      e.state=State::Ready;
      e.roundAttempts=0;
    }
    if(e.state!=State::Ready) continue;
    if(e.roundAttempts>=kMaxAttempts) {
      ++stats_.retryLimit;
      port_.trace("RETRY_LIMIT",e.data,e.attempts);
      if(e.data.id.source==local_.id) {
        e.state=State::Retained;
      } else {
        e.state=State::ForwardRetryWait;
        e.readyAt=now+kForwardRetryDelayMs;
        port_.trace("FORWARD_RETRY_SCHEDULED",e.data,e.attempts);
      }
      continue;
    }
    if(now<e.readyAt) continue;
    if(!next || e.data.priority>next->data.priority) next=&e;
  }
  if(pumpAck(now)) return;
  if(next && !waiting && now>=radioReadyAt_ && now>=dataReadyAt_ && port_.radioIdle()) send(*next,now);
}
}  // namespace mw
