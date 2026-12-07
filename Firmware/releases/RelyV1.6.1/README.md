# MobiWeave RelyV1.6.1

这是 2026-12-07 交付的 **串口精简版**。旧版 [RelyV1.6](../RelyV1.6/) 保留供追溯。

- [下载原始 ZIP](relyV1.6.1.zip)；也可在 Arduino IDE 直接打开 [发布源码](Firmware/nodes/MobiWeaveRelay/MobiWeaveRelay.ino)。本包是源码，没有可直接烧录的预编译镜像。
- V1 无线帧和 BLE 通知格式不变；静态路由与重试规则不变。启动打印 `LOG_MODE mode=EVENTS periodic_stats=off`，不再每 5 秒刷整段统计；相同手机等待原因不再重复刷屏，收发、ACK 和状态变化仍记录。
- **原始 ZIP 和本目录发布源码的 `MW_NODE_ID` 默认值均为 3（B）**。原 ZIP 内旧说明写“默认 C”，与代码不符。烧录前在 `NetworkConfig.h` 设置目标板：A=1、C=2、B=3；Flash 容量与分区按实板设置。
- 电脑串口设 115200。需要完整状态发 `?`（Logger 的 S 键），需要累计统计发 `stats` 加换行。各板上传时先关闭占用 COM 的监视器。

[随包主机测试记录](validation/host-results.txt) 为 24/24 组通过（含 1,000 条交替双向模拟消息）；不是本发布包的实板烧录证明。[同日台架实验](../../experiments/2026-12-07-three-node-ble-lora/README.md) 验证了链路，但截图没有三板启动版本记录，不能据此认定三板都烧的是本 ZIP。

原始 ZIP SHA-256：`7c6e8c5ea53ce75d482d90542c837477f2d9e13b043b208e001aa8e7150c8777`。
