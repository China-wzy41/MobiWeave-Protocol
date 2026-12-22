# App 日志来源修复与复测

基线：b54408a。问题证据见 `Tests/raw/2026-12-18-app-log-source/`。

## 改动

- 每条存储记录携带 RecordSource：REAL、SIM、UNKNOWN。未标记默认 UNKNOWN，绝不默认真实。
- V1 蓝牙接收和 V2 收件箱读取明确写 REAL；注入测试帧写 SIM，并使用独立分帧缓冲，避免污染尚未收齐的真实 BLE 数据。
- SQLite 升到版本 3。旧消息、ACK 保留为 UNKNOWN；不通过板名、消息编号或坐标猜测其来源。原消息载荷、会话及收件箱游标保留。
- SQLite 与内存去重键均包含来源，同编号的 REAL/SIM 可以并存。JSONL 首次交付去重同样隔离来源。
- JSONL 只输出来源明确的记录。REAL 仍使用 node_session；SIM 使用 simulation_run。UNKNOWN 保留在数据库，导出时显示跳过数量；旧消息可由 CSV 查看，CSV 新增最后一列 source_kind。

## 已完成的检查

- Kotlin 2.0.21 + JUnit 4.13.2：仓库所有纯 JVM 测试及新增 14 项来源用例，共 111 项通过。独立 JVM 编译不包含 Android UI、BleClient 和 SQLiteOpenHelper，不能替代 Android Gradle 全量构建。
- `python App/tools/test_source_migration.py`：5 项 SQLite SQL 检查通过，涵盖旧记录保留、来源隔离、索引/会话/游标保留、迁移事务失败回滚和新建表。
- 用来源混合单元用例生成的 4 条 JSONL，通过基线 `tools/mwlog_check.py --strict`，0 错误、0 警告。这是单元用例输出，不是设备观测。
- 差异空白检查通过。完整 APK 构建和 Android 真机升级迁移待用户本地验证。

## 本地构建

在 App 目录执行：

```powershell
.\gradlew.bat test assembleDebug
python tools/test_source_migration.py
```

## 手机复测

1. 保留已有 App 数据，直接安装更新包。不要清除数据或卸载，否则验证不到旧库升级。
2. 先导出 CSV，检查旧记录仍存在，新增 source_kind 列，旧记录为 UNKNOWN。
3. 此时直接导出 JSONL，旧 UNKNOWN 不应变成 REAL；若全是旧记录，应给出无来源明确记录的提示。
4. 未连接 ESP32 时注入一帧，导出 JSONL，应出现 source_kind=SIM、clock_basis=simulation_run。
5. 关闭 App 后重开，再导出，应仍为 SIM；同编号的旧 UNKNOWN 和新 SIM 不应互相覆盖。
6. 有硬件后用真实 BLE 接收，确认新记录为 REAL；与同编号模拟记录分别保留。此项目前未在硬件上测试。

## 范围

此修复处理来源标记与来源去重，不修正原导出器已有的实验/会话时间映射、V2 消息键降维等其他问题。后续要按实验、组与终端语义另行核对。UNKNOWN 是内部状态，未作为新的日志 V1 枚举值输出。
