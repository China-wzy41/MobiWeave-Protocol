# 初次连接测试

2026-11-17 在板1、板2上做过串口实测的程序。从 `LoRa_AT_Test_v2.ino` 原样保存，只改了所在目录和文件名。

- ESP32-S3 + DX-LR22-433T22D。
- PJ15 只给 LoRa 独立 5V。ESP32 用自己的 USB。固定共地，不把两路 5V 输出并在一起。
- LoRa TXD → ESP GPIO18，LoRa RXD → ESP GPIO17。PJ15 的 TX/RX 断开。
- 电脑 115200；LoRa 9600、8N1。
- USB CDC On Boot：Disabled。程序开头的注释写明使用板子的 COM USB 口。
- 输入数字 4 发送 `+++` 加 CR、LF，进入 AT；2 发送 `AT` 加 CR、LF，应返回 OK；3 发送 `AT+HELP` 加 CR、LF，读参数。
- 监视器的行结束符不影响这些硬编码命令。选 NL/CR 不会自动改变菜单 1；菜单 1 仍只发三个加号。
- 不改射频参数，不自动发送，不控制 M0/M1。
- 这份 AT 程序的通过是串口结果。实验台两节点无线通信另有记录，不由这份菜单程序代表，也不包括确认、重试、去重、转发或多跳。

仓库目录是 `Firmware/experiments/first-connection`，草图文件是 `first-connection.ino`。文件夹名和 `.ino` 文件名一致，Arduino IDE 可以直接打开。
