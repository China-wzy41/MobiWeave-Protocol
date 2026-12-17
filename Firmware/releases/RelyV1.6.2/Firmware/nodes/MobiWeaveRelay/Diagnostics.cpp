#include "Diagnostics.h"
#include "NetworkConfig.h"
#include <Arduino.h>
#include <esp_timer.h>
#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>

namespace diag {
namespace {
constexpr size_t kLine=768, kDepth=32;
struct Line { uint16_t length=0; char text[kLine]; };
StaticQueue_t control;
uint8_t storage[kDepth*sizeof(Line)];
QueueHandle_t queue=nullptr;
std::atomic<uint32_t> lost{0}, sequence{0};
std::atomic<bool> rawOn{false}, payloadOn{true};
Line pending;
size_t offset=0;
uint32_t reported=0;
}
uint64_t nowMs() { return uint64_t(esp_timer_get_time())/1000; }
void begin() { queue=xQueueCreateStatic(kDepth,sizeof(Line),storage,&control); }
uint64_t dropped() { return lost.load(); }
unsigned queued() { return queue ? unsigned(uxQueueMessagesWaiting(queue)) : 0; }
void setRaw(bool b) { rawOn=b; }
bool rawEnabled() { return rawOn.load(); }
void setPayload(bool b) { payloadOn=b; }
bool payloadEnabled() { return payloadOn.load(); }
void event(const char* name,const char* format,...) {
  if(!queue) { ++lost; return; }
  Line line;
  int n=snprintf(line.text,kLine,"ms=%llu log=%lu node=%u event=%s ",
      (unsigned long long)nowMs(),(unsigned long)(++sequence),config::local.id,name);
  if(n<0 || size_t(n)>=kLine-2) { ++lost; return; }
  va_list args; va_start(args,format);
  int added=vsnprintf(line.text+n,kLine-size_t(n)-1,format,args);
  va_end(args);
  if(added<0) { ++lost; return; }
  if(size_t(added)>=kLine-size_t(n)-1) {
    const char* mark=" [LOG_TRUNCATED]";
    n=int(kLine-2); std::memcpy(line.text+n-std::strlen(mark),mark,std::strlen(mark));
    ++lost;
  } else n+=added;
  line.text[n++]='\n'; line.text[n]=0; line.length=uint16_t(n);
  if(xQueueSend(queue,&line,0)!=pdTRUE) ++lost;
}
void drain() {
  // Only loop() writes the console. Callbacks enqueue without blocking.
  // Bound writes by the driver's free TX space, so logging cannot stall RF.
  if(!queue) return;
  if(offset==pending.length) {
    offset=0; pending.length=0;
    if(xQueueReceive(queue,&pending,0)!=pdTRUE) return;
  }
  const int room=Serial.availableForWrite();
  if(room>0) {
    size_t n=pending.length-offset;
    if(n>size_t(room)) n=size_t(room);
    if(n>256) n=256;
    offset+=Serial.write(reinterpret_cast<const uint8_t*>(pending.text+offset),n);
  }
  const uint32_t total=lost.load();
  if(total!=reported && queued()<kDepth/2) {
    reported=total; event("LOG_OVERFLOW","dropped_or_truncated_total=%lu",(unsigned long)total);
  }
}
void payload(const mw::DataFrame& d) {
  if(!payloadOn) return;
  char escaped[4*mw::kPayloadMax+1]; size_t n=0;
  for(size_t i=0;i<d.payloadLen && i<mw::kPayloadMax;++i) {
    const uint8_t c=d.payload[i];
    if(d.payloadType!=1 || c<32 || c==127) {
      n+=size_t(snprintf(escaped+n,sizeof(escaped)-n,"\\x%02X",c));
    } else if(c=='"' || c=='\\') { escaped[n++]='\\'; escaped[n++]=char(c); }
    else escaped[n++]=char(c);
  }
  escaped[n]=0;
  event("PAYLOAD","id=%u/%lu/%lu type=%u bytes=%u text=\"%s\"",d.id.source,
      (unsigned long)d.id.boot,(unsigned long)d.id.seq,d.payloadType,unsigned(d.payloadLen),escaped);
}
void raw(const char* direction,const uint8_t* bytes,size_t len) {
  if(!rawOn) return;
  char hex[mw::kFrameMax*2+1];
  for(size_t start=0;start<len;start+=mw::kFrameMax) {
    size_t count=len-start; if(count>mw::kFrameMax) count=mw::kFrameMax;
    for(size_t i=0;i<count;++i) snprintf(hex+2*i,3,"%02X",bytes[start+i]);
    hex[2*count]=0;
    event("RAW","direction=%s bytes=%u hex=%s",direction,unsigned(count),hex);
  }
}
}  // namespace diag
