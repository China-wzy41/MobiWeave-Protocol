// ESP32-S3 N16R8 + DX-LR22-433T22D. USB UART0 115200, LoRa UART1 9600 8N1.
#include <Arduino.h>
#include <ctype.h>
#include <string.h>

HardwareSerial radio(1);

namespace {
struct Setting {
  const char *key;
  const char *expected;  // AT+HELP 整行去空白并转大写后的值
  const char *command;
};

constexpr Setting profile[] = {
  {"POWER",     "10DBM",            "AT+POWE10"},
  {"LEVEL",     "3>>6250BPS",       "AT+LEVEL3"},
  {"FREQUENCY", "434150000HZ>>01",  "AT+CHANNEL01"},
  {"MODE",      "0",                "AT+MODE0"},
  {"SLEEP",     "2",                "AT+SLEEP2"},
};
constexpr size_t count = sizeof(profile) / sizeof(profile[0]);
constexpr uint32_t restartMs = 2200;
char reply[1024];

// 独立收取本条指令的回显。总时限和静默时限都有限制，避免卡在持续输入中。
bool exchange(const char *command) {
  for (int n = 0; n < 1024 && radio.available(); ++n) radio.read();
  Serial.printf("\n> %s\n", command);
  radio.print(command);
  radio.print("\r\n");
  radio.flush();

  size_t used = 0;
  const uint32_t start = millis();
  uint32_t last = start;
  while (millis() - start < 3500) {
    int c = radio.read();
    if (c >= 0) {
      if (used == sizeof(reply) - 1 || c == 0) {
        Serial.println("[错误] 模块响应过长或含空字节");
        return false;
      }
      reply[used++] = static_cast<char>(c);
      last = millis();
    } else if (used && millis() - last >= 350) {
      break;
    } else {
      delay(2);
    }
  }
  reply[used] = '\0';
  if (!used || millis() - last < 350) {
    Serial.println("[错误] 响应超时或未收完整");
    return false;
  }
  Serial.println(reply);
  char *out = reply;
  for (char *p = reply; *p; ++p) {
    unsigned char c = *p;
    if (c == '\r' || c == '\n') *out++ = '\n';
    else if (!isspace(c)) *out++ = static_cast<char>(toupper(c));
  }
  *out = '\0';
  return *reply && !strstr(reply, "ERROR") && !strstr(reply, "FAIL");
}

// 只匹配整行，避免把 NOT OK、MODE:01 或 CH10 当成正确回显。
bool hasLine(const char *value) {
  const size_t len = strlen(value);
  for (const char *p = reply; *p;) {
    size_t n = strcspn(p, "\n");
    if (len == n && !strncmp(p, value, n)) return true;
    p += n + (p[n] != '\0');
  }
  return false;
}

bool enterAT() {
  if (!exchange("+++")) return false;
  if (hasLine("EXITAT")) {  // 上次中断时可能已在 AT 模式，刚刚触发了退出复位。
    delay(restartMs);
    if (!exchange("+++")) return false;
  }
  return hasLine("ENTRYAT") && !hasLine("EXITAT");
}

bool leaveAT() {
  const bool ok = exchange("+++") && hasLine("EXITAT") && !hasLine("ENTRYAT");
  delay(restartMs);  // DX-LR22 退出 AT 时自动重启，等待模块重新就绪。
  if (!ok) Serial.println("[错误] 未确认退出 AT，请给 LoRa 模块单独断电重启");
  return ok;
}

bool readProfile(bool matches[]) {
  if (!exchange("AT") || !hasLine("OK") || !exchange("AT+HELP")) return false;
  bool seen[count] = {};
  bool valid = true;
  char *save = nullptr;
  for (char *line = strtok_r(reply, "\n", &save); line;
       line = strtok_r(nullptr, "\n", &save)) {
    char *sep = strchr(line, ':');
    if (!sep) continue;
    *sep++ = '\0';
    for (size_t i = 0; i < count; ++i) {
      if (strcmp(line, profile[i].key)) continue;
      if (seen[i] || !isdigit(static_cast<unsigned char>(*sep))) valid = false;
      seen[i] = true;
      matches[i] = !strcmp(sep, profile[i].expected);
    }
  }
  for (size_t i = 0; i < count; ++i) {
    if (!seen[i]) valid = false;
    Serial.printf("[%s] %s  目标 %s\n", !seen[i] ? "缺失" : matches[i] ? "一致" : "不符",
                  profile[i].key, profile[i].expected);
  }
  if (!valid) Serial.println("[错误] 回显有缺项、重复或格式异常");
  return valid;
}

bool runSession(bool apply) {
  if (!enterAT()) {
    Serial.println("[错误] 未确认 Entry AT，检查供电、共地、RX18/TX17 和 9600 波特率");
    return false;
  }
  bool matches[count] = {};
  bool ok = readProfile(matches);
  if (ok) {
    for (size_t i = 0; i < count; ++i) {
      if (matches[i]) continue;
      if (!apply) {
        ok = false;
        break;
      }
      if (!exchange(profile[i].command)) {
        Serial.println("[错误] 设置中断，已写入的项目可能生效");
        ok = false;
        break;
      }
    }
  }
  // 已确认进入 AT 后，即使查询、写入或比较失败，也要尝试退出。
  const bool exited = leaveAT();
  return ok && exited;
}

void showMenu() {
  Serial.println("\nDX-LR22  |  1 初始化并复核   2 只读核对   ? 菜单");
  Serial.println("10 dBm / LEVEL3 6250 bps / CH01 434.15 MHz / MODE0 / SLEEP2");
}
}  // namespace

void setup() {
  Serial.begin(115200);
  radio.setRxBufferSize(1024);
  radio.begin(9600, SERIAL_8N1, 18, 17);
  delay(restartMs);
  showMenu();
}

void loop() {
  const int key = Serial.read();
  if (key == '1' || key == '2') {
    bool ok = true;
    if (key == '1') {
      Serial.println("读取当前配置，仅写入不一致的项目，退出 AT 使模块重启");
      ok = runSession(true);
    }
    if (ok) {
      Serial.println("读取并核对五项参数");
      ok = runSession(false);
    }
    Serial.println(ok ? "[PASS] 五项读回一致，已退出 AT" : "[FAIL] 未通过，请检查上方日志");
    while (Serial.available()) Serial.read();  // 丢弃执行期间重复发送的按键
    showMenu();
  } else if (key == '?') {
    showMenu();
  }
  delay(5);
}
