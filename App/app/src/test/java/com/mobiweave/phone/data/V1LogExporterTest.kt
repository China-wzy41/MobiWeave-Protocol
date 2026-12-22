package com.mobiweave.phone.data

import com.mobiweave.phone.protocol.MessageId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导出的 JSONL 必须能过 `Host/mwlog/records.py` 的校验规则。 */
class V1LogExporterTest {

    private fun msg(
        source: Int = 1,
        seq: Long = 1,
        dest: Int = 3,
        type: Int = 2,
        at: Long = 10_000,
        board: String? = "MobiWeave-B",
    ) = StoredMessage(
        messageId = MessageId(source, 7, seq),
        senderId = 2,
        receiverId = 3,
        destinationId = dest,
        priority = 0,
        ageMs = 12,
        lifetimeMs = 60_000,
        hopCount = 2,
        hopLimit = 2,
        payloadType = type,
        payload = byteArrayOf(0x80.toByte(), 0x61, 0x9D.toByte(), 0x12, 0x68, 0x6A, 0x67, 0x48),
        boardName = board,
        receivedAt = at,
        sourceKind = RecordSource.REAL,
    )

    private fun ack(peer: Int = 3, seq: Long = 1, at: Long = 11_000) = StoredAck(
        peerId = peer,
        messageId = MessageId(1, 7, seq),
        status = 0,
        statusText = "ACCEPTED",
        receivedAt = at,
        sourceKind = RecordSource.REAL,
        boardName = "MobiWeave-B",
    )

    private fun lines(text: String) =
        text.trim().lines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }

    @Test
    fun `空输入导出空串`() {
        assertEquals("", V1LogExporter.export(emptyList(), emptyList(), "run-1"))
    }

    @Test
    fun `每行都有必填字段且 channel 是 ble`() {
        val out = V1LogExporter.export(listOf(msg()), listOf(ack()), "run-1")
        val rows = lines(out)
        assertEquals(2, rows.size)
        val required = listOf(
            "format_version", "run_id", "source_kind", "code_version", "config_version",
            "strategy_version", "node_id", "session_id", "event_seq", "monotonic_ms",
            "clock_basis", "message_id", "event", "result", "reason", "details", "channel",
        )
        rows.forEach { row ->
            required.forEach { key ->
                assertTrue("缺字段 $key", row.containsKey(key))
            }
            assertEquals("ble", row["channel"]!!.jsonPrimitive.content)
            assertEquals("REAL", row["source_kind"]!!.jsonPrimitive.content)
            assertEquals("node_session", row["clock_basis"]!!.jsonPrimitive.content)
            assertEquals(1, row["format_version"]!!.jsonPrimitive.content.toInt())
        }
    }

    @Test
    fun `result=OK 时 reason 必须是 null`() {
        val rows = lines(V1LogExporter.export(listOf(msg()), emptyList(), "run-1"))
        rows.forEach { row ->
            assertEquals("OK", row["result"]!!.jsonPrimitive.content)
            assertTrue("reason 应为 null 字面量", row["reason"].toString() == "null")
        }
    }

    @Test
    fun `同一条消息只记一次 APP_DELIVERED`() {
        // 两块板各推一次，但交付只算一次
        val out = V1LogExporter.export(
            listOf(msg(board = "MobiWeave-A"), msg(board = "MobiWeave-B")),
            emptyList(),
            "run-1",
        )
        val rows = lines(out)
        assertEquals(1, rows.size)
        assertEquals("APP_DELIVERED", rows[0]["event"]!!.jsonPrimitive.content)
    }

    @Test
    fun `event_seq 从 1 递增且 monotonic_ms 不递减`() {
        val out = V1LogExporter.export(
            listOf(msg(seq = 1, at = 10_000), msg(seq = 2, at = 12_000)),
            listOf(ack(seq = 1, at = 11_000)),
            "run-1",
        )
        val rows = lines(out)
        assertEquals(3, rows.size)
        assertEquals(listOf(1, 2, 3), rows.map { it["event_seq"]!!.jsonPrimitive.content.toInt() })
        val mono = rows.map { it["monotonic_ms"]!!.jsonPrimitive.content.toLong() }
        assertEquals(0L, mono.first())
        assertEquals(mono.sorted(), mono)
    }

    @Test
    fun `ACK_RX 带 peer_id 与 ack_status`() {
        val out = V1LogExporter.export(emptyList(), listOf(ack(peer = 3)), "run-1")
        val row = lines(out).first()
        assertEquals("ACK_RX", row["event"]!!.jsonPrimitive.content)
        val details = row["details"]!!.jsonObject
        assertEquals(3, details["peer_id"]!!.jsonPrimitive.content.toInt())
        assertEquals("ACCEPTED", details["ack_status"]!!.jsonPrimitive.content)
        assertEquals(23, details["frame_bytes"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `APP_DELIVERED 带 destination_id`() {
        val out = V1LogExporter.export(listOf(msg(dest = 3)), emptyList(), "run-1")
        val details = lines(out).first()["details"]!!.jsonObject
        assertEquals(3, details["destination_id"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `code_version 未知时是 null`() {
        val row = lines(V1LogExporter.export(listOf(msg()), emptyList(), "run-1")).first()
        assertTrue("应为 null 字面量", row["code_version"].toString() == "null")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `非法 run_id 直接被拒`() {
        V1LogExporter.export(listOf(msg()), emptyList(), "run 1/坏")
    }
}
