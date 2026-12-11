# 2026-12-07 三节点 BLE / LoRa 台架原始截图

原图按证据角色归档，未裁剪、未拼接。项目成员 A（wzy）、F（zxw）参加测试；节点编号 A=1、C=2、B=3。

| 文件 | 可核对事实 |
|---|---|
| [A-serial.png](A-serial.png) | A：`1/10/1`，明文 `aaaa`，发送 1→2、确认 2→1；旁听 2→3 及其确认 3→2。 |
| [C-serial.png](C-serial.png) | C：同一 `1/10/1`，收自 A，向 B 转发，收到 B 的 `ACCEPTED`。 |
| [B-serial.png](B-serial.png) | B：`1/11/2` 与 `1/11/3` 均自 C 收到 `B739`、进入通知队列并回 ACK。 |
| [B-phone-notify.jpg](B-phone-notify.jpg) | nRF Connect：`6E400003…` 显示完整 40 字节 V1 通知，ID `1/10/7`，正文 `B739`，CRC `0x700E`。 |
| [LoRa-AT-readback.png](LoRa-AT-readback.png) | 模块读回 CH01（434.15 MHz）、LEVEL3（6250 bps）、10 dBm、MODE0、SLEEP2；未显示 DRSSI。 |

只有 A、C 的 `1/10/1` 是截图间同一条消息。B 串口和手机截图不能按相同正文当作同一条消息。未记录三板启动标记，不将本组实测归因于某个归档源码快照。

补充：2026-12-07，用户（A，wzy）与队友 F（zxw）测试了 B→C→A，结果与正向相同，可以传输。本目录仍只有上表正向截图，没有反向串口原文、截图或包计数。

[实验成果](../../../Firmware/experiments/2026-12-07-three-node-ble-lora/README.md) · [团队日志](../../../docs/ProjectLog/TeamLog/2026-12-07-三节点LoRa中继与手机短文字验证.md)
