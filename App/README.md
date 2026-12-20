# MobiWeave 手机端（Android）

接收 ESP32 经 **BLE** 送来的位置和短文字显示在手机上；**V2 固件按 V2 协议走，旧固件仍走 V1 兼容路径**。

> **工程位置：`D:\MobiWeaveApp`**（纯英文路径，原因见文末「路径必须纯英文」）。
> 现状（2026-12-17）：**V2 协议（`docs/protocol/protocol-v2-draft.md`）协议层与 BLE 层已实现，94 项单测全过**；
> 连接后先读能力特征 `A127…0006`：`0x02` 走 V2，否则回退 V1；配置页也可手动强制 V1/V2。
> 真机只验过 V1（12-12 双向位置/文字通过）；**V2 固件还没落地，V2 这条只在单测与字节样例层验证过**。

## V2 支持了什么（2026-12-17）

- **帧与载荷**：`V2FrameCodec`（A5 5A 02 / DATA 52 字节固定 / ACK 23）、类型 1 文本、
  类型 2 位置与类型 3 集合点（都是 **16 字节：8 字节坐标 + 8 字节 Unix 毫秒时间戳**）、
  类型 4 终端名、类型 5 组名、类型 6 私聊。样例对照 `protocol-v2-draft.md` 第 6 节逐字节校验。
- **BLE 业务封装**：6 字节分片头（transfer_id / total_len / offset）+ 01 SUBMIT / 02 SUBMIT_RESULT /
  04 INBOX_SYNC / 05 INBOX_ITEM / 06 INBOX_ACK / 07 INBOX_STATUS。
- **配置特征**：`A127…0002` 组配置（12 字节，读回**整字节比对**才算保存）、`…0003` 设备号、
  `…0004` 清除组配置、`…0005` 绑定终端、`…0006` 能力版本。
- **终端号**：首次运行生成 UUID v4 并持久保存；收件箱游标按 (组号, 设备号, 终端号) 分开持久化（存 SQLite，与消息入库同一个事务）。
- **私聊**：类型 6，`privMessages` 会话列表 + 「私聊」页；需要对方在类型 4 名称公告里报过节点号。
- **协议模式切换**（2026-12-20）：配置页可选 自动 / V1 / V2；自动按能力特征 0006 判断，强制模式会持久保存并在已连接时立刻重新识别。
- **配对与绑定**（2026-12-19）：连上 V2 板先确认系统配对（6 位数字比对，30 秒内短按板上 BOOT）；首次绑定/授权被拒时自动重试 8 次（每 3 秒），并提示短按 BOOT。
- **公告**（2026-12-19）：连接后自动发布本机终端名（类型 4）；队长发布组名（类型 5）；改名后版本 +1，重连原样重发。
- **发送**：位置带 `sampled_at_ms`（手动坐标填 0 = 未知），集合点带发布时间且只有队长能发；
  等 `SUBMIT_RESULT` 才算"已提交"，不再把 GATT 写成功当成功。

## 已验证什么

```
gradlew.bat test           → 99 项通过（V1 编解码 16 + 分帧 7 + 交叉验证 6 + 提交帧 11 + 设备过滤 6
                              + V2 帧/载荷 11 + V2 BLE 记录与分片 10 + 存储 9 + 导出 9 + 组配置 8 + 顺序 4 + 终端号 2）
gradlew.bat assembleDebug  → app-debug.apk，16.28 MB
```

没验证：V2 真机链路（RV2.0 固件已发布，待实板联调）、V2 收件箱补收、私聊、组名/终端名公告的实机表现；配对/绑定自动重试也只有编译与单测层验证。

## 和协议的关系（重要）

2026-12-01 起，仓库 `docs/protocol/` 里已经有冻结的协议 V1 和位置载荷定义，本工程按它实现：

```
A5 5A | version | frame_type | body_length(LE) | body | crc16(LE)
CRC-16/IBM-3740，覆盖 version..body
DATA 正文 28 字节固定 + 载荷（≤132），整帧 36–168
payload_type 1 = UTF-8 文本，2 = 8 字节经纬度（lat_e7/lon_e7，int32 小端）
```

对照表、字段偏移、以及"哪一段还没定"全写在 [`docs/v1-frame-in-app.md`](docs/v1-frame-in-app.md)。

单测里有一条就是协议文档给的编码样例：纬度 31.2304 / 经度 121.4737 → `80 61 9D 12 68 6A 67 48`。

另外 4 条是**交叉验证**：用 main 上的参考实现 `tools/mwframe.py` 造出 DATA / ACK / 中文文字三帧的十六进制，
断言我的编码结果与它**逐字节相同**、解析结果一致。两套实现互通，不是自说自话。

## 界面上的三条硬规则

1. **采样时间是推算的**：协议没有绝对时钟，只有 `age_ms`。界面写「采样 hh:mm:ss（推算）」，没有 `age_ms` 就写「未知」；
2. **过期 = 历史位置**：`age_ms` 超过 `lifetime_ms` 的点变灰并标「历史位置」，不当当前有效；
3. **本跳 ≠ 送达**：收到 ACK 只写「本跳确认 · 只代表节点收到了」。

地图右下角常驻「示意图 · 不是实测底图」。

## 本机环境（2026-12-01 装好）

| 东西 | 位置 | 备注 |
|---|---|---|
| Android Studio | `C:\Program Files\Android\Android Studio` | 2026.2.2.11，自带 JDK 25 |
| Android SDK | `D:\AndroidSdk` | platform 35、build-tools 35/34 |
| JDK（构建用） | `D:\jdk21` | Temurin 21.0.13.1 |
| Gradle | 工程内 `gradlew` | 8.9，发行包走腾讯镜像 |

**Android Studio 第一次打开要改一处**：`Settings → Build Tools → Gradle → Gradle JDK` 选 `D:\jdk21`
（AS 自带的 JDK 25，Gradle 8.9 不支持）。命令行已配好：用户级 `~/.gradle/gradle.properties`
写了 `org.gradle.java.home`，环境变量有 `JAVA_HOME` / `ANDROID_HOME`。

## 目录

```
App/
  docs/v1-frame-in-app.md      协议对照与未定事项
  app/src/main/java/com/mobiweave/phone/
    protocol/MwFrame.kt          帧模型、常量、消息编号
    protocol/MwCrc16.kt          CRC-16/IBM-3740
    protocol/MwFrameCodec.kt     单帧编解码 + 合法性检查
    protocol/MwFrameAssembler.kt 字节流分帧（半包/粘包/重同步/超限丢弃）
    protocol/PositionPayload.kt  类型 2 载荷
    ble/BleClient.kt             BLE 扫描、连接、MTU、订阅、写入
    ui/ReceiveViewModel.kt       帧 → 状态
    ui/ReceiveScreen.kt          接收界面
    ui/MapCanvas.kt              经纬度网格 + 点
    ui/SendScreen.kt             联调面板：提交帧 / 纯文本两条路径各发一次
    MainActivity.kt              权限 + 两个 Tab
  app/src/test/java/...          纯 JVM 单测（43 项）
```

## 怎么跑

**Android Studio**：`File → Open` 选 `D:\MobiWeaveApp`，Gradle sync 完改 Gradle JDK，点运行。

**命令行**：

```bat
cd /d D:\MobiWeaveApp
gradlew.bat test              :: 23 项单测
gradlew.bat assembleDebug     :: 出 APK
gradlew.bat installDebug      :: 装到已连的手机
```

### 没有板子怎么验界面

界面上有 **「注入测试帧」**：走的是完整链路——造一条合法的 V1 DATA 帧（位置载荷）→ 编码成字节
→ 喂给 `MwFrameAssembler` → 解析 → 显示。和真实 BLE 收到字节之后走的路径完全一样。

## 还没做的

- **正式发送侧**（取本机坐标 → 组帧 → 写 BLE）：另一位队友负责，合并点是 `protocol/Submission.kt`；
  目前「发送（联调）」页有两个固定文本按钮，用来分别验证固件的两条写入路径（提交帧 / 纯文本）；
- 断线自动重连；
- 落盘成 v1 JSONL；
- 离线地图瓦片；
- 真机验证。

## 路径必须纯英文

工程原先放在 `D:\大学二三事\projet-MobiWave\AndroidApp`，AGP 直接拒绝
（`Your project path contains non-ASCII characters`）；关掉检查后能编译，但单测 worker
会 `ClassNotFoundException`。换到 `D:\MobiWeaveApp` 后正常。**别挪回中文路径。**

## 已知风险

- BLE 扫描是「不过滤广播 + 名字关键字」（`uart/mobi/node/esp/lora`），板子广播名不在这几个词里会扫不到——改 `BleClient.NAME_HINTS`；
- 一帧 168 字节可能超过单次 BLE 写入上限（MTU−3）。协议本阶段不自动分片，所以 `writeBytes` 会**拒发并告警**，不静默截断；
- `MapCanvas` 的标签字号是硬编码像素，不同 DPI 上可能偏大偏小。
