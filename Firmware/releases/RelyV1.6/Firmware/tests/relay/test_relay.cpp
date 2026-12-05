// Runs the actual portable firmware core. UART/BLE/clock are simulated.
#include "../../nodes/MobiWeaveRelay/NetworkConfig.h"
#include "../../nodes/MobiWeaveRelay/RelayNode.h"
#include "../../nodes/MobiWeaveRelay/PhoneUart.h"
#include "../../nodes/MobiWeaveRelay/ConsoleInput.h"
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <deque>
#include <fstream>
#include <functional>
#include <memory>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>
using namespace mw;
using Bytes=std::vector<uint8_t>;
#define CHECK(x) do { if(!(x)) throw std::runtime_error(std::string(__func__)+":"+std::to_string(__LINE__)+" " #x); } while(0)
struct Packet { Frame frame; Bytes wire; uint16_t sender; uint64_t at; bool collision=false; };
struct Harness;
struct Board : NodePort {
  Harness& h; uint16_t id;
  std::array<Route,3> routes;
  RelayNode node;
  StreamParser parser;
  std::vector<std::string> events;
  std::vector<DataFrame> delivered;
  std::vector<Packet> sent;
  PhoneResult phoneState=PhoneResult::Queued;
  bool online=true, idle=true;
  unsigned failWrites=0;
  Board(Harness& h,uint16_t id);
  bool writeRadio(const uint8_t*,size_t) override;
  bool radioIdle() const override { return idle; }
  PhoneResult notifyPhone(const DataFrame& d) override {
    if(phoneState==PhoneResult::Queued) delivered.push_back(d);
    return phoneState;
  }
  void trace(const char*,const DataFrame&,unsigned) override;
  void traceAck(const char*,const AckFrame&) override;
  bool saw(const char* name) const { return std::find(events.begin(),events.end(),name)!=events.end(); }
  void rx(const Bytes& bytes,uint64_t now) {
    Frame f;
    for(uint8_t byte:bytes) if(parser.push(byte,f)) {
      do { node.receive(f,now); } while(parser.next(f));
    }
  }
};
struct Harness {
  uint64_t now=0;
  std::vector<Packet> flights;
  std::unique_ptr<Board> a,c,b;
  bool collisions=false;
  uint64_t collided=0;
  std::function<bool(const Packet&,uint16_t)> drop;
  std::ostream* log=nullptr;
  Harness() : a(new Board(*this,1)),c(new Board(*this,2)),b(new Board(*this,3)) {}
  void step() {
    std::vector<Packet> ready;
    for(size_t i=0;i<flights.size();) {
      if(flights[i].at<=now) { ready.push_back(flights[i]); flights.erase(flights.begin()+i); }
      else ++i;
    }
    for(const auto& p:ready) {
      if(p.collision) { ++collided; continue; }
      for(Board* target:{a.get(),c.get(),b.get()}) {
        if(target->online && target->id!=p.sender && (!drop || !drop(p,target->id))) target->rx(p.wire,now);
      }
    }
    for(Board* board:{a.get(),c.get(),b.get()}) if(board->online) board->node.poll(now);
    now+=5;
  }
  void run(uint64_t milliseconds) { const auto until=now+milliseconds; while(now<until) step(); }
  void message(Board& from,uint16_t to,const std::string& text) {
    CHECK(from.node.fromPhone(to,1,reinterpret_cast<const uint8_t*>(text.data()),text.size(),now)==SubmitResult::Accepted);
  }
};
Board::Board(Harness& env,uint16_t number) : h(env),id(number),routes(buildRoutes(number,config::nodes,config::links)),
    node(config::nodes[nodeIndex(config::nodes,number)],RoutingTable(routes),*this) { node.beginBoot(19); }
bool Board::writeRadio(const uint8_t* bytes,size_t length) {
  if(failWrites) { --failWrites; return false; }
  Packet p{}; size_t used=0;
  CHECK(decodeFrame(bytes,length,p.frame,used)==ParseResult::Ok && used==length);
  p.wire.assign(bytes,bytes+length); p.sender=id; p.at=h.now+20+length*2;
  if(h.collisions) for(auto& other:h.flights) if(other.at>h.now) { other.collision=true; p.collision=true; }
  sent.push_back(p); h.flights.push_back(p); return true;
}
void Board::trace(const char* event,const DataFrame& d,unsigned attempt) {
  events.emplace_back(event);
  if(h.log) *h.log<<"ms="<<h.now<<" node="<<id<<" event="<<event<<" id="<<d.id.source<<"/"<<d.id.boot<<"/"<<d.id.seq
      <<" dst="<<d.destination<<" link="<<d.sender<<">"<<d.receiver<<" hops="<<unsigned(d.hopCount)<<"/"<<unsigned(d.hopLimit)
      <<" payload="<<d.payloadLen<<" type="<<unsigned(d.payloadType)<<" attempt="<<attempt<<"\n";
}
void Board::traceAck(const char* event,const AckFrame& a) {
  events.emplace_back(event);
  if(h.log) *h.log<<"ms="<<h.now<<" node="<<id<<" event="<<event<<" id="<<a.id.source<<"/"<<a.id.boot<<"/"<<a.id.seq
      <<" link="<<a.sender<<">"<<a.receiver<<" status="<<ackName(a.status)<<"\n";
}
const Bytes golden{0xa5,0x5a,1,1,31,0,1,0,2,0,1,0,3,0,7,0,0,0,12,0,0,0,2,0,0,0,0,
                   0x60,0xea,0,0,1,3,1,'S','O','S',0xba,0xd0};
Frame sample() { Frame f; size_t used; CHECK(decodeFrame(golden.data(),golden.size(),f,used)==ParseResult::Ok); return f; }
Bytes encode(const Frame& f) {
  Bytes b(kFrameMax); const size_t len=f.type==kTypeData ? encodeData(f.data,b.data(),b.size()) : encodeAck(f.ack,b.data(),b.size());
  CHECK(len); b.resize(len); return b;
}
void wireVectors() {
  auto f=sample(); CHECK(encode(f)==golden);
  CHECK(crc16(reinterpret_cast<const uint8_t*>("123456789"),9)==0x29b1);
  f.type=kTypeAck; f.ack={2,1,{1,7,12},AckStatus::Accepted};
  const Bytes expected{0xa5,0x5a,1,2,15,0,2,0,1,0,1,0,7,0,0,0,12,0,0,0,0,0xf0,0x82};
  CHECK(encode(f)==expected);
  f=sample(); f.data.payloadLen=kPayloadMax; std::memset(f.data.payload,'x',kPayloadMax);
  CHECK(encode(f).size()==kFrameMax);
  uint8_t small[2]; CHECK(!encodeData(f.data,small,sizeof(small))); CHECK(!encodeAck(f.ack,nullptr,0));
  CHECK((!MessageId{UINT16_MAX,1,1}.valid()));
}
void parserSplitsAndChunks() {
  for(size_t split=0;split<=golden.size();++split) {
    StreamParser p; Frame f; size_t n; unsigned frames=0;
    if(p.feed(golden.data(),split,f,n)) ++frames;
    CHECK(n==split);
    if(p.feed(golden.data()+split,golden.size()-split,f,n)) ++frames;
    CHECK(n==golden.size()-split); CHECK(frames==1); CHECK(f.data.id.seq==12);
  }
  Bytes many{0,3,0xa5,0,0xff};
  for(unsigned i=0;i<30;++i) many.insert(many.end(),golden.begin(),golden.end());
  StreamParser p; Frame f; size_t pos=0; unsigned frames=0;
  while(pos<many.size()) { size_t used; if(p.feed(many.data()+pos,many.size()-pos,f,used)) ++frames; pos+=used; }
  CHECK(frames==30); CHECK(p.stats().discarded==5); CHECK(!p.hasPartial());
  // Magic inside a legal payload must not split a frame.
  auto embedded=sample(); embedded.data.payload[0]=0xa5; embedded.data.payload[1]=0x5a;
  auto wire=encode(embedded); frames=0;
  for(uint8_t byte:wire) if(p.push(byte,f)) ++frames;
  CHECK(frames==1 && f.data.payload[0]==0xa5);
}
void parserCorruptionAndIdle() {
  for(unsigned kind=0;kind<4;++kind) {
    Bytes bad=golden;
    if(kind==0) bad.back()^=1;
    if(kind==1) bad[2]=9;
    if(kind==2) bad[3]=9;
    if(kind==3) bad[4]=255;
    bad.insert(bad.end(),golden.begin(),golden.end());
    StreamParser p; Frame f; unsigned count=0;
    for(uint8_t b:bad) if(p.push(b,f)) { do { ++count; } while(p.next(f)); }
    CHECK(count==1); CHECK(p.stats().discarded==golden.size());
    CHECK(p.stats().badCrc+p.stats().badVersion+p.stats().badType+p.stats().badLength==1);
  }
  StreamParser p; Frame f;
  Bytes broken{0xa5,0x5a,1,1,160,0}; broken.insert(broken.end(),golden.begin(),golden.end());
  for(uint8_t b:broken) CHECK(!p.push(b,f));
  CHECK(p.next(f,true)==golden.size()); CHECK(f.data.id.seq==12);
  CHECK(!p.next(f,true)); CHECK(!p.hasPartial() && p.stats().truncated==1);
}
void parserFuzz() {
  std::mt19937 random(20261204); StreamParser p; Frame f;
  for(unsigned i=0;i<200000;++i) {
    p.push(uint8_t(random()),f);
    while(p.next(f)) {}
    if(i%97==0) while(p.next(f,true)) {}
    CHECK(p.pendingBytes()<=kFrameMax);
  }
  while(p.next(f,true)) {}
  unsigned count=0;
  for(uint8_t b:golden) if(p.push(b,f)) ++count;
  CHECK(count==1 && f.data.id.seq==12); CHECK(p.stats().discarded>190000);
}
void bidirectional() {
  Harness h; std::ofstream trace("simulation-flow.log"); h.log=&trace;
  h.message(*h.a,3,u8"A1 你好"); h.run(1500);
  CHECK(h.b->delivered.size()==1 && h.a->delivered.empty());
  const auto& d=h.b->delivered[0]; CHECK(d.id.source==1 && d.hopCount==2 && d.hopLimit==2);
  CHECK(d.sender==2 && d.receiver==3 && d.destination==3);
  CHECK(h.a->node.stats().confirmed==1 && h.c->node.stats().confirmed==1);
  CHECK(h.b->saw("DATA_NOT_FOR_US"));
  h.message(*h.b,1,"B1 received"); h.run(1500);
  CHECK(h.a->delivered.size()==1 && h.a->delivered[0].id.source==3);
  CHECK(h.c->delivered.empty());
}
void lostAcks() {
  Harness h; bool upstream=false, downstream=false;
  h.drop=[&](const Packet& p,uint16_t to) {
    if(p.frame.type!=kTypeAck || p.frame.ack.receiver!=to) return false;
    if(to==1 && !upstream) { upstream=true; return true; }
    if(to==2 && !downstream) { downstream=true; return true; }
    return false;
  };
  h.message(*h.a,3,"lost ack"); h.run(14000);
  CHECK(upstream && downstream); CHECK(h.b->delivered.size()==1);
  CHECK(h.a->node.stats().confirmed==1 && h.c->node.stats().confirmed==1);
  CHECK(h.c->node.stats().duplicates>=1 && h.b->node.stats().duplicates>=1);
  CHECK(h.a->node.stats().retries>=1 && h.c->node.stats().retries>=1);
}
void unavailableRelay() {
  Harness h; h.c->online=false; h.message(*h.a,3,"no C"); h.run(15000);
  CHECK(h.a->node.stats().txData==3 && h.a->node.stats().retryLimit==1);
  CHECK(!h.a->node.stats().confirmed && h.b->delivered.empty());
  h.c->online=true; h.message(*h.a,3,"C restored"); h.run(2000); CHECK(h.b->delivered.size()==1);
}
void downstreamFailure() {
  Harness h; h.b->online=false; h.message(*h.a,3,"no B"); h.run(15000);
  CHECK(h.a->node.stats().confirmed==1); CHECK(h.c->node.stats().confirmed==0);
  CHECK(h.c->node.stats().retryLimit==1 && h.c->node.stats().txData==3);
  CHECK(h.b->delivered.empty());
}
void phoneRecovery() {
  for(auto state:{PhoneResult::Disconnected,PhoneResult::NotSubscribed,PhoneResult::MtuTooSmall,PhoneResult::NoMemory,PhoneResult::StackError}) {
    Harness h; h.b->phoneState=state; h.message(*h.a,3,std::string(132,'x')); h.run(2000);
    CHECK(h.b->delivered.empty() && h.b->saw(phoneResultName(state)));
    h.b->phoneState=PhoneResult::Queued; h.run(500); CHECK(h.b->delivered.size()==1);
    h.run(1000); CHECK(h.b->delivered.size()==1);
  }
  Harness h; h.b->phoneState=PhoneResult::Disconnected; h.message(*h.a,3,"expire at phone"); h.run(65000);
  h.b->phoneState=PhoneResult::Queued; h.run(500); CHECK(h.b->delivered.empty() && h.b->saw("MESSAGE_EXPIRED"));
}
void capacityAndBackpressure() {
  Harness h; const uint8_t text='x';
  for(size_t i=0;i<kActiveSlots;++i) CHECK(h.a->node.fromPhone(3,1,&text,1,0)==SubmitResult::Accepted);
  CHECK(h.a->node.fromPhone(3,1,&text,1,0)==SubmitResult::Busy);
  h.run(30000); CHECK(h.b->delivered.size()==kActiveSlots); CHECK(h.a->node.activeCount()==0);
  h.message(*h.a,3,"after more than eight"); h.run(1500); CHECK(h.b->delivered.size()==kActiveSlots+1);
  // A destination can fill all exact-content records without active work.
  Harness full; Frame f=sample(); f.data.sender=2; f.data.receiver=3; f.data.hopCount=2;
  for(size_t i=0;i<kCacheSlots;++i) {
    f.data.id.seq=uint32_t(i+1); full.b->node.receive(f,i); full.b->node.poll(i);
  }
  CHECK(full.b->node.count()==kCacheSlots && full.b->node.activeCount()==0);
  ++f.data.id.seq; full.b->node.receive(f,kCacheSlots); CHECK(full.b->saw("CACHE_FULL"));
  f.data.id.seq=1; full.b->node.receive(f,kCacheSlots+1); CHECK(full.b->saw("DUPLICATE"));
  full.b->node.poll(61000); CHECK(full.b->node.count()==0);
}
void invalidFrames() {
  Harness h; auto valid=sample(); unsigned tested=0;
  auto reject=[&](Frame f,const char* reason) { h.c->node.receive(f,++tested); CHECK(h.c->saw(reason)); CHECK(h.c->node.count()==0); };
  Frame f=valid; f.data.sender=9; reject(f,"SENDER_NOT_NEIGHBOR");
  f=valid; f.data.id.boot=0; reject(f,"INVALID_MESSAGE_ID");
  f=valid; f.data.id.source=UINT16_MAX; reject(f,"INVALID_MESSAGE_ID");
  f=valid; f.data.destination=0; reject(f,"INVALID_DESTINATION");
  f=valid; f.data.id.source=2; reject(f,"SOURCE_LOOP");
  f=valid; f.data.priority=3; reject(f,"INVALID_PRIORITY");
  f=valid; f.data.payload[0]=0xff; reject(f,"INVALID_UTF8");
  f=valid; f.data.payloadType=9; reject(f,"INVALID_PAYLOAD_TYPE");
  f=valid; f.data.payloadType=2; reject(f,"INVALID_POSITION");
  f=valid; f.data.destination=99; reject(f,"NO_ROUTE");
  f=valid; f.data.destination=1; reject(f,"ROUTE_BACK_TO_SENDER");
  f=valid; f.data.hopLimit=1; reject(f,"HOP_LIMIT");
  f=valid; f.data.hopCount=0; reject(f,"HOP_LIMIT");
  f=valid; f.data.ageMs=f.data.lifetimeMs; reject(f,"RX_EXPIRED");
  h.c->node.receive(valid,100); CHECK(h.c->node.count()==1);
  valid.data.payload[0]='X'; h.c->node.receive(valid,101); CHECK(h.c->saw("ID_CONFLICT"));
  CHECK(h.c->node.count()==1);
}
void ackMatching() {
  Harness h; h.message(*h.a,3,"match"); h.a->node.poll(0);
  Frame ack{}; ack.type=kTypeAck; ack.ack={2,1,h.a->sent[0].frame.data.id,AckStatus::Accepted};
  auto wrong=ack; wrong.ack.sender=3; h.a->node.receive(wrong,1); CHECK(h.a->saw("ACK_WRONG_SENDER"));
  wrong=ack; ++wrong.ack.id.boot; h.a->node.receive(wrong,2); CHECK(h.a->saw("ACK_NO_MATCH"));
  wrong=ack; wrong.ack.status=static_cast<AckStatus>(99); h.a->node.receive(wrong,3); CHECK(h.a->saw("UNKNOWN_ACK_STATUS"));
  CHECK(h.a->node.stats().confirmed==0);
  h.a->node.receive(ack,4); CHECK(h.a->node.stats().confirmed==1);
  h.a->node.receive(ack,5); CHECK(h.a->saw("ACK_NOT_WAITING") && h.a->node.stats().confirmed==1);
}
void busyAndExpiredAcks() {
  for(auto state:{AckStatus::Busy,AckStatus::Expired}) {
    Harness h; h.message(*h.a,3,"backoff"); h.a->node.poll(0);
    Frame ack{}; ack.type=kTypeAck; ack.ack={2,1,h.a->sent[0].frame.data.id,state};
    h.a->node.receive(ack,1); h.a->node.poll(1000); CHECK(h.a->sent.size()==1);
    CHECK(h.a->node.stats().confirmed==0);
    if(state==AckStatus::Busy) { h.a->node.poll(3500); CHECK(h.a->sent.size()==2 && h.a->saw("PEER_BUSY_BACKOFF")); }
    else { h.a->node.poll(3500); CHECK(h.a->sent.size()==1 && h.a->saw("PEER_EXPIRED")); }
  }
}
void expiryAndClockWidth() {
  Harness h; auto f=sample(); f.data.lifetimeMs=UINT32_MAX; f.data.ageMs=UINT32_MAX-500;
  const uint64_t start=uint64_t(UINT32_MAX)+1000; h.now=start;
  h.c->node.receive(f,start); h.c->node.poll(start+400);
  CHECK(h.c->sent.back().frame.type==kTypeData);
  CHECK(h.c->sent.back().frame.data.ageMs==UINT32_MAX-100);
  h.c->node.poll(start+501); CHECK(h.c->saw("MESSAGE_EXPIRED"));
  f.data.ageMs=1; h.c->node.receive(f,start+502); CHECK(h.c->saw("CACHED_EXPIRED"));
  CHECK(h.c->node.activeCount()==0); // no resurrection from a late older retry
}
void uartFailuresAndAckQueue() {
  Harness h; h.a->failWrites=3; h.message(*h.a,3,"UART fail"); h.run(15000);
  CHECK(h.a->node.stats().ioErrors==3 && h.a->node.stats().retryLimit==1);
  CHECK(h.a->node.stats().txData==0);
  Harness busy; busy.c->idle=false; Frame f=sample();
  for(unsigned i=0;i<kAckQueueSlots+1;++i) { f.data.id.seq=i+1; busy.c->node.receive(f,i); }
  CHECK(busy.c->node.ackPending()==kAckQueueSlots && busy.c->saw("ACK_QUEUE_FULL"));
  f.data.id.seq=1; busy.c->node.receive(f,50); CHECK(busy.c->saw("ACK_COALESCED"));
  busy.c->idle=true; busy.c->node.poll(4000); CHECK(busy.c->saw("ACK_QUEUE_STALE"));
}
void prioritiesAndAckFirst() {
  Harness h; auto low=sample(), high=sample(); low.data.priority=0; high.data.priority=2; high.data.id.seq++;
  h.c->idle=false; h.c->node.receive(low,0); h.c->node.receive(high,1);
  h.c->idle=true; h.c->node.poll(20); CHECK(h.c->sent.back().frame.type==kTypeAck);
  h.c->node.poll(300); CHECK(h.c->sent.back().frame.type==kTypeAck);
  h.c->node.poll(600); CHECK(h.c->sent.back().frame.type==kTypeData && h.c->sent.back().frame.data.id==high.data.id);
}
void expiryWhileAckQueued() {
  Harness h; h.c->idle=false; Frame f=sample(); f.data.lifetimeMs=100;
  h.c->node.receive(f,0); CHECK(h.c->node.ackPending()==1);
  h.c->idle=true; h.c->node.poll(150);
  CHECK(h.c->sent.size()==1 && h.c->sent[0].frame.ack.status==AckStatus::Expired);
  CHECK(h.c->saw("ACK_BECAME_EXPIRED") && h.c->node.stats().txData==0);
}
void sourceValidation() {
  Harness h; uint8_t data[133]{};
  CHECK(h.c->node.fromPhone(3,1,data,1,0)==SubmitResult::NoIdentity);
  CHECK(h.a->node.fromPhone(99,1,data,1,0)==SubmitResult::NoRoute);
  CHECK(h.a->node.fromPhone(3,1,data,133,0)==SubmitResult::BadLength);
  for(const Bytes& bad:std::vector<Bytes>{{0xc0,0x80},{0xed,0xa0,0x80},{0xf4,0x90,0x80,0x80},{0xe2,0x82}})
    CHECK(h.a->node.fromPhone(3,1,bad.data(),bad.size(),0)==SubmitResult::BadText);
  CHECK(h.a->node.fromPhone(3,1,nullptr,1,0)==SubmitResult::BadText);
  h.a->node.beginBoot(0); CHECK(h.a->node.fromPhone(3,1,data,1,0)==SubmitResult::NoIdentity);
  h.a->node.beginBoot(20); CHECK(h.a->node.fromPhone(3,1,data,1,0)==SubmitResult::Accepted);
  h.a->node.poll(1); CHECK(h.a->sent.back().frame.data.id.boot==20);
}
void putI32(uint8_t* p, int32_t value) {
  const uint32_t bits=static_cast<uint32_t>(value);
  for (int i=0; i<4; ++i) p[i]=uint8_t(bits >> (8*i));
}
void phoneSubmitAndNotify() {
  // App SubmissionTest vectors. Identity fields are 0; destination is 3.
  const uint8_t textSubmit[]={
    0xA5,0x5A,0x01,0x01,0x25,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x03,0x00,
    0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,
    0x00,0x00,0x00,0x00,0x00,0x01,0x41,0x31,0x20,0xE4,0xBD,0xA0,0xE5,0xA5,0xBD,0x24,0xE6};
  const uint8_t positionSubmit[]={
    0xA5,0x5A,0x01,0x01,0x24,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x03,0x00,
    0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,
    0x00,0x00,0x00,0x00,0x00,0x02,0x80,0x61,0x9D,0x12,0x68,0x6A,0x67,0x48,0x4D,0x9F};
  const uint8_t position[]={0x80,0x61,0x9D,0x12,0x68,0x6A,0x67,0x48};
  const uint8_t plaintext[]={0x41,0x31,0x20,0xE4,0xBD,0xA0,0xE5,0xA5,0xBD}; // A1 你好
  CHECK(sizeof(textSubmit)==45 && sizeof(positionSubmit)==44);
  CHECK(startsWithV1Magic(textSubmit,sizeof(textSubmit)));
  CHECK(!startsWithV1Magic(plaintext,sizeof(plaintext)));

  uint16_t dest=0; uint8_t type=0; uint8_t payload[kPayloadMax]; size_t n=0;
  CHECK(parseSubmitFrame(textSubmit,sizeof(textSubmit),dest,type,payload,sizeof(payload),n)==SubmitParse::Ok);
  CHECK(dest==3 && type==1 && n==9 && std::memcmp(payload,plaintext,9)==0);
  CHECK(submitParseName(SubmitParse::BadCrc)!=nullptr);

  // The same bytes are a legal V1 frame, but receive() must not create a message.
  Harness dropped; Frame wire; size_t used=0;
  CHECK(decodeFrame(textSubmit,sizeof(textSubmit),wire,used)==ParseResult::Ok && used==sizeof(textSubmit));
  dropped.a->node.receive(wire,0);
  CHECK(dropped.a->saw("DATA_NOT_FOR_US") && dropped.a->node.stats().created==0);
  wire.data.receiver=1; wire.data.sender=2;
  dropped.a->node.receive(wire,1);
  CHECK(dropped.a->saw("INVALID_MESSAGE_ID") && dropped.a->node.stats().created==0);

  Harness h;
  CHECK(h.a->node.fromPhone(dest,type,payload,n,0)==SubmitResult::Accepted);
  h.a->node.poll(1);
  CHECK(h.a->sent.back().frame.data.payloadType==1 && h.a->sent.back().frame.data.payloadLen==9);
  CHECK(h.a->sent.back().frame.data.id.source==1 && h.a->sent.back().frame.data.id.boot==19);
  CHECK(h.a->sent.back().frame.data.id.seq!=0);
  CHECK(h.a->sent.back().frame.data.hopCount==1 && h.a->sent.back().frame.data.hopLimit==2);
  // Plaintext that does not start with A5 5A stays a type-1 text message.
  CHECK(h.a->node.fromPhone(3,1,plaintext,sizeof(plaintext),0)==SubmitResult::Accepted);

  CHECK(parseSubmitFrame(positionSubmit,sizeof(positionSubmit),dest,type,payload,sizeof(payload),n)==SubmitParse::Ok);
  CHECK(dest==3 && type==2 && n==8 && std::memcmp(payload,position,8)==0);
  Harness pos; std::ofstream trace("simulation-flow.log", std::ios::app); pos.log=&trace;
  CHECK(pos.a->node.fromPhone(dest,type,payload,n,pos.now)==SubmitResult::Accepted);
  pos.run(2000);
  CHECK(pos.b->delivered.size()==1);
  const DataFrame& got=pos.b->delivered[0];
  CHECK(got.payloadType==2 && got.payloadLen==8 && std::memcmp(got.payload,position,8)==0);
  CHECK(pos.a->sent.front().frame.data.hopCount==1 && pos.a->sent.front().frame.data.hopLimit==2);
  CHECK(pos.c->sent.front().frame.type==kTypeAck && pos.c->sent.front().frame.ack.status==AckStatus::Accepted);
  bool forwarded=false;
  for(const auto& packet:pos.c->sent) if(packet.frame.type==kTypeData) {
    CHECK(packet.frame.data.hopCount==2 && packet.frame.data.hopLimit==2 && packet.frame.data.payloadType==2);
    forwarded=true;
  }
  CHECK(forwarded);
  uint8_t note[kFrameMax];
  const size_t noteLen=phone::notifyBytes(got,note,sizeof(note));
  CHECK(noteLen==8+kDataFixed+8 && note[0]==0xA5 && note[1]==0x5A && noteLen!=8);
  Frame decoded; size_t consumed=0;
  CHECK(decodeFrame(note,noteLen,decoded,consumed)==ParseResult::Ok && consumed==noteLen);
  CHECK(decoded.data.payloadType==2 && decoded.data.payloadLen==8);
  CHECK(std::memcmp(decoded.data.payload,position,8)==0);
  // ATT payload is MTU-3. A full frame never fits the default MTU of 23.
  CHECK(noteLen>20);
  DataFrame one=got; one.payloadLen=1; one.payloadType=1; one.payload[0]='x';
  CHECK(phone::notifyBytes(one,note,sizeof(note))==37 && 37>20);

  uint8_t mutated[sizeof(positionSubmit)];
  std::memcpy(mutated,positionSubmit,sizeof(mutated)); mutated[sizeof(mutated)-1]^=0xFF;
  CHECK(parseSubmitFrame(mutated,sizeof(mutated),dest,type,payload,sizeof(payload),n)==SubmitParse::BadCrc);
  std::memcpy(mutated,positionSubmit,sizeof(mutated)); mutated[2]=9;
  CHECK(parseSubmitFrame(mutated,sizeof(mutated),dest,type,payload,sizeof(payload),n)==SubmitParse::BadVersion);
  const uint8_t ack[]={0xA5,0x5A,1,2,15,0,2,0,1,0,1,0,7,0,0,0,12,0,0,0,0,0xF0,0x82};
  CHECK(startsWithV1Magic(ack,sizeof(ack)));
  CHECK(parseSubmitFrame(ack,sizeof(ack),dest,type,payload,sizeof(payload),n)==SubmitParse::BadType);
  CHECK(parseSubmitFrame(positionSubmit,10,dest,type,payload,sizeof(payload),n)==SubmitParse::BadLength);
  uint8_t extra[sizeof(positionSubmit)+1];
  std::memcpy(extra,positionSubmit,sizeof(positionSubmit)); extra[sizeof(positionSubmit)]=0;
  CHECK(parseSubmitFrame(extra,sizeof(extra),dest,type,payload,sizeof(payload),n)==SubmitParse::BadLength);
  CHECK(parseSubmitFrame(nullptr,0,dest,type,payload,sizeof(payload),n)==SubmitParse::BadMagic);

  uint8_t coord[8];
  auto accept=[&](int32_t lat,int32_t lon){ putI32(coord,lat); putI32(coord+4,lon);
    CHECK(h.a->node.fromPhone(3,2,coord,8,0)==SubmitResult::Accepted); };
  accept(0,0); accept(900000000,1800000000); accept(-900000000,-1800000000);
  accept(312304000,1214737000);
  putI32(coord,900000001); putI32(coord+4,0);
  CHECK(h.a->node.fromPhone(3,2,coord,8,0)==SubmitResult::BadPayload);
  putI32(coord,-900000001); putI32(coord+4,0);
  CHECK(h.a->node.fromPhone(3,2,coord,8,0)==SubmitResult::BadPayload);
  putI32(coord,0); putI32(coord+4,1800000001);
  CHECK(h.a->node.fromPhone(3,2,coord,8,0)==SubmitResult::BadPayload);
  putI32(coord,0); putI32(coord+4,-1800000001);
  CHECK(h.a->node.fromPhone(3,2,coord,8,0)==SubmitResult::BadPayload);
  CHECK(h.a->node.fromPhone(3,2,coord,7,0)==SubmitResult::BadPayload);
  CHECK(h.a->node.fromPhone(3,2,nullptr,8,0)==SubmitResult::BadPayload);
  CHECK(h.a->node.fromPhone(3,2,coord,133,0)==SubmitResult::BadLength);
  CHECK(h.a->node.fromPhone(3,0,coord,8,0)==SubmitResult::BadPayload);
  CHECK(h.a->node.fromPhone(3,3,coord,8,0)==SubmitResult::BadPayload);
  CHECK(h.a->node.fromPhone(3,255,coord,8,0)==SubmitResult::BadPayload);
  CHECK(std::string(submitResultName(SubmitResult::BadPayload))=="INVALID_PAYLOAD");
  CHECK(h.a->node.fromPhone(3,1,position,8,0)==SubmitResult::BadText);
  CHECK(h.a->node.fromPhone(3,1,nullptr,0,0)==SubmitResult::Accepted);
}
void consoleCases() {
  ConsoleInput c; std::vector<std::string> lines; auto emit=[&](const char* p){lines.emplace_back(p);};
  for(char b:std::string("?\r\nstatus\r\nroutes\n")) c.feed(b,0,emit);
  CHECK(lines==std::vector<std::string>({"status","status","routes"}));
  lines.clear(); for(unsigned i=0;i<250;++i) c.feed('x',1,emit); c.feed('\n',2,emit);
  CHECK(lines==std::vector<std::string>({"__overflow"}));
  c.feed('s',3,emit); c.poll(5003,emit); CHECK(lines.back()=="__timeout");
  for(char b:std::string("statux\bs\n")) c.feed(b,5004,emit);
  CHECK(lines.back()=="status");
}
void extendedRoutes() {
  constexpr NodeProfile nodes[]={{1,"A",3},{2,nullptr,0},{4,"D",1},{3,"B",1}};
  constexpr RadioLink links[]={{1,2},{2,4},{4,3}};
  static_assert(validPlan(nodes,links));
  static_assert(buildRoutes(1,nodes,links)[3].distance==3);
  static_assert(buildRoutes(2,nodes,links)[3].nextHop==4);
  constexpr RadioLink mesh[]={{1,2},{2,3},{1,4},{4,3}};
  static_assert(buildRoutes(1,nodes,mesh)[3].nextHop==2);
}
void simultaneousCollisionRecovery() {
  Harness h; std::ofstream trace("simulation-collision.log"); h.log=&trace;
  h.collisions=true; h.message(*h.a,3,"simultaneous A"); h.message(*h.b,1,"simultaneous B");
  h.run(20000); CHECK(h.collided>=2);
  CHECK(h.a->delivered.size()==1 && h.b->delivered.size()==1);
}
void sustainedThousand() {
  Harness h;
  for(unsigned i=0;i<1000;++i) {
    Board& from=(i%2) ? *h.b : *h.a; const uint16_t dst=(i%2) ? 1 : 3;
    h.message(from,dst,"SEQ-"+std::to_string(i)); h.run(1000);
  }
  h.run(5000);
  CHECK(h.a->delivered.size()==500 && h.b->delivered.size()==500);
  CHECK(h.c->node.stats().confirmed==1000 && h.c->node.stats().busy==0);
  CHECK(h.c->node.stats().retryLimit==0 && h.c->node.stats().ioErrors==0);
  CHECK(h.c->node.stats().cacheHigh<kCacheSlots);
  for(unsigned i=0;i<500;++i) {
    const auto& a=h.a->delivered[i]; const auto& b=h.b->delivered[i];
    CHECK(std::string(a.payload,a.payload+a.payloadLen)=="SEQ-"+std::to_string(i*2+1));
    CHECK(std::string(b.payload,b.payload+b.payloadLen)=="SEQ-"+std::to_string(i*2));
  }
  std::printf("SIMULATION 1000 messages: A->B=500 B->A=500, C confirmations=%llu, cache_high=%u, busy=0\n",
      static_cast<unsigned long long>(h.c->node.stats().confirmed),unsigned(h.c->node.stats().cacheHigh));
}
int main() {
  const std::pair<const char*,void(*)()> tests[]={
    {"V1 golden vectors and CRC",wireVectors},{"parser splits/chunks/embedded magic",parserSplitsAndChunks},
    {"parser corruption and idle recovery",parserCorruptionAndIdle},{"200000 seeded noise bytes",parserFuzz},
    {"A-C-B and B-C-A with flow log",bidirectional},{"lost ACK on both hops",lostAcks},
    {"C unavailable and restored",unavailableRelay},{"B unavailable: no false end-to-end delivery",downstreamFailure},
    {"phone disconnect/subscribe/MTU/memory/recovery/expiry",phoneRecovery},
    {"active and retained capacity/backpressure/reclamation",capacityAndBackpressure},
    {"invalid DATA and ID conflict",invalidFrames},{"strict ACK matching",ackMatching},
    {"BUSY and EXPIRED ACK",busyAndExpiredAcks},{"expiry and 64-bit clock",expiryAndClockWidth},
    {"UART failures/ACK overflow/coalescing/stale",uartFailuresAndAckQueue},{"priority and ACK-first scheduling",prioritiesAndAckFirst},
    {"expiry while ACK waits in queue",expiryWhileAckQueued},
    {"source validation and identity",sourceValidation},
    {"phone submit frame, plaintext and full-frame notify",phoneSubmitAndNotify},
    {"console CRLF/overflow/timeout/backspace",consoleCases},
    {"extended static routes",extendedRoutes},{"simultaneous collision/backoff",simultaneousCollisionRecovery},
    {"1000 alternating bidirectional messages",sustainedThousand}};
  unsigned passed=0;
  for(const auto& t:tests) try { t.second(); ++passed; std::printf("PASS %s\n",t.first); }
  catch(const std::exception& e) { std::fprintf(stderr,"FAIL %s: %s\n",t.first,e.what()); return 1; }
  std::printf("PASS %u/%u scenario groups; hardware/radio/BLE stack are simulated, not measured.\n",passed,unsigned(sizeof(tests)/sizeof(tests[0])));
}
