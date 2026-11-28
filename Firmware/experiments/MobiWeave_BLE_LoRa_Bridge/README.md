# 本次修订说明（subscription-fix-v1）

此版本补上板卡包内置 NimBLE 后端的 onSubscribe 回调；Bluedroid 后端保留 CCCD 写入回调并增加日志。NimBLE 下不再手动添加 BLE2902，也不在连接时调用 setNotifications(false)，因为该后端此方法会修改特征属性。

**2026-11-28（北京时间）实验台：** subscription-fix-v1 已在实物上跑过短文字路径：手机—BLE—ESP—LoRa—LoRa—ESP—手机，后端为 NimBLE。串口出现 `[READY] ... esp32 core 3.3.4` 和 `[BLE_BACKEND] NimBLE; subscription-fix-v1`。用户报告用 nRF Connect 完成了双向收发，手机上能看到对方的短文字。开启 Notify 后，板端出现 `[BLE_SUBSCRIBE] ... notify=1`，随后 `subscribed=1`。

这次交接归档的两张串口截图大约相隔 2 分钟。COM10 是 `seq=1` 的 `[BLE_RX->UART_TX] ... LOCAL_ONLY`，COM14 是 `seq=2` 的 `[LORA_RX] ... CRC_OK`。两张图不能当作同一条消息的两端记录。`LOCAL_ONLY` 表示本机 UART 写出。对端 `[LORA_RX]` 且 `CRC_OK` 才是这条空口帧到达的板端证据。`[BLE_NOTIFY_ATTEMPT]` 是通知尝试；手机是否显示，以用户当次结论为准。原文和截图见 [工程日志](../../../docs/ProjectLog/A_wzy/2026-11-28-手机BLE与LoRa短文字桥接测试.md)。

第 7 节里的程序字节数仍是原版编译记录。这次没有对 subscription-fix-v1 重测那些数字。第 6 节里本次交接没有证据的检查仍然待做。载荷仍是 1～20 个可打印 ASCII 字节。

两板分别配置 A/B 后上传。启动应显示 BLE_BACKEND，开启通知应显示 BLE_SUBSCRIBE 和 subscribed=1。2026-11-28 的两张截图里，这一预期在 NimBLE 上出现过。若后端是 Bluedroid 而仍没有订阅日志，请提供完整启动与重新连接日志，不能把 NimBLE 兼容性问题直接认定为该板的根因。

---

# 两手机 BLE ↔ ESP32-S3 ↔ LoRa 桥接测试

这是供实验台使用的最小短文字桥接固件。安卓和 iPhone 各通过 nRF Connect 连接自己的节点，两套 DX-LR22-433T22D 通过 LoRa 互传。两块 ESP32 使用同一套源码，只改节点编号。手机收到的通知只来自远端 LoRa 数据，不做本地回显，也不再发送旧 BLE 示例的周期计数。

```text
安卓 nRF Connect                         iPhone nRF Connect
       ↕ BLE                                    ↕ BLE
  MobiWeave-A                              MobiWeave-B
   ESP32-S3                                  ESP32-S3
       ↕ UART 9600/8N1                           ↕ UART 9600/8N1
    LoRa A  ←──────────── LoRa 无线 ───────────→ LoRa B
```

状态：subscription-fix-v1 已于 2026-11-28 在实验台上做过短文字的手机—BLE—ESP—LoRa—LoRa—ESP—手机（NimBLE）。用户报告双向收发和手机显示已经完成。归档的两张串口不是同一序号的一对，第 6 节其余检查仍待做。原版曾通过 esp32 3.3.4 的 A/B 两种配置编译和主机端帧解析测试；那些字节数不自动等于本修订。这里的 `@B1` 帧是独立的实验封装，不替代 [MobiWeave v1 协议与日志](../../../docs/protocol/README.md)，也不与原来的裸透传程序互通；A、B 必须都烧本固件。这次实验台记录不包含确认、重试、去重、转发或多跳。

## 1. 开始之前

- 两块能稳定启动的 ESP32-S3；两套 DX-LR22-433T22D 和匹配天线；安卓、iPhone 各一部。
- 两手机安装 nRF Connect for Mobile，允许蓝牙权限；安卓如要求附近设备／定位权限，按系统要求授予。先保持 App 在前台。
- Arduino IDE 安装 **Espressif Systems 的 esp32 3.3.4**；使用板卡包自带的 BLE 库，不额外安装旧版“ESP32 BLE Arduino”。本项目没有使用 NimBLE-Arduino。
- 保存此前成功的板卡菜单、LoRa 参数和旧固件，以便回退。本次不改原有 AT 测试草图。
- **两个模块必须已处于透明传输的数据模式**，不能停在 AT 模式或定点传输模式；双方信道、LEVEL、密钥及其他互通参数要一致，UART 为 9600/8N1。使用此前已核对能互通的配置，并保存读回记录。
- **要求 `DRSSI=0`**，不在串口负载后附加 RSSI。此前若开启过，须先通过独立 AT 配置流程关闭、重启并复核。本桥接不分析附加 RSSI/SNR，不自动发 AT 或改变射频参数。
- 本固件**不驱动 M0/M1，也不读取 AUX**。最小接法沿用早期 `SWITCH=0`、M0/M1 不接的模式控制方式；不能用 `MODE:0` 推断 `SWITCH`。如果你的现有装置已切换到 `SWITCH=1` 引脚控制，必须先确保 M0/M1 由符合模块要求的外部电平保持在正常传输状态，不能依赖被本固件替换的旧程序继续驱动，更不能让输入悬空。不确认当前模式控制方式时先核对模块配置和接线。
- 天线在模块上电前接好。射频参数和测试用途按 [项目硬件说明](../../hardware/硬件清单与接线.md) 与 [现行计划](../../../docs/planning/长期计划.md) 核对；历史出厂 22 dBm／LEVEL2／信道00 不等于本次可用或合规结论。外场测试仍需完成项目规定的无线电核对。

## 2. 每块板的接线

| LoRa / 供电 | 接到哪里 |
|---|---|
| 模块 TXD | ESP32 GPIO18（UART RX） |
| 模块 RXD | ESP32 GPIO17（UART TX） |
| 模块 GND | ESP32 GND、独立电源 GND，共地 |
| 模块 VCC | 此前验证过的 PJ15 独立 5V 或合适的独立 5V 电源 |
| ESP32 | 自己的 USB 供电、烧录和串口日志 |
| PJ15 TX/RX | 断开，不与 ESP32 同时驱动模块 |
| M0/M1/AUX | 本固件不控制；必须满足上一节的模式前提 |

不要并联两路 5V 输出，不把 5V 接到 UART 信号脚，不用开发板 3V3 给 LoRa 供电。接线依据 [成功板记录](../../hardware/2026-11-17-ESP32-LoRa成功板记录.md)。

2026-11-28 用户报告：实验台上一块 PJ15 同时给两只 LoRa 模块供电，短文字测试能够进行。这只是当次实验台观察，不是量产供电设计。不要把 ESP 的 5V 和 LoRa 的 5V 正极接在一起。

## 3. 烧录 A、B 两块板

1. 保持 `MobiWeave_BLE_LoRa_Bridge.ino` 和 `BridgeProtocol.h` 在同一个 `MobiWeave_BLE_LoRa_Bridge` 文件夹里，用 Arduino IDE 打开 `.ino`。不能只下载 `.ino` 而遗漏头文件。
2. A 板保留文件开头的 `#define BRIDGE_NODE_ID 'A'`，上传后广播名为 **MobiWeave-A**。
3. 给 B 板上传前，将这一行改成 `#define BRIDGE_NODE_ID 'B'`，广播名为 **MobiWeave-B**。只需修改编号，A/B 的 BLE UUID 完全相同。
4. 选 `ESP32S3 Dev Module`，Flash Size 按屏蔽罩/已核验容量选择；N16R8 为 16MB、N8R8 为 8MB，R8 的 PSRAM 为 OPI PSRAM，不是 OPI Flash。优先保留已验证能启动的板卡设置。
5. 16MB 板可用 `16M Flash (3MB APP/9.9MB FATFS)`，8MB 板可用 `8M with spiffs (3MB APP/1.5MB SPIFFS)`。选项用于提供足够程序空间；代码不使用文件系统、PSRAM 缓存或 OTA。
6. USB 转串口口（如 COM／USB-ISP）对应 `USB CDC On Boot: Disabled`；原生 USB 口对应 `Enabled`。电脑串口监视器 **115200**。完整背景见 [开发环境与烧录](../../hardware/开发环境与烧录.md)。
7. 上传后复位，串口应显示 `[READY] MobiWeave-A` 或 `MobiWeave-B` 及配置提示。只上电不会自动发 LoRa 数据；手机写入有效消息后才会发送。

## 4. 两部手机互传

三个 UUID 的共同后缀都是 `-B5A3-F393-E0A9-E50E24DCCA9E`：

| UUID 前段 | 功能 | 手机操作 |
|---|---|---|
| `6E400001` | UART 服务 | 展开 |
| `6E400003` | 板端 TX，Notify | **两部手机都先开启通知订阅** |
| `6E400002` | 板端 RX，Write | 按文本／UTF-8 写入；选择 Write with response（如有选项） |

1. 安卓连接 **MobiWeave-A**，iPhone 连接 **MobiWeave-B**，各自打开 `…003` 的通知。串口应显示 `connected=1 subscribed=1`。安卓和 iPhone 角色也可对调。
2. 安卓向 `…002` 写入 **`A001 hello`**，不添加 CR/LF。A 串口应记录 `[BLE_RX->UART_TX]`；B 串口应出现 `[LORA_RX] ... CRC_OK` 和 `[BLE_NOTIFY_ATTEMPT]`；iPhone 的 `…003` 接收值应为 `A001 hello`。
3. iPhone 向 `…002` 写入 **`B001 hello`**，安卓应收到相同文本，日志方向相反。
4. 将接收显示格式设为文本／UTF-8。每条仅支持 **1～20 个可打印 ASCII 字节**（英文、数字、空格、常见英文标点）。不支持中文、表情、二进制、换行、空消息和超长消息；这些输入整条丢弃，原因在串口打印。
5. **轮流发送，等对方看见再回，建议每次间隔至少 2 秒。** 固件只限制本机两次 UART 提交至少相隔 1.5 秒，这不是实测空口时间，也不是 AUX 忙闲检测；不保证两端同时发时无碰撞。
6. GATT 写入成功提示只表示 BLE 层完成写操作，不能证明本固件接受、LoRa 发射完成或对方收到；以接收端手机显示和两端串口对应日志为验收依据。序号出现在串口，手机只显示原始短文字，因此建议正文保留 `A001`／`B001` 这样的人工测试编号。

2026-11-28 归档串口里的正文是 `hello`，不是上面的 `A001 hello`／`B001 hello`。下一轮仍按带人工编号的步骤做。那两张截图也不是同一序号的收发配对。

**这里没有旧示例的每秒计数通知。** 未经远端 LoRa 收到有效消息时，手机的接收值不变化是正常的。`PING 1`、`STREAM OFF` 等在本固件中只是普通文字，会发到另一节点，不是本地控制命令。

## 5. 日志和失败定位

下列日志是程序会打印的格式。2026-11-28 的截图里出现过同类行，正文是 `hello`。COM10 的 `seq=1` 与 COM14 的 `seq=2` 不是同一条。下面示例里的 `A001 hello` 和同一 `seq=1` 仍然只是操作说明，不要把示例编号当成已经归档的实测配对。

```text
[BLE] connected=1 subscribed=1 session=2
[BLE_RX->UART_TX] node=A seq=1 text="A001 hello" bytes=41/41 LOCAL_ONLY
[LORA_RX] from=A seq=1 text="A001 hello" CRC_OK
[BLE_NOTIFY_ATTEMPT] from=A seq=1 text="A001 hello" (verify on phone)
```

| 现象／日志 | 含义与检查方向 |
|---|---|
| 搜不到设备 | 查板子是否启动、手机蓝牙权限、是否已经连接了另一部手机；核对串口 READY 名称 |
| 扫到旧的 `UART Service` 或收到计数 | 仍在运行旧示例，检查烧录端口和板子 |
| `bad_input` | 不是 1～20 字节的可打印 ASCII，常见为 App 自动加换行、中文或超长输入 |
| `not_subscribed` | 本机手机尚未连接并订阅 TX；本版要求先开 Notify 才接收手机写入 |
| `tx_queue_full` | 本机待发队列已满，最新消息被拒绝；降低发送频率 |
| A 有 `UART_TX`，B 没有 `UART_RX_BYTES` | 查 UART 接线/共地、LoRa 电源、模式、天线和双方无线参数；UART_TX 只是本地 UART 接受字节 |
| 有 `UART_RX_BYTES`，但没有 `LORA_RX` | 串口有字节但不是完整有效帧，查另一块是否也烧本固件、9600/8N1、透明模式和 DRSSI=0；AT 输出不会当成聊天内容 |
| `malformed/oversize/CRC` 或 `partial-frame timeout` | 帧损坏、过长、丢字节或半帧超时，本帧未交给手机 |
| `own node ID` | 两块都配置成 A 或都配置成 B，或存在本地 UART 回环；改成 A/B 各一块 |
| B 有 `LORA_RX`，提示 `phone disconnected or Notify off` | B 手机未就绪，收到的文字被丢弃，不离线保存 |
| 有 `BLE_NOTIFY_ATTEMPT`，手机无显示 | 这只是调用通知的记录；检查订阅、App 前台状态、显示格式和断连情况，不能据此认定手机已收到 |
| `old session or expired` | 连接／订阅状态改变或消息排队超过 10 秒，旧消息被丢弃 |

上行、下行队列各最多 4 条；队满丢弃最新消息，不覆盖旧消息。连接或订阅改变会使旧队列项失效。收到远端消息后不会再次通过 LoRa 发回，避免互相回环。断开后固件恢复广播，需要手机重新连接并开启通知；不实现手机端自动重连。已提交给 UART 或 BLE 栈的内容无法撤回。

## 6. 验收步骤（下列各项本次交接仍待做）

2026-11-28 的范围是：用户报告的短文字双向，加上两张序号不同的串口截图。下面这些检查没有出现在这次交接里，保持未完成：

- 记录 A/B 板标签、烧录配置、模块参数、供电和手机/App 版本。
- A→B 发 `A001 hello` 至 `A010 hello`，每条由对方手机确认后再发下一条；然后反向发 `B001 hello` 至 `B010 hello`。保存两端串口及手机日志，记录缺失、重复或错误。
- 断开 B 手机，A 发一条新编号消息；B 应只记收到后丢弃。B 重连、重新订阅后不应补发那条离线消息，再发一条新编号验证恢复。
- 验证 20 字节可发送、21 字节/空值/中文/换行被拒绝，不能把输入拒绝误认为射频丢包。
- **确认经过 LoRa：**断电后断开其中一个 LoRa 的供电或 UART，再恢复 ESP 的 BLE 连接，发送新编号短消息，另一部手机不应收到该新消息。接回 LoRa 后再恢复验证。不要带电拔天线作为负测试。
- 距离、碰撞、后台、吞吐、耗电、长期运行和外场另外验收。2026-11-28 的近距短文字不代替这些项。本版没有自动 ACK、重试、去重、存储携带转发或多跳，也未启用 BLE 配对加密/应用身份验证。

## 7. 帧格式与软件检查

本次软件检查结果来自原版。下表的字节数没有在 subscription-fix-v1 上重测，也不能代替 2026-11-28 的实验台记录：

| 检查 | 结果 |
|---|---|
| A：16MB Flash、OPI PSRAM、USB CDC Disabled | 编译通过；程序 610959 字节，静态 RAM 32908 字节 |
| B：8MB Flash、OPI PSRAM、USB CDC Enabled | 编译通过；程序 642919 字节，静态 RAM 33480 字节 |
| 主机端测试，启用 AddressSanitizer/UndefinedBehaviorSanitizer | 通过标准 CRC 向量、2000 次编码解码、所有分片切点、连续帧、单字节损坏、超时/时钟回绕、超长输入、语义拒绝和 200000 字节噪声后的恢复测试 |

编译工具为 Arduino CLI 1.3.1，板卡包 esp32 3.3.4。上表是原版的编译和主机测试。2026-11-28 的实验台已经看到 NimBLE 订阅回调，以及 COM14 上一条 `from=A seq=2` 的 `LORA_RX` `CRC_OK`。这条和 COM10 上 `seq=1` 的 `LOCAL_ONLY` 不是同一条消息。第 6 节列出的成套检查仍然待做。手机显示以用户当次结论为准。

手机写入的是文本，固件自动编码成下面的 UART 帧，手机不用手工填写头或 CRC：

```text
@B1|<A或B>|<8位大写十六进制序号>|<文本字节的大写HEX>|<4位CRC>\n
```

- CRC 为 CRC-16/CCITT-FALSE，初值 0xFFFF、多项式 0x1021、不反射、无末尾异或，覆盖从 `@` 到文本 HEX 末尾，不包括最后的 `|CRC\n`。这是实验完整性检查，不是加密认证。
- 序号从本次启动的 1 开始，32 位自然回绕，仅辅助日志对照，不是全局消息 ID，不做去重。
- 20 字节正文最多编码为 61 字节 UART 帧。HEX 编码避免正文中的换行、分隔符和 `+++` 被误当作帧边界或模块命令。帧解析能处理 UART 分片及连续多帧，最多保存 60 字节（不含 LF），2 秒没有新字节则丢弃半帧；新 `@` 可重新同步。该超时是本测试配置，不是模块规格保证。
- LoRa 内部分包不等于应用帧边界，必须保持串口字节次序且 DRSSI=0；缓慢分段超过本超时会丢帧。

在仓库根目录运行主机端测试：

```sh
g++ -std=c++11 -Wall -Wextra -Werror -fsanitize=address,undefined \
  -fno-omit-frame-pointer -g Firmware/tests/ble_lora_bridge_protocol_test.cpp \
  -o /tmp/mw-bridge-protocol-test
/tmp/mw-bridge-protocol-test
```

Arduino CLI 编译示例（先安装 `esp32:esp32@3.3.4`；本机 Arduino 目录按实际安装配置）：

```sh
arduino-cli compile \
  --fqbn esp32:esp32:esp32s3:FlashSize=16M,PartitionScheme=app3M_fat9M_16MB,PSRAM=opi,CDCOnBoot=default \
  Firmware/experiments/MobiWeave_BLE_LoRa_Bridge

# 数字 66 是字符 B；用户在 IDE 中直接改为 'B' 即可。
arduino-cli compile --build-property 'compiler.cpp.extra_flags=-DBRIDGE_NODE_ID=66' \
  --fqbn esp32:esp32:esp32s3:FlashSize=8M,PartitionScheme=default_8MB,PSRAM=opi,CDCOnBoot=cdc \
  Firmware/experiments/MobiWeave_BLE_LoRa_Bridge
```

编译不能代替实物验证。源码测试与无线测试记录要分开存放，原始实验日志按 `Tests/raw/<run_id>/` 归档。2026-11-28 的两张串口截图在 [Tests/raw/2026-11-28-ble-lora-phone-short-text](../../../Tests/raw/2026-11-28-ble-lora-phone-short-text/README.md)。

这次入库的源文件是 `MobiWeave_BLE_LoRa_Bridge.ino`、`BridgeProtocol.h`、本 README 和 `VALIDATION.txt`。上面命令里的 `Firmware/tests/ble_lora_bridge_protocol_test.cpp` 不在这次包里，仓库里目前也没有这个文件。那条命令保留为原版记录，不能把它当成已经随本修订提交的测试。
