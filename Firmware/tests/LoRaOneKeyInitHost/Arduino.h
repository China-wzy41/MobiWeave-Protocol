#pragma once
// 电脑端模拟时钟与两个串口，逐一核对由真实草图发出的字节。
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <deque>
#include <string>
#include <utility>

constexpr int SERIAL_8N1 = 1;
static uint32_t nowMs;
inline uint32_t millis() { return nowMs; }
inline void delay(uint32_t ms) { nowMs += ms; }

struct HardwareSerial {
  explicit HardwareSerial(int) {}
  std::string rx, tx;
  std::deque<std::pair<std::string, std::string>> script;
  uint32_t ready = 0;
  void setRxBufferSize(size_t) {}
  void begin(int baud, int mode = 0, int rxPin = -1, int txPin = -1) {
    assert(baud == 115200 || (baud == 9600 && mode == SERIAL_8N1 && rxPin == 18 && txPin == 17));
  }
  int available() const { return static_cast<int>(rx.size()); }
  int read() {
    if (rx.empty()) return -1;
    unsigned char c = rx.front();
    rx.erase(0, 1);
    return c;
  }
  void print(const char *s) { tx += s; }
  void println(const char *s) { tx += s; tx += '\n'; }
  template<typename... Args> void printf(const char *fmt, Args... args) {
    char buf[256];
    std::snprintf(buf, sizeof(buf), fmt, args...);
    tx += buf;
  }
  void flush() {
    assert(!script.empty() && nowMs >= ready);
    auto step = script.front();
    script.pop_front();
    assert(tx == step.first + "\r\n");
    tx.clear();
    rx = step.second;
    if (rx.find("Exit AT") != std::string::npos) ready = nowMs + 1500;
  }
};
static HardwareSerial Serial(0);
