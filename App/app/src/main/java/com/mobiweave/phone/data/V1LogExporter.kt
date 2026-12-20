package com.mobiweave.phone.data

import com.mobiweave.phone.protocol.MessageId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 把手机收到的记录导成 **日志 V1 的 JSONL**（`docs/protocol/log-v1.md`）。
 *
 * 只发两种事件，都是规范里对「手机/上位机」成立的：
 *
 * - `APP_DELIVERED`：最终目的节点的应用实际接受该消息、首次交付。手机把它交给界面时写一条。
 * - `ACK_RX`：收到有效 ACK。
 *
 * REAL/SIM 沿用记录来源；UNKNOWN 旧记录保留在库中但不导出。
 * 统一 `channel="ble"`（2026-12-10 起 log-v1 定义：手机与节点之间的 BLE 链路）。
 * 同一条消息的 LoRa 串口收发仍由板端记 `uart1`，手机这里不重复记。
 *
 * 硬规则（`Host/mwlog/records.py` 会拒）：
 * - `result=OK` 时 `reason` 必须为 null；
 * - `source_kind=REAL` 时 `clock_basis` 必须是 `node_session`；
 * - `APP_DELIVERED` / `ACK_RX` 的 `message_id` 不能为 null。
 *
 * 故意不用 `org.json`：那是 Android 才有的，JVM 单测跑不了；这里用已经在依赖里的 kotlinx-serialization。
 */
object V1LogExporter {

    const val CHANNEL_BLE = "ble"


    /** ACK 帧固定 23 字节（15 字节正文 + 8 字节帧头）。 */
    private const val ACK_FRAME_BYTES = 23

    private val RUN_ID_RE = Regex("^[A-Za-z0-9._-]{1,64}$")


    /**
     * @param messages 收到的消息
     * @param acks     本跳确认
     * @param runId    本次实验标识，只能由字母数字与 `. _ -` 组成，1～64 字符
     * @param appVersion 写进 `code_version`，未知传 null
     * @return JSONL 文本；没有记录时返回空串
     */
    fun export(
        messages: List<StoredMessage>,
        acks: List<StoredAck>,
        runId: String,
        appVersion: String? = null,
    ): String {
        require(RUN_ID_RE.matches(runId)) { "run_id 只能由字母数字与 . _ - 组成，长度 1～64" }

        class Event(val at: Long, val nodeId: Int, val obj: JsonObject)

        val events = ArrayList<Event>()

        // APP_DELIVERED 是「首次交付」，同一条消息只记第一次
        val delivered = HashSet<String>()
        messages.sortedBy { it.receivedAt }.forEach { m ->
            if (m.sourceKind == RecordSource.UNKNOWN) return@forEach
            if (!delivered.add("${m.sourceKind.name}/${m.messageId}")) return@forEach
            events.add(
                Event(
                    m.receivedAt,
                    m.receiverId,
                    line(
                        runId = runId,
                        nodeId = m.receiverId,
                        sourceKind = m.sourceKind,
                        event = "APP_DELIVERED",
                        messageId = m.messageId,
                        details = buildJsonObject { put("destination_id", m.destinationId) },
                        appVersion = appVersion,
                    ),
                ),
            )
        }

        acks.sortedBy { it.receivedAt }.forEach { a ->
            if (a.sourceKind == RecordSource.UNKNOWN) return@forEach
            events.add(
                Event(
                    a.receivedAt,
                    a.peerId,
                    line(
                        runId = runId,
                        nodeId = a.peerId,
                        sourceKind = a.sourceKind,
                        event = "ACK_RX",
                        messageId = a.messageId,
                        details = buildJsonObject {
                            put("peer_id", a.peerId)
                            put("ack_status", a.statusText)
                            put("frame_bytes", ACK_FRAME_BYTES)
                        },
                        appVersion = appVersion,
                    ),
                ),
            )
        }

        if (events.isEmpty()) return ""
        val base = events.minOf { it.at }

        val sb = StringBuilder()
        events.sortedBy { it.at }.forEachIndexed { index, e ->
            // event_seq 从 1 递增；monotonic_ms 相对本批第一条，保证不递减
            val line = buildJsonObject {
                e.obj.forEach { (k, v) -> put(k, v) }
                put("event_seq", index + 1)
                put("monotonic_ms", (e.at - base).coerceAtLeast(0))
            }
            sb.append(line.toString()).append('\n')
        }
        return sb.toString()
    }

    private fun line(
        runId: String,
        nodeId: Int,
        sourceKind: RecordSource,
        event: String,
        messageId: MessageId,
        details: JsonObject,
        appVersion: String?,
    ): JsonObject = buildJsonObject {
        put("format_version", 1)
        put("run_id", runId)
        put("source_kind", sourceKind.name)
        put("code_version", appVersion)
        put("config_version", JsonPrimitive(null as String?))
        put("strategy_version", JsonPrimitive(null as String?))
        put("node_id", nodeId)
        put("session_id", runId)
        put("event_seq", 0)
        put("monotonic_ms", 0)
        put("clock_basis", requireNotNull(sourceKind.clockBasis))
        put(
            "message_id",
            buildJsonObject {
                put("source_id", messageId.sourceId)
                put("boot_counter", messageId.bootCounter)
                put("sequence", messageId.sequence)
            },
        )
        put("event", event)
        put("result", "OK")
        put("reason", JsonPrimitive(null as String?))
        put("details", details)
        put("channel", CHANNEL_BLE)
    }
}
