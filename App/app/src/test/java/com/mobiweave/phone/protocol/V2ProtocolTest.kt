package com.mobiweave.phone.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对照 `docs/protocol/protocol-v2-draft.md` 第 6 节的字节样例。 */
class V2ProtocolTest {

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

    private val unicastPositionData = hex(
        "A5 5A 02 01 44 00 08 07 06 05 04 03 02 01 01 00 " +
            "02 00 01 00 02 00 07 00 00 00 67 00 00 00 01 00 " +
            "00 00 00 60 EA 00 00 01 02 02 00 11 22 33 44 55 " +
            "46 77 88 99 AA BB CC DD EE FF 80 61 9D 12 68 6A " +
            "67 48 00 F1 93 7C A2 01 00 00 C5 0C",
    )

    private val unicastAck = hex(
        "A5 5A 02 02 17 00 08 07 06 05 04 03 02 01 02 00 " +
            "01 00 01 00 07 00 00 00 67 00 00 00 00 53 21",
    )

    private val groupRallyData = hex(
        "A5 5A 02 01 44 00 08 07 06 05 04 03 02 01 01 00 " +
            "FF FF 01 00 FF FF 07 00 00 00 67 00 00 00 01 00 " +
            "00 00 00 60 EA 00 00 01 02 03 00 11 22 33 44 55 " +
            "46 77 88 99 AA BB CC DD EE FF 80 61 9D 12 68 6A " +
            "67 48 E0 84 98 7C A2 01 00 00 17 59",
    )

    private val privateChatData = hex(
        "A5 5A 02 01 46 00 08 07 06 05 04 03 02 01 01 00 " +
            "02 00 01 00 02 00 07 00 00 00 68 00 00 00 00 00 " +
            "00 00 00 60 EA 00 00 01 08 06 00 11 22 33 44 55 " +
            "46 77 88 99 AA BB CC DD EE FF FE DC BA 98 76 54 " +
            "42 10 B1 23 45 67 89 AB CD EF 68 69 CC 62",
    )

    @Test
    fun `单播位置 DATA 逐字节往返一致`() {
        val r = V2FrameCodec.parse(unicastPositionData)
        assertTrue(r is V2ParseResult.Ok)
        val f = (r as V2ParseResult.Ok).frame as V2Frame.Data
        assertEquals(0x0102030405060708L, f.groupId)
        assertEquals(1, f.senderId)
        assertEquals(2, f.receiverId)
        assertEquals(1, f.sourceId)
        assertEquals(2, f.destinationId)
        assertEquals(MessageId(1, 7, 103), f.messageId)
        assertEquals(1, f.priority)
        assertEquals(0L, f.ageMs)
        assertEquals(60000L, f.lifetimeMs)
        assertEquals(1, f.hopCount)
        assertEquals(2, f.hopLimit)
        assertEquals(V2Spec.PAYLOAD_POSITION, f.payloadType)
        assertEquals(16, f.terminalId.size)
        assertArrayEquals(
            byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x46, 0x77, 0x88.toByte(), 0x99.toByte(),
                0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte()),
            f.terminalId,
        )
        assertArrayEquals(unicastPositionData, V2FrameCodec.encode(f))
    }

    @Test
    fun `单播位置的时间戳解码正确`() {
        val f = (V2FrameCodec.parse(unicastPositionData) as V2ParseResult.Ok).frame as V2Frame.Data
        val p = V2Payloads.decodeTimedPosition(f.payload)!!
        assertEquals(31.2304, p.lat, 1e-7)
        assertEquals(121.4737, p.lon, 1e-7)
        assertEquals(1797386400000L, p.atMs)
    }

    @Test
    fun `ACK 逐字节往返一致`() {
        val r = V2FrameCodec.parse(unicastAck)
        val a = (r as V2ParseResult.Ok).frame as V2Frame.Ack
        assertEquals(0x0102030405060708L, a.groupId)
        assertEquals(2, a.senderId)
        assertEquals(1, a.receiverId)
        assertEquals(MessageId(1, 7, 103), a.messageId)
        assertEquals(AckStatus.ACCEPTED, a.status)
        assertArrayEquals(unicastAck, V2FrameCodec.encode(a))
    }

    @Test
    fun `群聊集合点 DATA 解码与往返`() {
        val f = (V2FrameCodec.parse(groupRallyData) as V2ParseResult.Ok).frame as V2Frame.Data
        assertEquals(V2Spec.BROADCAST, f.destinationId)
        assertEquals(V2Spec.BROADCAST, f.receiverId)
        assertEquals(V2Spec.PAYLOAD_RALLY, f.payloadType)
        val p = V2Payloads.decodeTimedPosition(f.payload)!!
        assertEquals(1797386700000L, p.atMs)
        assertArrayEquals(groupRallyData, V2FrameCodec.encode(f))
    }

    @Test
    fun `旧 8 字节位置载荷被拒绝`() {
        val coord = PositionPayload.encode(GeoPosition(31.2304, 121.4737))
        assertEquals(8, coord.size)
        assertNull(V2Payloads.decodeTimedPosition(coord))
    }

    @Test
    fun `8 字节坐标本身仍能解出，但必须包成 16 字节才算合法`() {
        val p = V2Payloads.encodeTimedPosition(31.2304, 121.4737, 0)
        assertEquals(16, p.size)
        val d = V2Payloads.decodeTimedPosition(p)!!
        assertEquals(0L, d.atMs)
        assertEquals(31.2304, d.lat, 1e-7)
    }

    @Test
    fun `私聊 DATA 解码`() {
        val f = (V2FrameCodec.parse(privateChatData) as V2ParseResult.Ok).frame as V2Frame.Data
        assertEquals(V2Spec.PAYLOAD_PRIVATE, f.payloadType)
        assertEquals(104L, f.messageId.sequence)
        val p = V2Payloads.decodePrivate(f.payload)!!
        assertEquals("hi", p.text)
        assertEquals(16, p.destinationTerminalId.size)
        assertArrayEquals(privateChatData, V2FrameCodec.encode(f))
    }

    @Test
    fun `名称公告编解码`() {
        val a = V2Payloads.encodeAnnouncement(3, "领队")!!
        val d = V2Payloads.decodeAnnouncement(a)!!
        assertEquals(3L, d.version)
        assertEquals("领队", d.name)
        assertNull(V2Payloads.encodeAnnouncement(0, "x"))
        assertNull(V2Payloads.encodeAnnouncement(1, ""))
    }

    @Test
    fun `坏 CRC 被拒`() {
        val bad = unicastPositionData.copyOf()
        bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 0xFF).toByte()
        val r = V2FrameCodec.parse(bad)
        assertTrue(r is V2ParseResult.Bad)
        assertEquals("BAD_CRC", (r as V2ParseResult.Bad).reason)
    }

    @Test
    fun `V1 帧不被当成 V2`() {
        val v1 = hex("A5 5A 01 01 24 00 00 00 00 00 00 00 03 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 03 80 61 9D 12 68 6A 67 48 6E 74")
        val r = V2FrameCodec.parse(v1)
        assertTrue(r is V2ParseResult.Bad)
        assertEquals("UNSUPPORTED_VERSION", (r as V2ParseResult.Bad).reason)
    }
    @Test
    fun `私聊载荷编码：16 字节目标终端 + UTF-8 文本`() {
        val dest = hex("FE DC BA 98 76 54 42 10 B1 23 45 67 89 AB CD EF")
        val payload = V2Payloads.encodePrivate(dest, "hi")!!
        assertEquals(18, payload.size)
        assertArrayEquals(dest, payload.copyOfRange(0, 16))
        val decoded = V2Payloads.decodePrivate(payload)!!
        assertEquals("hi", decoded.text)
        assertArrayEquals(dest, decoded.destinationTerminalId)
        assertNull(V2Payloads.encodePrivate(dest, ""))
        assertNull(V2Payloads.encodePrivate(ByteArray(15), "hi"))
    }
}