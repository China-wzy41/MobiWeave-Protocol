# 手机端实现的 V1 帧（对照 `docs/protocol/protocol-v1.md`）

> 这份文件说明 **App 里到底实现了什么**，以及**哪一段还没定**。
> 协议正文以仓库 `docs/protocol/protocol-v1.md` 为准，这里只做对照，不另立标准。

## 一、帧格式（已冻结，App 按这个实现）

```
A5 5A | version(1) | frame_type(1) | body_length(2, LE) | body | crc16(2, LE)
```

- `version = 1`；`frame_type`：1 = DATA，2 = ACK。
- CRC 覆盖 **version 到 body 末尾**，参数 CRC-16/IBM-3740（= CCITT-FALSE），小端写入。
- 整帧长度 = 8 + body_length；DATA 36–168 字节，ACK 固定 23 字节。

### DATA 正文（28 字节固定 + 载荷）

| 偏移 | 字段 | 类型 | 字节 |
|---:|---|---|---:|
| 0 | sender_id | uint16 | 2 |
| 2 | receiver_id | uint16 | 2 |
| 4 | source_id | uint16 | 2 |
| 6 | destination_id | uint16 | 2 |
| 8 | boot_counter | uint32 | 4 |
| 12 | sequence | uint32 | 4 |
| 16 | priority | uint8 | 1 |
| 17 | age_ms | uint32 | 4 |
| 21 | lifetime_ms | uint32 | 4 |
| 25 | hop_count | uint8 | 1 |
| 26 | hop_limit | uint8 | 1 |
| 27 | payload_type | uint8 | 1 |
| 28 | payload | 变长 0–132 | — |

### ACK 正文（15 字节）

`sender_id(2) | receiver_id(2) | source_id(2) | boot_counter(4) | sequence(4) | status(1)`，
`status`：0 ACCEPTED / 1 ALREADY_HAVE / 2 BUSY / 3 EXPIRED。

### 载荷类型

| payload_type | 内容 | 规则 |
|---:|---|---|
| 1 | UTF-8 文本 | 不附加结尾零字节；超 132 字节发送端必须拒发，不截断不分片 |
| 2 | WGS-84 经纬度 | **固定 8 字节**：lat_e7、lon_e7 各 int32 小端；长度≠8 或越界一律拒收；(0,0) 合法 |

编码样例（协议文档给的那条，已写进单测）：
纬度 31.2304、经度 121.4737 → `80 61 9D 12 68 6A 67 48`。

## 二、App 里对应哪个文件

| 文件 | 职责 |
|---|---|
| `protocol/MwFrame.kt` | 帧模型、地址/长度常量、消息编号（`source-boot-sequence`） |
| `protocol/MwCrc16.kt` | CRC-16/IBM-3740 |
| `protocol/MwFrameCodec.kt` | 单帧编码/解析，含长度、CRC、地址合法性检查 |
| `protocol/MwFrameAssembler.kt` | 字节流 → 帧：半包缓存、帧头重同步、超限丢弃并计数 |
| `protocol/PositionPayload.kt` | 类型 2 载荷编解码（含"半数远离零"取整） |
| `ui/ReceiveViewModel.kt` | 帧 → 界面状态；采样时间推算、过期判定 |
| `ui/ReceiveScreen.kt` | 位置 / 短文字 / 本跳确认 / 问题 / 日志 |

## 三、界面上的三条硬规则

1. **采样时间是推算的**：协议里没有绝对时钟，只有发送时的 `age_ms`。
   界面显示 `收到时刻 − age_ms`，并标注「（推算）」。没有 `age_ms` 就显示「未知」，不猜。
2. **过期就是历史位置**：`age_ms` 超过 `lifetime_ms` 的地点标成「历史位置」并变灰，
   不参与当前位置判断。`lifetime_ms = 0` 表示发送端没声明有效期，界面写「未声明有效期」。
3. **本跳 ≠ 送达**：收到 ACK 只显示「本跳确认 · 只代表节点收到了」，界面上没有「已送达」。

## 四、手机 ↔ 节点这一段：**已定 A 路**（2026-12-04）

协议文档冻结的是**空口（LoRa）**帧格式；手机经 BLE 连本机节点这一段，团队已定为：

> **A 路：BLE 上写的就是一整条 V1 DATA 帧**（二进制），不是文本行、不是 JSON。

### 4.1 手机发出去的「提交帧」

关键约束：**消息身份只能由节点给**。`sender/source/boot_counter/sequence/hop_*`
是节点的财产（它持有自己的启动计数），手机不知道也不该知道。所以提交帧里这些字段填 0：

| 字段 | 手机填 | 说明 |
|---|---|---|
| `sender_id` / `source_id` / `receiver_id` | **0** | 由节点覆盖 |
| `boot_counter` / `sequence` | **0** | 由节点覆盖 |
| `hop_count` / `hop_limit` | **0** | 由节点按路由覆盖 |
| `age_ms` / `lifetime_ms` | **0** | 由节点覆盖 |
| `priority` | 0–2 | 手机可以给 |
| `destination_id` | 必填 | 最终目的节点；0 和 65535 是保留值 |
| `payload_type` | 1 或 2 | 1 = UTF-8 文本，2 = 8 字节经纬度 |
| `payload` | ≤132 字节 | 文本不截断；坐标越界直接拒发 |

代码见 `protocol/Submission.kt`：`Submission.text(...)` / `Submission.position(...)`
→ `Submission.bytes(frame)` 得到要写进 RX 特征的字节。

### 4.2 节点侧必须怎么配合（给固件负责人）

提交帧**不能**套用无线侧的严格校验——身份字段本来就是 0，严格校验会把它判成非法地址。

| 检查项 | 无线侧（LoRa） | BLE 提交帧 |
|---|---|---|
| 帧头 / version / frame_type=DATA / body_length | 要 | **要** |
| CRC16 | 要 | **要** |
| `sender_id` / `source_id` 是合法地址 | 要 | **不要**（节点自己填） |
| `boot_counter` / `sequence` 非 0 | 要 | **不要** |
| payload 合法性（UTF-8 / 8 字节坐标与范围） | 要 | **要** |
| `hop_count` 规则 | 要 | **不要**（建消息时为 0） |

也就是说 BLE 写入路径要**单独解析**，解析出 `destination + payload_type + payload`，
再走"建消息"（当前固件里是 `RelayNode::fromPhone`），由节点补全身份后转发。

**当前固件还差一步**：`fromPhone(destination, text, length)` 把 BLE 写入的字节
**一律当成 UTF-8 文本**（`payloadType` 默认 1），而且没有任何参数能传类型，
所以位置帧现在发不进去。需要给它加一个 `payloadType` 参数，并在 BLE 路径上
先解析提交帧外壳。

### 4.3 手机侧现状

接收侧已按 A 路实现（`MwFrameAssembler` 直接吃二进制帧）。
发送侧由另一位队友负责，合并点就是 `protocol/` 包：他只要调
`Submission.text(...)` / `Submission.position(...)` → `BleClient.writeFrame(...)`。

## 五、本阶段没做的

- 发送侧（取本机坐标 → 组帧 → 写 BLE）：另一位队友负责，合并点在 `protocol/` 包；
- 断线自动重连；
- 落盘成 v1 JSONL（`docs/protocol/log-v1.md`），字段映射另做；
- 离线地图瓦片（现在只有经纬度网格示意图）。
