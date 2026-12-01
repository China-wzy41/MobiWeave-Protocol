# MobiWeave 手机端（Android）

接收 ESP32 通过 **BLE** 发来的坐标，解析后显示在手机上；有时间再上地图可视化。

> **工程位置：`D:\MobiWeaveApp`**（不在 `D:\大学二三事\` 下面，原因见「路径必须纯英文」）。
> 现状（2026-12-01）：**能编译、14 项单测全过、能打出 APK**，但**还没在真机上跑过**，
> 因为 BLE 帧格式还在等 B 确认（见 `docs/ble-frame-v0.md`）。

## 已验证什么

```
gradlew.bat test           → 14 项通过（FrameCodec 9 + LineAssembler 5）
gradlew.bat assembleDebug  → app-debug.apk，15.88 MB
```

没验证的：真机 BLE 连接、真机定位、真机界面观感。这三项要等板子和格式定下来。

## 本机环境（2026-12-01 已装好）

| 东西 | 位置 | 备注 |
|---|---|---|
| Android Studio | `C:\Program Files\Android\Android Studio` | 2026.2.2.11，**自带 JDK 25** |
| Android SDK | `D:\AndroidSdk` | platform 35、build-tools 35.0.0 + 34.0.0、platform-tools |
| JDK（构建用） | `D:\jdk21` | Temurin 21.0.13.1 |
| Gradle | 项目内 `gradlew` | 8.9，发行包走腾讯镜像 |
| Gradle 缓存 | `D:\gradle-home` | 已下好依赖，离线也能构建 |

### 两件必须知道的事

**① 路径必须纯英文。** 这个工程原先放在 `D:\大学二三事\projet-MobiWave\AndroidApp`，
AGP 直接拒绝（`Your project path contains non-ASCII characters`），
关掉检查后能编译，但 **单测 worker 加载不到类**（`ClassNotFoundException`）。
换到 `D:\MobiWeaveApp` 后一次通过。所以：**别把它挪回中文路径**。

**② Android Studio 的 Gradle JDK 要手动改成 21。**
AS 2026.2 自带 JDK 25，Gradle 8.9 不支持（会报 `Unsupported class file major version 25`）。

AS 里：`Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK` → 选 `Add JDK` → `D:\jdk21`。

命令行则已经配好了：用户级 `%USERPROFILE%\.gradle\gradle.properties` 里写了
`org.gradle.java.home=D:\jdk21`，用户环境变量也设了 `JAVA_HOME=D:\jdk21`、`ANDROID_HOME=D:\AndroidSdk`。

## 这个工程负责什么

| 方向 | 谁 | 状态 |
|---|---|---|
| 节点 → 手机：收坐标 + 显示 | 本工程（D） | 代码完成，单测通过 |
| 手机 → 节点：取本机坐标 + 写进去 | 另一位队友 | 待合并，`发送` Tab 是占位 |
| BLE 帧格式 | 两边共用 `protocol/` | 草案 `docs/ble-frame-v0.md`，待 B 确认 |

合并方式：**一个工程、两个界面、共享 `protocol` 包**。谁改 `protocol/` 都要通知对方，
改完两边跑同一份单测。不要各写一个 App 再缝合。

## 目录

```
D:\MobiWeaveApp\
  docs/ble-frame-v0.md          BLE 帧格式草案（要发给队友确认的那份）
  app/src/main/java/com/mobiweave/phone/
    protocol/Frame.kt           消息模型（pos/txt/mark/ack/hello/err）
    protocol/FrameCodec.kt      编解码 + 校验（合并点，改这里要通知对方）
    protocol/LineAssembler.kt   把 BLE 字节流按 \n 切行
    ble/BleClient.kt            扫描 / 连接 / 订阅 Notify / 写
    ui/ReceiveViewModel.kt      字节 → 行 → 帧 → 状态
    ui/ReceiveScreen.kt         接收界面
    ui/MapCanvas.kt             经纬度网格 + 点（不用在线瓦片）
    MainActivity.kt             权限 + 两个 Tab
  app/src/test/java/...         纯 JVM 单测，不需要手机
```

## 怎么跑

**在 Android Studio 里**：`File → Open` 选 `D:\MobiWeaveApp`（不是它的父目录），
等 Gradle sync 完，把 Gradle JDK 改成 `D:\jdk21`，然后点运行。

**命令行**：

```bat
cd /d D:\MobiWeaveApp
gradlew.bat test              :: 14 项单测
gradlew.bat assembleDebug     :: 出 APK
gradlew.bat installDebug      :: 装到已连的手机
```

### 没有板子怎么验界面

界面上有 **「注入测试坐标」** 按钮：每点一次造一条 `pos` 帧走完整解析链路，
地图上就出现一个新位置。这条路径和真实 BLE 收到的完全一样，
所以没板子也能验证「解析 → 状态 → 显示」。

## 界面上的三条硬规则（来自 issue #20 验收）

1. **过期不能当现在**：30 秒没更新变黄，120 秒变灰并标「已过期」。灰色点不画成有效位置。
2. **精度未知就说未知**：`acc` 缺失时显示「精度未知」，绝不补 0。
3. **本跳 ≠ 送达**：收到节点推来的数据只叫「节点收到了」，界面上不会出现「已送达」。

地图右下角常驻「示意图 · 不是实测底图」。

## 和 v1 日志的关系

v1 冻结的是**日志文件**格式，不是 BLE 上的字节。本工程：
- BLE 用 NDJSON（一行一条 JSON），方便用 nRF Connect 肉眼看；
- 要落盘成 v1 JSONL 给 C 的统计工具吃，映射关系写在 `docs/ble-frame-v0.md` §五。

## 还没做的

- 手机自己的定位（`LocationManager` / `FusedLocationProvider`）——归发送那边；
- 离线地图瓦片 —— 现在是经纬度网格示意图；
- 断线自动重连 —— 现在断开要手动再点连接；
- 落盘导出 v1 JSONL —— 留了位置，没接；
- 真机验证。

## 已知风险

- BLE 扫描是「不过滤广播 + 名字关键字」（`uart/mobi/node/esp/lora`），
  板子广播名不在这几个词里会扫不到——改 `BleClient.NAME_HINTS` 即可。
- `MapCanvas` 用 `android.graphics.Paint` + `nativeCanvas.drawText` 画标签，字号硬编码，
  不同 DPI 上可能偏大偏小，真机看过再调。
- 坐标只画点、连线都没有，远谈不上「地图可视化」；这一层等真数据有了再做。
