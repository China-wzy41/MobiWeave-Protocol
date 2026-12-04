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

## 四、还没定的一件事：手机 ↔ 节点这一段怎么传

协议文档冻结的是**空口（LoRa）**帧格式；串口那节写了半帧/多帧的解析规则。
但**手机经 BLE 连本机节点**这一段，目前板端跑的是 `Lora_BLE_Bridge`（裸字节透传），
还没有把 V1 帧接进 BLE 侧。两条路：

- **A 路（推荐）**：节点在 BLE 侧也走 V1 帧 —— 手机发什么、节点原样进 LoRa；
  App 现在就是按这条实现的（发/收都是完整 V1 帧，一帧一次写入）。
- **B 路**：BLE 只当文本管道，V1 只在节点之间用 —— 那 App 里的 `MwFrameCodec`
  只在"解析节点回传的字节"时用，发送侧要改成纯文本。

**在 A 路落地前，App 的发送按钮不会真发东西出去**（`发送` Tab 还是占位）。

## 五、本阶段没做的

- 发送侧（取本机坐标 → 组帧 → 写 BLE）：另一位队友负责，合并点在 `protocol/` 包；
- 断线自动重连；
- 落盘成 v1 JSONL（`docs/protocol/log-v1.md`），字段映射另做；
- 离线地图瓦片（现在只有经纬度网格示意图）。
