package com.mobiweave.phone.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 交叉验证：这些字节是**仓库 main 上的参考实现** `tools/mwframe.py` 生成的，
 * 不是我这边算的。能对上就说明两套实现互通，不是自说自话。
 */
class MwCrossCheckTest {

    private fun hex(text: String): ByteArray =
        text.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    // Python: encode_data(1,2,1,2,7,12,1,3500,300000,1,6, pos, payload_type=2)
    // pos = 31.2304 / 121.4737
    private val refData = hex(
        "a5 5a 01 01 24 00 01 00 02 00 01 00 02 00 07 00 00 00 0c 00 00 00 01 " +
            "ac 0d 00 00 e0 93 04 00 01 06 02 80 61 9d 12 68 6a 67 48 81 fa",
    )

    // Python: encode_ack(2,1,1,7,12,1)  status=1 ALREADY_HAVE
    private val refAck = hex(
        "a5 5a 01 02 0f 00 02 00 01 00 01 00 07 00 00 00 0c 00 00 00 01 d1 92",
    )

    // Python: encode_data(1,2,1,2,7,13,1,0,0,1,6, "我在北坡", payload_type=1)
    private val refText = hex(
        "a5 5a 01 01 28 00 01 00 02 00 01 00 02 00 07 00 00 00 0d 00 00 00 01 " +
            "00 00 00 00 00 00 00 00 01 06 01 e6 88 91 e5 9c a8 e5 8c 97 e5 9d a1 c7 b2",
    )

    @Test
    fun `参考实现的 DATA 帧能被解析`() {
        val parsed = MwFrameCodec.parse(refData)
        assertTrue(parsed is MwFrameCodec.ParseResult.Ok)
        val data = (parsed as MwFrameCodec.ParseResult.Ok).frame as MwFrame.Data
        assertEquals(1, data.senderId)
        assertEquals(2, data.receiverId)
        assertEquals(MessageId(1, 7, 12), data.messageId)
        assertEquals(2, data.payloadType)
        assertEquals(MwSpec.POSITION_PAYLOAD_LEN, data.payload.size)
        assertEquals(31.2304, data.payloadAsPosition()!!.lat, 1e-7)
        assertEquals(121.4737, data.payloadAsPosition()!!.lon, 1e-7)
        assertEquals(44, (parsed as MwFrameCodec.ParseResult.Ok).consumed)
    }

    @Test
    fun `我的编码结果与参考实现逐字节一致 - DATA`() {
        val mine = MwFrameCodec.encode(
            MwFrame.Data(
                senderId = 1, receiverId = 2, sourceId = 1, destinationId = 2,
                messageId = MessageId(1, 7, 12), priority = 1,
                ageMs = 3500, lifetimeMs = 300000, hopCount = 1, hopLimit = 6,
                payloadType = MwSpec.PAYLOAD_POSITION,
                payload = PositionPayload.encode(GeoPosition(31.2304, 121.4737)),
            ),
        )
        assertArrayEquals(refData, mine)
    }

    @Test
    fun `我的编码结果与参考实现逐字节一致 - ACK`() {
        val mine = MwFrameCodec.encode(
            MwFrame.Ack(
                senderId = 2, receiverId = 1,
                messageId = MessageId(1, 7, 12), status = AckStatus.ALREADY_HAVE,
            ),
        )
        assertArrayEquals(refAck, mine)
    }

    @Test
    fun `我的编码结果与参考实现逐字节一致 - 中文文字`() {
        val mine = MwFrameCodec.encode(
            MwFrame.Data(
                senderId = 1, receiverId = 2, sourceId = 1, destinationId = 2,
                messageId = MessageId(1, 7, 13), priority = 1,
                ageMs = 0, lifetimeMs = 0, hopCount = 1, hopLimit = 6,
                payloadType = MwSpec.PAYLOAD_TEXT,
                payload = "我在北坡".toByteArray(Charsets.UTF_8),
            ),
        )
        assertArrayEquals(refText, mine)
        val back = (MwFrameCodec.parse(refText) as MwFrameCodec.ParseResult.Ok).frame as MwFrame.Data
        assertEquals("我在北坡", back.payloadAsText())
    }

    // 下面两帧由 A 的中继固件（RelyV1.6 的 mw::encodeData）生成，模拟「节点通知给手机」的字节。
    private val relayNotifyPosition = hex(
        "A5 5A 01 01 24 00 02 00 03 00 01 00 03 00 07 00 00 00 02 00 00 00 00 DC 05 00 00 60 EA 00 00 02 02 02 80 61 9D 12 68 6A 67 48 F9 3F",
    )
    private val relayNotifyText = hex(
        "A5 5A 01 01 25 00 02 00 03 00 01 00 03 00 07 00 00 00 01 00 00 00 00 00 00 00 00 60 EA 00 00 02 02 01 41 31 20 E4 BD A0 E5 A5 BD A2 68",
    )

    @Test
    fun `中继固件通知的位置帧能被手机解析`() {
        val parsed = MwFrameCodec.parse(relayNotifyPosition)
        assertTrue(parsed is MwFrameCodec.ParseResult.Ok)
        val data = (parsed as MwFrameCodec.ParseResult.Ok).frame as MwFrame.Data
        assertEquals(2, data.senderId)
        assertEquals(3, data.receiverId)
        assertEquals(3, data.destinationId)
        assertEquals(MessageId(1, 7, 2), data.messageId)
        assertEquals(1500L, data.ageMs)
        assertEquals(60000L, data.lifetimeMs)
        assertEquals(2, data.hopCount)
        assertEquals(2, data.hopLimit)
        assertEquals(MwSpec.PAYLOAD_POSITION, data.payloadType)
        assertEquals(31.2304, data.payloadAsPosition()!!.lat, 1e-7)
        assertEquals(121.4737, data.payloadAsPosition()!!.lon, 1e-7)
    }

    @Test
    fun `中继固件通知的文本帧能被手机解析`() {
        val parsed = MwFrameCodec.parse(relayNotifyText)
        val data = (parsed as MwFrameCodec.ParseResult.Ok).frame as MwFrame.Data
        assertEquals(MwSpec.PAYLOAD_TEXT, data.payloadType)
        assertEquals("A1 你好", data.payloadAsText())
        assertEquals(MessageId(1, 7, 1), data.messageId)
    }
}