#include "Hardware.h"
#include "BoardPins.h"
#include "Runtime.h"
#include "NvsDiag.h"
#include <Arduino.h>
#include <atomic>
#include <esp_arduino_version.h>
#include <esp_mac.h>
#include <esp_partition.h>
#include <esp_random.h>
#include <esp_system.h>
#include <esp_timer.h>
#include <nvs.h>

#if !CONFIG_IDF_TARGET_ESP32S3
#error Select ESP32S3 Dev Module
#endif

namespace hardware {
EspPort port;
mw::Board board(port);
mw::Time nowMs() { return uint64_t(esp_timer_get_time()) / 1000u; }
namespace {
struct Log {
  mw::Time time;
  mw::Key key;
  const char* name;
  uint32_t a, b;
  uint16_t node;
};
QueueHandle_t logs = nullptr;
std::atomic<uint32_t> lost{0};
std::atomic<bool> query{false};
enum Led { Fault, Unconfigured, Config, Active, Pair, Grant };
std::atomic<Led> led{Fault};
mw::Time lastRx = 0, resetAt = 0;
nvs_handle_t space;
uint32_t boot = 0;
char name[28]{};
// The setup/loop task owns the report. Buffer the steps in RAM so there is
// no synchronous serial output between set, commit and verification.
char bootText[1792]{};
rvdiag::Trace trace{bootText, sizeof bootText};
const char* stopReason = nullptr;

void printReport() {
  Serial.println("=== RV2.0-DIAG v1 | boot report | mw-v2/state ===");
  Serial.print(bootText);
  if (trace.truncated)
    Serial.println("DIAG WARN report truncated");
  if (trace.failure)
    Serial.printf("DIAG RESULT=FAIL step=%s\n", trace.failure);
  else
    Serial.printf("DIAG RESULT=PASS source=%s boot=%lu\n",
                  trace.missing ? "MISSING" : "STORED", (unsigned long)boot);
  if (stopReason)
    Serial.println(stopReason);
}

void finishReport(const char* stop = nullptr) {
  stopReason = stop;
  // Supplementary queries only. Their results do not gate startup.
  const auto* p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_NVS,
                                           "nvs");
  if (p)
    trace.line("DIAG partition=nvs address=0x%lX size=0x%lX\n",
               (unsigned long)p->address, (unsigned long)p->size);
  else
    trace.line("DIAG WARN partition=nvs not_found\n");
  nvs_stats_t stats{};
  const esp_err_t rc = nvs_get_stats("nvs", &stats);
  if (rc == ESP_OK)
    trace.line("DIAG slots used=%u free=%u available=%u total=%u\n", unsigned(stats.used_entries),
               unsigned(stats.free_entries), unsigned(stats.available_entries), unsigned(stats.total_entries));
  else
    trace.line("DIAG WARN stats_rc=0x%04X %s\n", unsigned(rc), esp_err_to_name(rc));
  printReport();
}
void button(mw::Time now) {
  // Trigger once on release. Ignore BOOT being held over a reset.
  static bool raw = false, stable = false, armed = false;
  static mw::Time since = 0, down = 0;
  bool pressed = digitalRead(pins::Button) == LOW;
  if (raw != pressed) {
    raw = pressed;
    since = now;
  }
  if (now - since < 35)
    return;
  if (!armed) {
    if (!pressed)
      armed = true;
    return;
  }
  if (stable == pressed)
    return;
  stable = pressed;
  if (pressed) {
    down = now;
    return;
  }
  auto held = now - down;
  if (held >= 12000 && board.configuring()) {
    if (board.forgetRegistrations())
      eraseBonds();
    else
      port.event("NVS_ERROR");
  } else if (held >= 3000)
    board.longPress(now);
  else if (held >= 50 && held < 1500)
    board.shortPress(now);
}
void showLed() {
  if (pins::Rgb < 0)
    return;
  static int prior = -1;
  const Led value = led.load();
  const int mode = (value == Pair || value == Grant) && (nowMs() / 200) % 2 ? 6 : int(value);
  if (mode == prior)
    return;
  prior = mode;
  static constexpr uint8_t colors[][3] = {{18, 0, 0},  {5, 0, 5},   {0, 0, 12}, {0, 5, 0},
                                          {16, 10, 0}, {0, 10, 10}, {0, 0, 0}};
  rgbLedWrite(pins::Rgb, colors[mode][0], colors[mode][1], colors[mode][2]);
}
} // namespace

bool EspPort::save(const mw::Settings& next) {
  // Runtime writes are made on the BLE task. Keep logging on the original
  // event queue, and never mutate the startup report from a callback.
  rvdiag::Trace runtime{nullptr, 0};
  if (rvdiag::save(runtime, space, boot, next))
    return true;
  event(runtime.failure, {}, uint32_t(runtime.error), boot);
  return false;
}
uint32_t EspPort::randomWord() { return esp_random(); }
bool EspPort::radio(const mw::Frame& f) {
  if (!f.size || board.partial() || Serial1.available() || nowMs() - lastRx < 25 ||
      Serial1.availableForWrite() < int(f.size))
    return false;
  size_t sent = Serial1.write(f.bytes, f.size);
  if (sent != f.size) {
    event("UART_SHORT", {}, sent, f.size);
    return false;
  }
  return true;
}
void EspPort::flushRx() {
  for (int remaining = Serial1.available(); remaining > 0; --remaining)
    Serial1.read();
  lastRx = nowMs();
}
void EspPort::event(const char* eventName, const mw::Key& key, uint32_t a, uint32_t b) {
  Log record{nowMs(), key, eventName, a, b, board.net.node()};
  if (!logs || xQueueSend(logs, &record, 0) != pdTRUE)
    ++lost;
}
void begin() {
  Serial.begin(pins::ConsoleBaud);
  trace.line("DIAG Arduino=%s IDF=%s reset=%d flash_MB=%lu psram_MB=%lu\n",
             ESP_ARDUINO_VERSION_STR, ESP.getSdkVersion(), int(esp_reset_reason()),
             (unsigned long)(ESP.getFlashChipSize() >> 20), (unsigned long)(ESP.getPsramSize() >> 20));
  pinMode(pins::Button, INPUT_PULLUP);
  logs = xQueueCreate(48, sizeof(Log));
  Serial1.setRxBufferSize(2048);
  Serial1.setTxBufferSize(512);
  Serial1.begin(pins::RadioBaud, SERIAL_8N1, pins::RadioRx, pins::RadioTx);
  if (!Serial1 || !logs) {
    trace.fail(!Serial1 ? "RADIO_UART" : "LOG_QUEUE");
    finishReport("STOP UART_OR_LOG_INIT_FAILED");
    return;
  }
  uint8_t mac[6]{};
  if (!trace.result("FACTORY_MAC", esp_efuse_mac_get_default(mac))) {
    finishReport("STOP NO_FACTORY_MAC");
    return;
  }
  uint64_t device = 0x4d57; // 'MW' + factory base MAC in printed byte order
  for (auto b : mac)
    device = (device << 8) | b;
  snprintf(name, sizeof name, "MobiWeave-%06lX", (unsigned long)(device & 0xffffff));
  Serial.printf("MobiWeave V2 dev=%016llX name=%s\n", (unsigned long long)device, name);
  Serial.println("RV2.0-DIAG v1 | starting | send D to replay boot report");
  mw::Settings settings;
  if (!rvdiag::reserve(trace, space, boot, settings)) {
    finishReport("STOP CHECK_NVS_OR_BOOT_LIMIT");
    return;
  }
  if (!board.begin(boot, device, settings, nowMs())) {
    trace.fail("BOARD_BEGIN");
    finishReport("STOP CHECK_NVS_OR_BOOT_LIMIT");
    return;
  }
  trace.line("DIAG OK step=BOARD_BEGIN\n");
  if (!startBle(name)) {
    trace.fail("BLE_INIT");
    finishReport("STOP BLE_INIT_FAILED");
    return;
  }
  trace.line("DIAG OK step=BLE_INIT\n");
  finishReport();
}
// Executed on the same host event queue as all GAP/GATT callbacks. Serial
// logging and RGB output are on loop(), and never mutate protocol state.
void restartSoon() { resetAt = nowMs() + 500; }
void service() {
  if (resetAt) {
    if (nowMs() >= resetAt && digitalRead(pins::Button) != LOW)
      ESP.restart();
    return;
  }
  const auto now = nowMs();
  button(now);
  for (int n = 0; n < 256 && Serial1.available(); ++n) {
    int v = Serial1.read();
    if (v < 0)
      break;
    lastRx = now;
    board.byte(uint8_t(v), now);
  }
  board.tick(now);
  if (query.exchange(false)) {
    board.report(now);
    port.event("HEAP_STACK_FREE", {}, ESP.getFreeHeap(), uxTaskGetStackHighWaterMark(nullptr));
  }
  led = board.prompt() == mw::Action::Pair   ? Pair
        : board.prompt() != mw::Action::None ? Grant
        : board.configuring()                ? Config
        : board.net.active()                 ? Active
                                             : Unconfigured;
  if (board.net.needsRestart()) {
    static mw::Time limitAt = 0;
    if (!limitAt) {
      port.event("SEQUENCE_LIMIT");
      limitAt = now + 5000;
    }
    if (now >= limitAt)
      restartSoon();
  }
}
void console() {
  showLed();
  if (Serial.available()) {
    const int ch = Serial.read();
    if (ch == 'D' || ch == 'd' || (ch == '?' && stopReason))
      printReport();
    else if (ch == '?')
      query = true;
  }
  if (logs) {
    Log r;
    for (int i = 0; i < 6 && xQueueReceive(logs, &r, 0) == pdTRUE; ++i) {
      if (!strcmp(r.name, "COMPARE_6_DIGITS")) {
        Serial.printf("PAIR conn=%u compare=%06lu then press BOOT\n", unsigned(r.a),
                      (unsigned long)r.b);
        continue;
      }
      Serial.printf("%llu n=%u %s a=%lu b=%lu", (unsigned long long)r.time, unsigned(r.node),
                    r.name, (unsigned long)r.a, (unsigned long)r.b);
      if (r.key.valid())
        Serial.printf(" key=%016llX/%u/%lu/%lu", (unsigned long long)r.key.group,
                      unsigned(r.key.source), (unsigned long)r.key.boot, (unsigned long)r.key.seq);
      Serial.println();
    }
    if (auto n = lost.exchange(0))
      Serial.printf("LOG_LOST %lu\n", (unsigned long)n);
  }
  delay(5);
}
} // namespace hardware
