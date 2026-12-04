package com.mobiweave.phone.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 全部按 docs/protocol/protocol-v1.md 的冻结部分核对，纯 JVM，不需要手机。 */
class MwFrameCodecTest {

    private fun dataFrame(
        payload: ByteArray = byteArrayOf(),
        payloadType: Int = MwSpec.PAYLOAD_TEXT,
        source: Int = 1,
        sender: Int = 1,
        receiver: Int = 2,
        destination: Int = 2,
    ) = MwFrame.Data(
        senderId = sender,
        receiverId = receiver,
        sourceId = source,
        destinationId = destination,
        messageId = MessageId(source, 7, 12),
        priority = 1,
        ageMs = 3500,
        lifetimeMs = 300_000,
        hopCount = 1,
        hopLimit = 6,
        payloadType = payloadType,
        payload = payload,
    )

    @Test
    fun `CRC-16 标准向量`() {
        // CRC-16/CCITT-FALSE 对 "123456789" 的标准结果是 0x29B1
        assertEquals(0x29B1, MwCrc16.compute("123456789".toByteArray()))
    }

    @Test
    fun `空载荷 DATA 帧长度是 36 字节`() {
        val bytes = MwFrameCodec.encode(dataFrame())
        assertEquals(36, bytes.size)
        assertEquals(0xA5.toByte(), bytes[0])
        assertEquals(0x5A.toByte(), bytes[1])
        assertEquals(1, bytes[2].toInt())
        assertEquals(1, bytes[3].toInt())       // frame_type = DATA
        assertEquals(28, MwFrameCodec.readU16(bytes, 4))  // body_length
    }

    @Test
    fun `DATA 编解码往返一致`() {
        val payload = "我在北坡".toByteArray(Charsets.UTF_8)
        val frame = dataFrame(payload = payload)
        val parsed = MwFrameCodec.parse(MwFrameCodec.encode(frame))
        assertTrue(parsed is MwFrameCodec.ParseResult.Ok)
        val ok = parsed as MwFrameCodec.ParseResult.Ok
        assertEquals(frame, ok.frame)
        assertEquals(frame.messageId.toString(), (ok.frame as MwFrame.Data).messageId.toString())
    }

    @Test
    fun `ACK 帧长度 23 字节且状态能解出来`() {
        val ack = MwFrame.Ack(
            senderId = 2, receiverId = 1,
            messageId = MessageId(1, 7, 12), status = AckStatus.ALREADY_HAVE,
        )
        val bytes = MwFrameCodec.encode(ack)
        assertEquals(23, bytes.size)
        val parsed = MwFrameCodec.parse(bytes) as MwFrameCodec.ParseResult.Ok
        val back = parsed.frame as MwFrame.Ack
        assertEquals(AckStatus.ALREADY_HAVE, back.status)
        assertEquals(MessageId(1, 7, 12), back.messageId)
    }

    @Test
    fun `CRC 错了要被拒`() {
        val bytes = MwFrameCodec.encode(dataFrame(payload = "x".toByteArray()))
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
        val parsed = MwFrameCodec.parse(bytes)
        assertTrue(parsed is MwFrameCodec.ParseResult.Bad)
        assertTrue((parsed as MwFrameCodec.ParseResult.Bad).reason.contains("CRC"))
    }

    @Test
    fun `帧头不对返回 Bad 且只跳 1 字节`() {
        val parsed = MwFrameCodec.parse(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0))
        assertTrue(parsed is MwFrameCodec.ParseResult.Bad)
        assertEquals(1, (parsed as MwFrameCodec.ParseResult.Bad).skip)
    }

    @Test
    fun `版本不认识要被拒`() {
        val bytes = MwFrameCodec.encode(dataFrame())
        bytes[2] = 2
        val parsed = MwFrameCodec.parse(bytes)
        assertTrue(parsed is MwFrameCodec.ParseResult.Bad)
        assertTrue((parsed as MwFrameCodec.ParseResult.Bad).reason.contains("版本"))
    }

    @Test
    fun `DATA 正文长度超出 28 到 160 要被拒`() {
        val bytes = MwFrameCodec.encode(dataFrame())
        bytes[4] = 200.toByte()   // body_length = 200 > 160
        bytes[5] = 0
        val parsed = MwFrameCodec.parse(bytes)
        assertTrue(parsed is MwFrameCodec.ParseResult.Bad)
    }

    @Test
    fun `数据不够时返回 NeedMore 而不是报错`() {
        val bytes = MwFrameCodec.encode(dataFrame(payload = "hello".toByteArray()))
        assertTrue(MwFrameCodec.parse(bytes.copyOfRange(0, bytes.size - 1)) is MwFrameCodec.ParseResult.NeedMore)
    }

    @Test
    fun `地址 0 是保留值 不能当有效节点`() {
        val bytes = MwFrameCodec.encode(dataFrame(source = 0))
        val parsed = MwFrameCodec.parse(bytes)
        assertTrue(parsed is MwFrameCodec.ParseResult.Bad)
    }

    @Test
    fun `位置载荷能通过 DATA 帧带走`() {
        val pos = GeoPosition(31.2304, 121.4737)
        val frame = dataFrame(payload = PositionPayload.encode(pos), payloadType = MwSpec.PAYLOAD_POSITION)
        val parsed = MwFrameCodec.parse(MwFrameCodec.encode(frame)) as MwFrameCodec.ParseResult.Ok
        val back = (parsed.frame as MwFrame.Data).payloadAsPosition()
        assertNotNull(back)
        assertEquals(31.2304, back!!.lat, 1e-7)
        assertEquals(121.4737, back.lon, 1e-7)
    }

    @Test
    fun `位置载荷长度不对时解码返回 null`() {
        assertNull(PositionPayload.decode(ByteArray(7)))
        assertNull(PositionPayload.decode(ByteArray(9)))
    }

    @Test
    fun `协议文档给的位置编码样例要一字不差`() {
        // protocol-v1.md：纬度 31.2304、经度 121.4737 → 80 61 9D 12 68 6A 67 48
        val expected = byteArrayOf(
            0x80.toByte(), 0x61, 0x9D.toByte(), 0x12,
            0x68, 0x6A, 0x67, 0x48,
        )
        assertArrayEquals(expected, PositionPayload.encode(GeoPosition(31.2304, 121.4737)))
    }

    @Test
    fun `零度零度是合法坐标`() {
        val back = PositionPayload.decode(PositionPayload.encode(GeoPosition(0.0, 0.0)))
        assertEquals(0.0, back!!.lat, 0.0)
        assertEquals(0.0, back.lon, 0.0)
    }

    @Test
    fun `纬度越界编码要报错`() {
        var threw = false
        try {
            PositionPayload.encode(GeoPosition(91.0, 0.0))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `半数向远离零的方向取整`() {
        // 0.00000005 度 = 0.5 个 e7 单位，应进位到 1；负对称到 -1
        assertEquals(1L, PositionPayload.toE7(0.00000005))
        assertEquals(-1L, PositionPayload.toE7(-0.00000005))
    }
}
