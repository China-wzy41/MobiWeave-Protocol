# 2026-11-28 手机 BLE/LoRa 短文字串口截图

两张串口监视器截图原样放入，没有裁内容、没有改像素。当天日志在 [工程日志](../../../docs/ProjectLog/A_wzy/2026-11-28-手机BLE与LoRa短文字桥接测试.md)。固件在 [MobiWeave_BLE_LoRa_Bridge](../../../Firmware/experiments/MobiWeave_BLE_LoRa_Bridge/README.md)，修订 subscription-fix-v1。

| 文件 | 画面 | 大小 | SHA256 |
|---|---|---|---|
| [COM10-A.png](COM10-A.png) | COM10，MobiWeave-A，22:48:10–22:49:23 | 120230 | `128b9385114ee3f4e2a63907473c01cd55c7e3ad93d1147dd82b28f02027c8f1` |
| [COM14-B.png](COM14-B.png) | COM14，B 侧，22:50:57–22:51:15 | 66025 | `911b86b9da0bf61b3c35c2e49734bfa3e6f0c897d4d342dcbee3d6e9df6a7b84` |

COM14 画面里没有 READY 横幅。`[LORA_RX] from=A`，所以把这一侧记为 B。两张图大约相隔 2 分钟，序号是 `seq=1` 和 `seq=2`，不是同一条消息的两端。没有手机界面截图。双向和手机显示是 wzy 的测试结论，写在当天日志里。
