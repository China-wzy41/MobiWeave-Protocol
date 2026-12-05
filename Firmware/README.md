# 硬件与固件

A 主责，B 配合协议，D 配合电脑串口。

## 现在烧这一份

在 Arduino IDE 中打开 [nodes/MobiWeaveRelay](nodes/MobiWeaveRelay/)。内部标记 `1.1.1-phoneframe`。三板角色在 `NetworkConfig.h` 的 `MW_NODE_ID`：A=1，C=2（源码默认），B=3。

板型 ESP32S3 Dev Module，Arduino-ESP32 板卡包 3.3.4。QIO 80MHz，PSRAM Disabled，USB CDC On Boot Disabled，Hardware CDC and JTAG，Partition Scheme 为 Default 4MB with spiffs。Erase All Flash Before Sketch Upload 设为 Disabled。建议顺序先 C，再 A，再 B。串口 115200，输入 `?` 后应看到对应节点号和 `firmware=1.1.1-phoneframe`。

这一份尚未在实板上编译、烧录或测试。烧录注意事项和当天记录见 [2026-12-05 工程日志](../docs/ProjectLog/A_wzy/2026-12-05-RelyV1.6手机整帧BLE提交.md)。

## 目录

- [nodes](nodes/)：当前中继源码 [MobiWeaveRelay](nodes/MobiWeaveRelay/)。[fixed-nodes](nodes/fixed-nodes/README.md) 是更早的节点说明，里面没有可烧录的草图。
- [releases](releases/RelyV1.6/)：RelyV1.6 桌面交付快照，含说明、主机测试、工具和校验记录。主机测试 23/23 组在包内，是 PC 模拟。实板尚未烧录。编译上传时打开上面的 `nodes/MobiWeaveRelay`。
- [hardware](hardware/硬件清单与接线.md)：接线、板记录和 [开发环境与烧录](hardware/开发环境与烧录.md)。[板1、板2](hardware/2026-11-17-ESP32-LoRa成功板记录.md)。[芯路城资料](hardware/vendor/xinlu-esp32s3/README.md)。
- [experiments](experiments/)：[BLE/LoRa 短文字桥](experiments/MobiWeave_BLE_LoRa_Bridge/README.md)（2026-11-28，subscription-fix-v1）、[LoRa USB 桥](experiments/LoRaUsbBridge/README.md)、[初次连接测试](experiments/first-connection/README.md)（2026-11-17 的 AT 菜单）。
- [tests](tests/)：[板内自测](tests/MobiWeave_Stream_Timeout_Test/MobiWeave_Stream_Timeout_Test.ino)、[空口联调](tests/MobiWeave_Link_Test/README.md)（[2026-11-21 记录](../Tests/hardware-bringup-2026-11-21.md)）、[双板 ACK 联调](tests/MobiWeave_Node_Test/README.md)（[2026-12-01 日志](../Tests/raw/2026-12-01-two-node-lora-ack/)）、[DiagBoot](tests/DiagBoot/README.md)。RelyV1.6 的主机测试留在发布快照里。
- [gateway](gateway/README.md)：近期不单做网关。

近期节点不带屏幕。2026-11-28 实验台短文字见上面的实验固件。2026-12-03 离机短消息、共地和电池见 [当天日志](../docs/ProjectLog/A_wzy/2026-12-03-两节点离机手机短消息与共地.md)。2026-11-17 的接线与串口见 [工程日志](../docs/ProjectLog/A_wzy/2026-11-17-电脑-ESP32-S3-LoRa串口联调.md)。

串口记录与待补验收在 [Tests](../Tests/README.md)。方向见 [长期计划](../docs/planning/长期计划.md)。
