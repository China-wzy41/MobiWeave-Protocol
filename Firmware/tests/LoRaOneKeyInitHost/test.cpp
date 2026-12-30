#include "../../experiments/LoRaOneKeyInit/LoRaOneKeyInit.ino"

using std::string;
const string good =
    "===================================\r\nLoRa Parameter:\r\n+VERSION=V1.2.4\r\n"
    "MODE:0\r\nLEVEL:3 >> 6250bps\r\nSLEEP:2\r\nFrequency:434150000hz >> 01\r\n"
    "MAC:ff,ff\r\nCRC:0(false)\r\nIQ:0(false)\r\nPower:10dBm\r\n===================================\r\n";
const string other = "MODE:1\r\nLEVEL:2 >> 2149bps\r\nSLEEP:1\r\n"
                     "Frequency:433150000hz >> 00\r\nPower:22dBm\r\n";
const string exitReply = "Exit AT\r\nPower on\r\n";
void step(string cmd, string reply) { radio.script.emplace_back(cmd, reply); }
void query(string params) {
  step("+++", "Entry AT\r\n");
  step("AT", "OK\r\n");
  step("AT+HELP", params);
}
void finish() { step("+++", exitReply); }
int cases = 0;
void check(string key, bool pass) {
  Serial.tx.clear();
  Serial.rx = key + "\r\n";
  loop();
  assert(radio.script.empty());
  assert((Serial.tx.find("[PASS]") != string::npos) == pass);
  assert((Serial.tx.find("[FAIL]") != string::npos) == !pass);
  ++cases;
}
string changed(string from, string to) {
  string s = good;
  return s.replace(s.find(from), from.size(), to);
}
int main() {
  setup();
  loop();  // 启动时不能向模块发送任何命令
  query(other);
  step("AT+POWE10", "+POWE=10\r\n");
  step("AT+LEVEL3", "+LEVEL=3\r\n");
  step("AT+CHANNEL01", "+CHANNEL=01\r\n");
  step("AT+MODE0", "+MODE=0\r\n");
  step("AT+SLEEP2", "+SLEEP=2\r\n");
  finish(); query(good); finish(); check("1", true);

  query(good); finish(); query(good); finish(); check("1", true);
  finish(); query(good); finish(); check("2", true);  // 模块已经在 AT
  query(other); finish(); check("2", false);
  const string wrong = changed("10dBm", "22dBm");
  query(wrong); step("AT+POWE10", "+POWE=10\r\n"); finish();
  query(wrong); finish(); check("1", false);  // ACK 成功但没有保存
  query(other); step("AT+POWE10", "ERROR=105\r\n"); finish(); check("1", false);
  step("+++", ""); check("1", false);
  query(good); step("+++", ""); check("2", false);
  query(good + "MODE:0\r\n"); finish(); check("1", false);
  query(changed("Power:10dBm", "")); finish(); check("1", false);
  query(changed("6250bps", "62500bps")); finish(); check("2", false);
  query(changed(">> 01", ">> 010")); finish(); check("2", false);
  query(changed("434150000hz", "433150000hz")); finish(); check("2", false);
  query(changed("MODE:0", "MODE:01")); finish(); check("2", false);
  query(changed("SLEEP:2", "SLEEP:1")); finish(); check("2", false);
  query(good + string(1200, 'X')); finish(); check("2", false);
  step("+++", "Entry AT\r\n"); step("AT", "NOT OK\r\n"); finish(); check("1", false);
  std::printf("%d simulated sessions passed\n", cases);
}
