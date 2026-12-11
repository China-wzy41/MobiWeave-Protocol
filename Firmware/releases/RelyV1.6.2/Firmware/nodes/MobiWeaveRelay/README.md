# RelyV1.6.2 固件源码

本目录是 RelyV1.6.2 的源码副本。**这一版加入 retry（中继断链续发）。** 发布说明见 [RelyV1.6.2](../../../README.md)。使用说明、Arduino 编译烧录和串口测试流程仍见 [RelyV1.6 交付包说明](../../../../RelyV1.6/README.md)。验证断链恢复时，给中继 C 烧录本目录草图（MW_NODE_ID=2）。历史发布包保留原行为。

手机写入有两条路径，只看前两个字节。`A5 5A` 走 `parseSubmitFrame()`，取出目的节点、载荷类型和载荷后调用 `fromPhone`，不经过 `decodeFrame()` + `receiveData()`。其他写入仍是明文 UTF-8，类型固定为 1，目的节点用 BLE 目的特征的当前值。发给手机的 Notify 由 `notifyBytes()` 编成一条完整 V1 DATA 帧。内部版本字符串是 `1.1.3-relay-retry`。

- A：`MW_NODE_ID=1`，16MB Flash，BLE `MobiWeave-A`。
- C：`MW_NODE_ID=2`，16MB Flash，纯中继；本目录默认值。
- B：`MW_NODE_ID=3`，8MB Flash，BLE `MobiWeave-B`。

Arduino ESP32 板卡包固定为 3.3.4。GPIO17 TX、GPIO18 RX，LoRa UART 9600 8N1，调试串口 115200，沿用原模块配置。`TimingConfig.h` 管理超时和队列容量。发布快照里的 `tools/build.ps1` 会分别传入各板的 ID，无需修改源码三次。

主要文件：`RelayNode.*` 为可在 PC 模拟的状态机，`mw_wire.*` 为 V1 编解码和流解析，`PhoneUart.*` 为内置 NimBLE 接口，`Diagnostics.*` 为缓冲日志，`ConsoleInput.h` 为串口命令分行器，`.ino` 为板端调度与命令。

串口空闲时不再定时打印统计。输入 `status` 或 `stats` 加换行可手动查询。串口输出是人可读的键值行，不是历史 `docs/protocol/log-v1.md` 的 JSONL V1 格式；不能把它直接当作旧 JSONL 查看器的输入。

## 中继断链恢复

中继已接收的消息每轮最多发送 3 次。用尽后记录 `RETRY_LIMIT` 与 `FORWARD_RETRY_SCHEDULED`，等待 5 秒后用原消息编号开启下一轮。日志的 attempt 为累计发送次数。等待期间继续占用待转发队列，消息年龄持续增长。收到有效确认或过期即停止。源节点的首次转发仍保留单轮上限。
