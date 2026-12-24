# MobiWeave 手机端 v0.2.0

Android 8.0 及以上。手机通过 BLE 连接本地节点，节点通过 LoRa 传递消息、位置和集合点。首页标题显示 App 版本，连接信息中的 V2 表示通信协议。

[版本记录与验收清单](CHANGELOG.md) · [下载 D 的调试 APK](https://github.com/China-wzy41/MobiWeave-Protocol/raw/refs/heads/codex/d-wzx-apk-v0.2.0/App/releases/D_wzx/MobiWeave-v0.2.0-D-debug.apk)

## 第一次配组

1. 在「接收」页连接节点，核对配对数字后在 30 秒内短按 BOOT。打开「配置」，确认顶部显示的设备与手中的板子一致。读取失败时先检查配对，再点「重新读取」。
2. 展开「节点身份」。队长固定为 A（节点 1）。队员按分工选择 C（节点 2，中继）或 B（节点 3）。同组请勿重复分配节点号。
3. 队长在新板上生成一次组号。队员在「加入已有组」粘贴队长提供的 16 位十六进制组号，保留前导零。同一手机换板时请先复制组号。
4. 在「核对并写入」确认组号、身份和槽位。长按 BOOT 约 3 秒进入配置模式，再写入。只有读回的 12 字节全部一致才算保存。按板端提示退出配置模式，V2 下点「重新同步」。
5. 已配置的节点默认收起表单。绑定成功后可在「名称管理」更新终端名。队长可发布组名和集合点。协议模式、能力读取值及会话信息在「协议与诊断」中，平时保留自动模式。

## 验证范围

12 月 20 日的 [RV2.1 双板记录](https://github.com/China-wzy41/MobiWeave-Protocol/pull/99) 覆盖手动 V2 下的群聊、私聊、补收及群聊历史恢复。新版折叠配置页仍需真机复核。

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

## V1 界面判据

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
  app/src/test/java/...          纯 JVM 单测
```

## 怎么跑

**Android Studio**：`File → Open` 选 `D:\MobiWeaveApp`，Gradle sync 完改 Gradle JDK，点运行。

**命令行**：

```bat
cd /d D:\MobiWeaveApp
gradlew.bat testDebugUnitTest
gradlew.bat assembleDebug     :: 出 APK
gradlew.bat installDebug      :: 装到已连的手机
```

### 没有板子怎么验界面

界面上有 **「注入测试帧」**：走的是完整链路——造一条合法的 V1 DATA 帧（位置载荷）→ 编码成字节
→ 喂给 `MwFrameAssembler` → 解析 → 显示。和真实 BLE 收到字节之后走的路径完全一样。

## 路径必须纯英文

工程原先放在 `D:\大学二三事\projet-MobiWave\AndroidApp`，AGP 直接拒绝
（`Your project path contains non-ASCII characters`）；关掉检查后能编译，但单测 worker
会 `ClassNotFoundException`。换到 `D:\MobiWeaveApp` 后正常。**别挪回中文路径。**

## 已知风险

- BLE 扫描是「不过滤广播 + 名字关键字」（`uart/mobi/node/esp/lora`），板子广播名不在这几个词里会扫不到——改 `BleClient.NAME_HINTS`；
- 一帧 168 字节可能超过单次 BLE 写入上限（MTU−3）。协议本阶段不自动分片，所以 `writeBytes` 会**拒发并告警**，不静默截断；
- `MapCanvas` 的标签字号是硬编码像素，不同 DPI 上可能偏大偏小。
