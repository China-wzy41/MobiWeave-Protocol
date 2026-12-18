# MobiWeave RV2.0 板端程序

**在 Arduino IDE 打开 [MobiWeaveV2.ino](MobiWeaveV2.ino)。** 同一套代码烧到所有节点，队长和队员通过蓝牙写入配置。每块板都可以连手机、收发消息和转发。

12 月 17 日，A、B 板双向群聊收发通过。C 板复位后无法正常启动 RV2.0。双方手机的保存回执待补验。详见[测试记录](docs/Verification.md)。

![一条消息怎么走](docs/MobiWeave-V2.png)

依据 [V2 协议草案](../../../docs/protocol/protocol-v2-draft.md)，本次校验使用 [933d0bc](https://github.com/China-wzy41/MobiWeave-Protocol/blob/933d0bc9dbc6995a77ea166442c7cc5f0828f7bc/docs/protocol/protocol-v2-draft.md) 中的样例。业务能力为 `02`。位置和集合点均为 16 字节，保留原始 Unix 毫秒时间戳。旧版 8 字节坐标、V1 整帧和裸文本不能提交。

## 第一次烧录

1. 保留草图文件夹和同目录的全部源文件。Arduino IDE 2.x 的「其他开发板管理器地址」加入 `https://espressif.github.io/arduino-esp32/package_esp32_index.json`。开发板管理器安装 Espressif Systems 的 **esp32 3.3.4**。使用板卡包内置 NimBLE，无需安装第三方蓝牙库。
2. 选择 **ESP32S3 Dev Module**，按模组丝印选下面一行。两种板都选 QIO 80MHz、OPI PSRAM、Hardware CDC and JTAG、Upload Mode 为 UART0 / Hardware CDC。若已有适用的 Flash 模式，以板商资料和实板记录为准。

| 模组 | Flash Size | Partition Scheme |
|---|---|---|
| N8R8 | 8MB | 8M with spiffs (3MB APP/1.5MB SPIFFS) |
| N16R8 | 16MB | 16M Flash (3MB APP/9.9MB FATFS) |

3. 使用 USB 转串口时，USB CDC On Boot 选 **Disabled**。使用原生 USB 看日志时改 **Enabled** 后重新编译。选择正确串口，保持 Erase All Flash Before Sketch Upload 为 **Disabled**，点击「验证」「上传」。卡在 Connecting 时按住 BOOT，点一下 RST/EN 后松开 BOOT。上传完成再复位。
4. 调试串口设 **115200**，开机可见 16 位出厂号、`MobiWeave-xxxxxx`、`BOOT` 和 `ADVERTISING`。输入单字符 `?` 查询节点、配组状态、连接、队列、邻居、下一跳及可用内存。广播名后六位只方便找板，认板要读全设备号。

**不要为换组或换手机执行全片擦除。** 全擦除会丢失启动计数、组配置和系统配对，可能造成消息键复用。若确已擦除，请用新组号重新建组，或由领队分配从未用过的新节点号。

## 接线与按键

| ESP32-S3 | DX-LR22-433T22D 或用途 |
|---|---|
| GPIO17 TX | 模块 RXD |
| GPIO18 RX | 模块 TXD |
| GND | 与模块和供电共地 |
| GPIO0 BOOT | 运行时短按批准，长按切换配置模式 |
| GPIO48 | 可选 WS2812 指示灯，板型不同时见 `BoardPins.h` |

沿用仓库的 3.3 V UART 逻辑、9600 8N1 和透传模式。确认模块供电符合手册、已接匹配天线、各板无线配置相同、单包至少支持 168 字节，建议 230 字节，关闭末尾 RSSI 字节。固件不会发送 AT 命令或改动频点、功率。实际发射前确认当地频段、用途及发射限制。没有 AUX 反馈，调度间隔需实测。

- 空白板上电自动开放配置。已经配组的板长按 BOOT **约 3 秒后松开**，可进入或退出。配置中暂停组内业务，合法配置操作会刷新 120 秒空闲计时。退出后重新读回、绑定、订阅并同步。运行时按 BOOT 请勿同时复位。
- 首次配对时核对手机和串口显示的六位数字，按手机提示确认，30 秒内短按 BOOT 一次。初次登记手机 UUID 还要再短按确认一次，随后手机重写同一 UUID。完整顺序和示例在 [联调卡](docs/Bringup.md)。每次只批准当前这台手机。无显示屏的板建议在可看串口时完成首次配对，无法比对数字时无法验证配对对象。
- 默认指示灯蓝色为配置，绿色为业务，紫色为空白且已退出配置，黄色闪烁为配对，青色闪烁为登记或管理授权，红色提示启动异常或初始化中。亮灯需要板子确有对应 RGB，若在 GPIO38 请修改 `BoardPins.h` 的 `Rgb`，没有时填 `-1`。以串口为准。
- **维护操作**仅在配置模式下，持续按住 BOOT 至少 12 秒再松开，撤销本机所有手机授权并尝试移除全部系统配对，保留组号、节点号、角色和启动计数。板子将重启，RAM 收件箱清空。手机端也要忘记此设备并重新配对。此操作只用于换机、配对表满或密钥失配。日常使用按 3 秒即可。

## 交付范围

| 功能 | 板端完成的工作 |
|---|---|
| 组与身份 | 校验并保存 12 字节配置、核对旧组号再清除、按蓝牙配对登记终端 UUID，源节点为所有手机统一分配消息键 |
| 聊天与公告 | 群聊本地回显及限跳广播，私聊按目标 UUID 投递，终端名、组名、普通位置、集合点按 V2 校验并传递 |
| 网络 | 从同组合法流量学习邻居和回程，按代价选路，未知路线用限跳广播，逐跳单播支持 ACK、超时、退避、重试和去重 |
| 补收 | 每板最近 32 条，最多 10 分钟，断电或清组清空。每台手机有独立游标和收件回执 |
| 容量 | 该板卡包支持 3 条同时连接、3 个系统配对名额，包含用于配置的手机。协议地址范围不能代表同时在线实测规模 |

领队 App 负责生成并永久作废组号、成员表、停用删除的节点号和离线待清除清单。手机端负责终端名称及版本、默认群聊和会话、消息入库、位置采样时间、历史标记、地图与指南针。旧板离线时不能被远程清除，仍持有旧组配置的板可能彼此通信。

**使用边界**　无线广播尽力传递。单播 ACK 只确认当前一跳，发送方没有对方手机已保存的端到端证明。私聊限制手机交付对象，V2 空口载荷仍为明文，组号与角色无法提供空口身份认证。请先用模拟位置和测试文本做联调。

## 按需要查阅

- [配组、绑定、发送首条消息与实板检查](docs/Bringup.md)
- [源码导读、路由算法和参数](docs/Design.md)
- [编译与测试记录](docs/Verification.md)
- [原始协议和全部字段](../../../docs/protocol/protocol-v2-draft.md)

## 在仓库根目录复现

主机测试使用 Python 3 和 g++，Linux 默认打开 ASan 与 UBSan。编译板端需要 Arduino CLI 和 esp32 3.3.4。两个板型分别输出到 `Firmware/build/MobiWeaveV2/8M` 和 `16M`，完成两次编译后可校验镜像。

```bash
bash Firmware/tests/host-v2/test.sh
bash Firmware/nodes/MobiWeaveV2/tools/build.sh 8
bash Firmware/nodes/MobiWeaveV2/tools/build.sh 16
python3 Firmware/nodes/MobiWeaveV2/tools/check_images.py
```

使用 Arduino IDE 的「上传」或 Arduino CLI 对应板型的上传操作。请勿把整个 merged.bin 写到需要保留 NVS 的设备。
