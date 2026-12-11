# 三节点 LoRa 中继与手机短文字验证

2026-12-07，A（wzy）与 F（zxw）配合验证 **手机 A → A(1) → C(2) → B(3) → 手机 B** 的单向短文字链路。静态两跳 DATA/ACK 和接收手机实际收到 V1 通知均有台架证据。以下截图来自不同轮次，仅 A、C 的 `1/10/1` 为同一条消息。补充：同日用户（A，wzy）与队友 F（zxw）测试了 B→C→A，结果与正向相同，可以传输。下表仍是正向截图，不另附反向原文、截图或包计数。

| 证据 | 结果 |
|---|---|
| [A 板串口](../../../Tests/raw/2026-12-07-three-node-ble-lora/A-serial.png) | 明文 `aaaa` 进入 V1；A→C 获确认 |
| [C 板串口](../../../Tests/raw/2026-12-07-three-node-ble-lora/C-serial.png) | 同一条 `aaaa` 转发给 B；C→B 获确认 |
| [B 板串口](../../../Tests/raw/2026-12-07-three-node-ble-lora/B-serial.png) | 两条 `B739` 进入 BLE 通知队列并向 C 回 ACK |
| [B 手机通知](../../../Tests/raw/2026-12-07-three-node-ble-lora/B-phone-notify.jpg) | 另一条 `B739` 的 40 字节完整 V1 帧，CRC 校验通过 |
| [LoRa 参数读回](../../../Tests/raw/2026-12-07-three-node-ble-lora/LoRa-AT-readback.png) | 新模块初始化的台架参考 |

按仓库约定，原文件在 [Tests/raw](../../../Tests/raw/2026-12-07-three-node-ble-lora/README.md)。[团队日志](../../../docs/ProjectLog/TeamLog/2026-12-07-三节点LoRa中继与手机短文字验证.md)记录复测方法与限制。未测反向、动态路由、断连恢复及性能指标，不量化本次成功率。补充：反向已于 2026-12-07 由用户（A，wzy）与队友 F（zxw）测试，结果与正向相同，可以传输。动态路由、断连恢复及性能指标仍未测。

手机截图抄录（ID `1/10/7`）：

```text
A5 5A 01 01 20 00 02 00 03 00 01 00 03 00 0A 00 00 00 07 00
00 00 00 27 01 00 00 60 EA 00 00 02 02 01 42 37 33 39 0E 70
```

正文 `42 37 33 39` = `B739`。对版本字段至载荷按 V1 CRC-16 规则复算为 `0x700E`，与帧尾小端 `0E 70` 一致。
