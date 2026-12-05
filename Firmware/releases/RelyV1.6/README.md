# MobiWeave RelyV1.6

仓库里要编译并烧录的目录是 [Firmware/nodes/MobiWeaveRelay](../../nodes/MobiWeaveRelay/)。本文件夹是 RelyV1.6 的版本快照，里面仍保留当时的草图副本。下面的板型和 `MW_NODE_ID` 对这两处源码相同。三份 NVS 转储 `backups/*.bin` 没有放进仓库，校验清单里也没有它们。这一版尚未在实板上烧录或测试。

归档编号 RelyV1.6，内部固件标记 `firmware=1.1.1-phoneframe`。无线仍是 V1 DATA/ACK，CRC、地址、UUID、132 字节载荷上限不变。这一版改的是手机和节点之间的 BLE 字节：手机可以写入一条完整 V1 DATA 提交帧，节点通知手机的也是一条完整 V1 帧。默认链路为 **手机 A ↔ A(1) ↔ C(2) ↔ B(3) ↔ 手机 B**。

本包按源码交付。请在 Arduino 中打开 `Firmware/nodes/MobiWeaveRelay`，按板设置节点号后编译并上传。

## 在 Arduino 里编译烧录

打开工程后，在 `NetworkConfig.h` 里设置 `MW_NODE_ID`，并选对 Flash 容量：A 为 1、16MB，BLE 名是 MobiWeave-A；C 为 2（源码默认）、16MB，关闭 BLE，只负责转发；B 为 3、8MB，BLE 名是 MobiWeave-B。

板型选 **ESP32S3 Dev Module**，其余与现有工程一致：QIO 80MHz、PSRAM Disabled、USB CDC On Boot Disabled、Hardware CDC and JTAG、Default 4MB with spiffs。分区名中的 4MB 是布局名称，16MB/8MB 是芯片容量；本程序不需要用满 Flash。上传时关闭全片擦除，以保留 NVS 里的启动计数。串口日志走 UART0，也就是原来使用的 USB 转串口接口。

建议先烧 C，再烧 A，最后烧 B。每次只连接要烧的那块板，并先关闭占用该端口的串口监视器。打开 Arduino 串口监视器，选 **115200**，输入 `?` 看状态，或按复位看启动日志。版本应为 `firmware=1.1.1-phoneframe`，节点号应分别是 1、2、3。三块板都烧好本包源码后，再开始下面的测试。

## 串口里怎么用

所有应用日志都有 `ms`（本板启动后毫秒）、`log`（日志编号）、`node` 和 `event`。消息事件带 `id=源节点/启动计数/序号`，并打印目的地、本跳地址、下一跳、跳数、年龄、有效期、优先级、`payload=`、`type=`、字节数和本地发送次数。位置消息创建成功时应看到 `payload=8 type=2`。

| 输入 | 作用 |
|---|---|
| `?` | 立即查看配置和状态，不需要换行 |
| `help` | 列出命令 |
| `status` / `config` / `stats` | 完整状态 / 配置 / 累计统计 |
| `routes` | 查看路由；C 到 A/B 的下一跳应为 1/3 |
| `queue` 或 `queue 1` | 每页 8 条缓存，页号 0–31；查看待发、等 ACK、等手机、保留、过期记录 |
| `raw on` / `raw off` | 开/关 UART 原始收发十六进制；默认关闭 |
| `payload on` / `payload off` | 开/关已通过验证的消息内容；默认开启 |
| `stats reset` | 开始新一轮统计；保留消息、重试和去重缓存；日志丢失/UART 错误仍为开机累计值 |
| `send 3 A001 你好` | 在 A 的 USB 串口创建发往 B 的文本，可替代源手机写入 |
| `send 1 B001 收到` | 在 B 的 USB 串口创建发往 A 的文本 |

除 `?` 外，命令都要发送换行；Arduino 选择“新行”或“NL 和 CR”均可。C 是纯中继，输入 `send` 会返回 `NO_IDENTITY`。它不创建消息编号。

每 5 秒自动输出状态、收发计数、重试次数、缓存占用、解析错误、UART 错误和内存情况。连续噪声的解析错误每 250ms 合并一次计数；完整累计值始终能从 `stats` 查看。日志拥塞时会显示 `LOG_OVERFLOW` 和累计丢失/截断数量，不会悄悄把日志丢弃当作正常。

日志可在 Arduino 串口监视器里保存。不要同时让两个程序占用同一端口。

## 第一轮双向测试

1. 三块板分别输入 `?` 和 `routes`，核对节点和版本。C 的 BLE 关闭是正常行为。
2. 手机分别连接 `MobiWeave-A`、`MobiWeave-B`。在 UART 服务中对 TX 特征开启 Notify。协商 MTU，默认 23 放不下一整帧通知。
3. 手机写入有两种，只看前两个字节：
   - 以 `A5 5A` 开头：一条完整 V1 DATA 提交帧。节点检查帧头、版本、类型、长度和 CRC，取出目的节点、载荷类型和载荷。文本样例 45 字节、目的地 3；位置样例 44 字节，纬度 31.2304、经度 121.4737。身份字段可以是 0。
   - 不以 `A5 5A` 开头：仍是 UTF-8 明文，例如 `A1 你好`。类型固定为 1，目的节点用 BLE 目的特征的当前值，不从文本里解析。
4. 也可以在 A 串口发送 `send 3 A001 你好`。串口命令始终是类型 1 文本。先用 20 字节以内的短文本。
5. 按相同 `id` 查看 A → C → B 的日志。手机 B 收到的通知是一条完整 V1 帧，解码后的载荷才是文本或 8 字节位置。反方向用 `B001 收到` 重复一次。

正常正向事件顺序大致如下；旁听事件和周期统计可能穿插出现：

```text
A: MESSAGE_CREATED → DATA_TX → ACK_RX → HOP_CONFIRMED
C: DATA_RX → QUEUED_FOR_FORWARD → ACK_QUEUED → ACK_TX
   → DATA_TX → ACK_RX → HOP_CONFIRMED
B: DATA_RX → QUEUED_FOR_PHONE → ACK_QUEUED → ACK_TX
   → BLE_NOTIFY_QUEUED → BLE_NOTIFY_TX_STATUS
```

`DATA_TX` / `ACK_TX` 表示整帧已提交本机 UART；`HOP_CONFIRMED` 表示下一跳缓存接收已确认；`BLE_NOTIFY_QUEUED` 表示 BLE 栈接受了通知。**这些都不单独证明对方手机界面已显示消息，最终仍以手机收到内容为准。** 发送方重试用尽也不能证明对端绝对没收到，因为 ACK 可能丢失。

通知入队后如果手机立即断开，程序无法仅凭 Notify 判断手机应用是否已处理它；没有应用层回执时不会把不确定结果自动变成“最终送达”。

| BLE 接口 | UUID |
|---|---|
| UART 服务 | `6e400001-b5a3-f393-e0a9-e50e24dcca9e` |
| RX（写入） | `6e400002-b5a3-f393-e0a9-e50e24dcca9e` |
| TX（通知） | `6e400003-b5a3-f393-e0a9-e50e24dcca9e` |
| 目的节点（两字节小端读写） | `a1270001-6fab-41a9-bcf1-e8a137970001` |

一条消息的载荷最多 132 **字节**。中文按 UTF-8 计字节。BLE 写入缓冲是整帧上限 168 字节；更长的写入在 GATT 层拒绝。133–168 字节的明文会在创建消息时以 `BAD_LENGTH` 拒绝。以 `A5 5A` 开头但不合法的帧也拒绝，不会改走明文。

发给手机的通知是完整 V1 帧，不是裸载荷。ATT 能带的字节数是 MTU − 3，要比的是整帧长度。一字节文本的通知也有 37 字节，所以 MTU 23 一定会 `MTU_TOO_SMALL`。132 字节载荷的帧长是 168，需要 MTU ≥ 171。断开或未订阅、MTU 太小时，目的板在有效期内保留消息并显示具体等待原因，条件恢复后再提交通知。重连后重新开启 Notify。手机提交帧里的 priority 不采用，节点自己填身份、60 秒有效期和跳数上限。

## 异常测试和判读

完整操作表见 [测试步骤](docs/测试步骤.md)，事件含义见 [串口事件说明](docs/串口事件说明.md)。建议每轮使用新的文本序号，测试前保存三块板 `status`，然后执行 `stats reset`；测试后保存 `stats`。

- C 暂停工作：源板最多首发 + 2 次重传，然后 `RETRY_LIMIT`。恢复 C 后发送一条新消息。
- 接收手机断连/关闭 Notify：B 的无线 ACK 仍可成功；串口显示 `DISCONNECTED` 或 `NOT_SUBSCRIBED`。60 秒内恢复，检查手机得到一份通知。
- 双端同时发送：查看重试和 `CHANNEL_DEFER`，确认内容/编号没有串线。
- 连续消息：先间隔 2 秒，再逐步缩短；查看 `ACTIVE_QUEUE_FULL`、`CACHE_FULL`、`BUSY`、超时和日志丢失。UART 9600 不是 LoRa 空中速率，不能用它直接推断空口容量。

## 已验证范围与边界

见 [验证与审核记录](validation/验证与审核记录.md)。RelyV1.6 在 PC 上重新跑了 23 组主机测试，包含两条手机提交样例、明文路径和“通知是完整 V1 帧”。2026-12-04 的三板编译和烧录脚本结果只属于 RelyV1.5。BLE 栈、NVS 实际写入和空口物理行为仍需在 Arduino 编译烧录后于板上验证。

本版保持静态路由、每跳 ACK 和 RAM 缓存；掉电丢失待发/去重记录，不能断电续传，也没有端到端送达回执。固定超时、退避与旁听等待是可调参数，不是对任何空中速率/干扰都保证送达的承诺。程序不会改写 LoRa 模块参数，也不会自动发送 AT 命令或测试消息。

## 源码与复现

- 源码：`Firmware/nodes/MobiWeaveRelay/MobiWeaveRelay.ino`。在 Arduino IDE 中编译时，在 `NetworkConfig.h` 设置 A=1、C=2、B=3，并按各板选择 Flash 容量；默认源码为 C。
- 行为参数：`TimingConfig.h`；32 条活动消息、256 条完整缓存记录、16 条 ACK 队列；源消息有效期 60 秒；ACK 等待 2500ms；首发加重传共 3 次。
- 编译：ESP32 **3.3.4**，使用内置 NimBLE，无第三方 BLE 库。`tools/build.ps1` 为三块板自动设置角色；源码和构建目录临时放入英文路径以兼容 Windows 工具链。
- 本地模拟：`tools/test.ps1`，需要 C++17 编译器，默认使用本机 CodeBlocks 的 MinGW。
- 校验：`manifest.json`、`SHA256SUMS.txt`；源码修改后请重新生成清单。
