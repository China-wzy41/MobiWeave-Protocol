# 织网 RV2.0 诊断版 v1

用于 ESP32-S3 16 MB Flash、8 MB PSRAM 的测试板。第一轮只需比较**上传后**和**按一次 RST 后**的两份报告。先不要配组、清除手机登记或擦除 Flash。

## Arduino IDE 操作

1. 打开 [MobiWeaveV2_Diag.ino](MobiWeaveV2_Diag/MobiWeaveV2_Diag.ino)。如果使用 ZIP，先完整解压，保留同目录所有源文件。确认窗口标题含有 `_Diag`。
2. 使用下表设置，上传到这块板。**Erase All Flash Before Sketch Upload 保持 Disabled**。不需要安装额外蓝牙库。
3. 打开串口监视器，选 **115200**。发半角 `D`，保存从 `=== RV2.0-DIAG v1` 到 `DIAG RESULT` 以及可能跟随的 `STOP`。上传过程可能自动复位，直接以本次报告的计数为准。
4. 只按一次 RST/EN，松开，不按 BOOT。等日志输出结束。再保存一份完整报告。错过开机输出可发 `D` 重看，重看不会增加计数。
5. 如果出现 `FAIL`，先保留这两份报告。无需反复复位。两次启动都通过后，再检查原手机重连时是否出现 `BOND_READY`。

| Arduino IDE 选项 | 本次验证使用的配置 |
|---|---|
| Board / Port | ESP32S3 Dev Module，按本机实际端口选择 |
| ESP32 板卡包 | 3.3.10-cn |
| Flash Size / Flash Mode | 16MB (128Mb) / QIO 80MHz |
| Partition Scheme | 16M Flash (3MB APP/9.9MB FATFS) |
| PSRAM | OPI PSRAM |
| USB Mode / USB CDC On Boot | Hardware CDC and JTAG / Disabled，使用 USB 转串口 |
| Upload Mode / Upload Speed | UART0 / Hardware CDC，115200 |
| Erase All Flash Before Sketch Upload | **Disabled** |

## 先看哪几行

以下是 [首板实测摘录](../../../../Tests/raw/2026-12-17-rv2-two-node/excerpts.txt) 中最关键的五行。

```text
DIAG OK step=SET_BLOB
DIAG OK step=COMMIT
DIAG FAIL step=READBACK rc=0xFFFFFFFF ESP_FAIL
DIAG RESULT=FAIL step=READBACK
STOP CHECK_NVS_OR_BOOT_LIMIT
```

首板的写入和提交接口返回成功，立即回读失败。此前 READ_OLD 的 0x1102 只表示未找到旧记录，这次使程序停止的是 READBACK 的 ESP_FAIL。保留第一条 `DIAG FAIL` 的整行，尤其是 `step` 和 `rc`。看到 `check=local` 表示程序自身的检查未通过，没有对应的底层 API 错误码。

| 结果 | 如何判断 |
|---|---|
| `DIAG RESULT=PASS source=STORED boot=K` | 启动时读到了旧状态，本次计数已写入并回读一致。下一次单独复位，应看到 `previous=K`，最终计数为 K+1。 |
| `DIAG RESULT=PASS source=MISSING boot=1` | 启动时旧记录不存在，按原版逻辑从 1 创建。本次写入通过。若上一次已经成功且没有擦除，复位后又出现这一行，跨复位保存仍异常。 |
| `DIAG WARN step=READ_OLD … NOT_FOUND` | 旧记录缺失，仅凭此行不能区分首次使用和记录丢失。继续看后面的写入、回读和最终结果。 |
| `DIAG RESULT=FAIL` | 对应步骤已失败。报告会保留原有 STOP 文本。 |

## 失败步骤速查

| step | 检查位置 |
|---|---|
| `RADIO_UART`、`LOG_QUEUE`、`FACTORY_MAC` | 无线模块串口、日志队列或出厂 MAC 初始化 |
| `OPEN` | 打开 `mw-v2` NVS 命名空间 |
| `READ_OLD`、`OLD_LENGTH` | 读取旧的 `state`，检查长度是否为 134 字节 |
| `OLD_MAGIC`、`OLD_CRC16` | 织网记录标识 MW02 或应用层 CRC16 校验。底层 NVS 拒绝的记录可能在此步骤之前就读不到 |
| `OLD_BOOT_ZERO`、`OLD_SETTINGS`、`BOOT_LIMIT` | 已保存的计数为零、配置不合法或计数已达上限 |
| `SAVE_BOOT_ZERO`、`SAVE_SETTINGS` | 准备写入的数据未通过本地校验 |
| `SET_BLOB` | 调用 nvs_set_blob 写入状态 |
| `COMMIT` | 调用 nvs_commit 提交 |
| `READBACK`、`READBACK_LENGTH` | 提交后立即回读，检查返回码与长度 |
| `COMPARE` | 回读数据与写入内容不同，前一行给出首个不同字节的偏移量和字段，偏移从 0 开始 |
| `BOARD_BEGIN`、`BLE_INIT` | NVS 步骤已经通过，板端状态或蓝牙初始化失败 |

串口 `D` 或 `d` 重放当前启动报告。正常启动时 `?` 保留原有的状态查询功能。若已打印 STOP，`?` 也会重放报告。报告仅保存在 RAM，复位后只保留新一轮报告。若程序在启动报告完成前发生硬件重置，保存整段原始串口输出。

## 诊断范围

- 启动报告记录 Arduino 和 ESP-IDF 版本、复位原因编号、Flash 和已识别的 PSRAM 容量、NVS 位置和槽位统计。槽位数的单位是条目。统计查询失败只会产生警告。
- 诊断版保留原来的数据格式、校验、启动计数递增与失败停止逻辑。启动会按原版流程写入状态。没有为诊断增加额外的 Flash 写入、自动修复、擦除或重试。板卡包自身的 NVS 初始化仍先于草图运行。
- 运行期间保存失败，原事件队列额外打印具体步骤名，`a` 为十进制底层错误码，本地检查失败时为 0，`b` 为本次启动计数。启动报告不会随运行期事件改变。
- 报告能定位程序观察到失败的步骤。要区分 Flash 器件、供电、驱动和时序问题，还需对照测试。没有记录原始配置、手机标识或密钥。原有配对提示仍会显示六位比较码。

## 可复现性

草图的 16 个文件与当天诊断版 v1 的源文件逐字节相同。与标准版相比，新增 NvsDiag.h，在 Hardware.cpp 接入分步报告，并给草图换了独立名称。归档只提供源码和主机测试。构建结果见 [验证记录](tests/verified.txt)。

实板首板与替换板的观察结果见 [启动与手机摘录](../../../../Tests/raw/2026-12-17-rv2-two-node/excerpts.txt)。先前的只读采样中，首板两条 NVS 条目头的 CRC32 字段重复了相邻的长度和保留位，织网 134 字节记录内的 CRC16 校验通过。两次观察都指向存储或回读异常。没有足够证据区分器件、驱动、供电或时序。未归档原始 NVS 内容。

## 主机测试（SIM）

在当前目录执行以下命令，保留仓库或离线包的相对目录结构。需要 Python 3 和 C++17 编译器。示例使用 Bash 和 g++。不要定义 NDEBUG，故障注入用例使用断言。

~~~bash
set -eu
mkdir -p build
python3 tests/vectors.py > build/vectors.h
sketch=MobiWeaveV2_Diag
sources=("$sketch"/{Wire,Board,Network,Routes,Phone}.cpp)
g++ -std=c++17 -Wall -Wextra -I"$sketch" -Itests/mock tests/diagnostics.cpp "${sources[@]}" -o build/diag
./build/diag
g++ -std=c++17 -Wall -Wextra -I"$sketch" -Ibuild tests/test.cpp "${sources[@]}" -o build/protocol
./build/protocol
~~~

首版 25 项诊断用例保留，另加 readback-esp-fail，依次注入旧记录缺失和提交后回读失败，验证停止步骤与错误码。模拟只能验证错误分支。15 组协议测试沿用标准版 test.cpp，向量脚本仅调整了草案路径，运行时检查草案 SHA-256。主机 mock 目录在 Arduino 草图之外。
