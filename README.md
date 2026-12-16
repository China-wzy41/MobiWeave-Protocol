# MobiWeave Protocol｜织网计划

户外徒步时，手机取得坐标，经低功耗蓝牙（BLE）交给无屏的 ESP32 + LoRa 节点，再发给队友的节点，由队友的手机显示位置、短文字和离线地图上的集合点。

整条链路作为整体还没有实现，也没有整段验证：手机取得坐标 → BLE → 本机无屏节点 → LoRa → 队友节点 → 队友手机显示。ESP 与 LoRa 的实验台通信，以及两节点无线通信，在已有记录的条件内已经做过。2026-11-28 另有一次实验台短文字：手机—BLE—ESP—LoRa—LoRa—ESP—手机，固件是 subscription-fix-v1 和实验性 @B1 帧，见 [工程日志](docs/ProjectLog/A_wzy/2026-11-28-手机BLE与LoRa短文字桥接测试.md)。那次记录不把坐标、定位或离线地图算作已经做成。2026-12-03 两套节点脱离电脑，两部 iPhone 经蓝牙连各自节点，节点之间用 LoRa 互传短消息，见 [工程日志](docs/ProjectLog/A_wzy/2026-12-03-两节点离机手机短消息与共地.md)。手机坐标、GNSS 和整段定位显示还在后面。没有蜂窝网络时手机仍可能定位，权限、冷启动和天空遮挡还没测。确认、重试、去重、转发和多跳没有验收。


## 已经有的记录

- 2026-11-17 保留了板1、板2 的 ESP↔LoRa 接线与串口 bring-up。[工程日志](docs/ProjectLog/A_wzy/2026-11-17-电脑-ESP32-S3-LoRa串口联调.md)、[板1、板2](Firmware/hardware/2026-11-17-ESP32-LoRa成功板记录.md)。实验台两节点无线通信另有记录，范围以那些记录为准。
- 2026-11-18 的[团队日志](docs/ProjectLog/TeamLog/2026-11-18-双节点LoRa互传与DATA-CRC验证.md)是短文字和 4 帧 DATA/CRC。[原始包](Tests/raw/2026-11-18-two-node-data-crc/README.md)、[核算](Tests/analysis/2026-11-18-two-node-data-crc.md)。那天没有 ACK，不是可靠性验收，也不是整条手机链路。
- 2026-11-28 的[工程日志](docs/ProjectLog/A_wzy/2026-11-28-手机BLE与LoRa短文字桥接测试.md)是实验台短文字：手机—BLE—ESP—LoRa—LoRa—ESP—手机（NimBLE，subscription-fix-v1）。用户报告双向和手机显示已完成。归档的两张串口不是同一序号。[原始截图](Tests/raw/2026-11-28-ble-lora-phone-short-text/README.md)。这不是坐标整段，也不是冻结的 v1。
- 2026-12-03 的[工程日志](docs/ProjectLog/A_wzy/2026-12-03-两节点离机手机短消息与共地.md)：两套节点脱离电脑，两部 iPhone 经蓝牙和 LoRa 互传短消息。当天加上 ESP32 GND 到 LoRa GND 的共地线，并用此前购买的 5V 2A 18650 锂电池同时给 ESP32 和 LoRa 供电。
- v1 日志格式已冻结，工作基线在分支 `Yanis0118-patch-1`（`ca128e3`），不在 `main`。格式冻结、送进 main 的拉取请求、合入 main，以及确认、重试、去重、转发、多跳，各自单独记账。

## 从这里进入

- [长期计划](docs/planning)
- [硬件与固件](Firmware/README.md)
- [V2 通信协议草案](docs/protocol/protocol-v2-draft.md)涵盖 BLE 配组、LoRa DATA／ACK、群聊、手机私聊、断线补收及集合点。接口样例已核对，App 与固件待实板联调。
- [协议与日志索引](docs/protocol/README.md)
- [怎么验证](docs/method/README.md)
- [测试记录](Tests/README.md)
- [工程日志](docs/ProjectLog/README.md)

队友手机上的显示和仿真目录里还没有可运行程序。实验台电脑侧的 DATA/CRC 工具在 [Host/v1_data_smoke](Host/v1_data_smoke/README.md)，不是手机界面。
