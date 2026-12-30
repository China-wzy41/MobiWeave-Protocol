# RV2.2 分段镜像

仅适用于 ESP32-S3 N16R8，16 MB Flash，QIO 80 MHz，OPI PSRAM，app3M_fat9M_16MB。四个文件在 `16M` 目录。

| 写入地址 | 文件 |
|---|---|
| 0x0000 | bootloader.bin |
| 0x8000 | partitions.bin |
| 0xE000 | boot_app0.bin |
| 0x10000 | application.bin |

先确认原板分区，保留 NVS 的 0x9000 至 0xDFFF。关闭全片擦除。不可把 application.bin 写到地址 0。默认镜像启用第三次重试改道策略。优先按上层 README 的 Arduino IDE 步骤升级。
