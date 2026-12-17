package com.mobiweave.phone.ble

import com.mobiweave.phone.protocol.V2Payloads
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V2BleTest {

    private fun hex(text: String): ByteArray {
        val out = ArrayList<Byte>()
        var hi = -1
        for (c in text) {
            val d = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> -1
            }
            if (d < 0) { hi = -1; continue }
            if (hi < 0) hi = d else { out.add(((hi shl 4) or d).toByte()); hi = -1 }
        }
        return out.toByteArray()
    }

    private val positionPayload = V2Payloads.encodeTimedPosition(31.2304, 121.4737, 1797386400000L)
    private val rallyPayload = V2Payloads.encodeTimedPosition(31.2304, 121.4737, 1797386700000L)

    @Test
    fun `位置 SUBMIT 记录与样例一致`() {
        val bundle = hex("32 00 14 00 00 00 01 02 00 02 80 61 9D 12 68 6A 67 48 00 F1 93 7C A2 01 00 00")
        val f = V2Ble.parseFragment(bundle)!!
        assertEquals(0x32, f.transferId)
        assertEquals(20, f.totalLen)
        assertEquals(0, f.offset)
        val record = f.data
        assertEquals(20, record.size)
        assertEquals(V2Ble.REC_SUBMIT, V2Ble.recordType(record))
        assertEquals(2, com.mobiweave.phone.protocol.V2FrameCodec.readU16Le(record, 1))
        assertEquals(2, record[3].toInt())

        val expected = V2Ble.encodeSubmit(2, 2, positionPayload)
        assertArrayEquals(record, expected)
    }

    @Test
    fun `集合点 SUBMIT 发往全组`() {
        val bundle = hex("33 00 14 00 00 00 01 FF FF 03 80 61 9D 12 68 6A 67 48 E0 84 98 7C A2 01 00 00")
        val f = V2Ble.parseFragment(bundle)!!
        assertEquals(0x33, f.transferId)
        assertArrayEquals(f.data, V2Ble.encodeSubmit(0xFFFF, 3, rallyPayload))
    }

    @Test
    fun `私聊 SUBMIT 与样例一致`() {
        val bundle = hex("2A 00 16 00 00 00 01 02 00 06 FE DC BA 98 76 54 42 10 B1 23 45 67 89 AB CD EF 68 69")
        val f = V2Ble.parseFragment(bundle)!!
        val rec = f.data
        assertEquals(22, rec.size)
        assertEquals(1, rec[0].toInt())
        assertEquals(2, com.mobiweave.phone.protocol.V2FrameCodec.readU16Le(rec, 1))
        assertEquals(6, rec[3].toInt())
        val p = V2Payloads.decodePrivate(rec.copyOfRange(4, rec.size))!!
        assertEquals("hi", p.text)
    }

    @Test
    fun `INBOX_SYNC 与 INBOX_ACK 样例一致`() {
        assertArrayEquals(
            hex("04 00 00 00 00 00 00 00 00"),
            V2Ble.encodeInboxSync(0, 0),
        )
        assertArrayEquals(
            hex("06 07 00 00 00 01 00 00 00"),
            V2Ble.encodeInboxAck(7, 1),
        )
        assertArrayEquals(
            hex("30 00 09 00 00 00 04 00 00 00 00 00 00 00 00"),
            V2Ble.fragments(0x30, V2Ble.encodeInboxSync(0, 0), 14).first(),
        )
    }

    @Test
    fun `低 MTU 分片为 14 字节，收齐后还原记录`() {
        val record = V2Ble.encodeSubmit(2, 2, positionPayload)
        assertEquals(20, record.size)
        val parts = V2Ble.fragments(0x2B, record, maxChunk = 14)
        assertEquals(2, parts.size)
        assertEquals(6 + 14, parts[0].size)
        assertEquals(6 + 6, parts[1].size)

        val re = V2Ble.Reassembler()
        assertNull(re.feed(parts[0], 1_000))
        val done = re.feed(parts[1], 1_100)
        assertNotNull(done)
        assertArrayEquals(record, done)
    }

    @Test
    fun `偏移 0 重开新记录覆盖未完成碎片`() {
        val record = V2Ble.encodeSubmit(2, 2, positionPayload)
        val parts = V2Ble.fragments(1, record, maxChunk = 14)
        val re = V2Ble.Reassembler()
        assertNull(re.feed(parts[0], 1_000))
        // 没等第二片，直接来了新的偏移 0
        val second = V2Ble.fragments(2, record, maxChunk = 14)
        assertNull(re.feed(second[0], 2_000))
        assertArrayEquals(record, re.feed(second[1], 2_100))
    }

    @Test
    fun `断片或 ID 不一致就丢弃当前组装`() {
        val record = V2Ble.encodeSubmit(2, 2, positionPayload)
        val parts = V2Ble.fragments(7, record, maxChunk = 14)
        val re = V2Ble.Reassembler()
        assertNull(re.feed(parts[0], 1_000))
        // 发了个别的 transferId 的后续片
        val other = V2Ble.fragments(8, record, maxChunk = 14)
        assertNull(re.feed(other[1], 1_100))
        // 状态已清，必须从偏移 0 重来
        assertNull(re.feed(other[1], 1_200))
        assertNull(re.feed(parts[0], 1_300))
        assertArrayEquals(record, re.feed(parts[1], 1_400))
    }

    @Test
    fun `SUBMIT_RESULT 解析结果与消息键`() {
        val key = com.mobiweave.phone.protocol.V2MessageKey(0x0102030405060708L, 1, 7, 103)
        val rec = V2Ble.encodeSubmitResult(0x55, 0, key)
        val r = V2Ble.parseSubmitResult(rec)!!
        assertEquals(0x55, r.transferId)
        assertEquals(0, r.result)
        assertEquals(key, r.key)
        assertEquals(22, rec.size)
    }

    @Test
    fun `INBOX_STATUS 解析`() {
        val s = V2Ble.parseInboxStatus(V2Ble.encodeInboxStatus(7, 3))!!
        assertEquals(7L, s.boot)
        assertEquals(3L, s.cleared)
    }

    @Test
    fun `记录类型判定与空记录`() {
        assertEquals(-1, V2Ble.recordType(ByteArray(0)))
        assertEquals(V2Ble.REC_INBOX_ITEM, V2Ble.recordType(byteArrayOf(5)))
        assertTrue(V2Ble.parseSubmitResult(byteArrayOf(1, 2, 3)).let { it == null })
    }
}
