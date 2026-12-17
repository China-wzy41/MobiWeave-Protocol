# 硬件与固件

A 主责，B 配合协议，D 配合电脑串口。

## 当前发布

Arduino 打开 [RelyV1.6.2 发布说明](releases/RelyV1.6.2/README.md)内的源码。这一版是内部版本 `1.1.3-relay-retry` 的快照，加入 retry（中继断链续发）。按目标板设置 `MW_NODE_ID`：A=1、C=2、B=3。本快照默认是 C（2）。上一版 [RelyV1.6.1](releases/RelyV1.6.1/README.md) 是串口精简版，默认是 B。Flash 容量与分区以实板配置为准。

串口 115200。1.6.2 输入 `status` 或 `stats` 加换行可查状态；启动版本字符串为 `1.1.3-relay-retry`。真机台架结果见 [三节点短文字实验](experiments/2026-12-07-three-node-ble-lora/README.md)。

## 目录

- [nodes](nodes/)：开发中的中继源码 [MobiWeaveRelay](nodes/MobiWeaveRelay/)。[fixed-nodes](nodes/fixed-nodes/README.md) 是更早的节点说明，里面没有可烧录的草图。
- [releases](releases/)：[RelyV1.6.2](releases/RelyV1.6.2/README.md)（`1.1.3-relay-retry`，加入 retry / 中继断链续发），[RelyV1.6.1](releases/RelyV1.6.1/README.md)（串口精简版），[RelyV1.6 历史快照](releases/RelyV1.6/README.md)。
- [hardware](hardware/硬件清单与接线.md)：接线、板记录和 [开发环境与烧录](hardware/开发环境与烧录.md)。[板1、板2](hardware/2026-11-17-ESP32-LoRa成功板记录.md)。[芯路城资料](hardware/vendor/xinlu-esp32s3/README.md)。
- [experiments](experiments/)：[BLE/LoRa 短文字桥](experiments/MobiWeave_BLE_LoRa_Bridge/README.md)（2026-11-28，subscription-fix-v1）、[LoRa USB 桥](experiments/LoRaUsbBridge/README.md)、[初次连接测试](experiments/first-connection/README.md)（2026-11-17 的 AT 菜单）。
- [tests](tests/)：[板内自测](tests/MobiWeave_Stream_Timeout_Test/MobiWeave_Stream_Timeout_Test.ino)、[空口联调](tests/MobiWeave_Link_Test/README.md)（[2026-11-21 记录](../Tests/hardware-bringup-2026-11-21.md)）、[双板 ACK 联调](tests/MobiWeave_Node_Test/README.md)（[2026-12-01 日志](../Tests/raw/2026-12-01-two-node-lora-ack/)）、[DiagBoot](tests/DiagBoot/README.md)。RelyV1.6 的主机测试留在发布快照里。
- [gateway](gateway/README.md)：近期不单做网关。

近期节点不带屏幕。2026-11-28 实验台短文字见上面的实验固件。2026-12-03 离机短消息、共地和电池见 [当天日志](../docs/ProjectLog/A_wzy/2026-12-03-两节点离机手机短消息与共地.md)。2026-11-17 的接线与串口见 [工程日志](../docs/ProjectLog/A_wzy/2026-11-17-电脑-ESP32-S3-LoRa串口联调.md)。

串口记录与待补验收在 [Tests](../Tests/README.md)。方向见 [长期计划](../docs/planning/长期计划.md)。
