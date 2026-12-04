# DiagBoot — 板子反复重启的诊断草图

> 什么时候用它：板子「一直在闪」、串口反复刷同一行、或者不确定到底是不是在重启。
> 固件里**没有一处操作 LED**，所以灯在闪通常意味着**板子在反复重启**，或者**供电在抖**。

## 怎么用

1. Arduino IDE 选 `ESP32S3 Dev Module`，Flash / PSRAM 按手里模组设置（N16R8 → 16MB + OPI PSRAM，别选 QSPI）；
2. 上传，打开串口监视器 **115200**；
3. 只看两件事。

```
================ DiagBoot ================
BOOT #7
reset_reason = 9 (BROWNOUT)
chip = ESP32-S3 rev 0, cores 2
flash = 16777216 bytes, psram = 8388608 bytes
free heap = 312004 bytes, min free = 298552 bytes
```

**BOOT # 编号**

| 现象 | 结论 |
|---|---|
| 编号一直往上加 | 板子在反复重启，看 `reset_reason` |
| 编号停在 1、心跳一直涨 | 没重启，问题不在固件（查供电 / LED 电路 / 线材） |

**reset_reason**

| 值 | 含义 | 常见原因 |
|---:|---|---|
| 1 | POWERON | 正常上电 |
| 3 | SW | 软件复位（`ESP.restart()`，或看门狗兜底） |
| 4 | PANIC | 程序崩了（Guru Meditation / abort / 断言失败） |
| 6 | TASK_WDT | 任务看门狗超时——某个循环不让出 CPU |
| 9 | BROWNOUT | **供电掉压**，最常见于 LoRa 发射瞬间、电池虚、线太细 |

另外两行也有用：`psram = 0` 说明 PSRAM 没起来（N16R8/N8R8 应该非 0）；`flash` 与实际模组不符说明烧录菜单选错了，这在 ESP32-S3 上会直接导致启动循环。

## 顺带：给中继固件加「有没有收到字节」的打印

中继节点「收不到」时，最难判断的是**字节到底有没有进来**——现在的固件在解析失败时一声不响。
在 `MobiWeaveRelay.ino` 的 `loop()` 里加这几行就能看见（只加打印，不改逻辑）：

```cpp
// 放在 loop() 外面
static uint32_t rxBytes = 0, rxFrames = 0, lastReport = 0;

// loop() 里，读到字节的地方
int byte = Serial1.read();
if (byte < 0) break;
++rxBytes;                       // ← 新增
...

// loop() 末尾
if (millis() - lastReport >= 1000) {
  lastReport = millis();
  Serial.printf("RXSTAT bytes=%lu frames=%lu pending=%u\n",
                (unsigned long)rxBytes, (unsigned long)rxFrames,
                unsigned(parser.pendingBytes()));
}
```

判读：

| 串口表现 | 结论 |
|---|---|
| `bytes` 一直是 0 | UART 上一个字节都没来：接线、共地、模块参数、或板子没跑起来 |
| `bytes` 涨但 `frames` 不涨 | 字节到了但不成帧：波特率不对、丢字节、或对端不是这套协议 |
| `frames` 涨 | 帧收下了，问题在路由 / 跳数 / 后续转发 |

## 已知的坑（都在这台机器上出现过）

- **ESP32 与 LoRa 模块必须共地**，2026-12-03 的记录里就为这个补过一根线；
- 模块的 M0/M1 接法三块板要一致，做 AT 时的接法不能直接拿来跑数据；
- 三块模块的**信道 / 空中速率 / 地址**必须相同，新加的第三块最容易是出厂默认值；
- `USB CDC On Boot` 与所用 USB 口不匹配时，串口监视器**一个字都看不到**，会被误判成"板子死了"。
