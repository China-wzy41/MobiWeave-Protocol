# 硬件与固件

A 主责，B 配合协议，D 配合电脑串口。已有板内自测草图及空口联调草图，正式节点固件仍未完成。

- [板内自测](tests/MobiWeave_Stream_Timeout_Test/MobiWeave_Stream_Timeout_Test.ino)：CRC、DATA 编解码、流式解析与模拟时间超时测试；负责人报告板端通过。
- [空口联调](tests/MobiWeave_Link_Test/README.md)：真实串口和无线链路准备程序；实测记录见 [2026-11-21 空口联调记录](../Tests/hardware-bringup-2026-11-21.md)。
- [双板 ACK 联调](tests/MobiWeave_Node_Test/README.md)：各草图独立打开；[LoRa ACK 实测日志](../Tests/raw/2026-12-01-two-node-lora-ack/)记录了两节点正常收发。

近期节点不带屏幕。坐标由手机经低功耗蓝牙（BLE）交给节点。整条手机坐标 → BLE → 节点 → LoRa → 队友节点 → 队友手机显示作为整体还没有实现，也没有整段验证。ESP 与 LoRa 的实验台通信，以及两节点无线通信，在已有记录的条件内已经做过。2026-11-28 有一次实验台短文字桥接（手机—BLE—ESP—LoRa—LoRa—ESP—手机），见下面的实验固件；那次不是坐标整段，也不是冻结的 v1。手机与 ESP32 的 BLE 双向通信已有独立记录。2026-12-03 两套节点脱离电脑，程序名 Lora_BLE_Bridge：两部 iPhone 经蓝牙连各自节点，节点之间用 LoRa 互传短消息，见 [当天日志](../docs/ProjectLog/A_wzy/2026-12-03-两节点离机手机短消息与共地.md)。手机坐标、GNSS 和整段定位显示还在后面。独立 GNSS 不列入近期预算；已到货模块和预留接口见硬件清单，不新购。

尚无已核验的整条徒步坐标链路固件。2026-11-17 保留了 ESP↔LoRa 的接线与串口 bring-up。2026-11-18 的短文字和 4 帧 DATA/CRC 见[团队日志](../docs/ProjectLog/TeamLog/2026-11-18-双节点LoRa互传与DATA-CRC验证.md)，没有 ACK，不是整条徒步链路。2026-11-28 的实验固件只覆盖短文字的手机—BLE—LoRa—手机，使用实验性 @B1，不是冻结的 v1。

- [硬件清单与接线](hardware/硬件清单与接线.md)
- [2026-11-17 工程日志](../docs/ProjectLog/A_wzy/2026-11-17-电脑-ESP32-S3-LoRa串口联调.md)
- [2026-12-03 工程日志](../docs/ProjectLog/A_wzy/2026-12-03-两节点离机手机短消息与共地.md)：两节点脱离电脑，两部 iPhone 互传短消息；ESP32 GND 与 LoRa GND 共地；5V 2A 18650 同时给 ESP32 和 LoRa 供电。
- [RelyV1.6](RelyV1.6/)：三板（A16/C16/B8）桌面源码包，内部标记 `1.1.1-phoneframe`，手机整帧 BLE 提交。在 Arduino 中打开 [nodes/MobiWeaveRelay](RelyV1.6/Firmware/nodes/MobiWeaveRelay/)。主机测试 23/23 组在包内。实板尚未烧录。见 [2026-12-05 工程日志](../docs/ProjectLog/A_wzy/2026-12-05-RelyV1.6手机整帧BLE提交.md)。
- [板1、板2](hardware/2026-11-17-ESP32-LoRa成功板记录.md)
- [开发环境与烧录](hardware/开发环境与烧录.md)
- [初次连接测试](初次连接测试/README.md)：2026-11-17 用过的 AT 程序。这份 AT 记录是串口，不是两节点无线记录。
- [LoRa USB 桥](LoRaUsbBridge/README.md)：两块板共用的 USB 与 LoRa 字节转发。编译通过不等于已经烧录或无线通过。
- [BLE/LoRa 短文字桥](experiments/MobiWeave_BLE_LoRa_Bridge/README.md)：2026-11-28 实验台记录。subscription-fix-v1，NimBLE。第 6 节其余检查仍待做。
- [芯路城 ESP32-S3 资料](hardware/vendor/xinlu-esp32s3/README.md)：普通 N16R8 图纸。新买的两块到货未确认，不是板1、板2。
- [固定节点](<nodes/fixed nodes/README.md>)：目录还没有可运行的徒步节点程序。
- 串口记录、已有无线记录与待补验收步骤在 [Tests](../Tests/README.md)。

方向见 [长期计划](../docs/planning/长期计划.md)。
