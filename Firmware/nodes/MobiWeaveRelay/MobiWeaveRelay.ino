// ESP32-S3: A=1/16MB, C=2/16MB, B=3/8MB. V1 wire format unchanged.
#include <Arduino.h>
#include <esp_system.h>
#include <esp_arduino_version.h>
#include <nvs.h>
#include <atomic>
#include <mutex>
#include <cstdlib>
#include <cstring>
#include "NetworkConfig.h"
#include "PhoneUart.h"
#include "RelayNode.h"
#include "Diagnostics.h"
#include "ConsoleInput.h"

using U64=unsigned long long;
static mw::StreamParser parser;
static mw::StreamParser::Stats parserReported;
static uint64_t parserReportAt=0;
static mw::ConsoleInput consoleInput;
static uint64_t lastByteMs=0, rxBytes=0, txBytes=0, nextStats=0, maxLoopUs=0;
static std::atomic<uint32_t> uartErrors{0};
static uint32_t lastUartErrors=0;
static bool radioStarted=false;
static uint8_t rawRx[32];
static size_t rawUsed=0;

class BoardPort : public mw::NodePort {
 public:
  bool radioIdle() const override {
    return radioStarted && !parser.hasPartial() && Serial1.available()==0 &&
        diag::nowMs()-lastByteMs>=mw::kRxQuietMs;
  }
  bool writeRadio(const uint8_t* bytes,size_t length) override {
    if(!radioStarted || Serial1.availableForWrite()<int(length)) {
      diag::event("UART_TX_NOT_READY","wanted=%u free=%d",unsigned(length),Serial1.availableForWrite());
      return false;
    }
    const size_t written=Serial1.write(bytes,length); txBytes+=written;
    diag::raw("TX",bytes,written);
    if(written!=length) diag::event("UART_TX_SHORT","wanted=%u written=%u",unsigned(length),unsigned(written));
    return written==length;
  }
  mw::PhoneResult notifyPhone(const mw::DataFrame& d) override {
    return config::local.bleName ? phone::notify(d) : mw::PhoneResult::Disconnected;
  }
  void trace(const char* event,const mw::DataFrame& d,unsigned attempt) override {
    diag::event(event,"id=%u/%lu/%lu dst=%u link=%u>%u next=%u hops=%u/%u age_ms=%lu ttl_ms=%lu priority=%u payload=%u type=%u bytes=%u attempt=%u",
        d.id.source,(unsigned long)d.id.boot,(unsigned long)d.id.seq,d.destination,d.sender,d.receiver,
        mw::RoutingTable(config::routes).nextHop(d.destination),d.hopCount,d.hopLimit,
        (unsigned long)d.ageMs,(unsigned long)d.lifetimeMs,d.priority,unsigned(d.payloadLen),d.payloadType,
        unsigned(d.payloadLen),attempt);
    if(!strcmp(event,"MESSAGE_CREATED") || !strcmp(event,"QUEUED_FOR_PHONE") || !strcmp(event,"QUEUED_FOR_FORWARD")) diag::payload(d);
  }
  void traceAck(const char* event,const mw::AckFrame& a) override {
    diag::event(event,"id=%u/%lu/%lu link=%u>%u status=%s status_code=%u",
        a.id.source,(unsigned long)a.id.boot,(unsigned long)a.id.seq,a.sender,a.receiver,mw::ackName(a.status),unsigned(a.status));
  }
};
static BoardPort port;
static std::mutex nodeMutex;
static mw::RelayNode node(config::local,mw::RoutingTable(config::routes),port);

static mw::SubmitResult submitPhone(uint16_t dst,uint8_t payloadType,const uint8_t* bytes,size_t len) {
  // Never wait on loop() inside NimBLE: loop may itself call NimBLE.
  std::unique_lock<std::mutex> lock(nodeMutex,std::try_to_lock);
  if(!lock.owns_lock()) { diag::event("SUBMIT_BUSY","reason=NODE_LOCK_BUSY"); return mw::SubmitResult::Busy; }
  return node.fromPhone(dst,payloadType,bytes,len,diag::nowMs());
}
static void receiveFrame(const mw::Frame& frame) {
  std::lock_guard<std::mutex> lock(nodeMutex);
  node.receive(frame,diag::nowMs());
}
static uint32_t reserveBootCounter() {
  nvs_handle_t handle;
  esp_err_t rc=nvs_open("mw-v1",NVS_READWRITE,&handle);
  if(rc!=ESP_OK) { diag::event("BOOT_COUNTER_FAILED","stage=open error=%s",esp_err_to_name(rc)); return 0; }
  char key[12]; snprintf(key,sizeof(key),"boot%u",config::local.id);
  uint32_t previous=0,verified=0;
  rc=nvs_get_u32(handle,key,&previous);
  if((rc!=ESP_OK && rc!=ESP_ERR_NVS_NOT_FOUND) || previous==UINT32_MAX) {
    diag::event("BOOT_COUNTER_FAILED","stage=read_or_limit error=%s previous=%lu",esp_err_to_name(rc),(unsigned long)previous);
  } else {
    if(rc==ESP_ERR_NVS_NOT_FOUND) diag::event("BOOT_COUNTER_NEW","key=%s",key);
    const uint32_t next=previous+1;
    rc=nvs_set_u32(handle,key,next);
    if(rc==ESP_OK) rc=nvs_commit(handle);
    if(rc==ESP_OK) rc=nvs_get_u32(handle,key,&verified);
    if(rc!=ESP_OK || verified!=next) {
      diag::event("BOOT_COUNTER_FAILED","stage=commit_or_verify error=%s",esp_err_to_name(rc)); verified=0;
    }
  }
  nvs_close(handle);
  if(verified) diag::event("BOOT_COUNTER_READY","boot=%lu",(unsigned long)verified);
  return verified;
}
static void showConfig() {
  diag::event("CONFIG","firmware=%s wire=V1 node=%u role=%s ble=%s default_peer=%u",
      diag::kVersion,config::local.id,config::local.bleName ? "ENDPOINT_RELAY" : "RELAY_ONLY",
      config::local.bleName ? config::local.bleName : "off",config::local.defaultPeer);
  diag::event("CONFIG_RADIO","baud=%lu rx=%d tx=%d mode=8N1 max_frame=%u max_payload=%u ack_timeout_ms=%lu frame_gap_ms=%lu idle_timeout_ms=%lu attempts=%u",
      (unsigned long)mw::kRadioBaud,mw::kRadioRxPin,mw::kRadioTxPin,unsigned(mw::kFrameMax),unsigned(mw::kPayloadMax),
      (unsigned long)mw::kAckTimeoutMs,(unsigned long)mw::kRadioTurnaroundMs,(unsigned long)mw::kStreamIdleMs,mw::kMaxAttempts);
  diag::event("CONFIG_MEMORY","active_limit=%u cache_limit=%u ack_queue=%u ttl_ms=%lu raw=%u payload=%u",
      unsigned(mw::kActiveSlots),unsigned(mw::kCacheSlots),unsigned(mw::kAckQueueSlots),(unsigned long)mw::kLifetimeMs,diag::rawEnabled(),diag::payloadEnabled());
  diag::event("CONFIG_CONTENTION","overhear_guard_ms=%lu retry_base_ms=%lu jitter_window_ms=attempt_times_1000",
      (unsigned long)mw::kOverhearGuardMs,(unsigned long)mw::kRetryBackoffMs);
}
static void showRoutes() {
  for(const auto& route:config::routes) diag::event("ROUTE","dst=%u next=%u distance=%u",route.destination,route.nextHop,route.distance);
}
static void showStats() {
  std::lock_guard<std::mutex> lock(nodeMutex);
  const auto& s=node.stats(); const auto& p=parser.stats();
  diag::event("STATUS","firmware=%s active=%u/%u cache=%u/%u ack_pending=%u heap=%lu min_heap=%lu log_queued=%u log_lost=%llu max_loop_us=%llu",
      diag::kVersion,unsigned(node.activeCount()),unsigned(mw::kActiveSlots),unsigned(node.count()),unsigned(mw::kCacheSlots),unsigned(node.ackPending()),
      (unsigned long)ESP.getFreeHeap(),(unsigned long)ESP.getMinFreeHeap(),diag::queued(),U64(diag::dropped()),U64(maxLoopUs));
  diag::event("STATS_RX","uart_bytes=%llu data=%llu ack=%llu accepted=%llu duplicate=%llu overheard=%llu rejected=%llu busy=%llu",
      U64(rxBytes),U64(s.rxData),U64(s.rxAck),U64(s.accepted),U64(s.duplicates),U64(s.overheard),U64(s.rejected),U64(s.busy));
  diag::event("STATS_TX","uart_bytes=%llu created=%llu data_tx=%llu ack_tx=%llu retry=%llu ack_timeout=%llu hop_confirmed=%llu retry_limit=%llu peer_busy=%llu io_error=%llu",
      U64(txBytes),U64(s.created),U64(s.txData),U64(s.ackTx),U64(s.retries),U64(s.timeouts),U64(s.confirmed),U64(s.retryLimit),U64(s.peerBusy),U64(s.ioErrors));
  diag::event("STATS_OTHER","expired=%llu phone_queued=%llu unmatched_ack=%llu ack_overflow=%llu cache_reclaimed=%llu cache_high=%u active_high=%u",
      U64(s.expired),U64(s.phoneQueued),U64(s.ackUnmatched),U64(s.ackOverflow),U64(s.cacheReclaimed),unsigned(s.cacheHigh),unsigned(s.activeHigh));
  diag::event("STATS_PARSER","frames=%llu discarded_bytes=%llu crc=%llu length=%llu version=%llu type=%llu truncated=%llu overflow=%llu pending=%u uart_errors=%lu last_rx_ago_ms=%llu",
      U64(p.frames),U64(p.discarded),U64(p.badCrc),U64(p.badLength),U64(p.badVersion),U64(p.badType),U64(p.truncated),U64(p.overflow),unsigned(parser.pendingBytes()),
      (unsigned long)uartErrors.load(),U64(rxBytes ? diag::nowMs()-lastByteMs : 0));
  if(config::local.bleName) phone::status();
}
static void showQueue(unsigned page) {
  std::lock_guard<std::mutex> lock(nodeMutex);
  constexpr size_t size=8;
  const size_t start=size_t(page)*size;
  if(page>=mw::kCacheSlots/size) { diag::event("COMMAND_ERROR","reason=PAGE_OUT_OF_RANGE"); return; }
  diag::event("QUEUE_PAGE","page=%u page_size=%u total=%u",page,unsigned(size),unsigned(node.count()));
  const uint64_t now=diag::nowMs();
  for(size_t i=start;i<start+size && i<node.count();++i) {
    const auto& e=*node.entry(i); const auto& d=e.data;
    diag::event("QUEUE_ITEM","index=%u id=%u/%lu/%lu dst=%u next=%u state=%s attempts=%u age_now_ms=%llu ttl_ms=%lu ready_in_ms=%llu",
        unsigned(i),d.id.source,(unsigned long)d.id.boot,(unsigned long)d.id.seq,d.destination,mw::RoutingTable(config::routes).nextHop(d.destination),
        mw::RelayNode::stateName(e.state),e.attempts,U64(d.ageMs+now-e.storedAt),(unsigned long)d.lifetimeMs,U64(e.readyAt>now ? e.readyAt-now : 0));
  }
}
static void help() {
  diag::event("HELP","commands: ? | status | stats | config | routes | queue [0..31] | raw on/off | payload on/off | stats reset | send <dst> <text> | help");
  diag::event("HELP","115200 baud; commands require newline except ?; send only on A/B; ACK=one-hop admission; BLE_NOTIFY_QUEUED=stack enqueue, not app receipt");
}
static void command(const char* text) {
  if(!strcmp(text,"status")) { showConfig(); showStats(); }
  else if(!strcmp(text,"stats")) showStats();
  else if(!strcmp(text,"config")) showConfig();
  else if(!strcmp(text,"routes")) showRoutes();
  else if(!strcmp(text,"help")) help();
  else if(!strcmp(text,"queue")) showQueue(0);
  else if(!strncmp(text,"queue ",6)) {
    char* end; const unsigned long page=strtoul(text+6,&end,10);
    if(end==text+6 || *end || page>=32) diag::event("COMMAND_ERROR","reason=BAD_PAGE");
    else showQueue(unsigned(page));
  } else if(!strcmp(text,"raw on") || !strcmp(text,"raw off")) {
    diag::setRaw(!strcmp(text,"raw on")); rawUsed=0; diag::event("RAW_MODE","enabled=%u",diag::rawEnabled());
  } else if(!strcmp(text,"payload on") || !strcmp(text,"payload off")) {
    diag::setPayload(!strcmp(text,"payload on")); diag::event("PAYLOAD_MODE","enabled=%u",diag::payloadEnabled());
  } else if(!strcmp(text,"stats reset")) {
    std::lock_guard<std::mutex> lock(nodeMutex);
    node.resetStats(); parser.resetStats(); parserReported=mw::StreamParser::Stats{};
    rxBytes=0; txBytes=0; maxLoopUs=0;
    diag::event("STATS_RESET","cache_and_pending_messages_preserved=1 uart_errors_and_log_loss_are_boot_totals=1");
  } else if(!strncmp(text,"send ",5)) {
    char* end; const unsigned long dest=strtoul(text+5,&end,10);
    if(end==text+5 || *end!=' ' || !mw::validAddress(uint16_t(dest)) || dest>UINT16_MAX) {
      diag::event("COMMAND_ERROR","reason=USE_send_dst_text");
    } else {
      const char* body=end+1;
      const auto result=submitPhone(uint16_t(dest),1,reinterpret_cast<const uint8_t*>(body),strlen(body));
      diag::event("SERIAL_SUBMIT","dst=%lu result=%s",dest,mw::submitResultName(result));
    }
  } else if(!strcmp(text,"__overflow")) diag::event("COMMAND_ERROR","reason=LINE_TOO_LONG_discarded");
  else if(!strcmp(text,"__timeout")) diag::event("COMMAND_ERROR","reason=INCOMPLETE_LINE_TIMEOUT");
  else diag::event("COMMAND_ERROR","reason=UNKNOWN_COMMAND use=help");
}
static void reportParser() {
  const auto& p=parser.stats();
  const auto& before=parserReported;
  if(diag::nowMs()<parserReportAt) return;
  if(p.discarded!=before.discarded || p.badCrc!=before.badCrc || p.truncated!=before.truncated) {
    diag::event("PARSER_RECOVERY","discarded=%llu bad_crc=%llu bad_length=%llu bad_version=%llu bad_type=%llu truncated=%llu overflow=%llu raw_hint=raw_on",
        U64(p.discarded-before.discarded),U64(p.badCrc-before.badCrc),U64(p.badLength-before.badLength),U64(p.badVersion-before.badVersion),
        U64(p.badType-before.badType),U64(p.truncated-before.truncated),U64(p.overflow-before.overflow));
    parserReported=p; parserReportAt=diag::nowMs()+250;
  }
}
void setup() {
#if !ARDUINO_USB_CDC_ON_BOOT
  Serial.setTxBufferSize(4096); Serial.setRxBufferSize(512);
#endif
  Serial.begin(mw::kConsoleBaud); diag::begin();
  const char* reset="OTHER";
  switch(esp_reset_reason()) {
    case ESP_RST_POWERON: reset="POWER_ON"; break;
    case ESP_RST_SW: reset="SOFTWARE"; break;
    case ESP_RST_PANIC: reset="PANIC"; break;
    case ESP_RST_INT_WDT: reset="INTERRUPT_WATCHDOG"; break;
    case ESP_RST_TASK_WDT: reset="TASK_WATCHDOG"; break;
    case ESP_RST_WDT: reset="WATCHDOG"; break;
    case ESP_RST_BROWNOUT: reset="BROWNOUT"; break;
    case ESP_RST_DEEPSLEEP: reset="DEEP_SLEEP"; break;
    default: break;
  }
  diag::event("RESET_REASON","name=%s code=%d",reset,int(esp_reset_reason()));
  diag::event("BOOT","firmware=%s build=%s_%s reset_reason=%d chip=%s revision=%u flash_bytes=%lu sdk=%s arduino=%s",
      diag::kVersion,__DATE__,__TIME__,int(esp_reset_reason()),ESP.getChipModel(),ESP.getChipRevision(),(unsigned long)ESP.getFlashChipSize(),
      ESP.getSdkVersion(),ESP_ARDUINO_VERSION_STR);
  Serial1.setRxBufferSize(4096); Serial1.setTxBufferSize(512);
  Serial1.onReceiveError([](hardwareSerial_error_t error) {
    ++uartErrors; diag::event("UART_RX_ERROR","code=%d",int(error));
  });
  Serial1.begin(mw::kRadioBaud,SERIAL_8N1,mw::kRadioRxPin,mw::kRadioTxPin);
  radioStarted=bool(Serial1);
  diag::event(radioStarted ? "RADIO_UART_READY" : "RADIO_UART_INIT_FAILED","baud=%lu",(unsigned long)mw::kRadioBaud);
  showConfig(); showRoutes(); help();
  if(config::local.bleName) { node.beginBoot(reserveBootCounter()); phone::begin(submitPhone); }
  else diag::event("BLE_DISABLED","reason=PURE_RELAY");
  nextStats=diag::nowMs()+mw::kStatsPeriodMs;
}
void loop() {
  const uint64_t started=uint64_t(esp_timer_get_time());
  mw::Frame frame;
  const uint32_t errors=uartErrors.load();
  if(errors!=lastUartErrors) {
    diag::event("UART_STREAM_RESYNC","error_total=%lu partial_discarded=%u",(unsigned long)errors,unsigned(parser.pendingBytes()));
    parser.reset(); lastUartErrors=errors;
  }
  // First consume queued UART bytes. A delayed loop must not expire a partial
  // frame while its remaining bytes are already in the driver's RX buffer.
  for(size_t i=0;i<4*mw::kFrameMax;++i) {
    const int b=Serial1.read(); if(b<0) break;
    lastByteMs=diag::nowMs(); ++rxBytes;
    if(diag::rawEnabled()) {
      rawRx[rawUsed++]=uint8_t(b);
      if(rawUsed==sizeof(rawRx)) { diag::raw("RX",rawRx,rawUsed); rawUsed=0; }
    }
    if(parser.push(uint8_t(b),frame)) {
      do { receiveFrame(frame); } while(parser.next(frame));
    }
  }
  const uint64_t now=diag::nowMs();
  if(rawUsed && now-lastByteMs>=mw::kRxQuietMs) { diag::raw("RX",rawRx,rawUsed); rawUsed=0; }
  if(parser.hasPartial() && Serial1.available()==0 && now-lastByteMs>=mw::kStreamIdleMs) {
    diag::event("STREAM_TIMEOUT","pending=%u",unsigned(parser.pendingBytes()));
    while(parser.next(frame,true)) receiveFrame(frame);
  }
  reportParser();
  { std::lock_guard<std::mutex> lock(nodeMutex); node.poll(diag::nowMs()); }
  for(unsigned i=0;i<64;++i) {
    const int b=Serial.read(); if(b<0) break;
    consoleInput.feed(char(b),diag::nowMs(),command);
  }
  consoleInput.poll(diag::nowMs(),command);
  if(now>=nextStats) { showStats(); nextStats=now+mw::kStatsPeriodMs; }
  diag::drain();
  const uint64_t duration=uint64_t(esp_timer_get_time())-started;
  if(duration>maxLoopUs) maxLoopUs=duration;
  delay(1);
}
