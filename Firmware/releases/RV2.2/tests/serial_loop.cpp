#include "Hardware.h"
#include "Runtime.h"
#include "Storage.h"
#include <Arduino.h>
#include <nvs.h>
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <cassert>

namespace {
bool failReadback, ble;
unsigned reads, writes, commits;
mw::Storage image;
}
esp_err_t nvs_open(const char*, int, nvs_handle_t* h) { *h = 42; return ESP_OK; }
esp_err_t nvs_get_blob(nvs_handle_t, const char*, void* out, size_t* n) {
  if (!reads++) return ESP_ERR_NVS_NOT_FOUND;
  if (failReadback) return ESP_FAIL;
  assert(*n == sizeof image);
  memcpy(out, &image, sizeof image);
  return ESP_OK;
}
esp_err_t nvs_set_blob(nvs_handle_t, const char*, const void* in, size_t n) {
  assert(n == sizeof image);
  memcpy(&image, in, sizeof image);
  ++writes;
  return ESP_OK;
}
esp_err_t nvs_commit(nvs_handle_t) { ++commits; return ESP_OK; }
namespace hardware {
bool startBle(const char*) { return ble = true; }
bool bleReady() { return ble; }
void eraseBonds() { std::abort(); }
bool EspPort::notify(uint16_t, const uint8_t*, size_t) { std::abort(); }
void EspPort::compare(uint16_t, bool) { std::abort(); }
}
static bool has(const char* s) { return Serial.output.find(s) != std::string::npos; }
static void send(const char* text, bool pump = true) {
  Serial.output.clear();
  Serial.input = text;
  for (int i = 0; i < 450; ++i) {
    hardware::console();
    if (ble && pump && i % 2 == 0) hardware::service();
  }
  assert(Serial.input.empty() && Serial1.output.empty() && writes == 1 && commits == 1);
}
int main(int argc, char**) {
  failReadback = argc > 1;
  hardware::begin();
  assert(writes == 1 && commits == 1 && reads == 2 && has("RV2.2"));
  if (failReadback) {
    assert(!ble && has("STOP CHECK_NVS_OR_BOOT_LIMIT") && has("READBACK") && has("ESP_FAIL"));
    send("status\r\ndiag\nhelp\r");
    assert(has("启动中止") && has("0xFFFFFFFF") && has("串口命令"));
    send("diag");
    assert(has("回读记录失败") && has("ESP_FAIL") && reads == 2);
    std::puts(Serial.output.c_str());
    std::puts("PASS startup-failure console");
  } else {
    assert(ble);
    send("status\r\nNEIGHBORS\nroutes\nqueue\nstats\ndiag\r\n?");
    assert(has("节点状态") && has("直连邻居") && has("路由表") && has("待发数据"));
    assert(has("本次启动统计") && has("只读诊断") && has("NODE_BOOT") && reads == 3);
    send("diag");
    assert(has("启动计数校验通过") && reads == 4);
    send("diag\n", false);
    assert(has("协议任务未响应") && reads == 4);
    send("status\n");
    assert(has("节点状态") && !has("协议任务未响应"));
    send("studio\nlinks\npaths 4\nchanges\n");
    assert(has("{\"mw\":1") && has("单播链路") && has("候选路径") && has("重试换路"));
    std::puts(Serial.output.c_str());
    std::puts("PASS running console");
  }
}
