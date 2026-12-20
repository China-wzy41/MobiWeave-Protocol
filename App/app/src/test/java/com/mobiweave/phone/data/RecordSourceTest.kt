package com.mobiweave.phone.data

import com.mobiweave.phone.protocol.MessageId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class RecordSourceTest {
    private fun message(source: RecordSource = RecordSource.UNKNOWN, at: Long = 1000) = StoredMessage(
        MessageId(1, 7, 100), 1, 2, 2, 0, 1500, 300000, 1, 6, 2,
        byteArrayOf(0x80.toByte(), 0x61, 0x9d.toByte(), 0x12, 0x68, 0x6a, 0x67, 0x48),
        null, at, source,
    )
    private fun ack(source: RecordSource) = StoredAck(1, MessageId(1, 7, 100), 0, "ACCEPTED", 1100, null, source)
    private fun rows(text: String) = text.lineSequence().filter { it.isNotBlank() }
        .map { Json.parseToJsonElement(it).jsonObject }.toList()

    @Test fun `测试记录导出为 SIM 而非 REAL`() {
        val row = rows(V1LogExporter.export(listOf(message(RecordSource.SIM)), emptyList(), "source-test")).single()
        assertEquals("SIM", row["source_kind"]!!.jsonPrimitive.content)
        assertEquals("simulation_run", row["clock_basis"]!!.jsonPrimitive.content)
    }
    @Test fun `真实记录保留 REAL 和真实时钟基准`() {
        val row = rows(V1LogExporter.export(listOf(message(RecordSource.REAL)), emptyList(), "source-test")).single()
        assertEquals("REAL", row["source_kind"]!!.jsonPrimitive.content)
        assertEquals("node_session", row["clock_basis"]!!.jsonPrimitive.content)
    }
    @Test fun `未声明来源不会自动成为 REAL`() {
        assertEquals(RecordSource.UNKNOWN, message().sourceKind)
        assertEquals("", V1LogExporter.export(listOf(message()), emptyList(), "source-test"))
    }
    @Test fun `未知 ACK 不冒充真实接收`() {
        assertEquals("", V1LogExporter.export(emptyList(), listOf(ack(RecordSource.UNKNOWN)), "source-test"))
    }
    @Test fun `模拟 ACK 使用模拟来源`() {
        val row = rows(V1LogExporter.export(emptyList(), listOf(ack(RecordSource.SIM)), "source-test")).single()
        assertEquals("SIM", row["source_kind"]!!.jsonPrimitive.content)
        assertEquals("ACK_RX", row["event"]!!.jsonPrimitive.content)
    }
    @Test fun `相同编号的真实和模拟消息分别导出`() {
        val rows = rows(V1LogExporter.export(listOf(message(RecordSource.SIM), message(RecordSource.REAL)), emptyList(), "source-test"))
        assertEquals(setOf("SIM", "REAL"), rows.map { it["source_kind"]!!.jsonPrimitive.content }.toSet())
        assertEquals(2, rows.size)
    }
    @Test fun `同来源重复交付仍只记一次`() {
        val m = message(RecordSource.SIM)
        assertEquals(1, rows(V1LogExporter.export(listOf(m, m.copy(boardName = "other")), emptyList(), "source-test")).size)
    }
    @Test fun `未知记录不占用真实消息的导出去重键`() {
        val rows = rows(V1LogExporter.export(listOf(message(), message(RecordSource.REAL, 2000)), emptyList(), "source-test"))
        assertEquals(1, rows.size)
        assertEquals("REAL", rows.single()["source_kind"]!!.jsonPrimitive.content)
        assertEquals("0", rows.single()["monotonic_ms"]!!.jsonPrimitive.content)
    }
    @Test fun `跳过未知后事件序号仍连续`() {
        val rows = rows(V1LogExporter.export(listOf(message(), message(RecordSource.REAL), message(RecordSource.SIM, 2000)), listOf(ack(RecordSource.REAL)), "source-test"))
        assertEquals(listOf(1, 2, 3), rows.map { it["event_seq"]!!.jsonPrimitive.content.toInt() })
    }
    @Test fun `存储的去重键隔离来源且仍拒绝同源重复`() {
        val store = InMemoryMessageStore()
        RecordSource.entries.forEach { source ->
            assertTrue(store.saveMessage(message(source)))
            assertFalse(store.saveMessage(message(source)))
        }
        assertEquals(3, store.count())
        assertEquals(RecordSource.entries.toSet(), store.recentMessages(10).map { it.sourceKind }.toSet())
    }
    @Test fun `CSV 保留未知数据并标明每条来源`() {
        val csv = CsvExporter.export(RecordSource.entries.map { message(it) })
        assertTrue(csv.lineSequence().first().endsWith(",source_kind"))
        RecordSource.entries.forEach { assertTrue(csv.contains(",${it.name}\n")) }
    }
    @Test fun `数据库未知来源值不能升级成 REAL`() {
        assertEquals(RecordSource.UNKNOWN, RecordSource.fromStorage(null))
        assertEquals(RecordSource.UNKNOWN, RecordSource.fromStorage("unexpected"))
        RecordSource.entries.forEach { assertEquals(it, RecordSource.fromStorage(it.name)) }
    }
    @Test fun `收件箱存储保留明确来源`() {
        val store = InMemoryMessageStore()
        val cursor = InboxCursor(1, 2, "terminal", 7, 100)
        store.saveInboxItem(message(RecordSource.REAL), cursor)
        assertEquals(RecordSource.REAL, store.recentMessages(1).single().sourceKind)
        assertEquals(cursor, store.loadInboxCursor(1, 2, "terminal"))
    }
    @Test fun `混合来源导出结果供严格校验`() {
        val output = V1LogExporter.export(
            listOf(message(RecordSource.SIM), message(RecordSource.REAL, 2000), message()),
            listOf(ack(RecordSource.SIM), ack(RecordSource.REAL), ack(RecordSource.UNKNOWN)), "source-test",
        )
        assertEquals(4, rows(output).size)
        System.getProperty("mobiweave.validation.dir")?.let {
            java.io.File(it, "mixed-source.jsonl").writeText(output)
        }
    }
}
