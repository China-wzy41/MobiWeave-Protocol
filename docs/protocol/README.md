# 协议与日志

2026-11-23 起，协议和日志格式冻结为 v1。工作文本现在是 B（hsr）工作分支 `Yanis0118-patch-1` 的 `fb1caa86d3250d9ddeaf66e7325f495e114f2d05`（2026-11-23 18:44，北京时间）。`ca128e3d88589a5ef82af96bcf9f2ea97a2768ec` 是 2026-11-23 记下的基线，写在后来的冻结声明提交（`0c56b5c`、`ae03b4d`）之前。拟送进 `main` 的是下面这些文件，不是整条分支：

- `docs/protocol/protocol-v1.md`
- `docs/protocol/log-v1.md`
- `docs/protocol/examples/log-v1-sim.jsonl`
- `docs/protocol/examples/log-v1-extra.jsonl`
- `tools/mwlog_check.py`

`tools/mwframe.py` 不在这次送入范围。本次不把 `Yanis0118-patch-1` 整支并进 `main`。

四件事分开：

1. 格式已经冻结。上面列出的文件是拟进入 `main` 的工作文本。
2. 把 v1 送进 `main` 的拉取请求就是携带这些文件的这一份。请求打开不等于已经合并。
3. 合入 `main` 还没有发生。
4. 确认、重试、去重、转发、多跳各自还要证据。样例日志不是无线实测。格式冻结不是无线 ACK 或转发验收，也不是 39 字节帧的 LoRa 空口验收。

[本目录的 protocol-v1.md](protocol-v1.md) 在本变更里换成上述提交里的冻结文本，不再是 `main` 上更早的讨论稿，也不是第二套格式。

不记录 SNR：DX-LR22 只有 RSSI（`AT+DRSSI1`）。没有测到的接收电平、电量和位置不要补造。方向见 [长期计划](../planning/长期计划.md)。
