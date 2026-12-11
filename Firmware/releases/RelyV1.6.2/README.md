# MobiWeave RelyV1.6.2

这是内部版本 `1.1.3-relay-retry` 的源码快照，从 [Firmware/nodes/MobiWeaveRelay](../../nodes/MobiWeaveRelay/) 复制，开发树仍留在原处。旧版 [RelyV1.6.1](../RelyV1.6.1/)（串口精简）和 [RelyV1.6](../RelyV1.6/) 保留供追溯。

**本版加入 retry（中继断链续发）。** 中继已接收的消息每轮最多发送 3 次。用尽后记录 `RETRY_LIMIT` 与 `FORWARD_RETRY_SCHEDULED`，等待 5 秒后用原消息编号开启下一轮。收到有效确认或过期即停止。源节点的首次转发仍保留单轮上限。细节与随包源码说明一致，见 [草图说明](Firmware/nodes/MobiWeaveRelay/README.md)。

Arduino IDE 打开 [MobiWeaveRelay.ino](Firmware/nodes/MobiWeaveRelay/MobiWeaveRelay.ino)。烧录前在 `NetworkConfig.h` 设置目标板：A=1、C=2、B=3。本快照默认 `MW_NODE_ID` 为 2（C）。Flash 容量与分区按实板设置。调试串口 115200；输入 `status` 或 `stats` 加换行可查询。启动版本字符串为 `1.1.3-relay-retry`。

本目录是源码副本，没有预编译镜像，也不含 RelyV1.6 的 `tools/` 与校验日志。没有为本版另附实板日志或主机测试记录。
