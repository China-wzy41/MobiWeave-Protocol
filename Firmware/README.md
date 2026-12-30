# 硬件与固件

A 主责，B 配合协议，D 配合电脑串口。

## 开发测试

[MW Studio S1.0](../tools/MWStudio/README.md) 支持多串口中文监测和原始日志记录。[RV2.2 候测版](releases/RV2.2/README.md) 增加状态快照与单播换路。仅构建 ESP32-S3 N16R8，尚待实板验证。

## 当前发布

当前版本为 [RV2.1](releases/RV2.1/README.md)，适用于 ESP32-S3 N16R8（16 MB Flash、8 MB OPI PSRAM）。用 Arduino IDE 打开 [MobiWeaveV2.ino](releases/RV2.1/MobiWeaveV2/MobiWeaveV2.ino)。所有板共用一套程序，通过蓝牙配组。

串口设为 115200，输入 `help` 查看[中文命令](releases/RV2.1/docs/Console.md)。用 `status` 查看节点状态，用 `diag` 排查启动和通信异常。RV2.1 已通过编译和电脑端测试，实板联调待做。

[RV2.0](releases/RV2.0/README.md) 已在 A、B 板上通过双向群聊测试，C 板的启动故障仍待排查。

## V1 历史版本

[RelyV1.6.1](releases/RelyV1.6.1/README.md) 使用 V1 无线帧和 BLE 通知格式。按目标板设置 `MW_NODE_ID`：A=1、C=2、B=3。发布包默认是 B。Flash 容量与分区以实板配置为准。

串口 115200，输入 `?` 看状态；启动显示 `LOG_MODE mode=EVENTS periodic_stats=off`。真机台架结果见 [三节点短文字实验](experiments/2026-12-07-three-node-ble-lora/README.md)。

## 目录

- [LoRa 一键初始化](experiments/LoRaOneKeyInit/README.md) 用于 DX-LR22-433T22D。串口发 `1` 写入并重启复核，发 `2` 只核对。参数依据为[实板读回截图](../Tests/raw/2026-12-07-three-node-ble-lora/LoRa-AT-readback.png)。
- [nodes](nodes/)：开发中的中继源码 [MobiWeaveRelay](nodes/MobiWeaveRelay/)。[fixed-nodes](nodes/fixed-nodes/README.md) 是更早的节点说明，里面没有可烧录的草图。
- [releases](releases/)：[RV2.1 当前发布](releases/RV2.1/README.md)、[RV2.0](releases/RV2.0/README.md)、[RelyV1.6.1](releases/RelyV1.6.1/README.md)（源码与主机测试），[RelyV1.6 历史快照](releases/RelyV1.6/README.md)。
- [hardware](hardware/硬件清单与接线.md)：接线、板记录和 [开发环境与烧录](hardware/开发环境与烧录.md)。[板1、板2](hardware/2026-11-17-ESP32-LoRa成功板记录.md)。[芯路城资料](hardware/vendor/xinlu-esp32s3/README.md)。
- [experiments](experiments/)：[BLE/LoRa 短文字桥](experiments/MobiWeave_BLE_LoRa_Bridge/README.md)（2026-11-28，subscription-fix-v1）、[LoRa USB 桥](experiments/LoRaUsbBridge/README.md)、[初次连接测试](experiments/first-connection/README.md)（2026-11-17 的 AT 菜单）。
- [tests](tests/)：[板内自测](tests/MobiWeave_Stream_Timeout_Test/MobiWeave_Stream_Timeout_Test.ino)、[空口联调](tests/MobiWeave_Link_Test/README.md)（[2026-11-21 记录](../Tests/hardware-bringup-2026-11-21.md)）、[双板 ACK 联调](tests/MobiWeave_Node_Test/README.md)（[2026-12-01 日志](../Tests/raw/2026-12-01-two-node-lora-ack/)）、[DiagBoot](tests/DiagBoot/README.md)。RelyV1.6 的主机测试留在发布快照里。
- [gateway](gateway/README.md)：近期不单做网关。

近期节点不带屏幕。2026-11-28 实验台短文字见上面的实验固件。2026-12-03 离机短消息、共地和电池见 [当天日志](../docs/ProjectLog/A_wzy/2026-12-03-两节点离机手机短消息与共地.md)。2026-11-17 的接线与串口见 [工程日志](../docs/ProjectLog/A_wzy/2026-11-17-电脑-ESP32-S3-LoRa串口联调.md)。

串口记录与待补验收在 [Tests](../Tests/README.md)。方向见 [长期计划](../docs/planning/长期计划.md)。
