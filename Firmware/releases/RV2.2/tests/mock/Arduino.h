#pragma once
// The serial integration test drives the real Hardware.cpp loop and service
// alternately. These stubs do not emulate radio propagation or BLE timing.
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <string>
#include <vector>
constexpr int SERIAL_8N1 = 0, INPUT_PULLUP = 1, LOW = 0, pdTRUE = 1;
inline uint64_t ms = 0;
inline int64_t esp_timer_get_time() { return int64_t(ms * 1000); }
inline void delay(int amount) { ms += amount; }
inline void pinMode(int, int) {}
inline int digitalRead(int) { return 1; }
inline void rgbLedWrite(int, int, int, int) {}
inline unsigned esp_random() { return 0; }
inline int esp_efuse_mac_get_default(uint8_t*) { return 0; }
inline unsigned uxTaskGetStackHighWaterMark(void*) { return 4096; }
enum { ESP_RST_POWERON, ESP_RST_EXT, ESP_RST_SW, ESP_RST_PANIC, ESP_RST_INT_WDT,
       ESP_RST_TASK_WDT, ESP_RST_WDT, ESP_RST_DEEPSLEEP, ESP_RST_BROWNOUT, ESP_RST_USB };
inline int esp_reset_reason() { return ESP_RST_POWERON; }
inline struct MockEsp {
  unsigned getFreeHeap() const { return 180*1024; }
  unsigned getMinFreeHeap() const { return 160*1024; }
  unsigned getFlashChipSize() const { return 16*1024*1024; }
  unsigned getPsramSize() const { return 8*1024*1024; }
  void restart() { std::abort(); }
} ESP;
inline struct MockSerial {
  std::string input, output;
  void begin(int, int = 0, int = 0, int = 0) {}
  void setRxBufferSize(int) {}
  void setTxBufferSize(int) {}
  explicit operator bool() const { return true; }
  int available() const { return int(input.size()); }
  int availableForWrite() const { return 512; }
  int read() {
    if (input.empty()) return -1;
    unsigned char value = input[0];
    input.erase(0, 1);
    return value;
  }
  size_t write(const uint8_t* bytes, size_t n) {
    output.append(reinterpret_cast<const char*>(bytes), n);
    return n;
  }
  void println(const char* line = "") { output += line; output += '\n'; }
  template<typename... Args> void printf(const char* fmt, Args... args) {
    char line[256];
    std::snprintf(line, sizeof line, fmt, args...);
    output += line;
  }
} Serial, Serial1;
struct MockQueue {
  size_t capacity, width;
  std::deque<std::vector<unsigned char>> entries;
};
using QueueHandle_t = MockQueue*;
inline QueueHandle_t xQueueCreate(size_t capacity, size_t width) {
  static MockQueue logs{capacity, width, {}};
  return &logs;
}
inline int xQueueSend(QueueHandle_t q, const void* data, int) {
  if (q->entries.size() == q->capacity) return 0;
  auto bytes = static_cast<const unsigned char*>(data);
  q->entries.emplace_back(bytes, bytes + q->width);
  return pdTRUE;
}
inline int xQueueReceive(QueueHandle_t q, void* data, int) {
  if (q->entries.empty()) return 0;
  memcpy(data, q->entries.front().data(), q->width);
  q->entries.pop_front();
  return pdTRUE;
}
