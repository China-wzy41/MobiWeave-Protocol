# mwlog — 日志 V1 的解析与状态聚合

`Host/` 下这个包的用途只有一件事：**把 V1 JSONL 日志读成人能看的样子**。
界面在上一层的 `app.py`（tkinter），本包**不依赖 tkinter**，所以以后接串口实时流可以直接复用。

> 定位：**内部调试工具**。队友手机上的显示是另一件事（issue #20 / PR #37），不在这里做。

## 怎么跑

```bat
cd Host

python -m mwlog.selftest                    :: 25 项逻辑自检，应全 PASS
python -m mwlog.acceptance samples\log-v1-sim.jsonl     :: 对接验收 R1–R4
python -m mwlog.acceptance 新日志.jsonl --verbose        :: 连每条事件一起打
python app.py                               :: 打开界面
```

零第三方依赖：Python 3.10+ 和标准库里的 tkinter。

## 文件

| 文件 | 管什么 |
|---|---|
| `records.py` | 逐行解析：字段表、硬错误 vs 软提示、4096 字节上限、去重键 `(run_id, source_kind, node_id, session_id, event_seq)`、消息键 `(run_id, message_id.text)` |
| `state.py` | 聚合：节点视图、链路四态（未知/正常/断开已确认/断开推断）、消息状态优先级 |
| `selftest.py` | 25 项自检，不读日志也能跑 |
| `acceptance.py` | 拿一份新日志判显示对不对（R1–R4） |

## 验收规则（`acceptance.py`）

| 规则 | 要求 |
|---|---|
| R1 | 有发送 + 有本跳 ACK、没有最终交付 → 必须显示「本跳已确认」 |
| R2 | 同一个 `message_id` 的多次发送归在一条消息下，attempt 连续递增 |
| R3 | 只有出现 `APP_DELIVERED` 才允许显示「已送达」 |
| R4 | 没有成功 ACK（`ACCEPTED` / `ALREADY_HAVE`）时，不能显示成已确认 |

FAIL 时的三分法：日志本身的问题 / 解析的问题 / 显示优先级的问题——看 `state.py` 里的 `MessageView.state` 顺序。

## 边界（别越线）

- **没有证据就不说正常**：`沉默 ≠ 正常`，缺事件就是「未知」；
- **不凭空补测量**：没有 RSSI 就写 null 显示「未知」；不记 SNR（DX-LR22 只开放 `AT+DRSSI1`）；
- **不把 ACK 当送达**：一次 ACK 只证明这一跳收到。

## 样例

`../samples/` 下三份：

- `log-v1-sim.jsonl` / `log-v1-extra.jsonl`：与 `Yanis0118-patch-1` 分支上 `docs/protocol/examples/` 的样例**逐字节一致**；
- `log-v1-with-bad-lines.jsonl`：extra 的副本，故意混入一条串口调试文本和一条缺字段 JSON，用来演示坏行不崩。

`logview/`（第二阶段那份独立 CLI 查看器）与本包功能重复，合并另议，暂不并进来。
