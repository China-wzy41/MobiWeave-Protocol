#include "Hardware.h"
#include "BoardPins.h"
#include "Runtime.h"
#include "Monitor.h"
#include "NvsDiag.h"
#include <Arduino.h>
#include <atomic>
#include <esp_mac.h>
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
// One request in flight. Only loop() formats the Chinese report. The protocol
// task captures it between ticks and never waits for USB serial I/O.
enum class Phase { Idle, Requested, Capturing, Ready };
std::atomic<Phase> phase{Phase::Idle};
mw::CommandLine input;
mw::Query request;
mw::Snapshot snapshot;
mw::Health health;
bool running = false;
mw::Time requestedAt = 0;
enum Led { Fault, Unconfigured, Config, Active, Pair, Grant };
std::atomic<Led> led{Fault};
mw::Time lastRx = 0, resetAt = 0;
nvs_handle_t space;
uint32_t boot = 0;
char name[28]{};
const char* resetReason() {
  switch (esp_reset_reason()) {
    case ESP_RST_POWERON: return "上电";
    case ESP_RST_EXT: return "外部复位";
    case ESP_RST_SW: return "软件重启";
    case ESP_RST_PANIC: return "程序异常";
    case ESP_RST_INT_WDT:
    case ESP_RST_TASK_WDT:
    case ESP_RST_WDT: return "看门狗";
    case ESP_RST_DEEPSLEEP: return "深睡唤醒";
    case ESP_RST_BROWNOUT: return "欠压";
    case ESP_RST_USB: return "USB 复位";
    default: return "其他";
  }
}
bool noteStorage(const rvdiag::Trace& t) {
  health.nvsChecked = true;
  health.nvs = {};
  if (!t.failure) return true;
  health.nvs = {t.failure, t.error ? esp_err_to_name(t.error) : nullptr, t.error};
  health.lastNvsFailure = health.nvs;
  ++health.totals.nvsFailures;
  return false;
}
void printLine(const char* line) { Serial.println(line); }
void capture(mw::Time now, bool live) {
  health.heap = ESP.getFreeHeap();
  health.minHeap = ESP.getMinFreeHeap();
  if (live) {
    health.stackFree = uxTaskGetStackHighWaterMark(nullptr);
    health.ble = bleReady();
    if (request.command == mw::Command::Diag) {
      rvdiag::Trace t{nullptr, 0};
      rvdiag::check(t, space, board);
      noteStorage(t);
    }
  }
  snapshot.capture(board, request, now, health);
}
void stopped(const char* reason, const char* code) {
  health.stopped = reason;
  Serial.printf("STOP %s\n", code);
  // On startup failure there is no NimBLE task. The console remains usable.
  request = {mw::Command::Diag};
  capture(nowMs(), false);
  mw::render(snapshot, printLine);
  Serial.println("输入 diag 可重看诊断，help 查看命令。");
}
void submit(mw::Query q) {
  if (q.command == mw::Command::None) return;
  if (q.command == mw::Command::Help || q.command == mw::Command::Unknown ||
      q.command == mw::Command::TooLong || q.command == mw::Command::BadPage) {
    snapshot.query = q;
    mw::render(snapshot, printLine);
    return;
  }
  request = q;
  requestedAt = nowMs();
  if (!running) {
    if (request.command == mw::Command::Legacy) request = {mw::Command::Diag};
    capture(requestedAt, false);
    mw::render(snapshot, printLine);
    return;
  }
  phase.store(Phase::Requested);
}
void commands() {
  auto state = phase.load();
  if (state == Phase::Ready) {
    mw::render(snapshot, printLine);
    phase.store(Phase::Idle);
  } else if (state == Phase::Requested && nowMs() - requestedAt > 2000 &&
             phase.compare_exchange_strong(state, Phase::Idle)) {
    Serial.println("协议任务未响应，请检查 TIMER_FAILED 或启动日志。");
  }
  if (phase.load() != Phase::Idle) return;
  for (int i = 0; i < 64 && Serial.available(); ++i) {
    int ch = Serial.read();
    if (ch < 0) break;
    auto q = input.feed(char(ch), nowMs());
    if (q.command != mw::Command::None) {
      submit(q);
      return;
    }
  }
  if (!Serial.available()) submit(input.idle(nowMs()));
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
  rvdiag::Trace t{nullptr, 0};
  rvdiag::save(t, space, boot, next);
  return noteStorage(t);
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
  health.totals.event(eventName, key, a, b, record.node);
  if (!logs || xQueueSend(logs, &record, 0) != pdTRUE) {
    ++health.totals.logLost;
    ++lost;
  }
}
void begin() {
  Serial.begin(pins::ConsoleBaud);
  health.reset = resetReason();
  health.flashMB = ESP.getFlashChipSize() / (1024 * 1024);
  health.psramMB = ESP.getPsramSize() / (1024 * 1024);
  Serial.println("\nMobiWeave RV2.2  |  N16R8  |  输入 help 查看命令");
  pinMode(pins::Button, INPUT_PULLUP);
  logs = xQueueCreate(48, sizeof(Log));
  Serial1.setRxBufferSize(2048);
  Serial1.setTxBufferSize(512);
  Serial1.begin(pins::RadioBaud, SERIAL_8N1, pins::RadioRx, pins::RadioTx);
  health.uart = bool(Serial1);
  if (!health.uart || !logs)
    return stopped(!health.uart ? "LoRa 串口初始化失败" : "日志队列创建失败",
                   "UART_OR_LOG_INIT_FAILED");
  uint8_t mac[6]{};
  if (esp_efuse_mac_get_default(mac) != ESP_OK)
    return stopped("设备号读取失败", "NO_FACTORY_MAC");
  uint64_t device = 0x4d57; // 'MW' + factory base MAC in printed byte order
  for (auto b : mac)
    device = (device << 8) | b;
  snprintf(name, sizeof name, "MobiWeave-%06lX", (unsigned long)(device & 0xffffff));
  Serial.printf("MobiWeave V2 dev=%016llX name=%s\n", (unsigned long long)device, name);
  mw::Settings settings;
  rvdiag::Trace trace{nullptr, 0};
  rvdiag::reserve(trace, space, boot, settings);
  if (!noteStorage(trace))
    return stopped("存储异常", "CHECK_NVS_OR_BOOT_LIMIT");
  if (!board.begin(boot, device, settings, nowMs()))
    return stopped("节点配置无效", "BOARD_INIT_FAILED");
  if (!startBle(name))
    return stopped("蓝牙初始化失败", "BLE_INIT_FAILED");
  running = true;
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
    ++health.totals.rxBytes;
    health.totals.lastByte = now;
    board.byte(uint8_t(v), now);
  }
  board.tick(now);
  auto expected = Phase::Requested;
  if (phase.compare_exchange_strong(expected, Phase::Capturing)) {
    if (request.command == mw::Command::Legacy) {
      board.report(now);
      port.event("HEAP_STACK_FREE", {}, ESP.getFreeHeap(), uxTaskGetStackHighWaterMark(nullptr));
      phase.store(Phase::Idle);
    } else {
      capture(now, true);
      phase.store(Phase::Ready);
    }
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
  commands();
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
