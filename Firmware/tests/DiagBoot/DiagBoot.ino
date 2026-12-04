// 板子「一直在闪 / 起不来」诊断草图——不碰 LED，只往串口说话。
//
// 用途：区分「板子在反复重启」和「板子没事、只是灯在闪」。
// 用法：
//   1. 选 ESP32S3 Dev Module，Flash / PSRAM 按手里模组设置（N16R8 → 16MB + OPI PSRAM）
//   2. 上传，串口监视器 115200
//   3. 看 BOOT # 编号：
//        编号一直往上加 → 板子在重启，看 reset_reason 判断原因
//        编号停在 1     → 没重启，「闪」跟固件无关（供电 / LED 电路）
//
// reset_reason 对照（esp_reset_reason_t）：
//   1  POWERON   正常上电        2  EXT        外部复位脚
//   3  SW        软件复位        4  PANIC      程序崩了（Guru Meditation / abort）
//   5  INT_WDT   中断看门狗      6  TASK_WDT   任务看门狗超时（循环卡住不让 CPU）
//   7  WDT       其它看门狗      8  DEEPSLEEP
//   9  BROWNOUT  供电掉压 —— 最常见于 LoRa 发射瞬间、电池虚、线太细

#include <Arduino.h>
#include <esp_system.h>

// 放在 RTC 内存里：普通重启不清零，用来数「这是第几次开机」
RTC_NOINIT_ATTR uint32_t g_bootCount;
RTC_NOINIT_ATTR uint32_t g_magic;

constexpr uint32_t kMagic = 0x4D574541;  // "MWEA"

const char* reasonName(esp_reset_reason_t r) {
  switch (r) {
    case ESP_RST_POWERON: return "POWERON";
    case ESP_RST_EXT: return "EXT";
    case ESP_RST_SW: return "SW";
    case ESP_RST_PANIC: return "PANIC";
    case ESP_RST_INT_WDT: return "INT_WDT";
    case ESP_RST_TASK_WDT: return "TASK_WDT";
    case ESP_RST_WDT: return "WDT";
    case ESP_RST_DEEPSLEEP: return "DEEPSLEEP";
    case ESP_RST_BROWNOUT: return "BROWNOUT";
    case ESP_RST_SDIO: return "SDIO";
    default: return "UNKNOWN";
  }
}

void setup() {
  Serial.begin(115200);
  delay(500);  // 等 USB CDC 枚举完，否则第一行会丢

  if (g_magic != kMagic) {
    g_magic = kMagic;
    g_bootCount = 0;
  }
  g_bootCount++;

  const esp_reset_reason_t reason = esp_reset_reason();

  Serial.println();
  Serial.println("================ DiagBoot ================");
  Serial.printf("BOOT #%lu\n", (unsigned long)g_bootCount);
  Serial.printf("reset_reason = %d (%s)\n", (int)reason, reasonName(reason));
  Serial.printf("chip = %s rev %d, cores %d\n", ESP.getChipModel(), ESP.getChipRevision(),
                ESP.getChipCores());
  Serial.printf("flash = %u bytes, psram = %u bytes\n", (unsigned)ESP.getFlashChipSize(),
                (unsigned)ESP.getPsramSize());
  Serial.printf("free heap = %u bytes, min free = %u bytes\n", (unsigned)ESP.getFreeHeap(),
                (unsigned)ESP.getMinFreeHeap());
  Serial.println("看完这一屏，下面每 2 秒一次心跳；编号再涨就是又重启了");
  Serial.println("==========================================");
}

void loop() {
  static uint32_t ticks = 0;
  static uint32_t lastReport = 0;
  ticks++;
  if (millis() - lastReport >= 2000) {
    lastReport = millis();
    Serial.printf("alive boot#%lu uptime=%lus heap=%u ticks=%lu\n", (unsigned long)g_bootCount,
                  (unsigned long)(millis() / 1000), (unsigned)ESP.getFreeHeap(),
                  (unsigned long)ticks);
  }
  delay(10);
}
