package com.mobiweave.phone.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MwFrameAssemblerTest {

    private fun frame(seq: Long, text: String = "hi") = MwFrame.Data(
        senderId = 1, receiverId = 2, sourceId = 1, destinationId = 2,
        messageId = MessageId(1, 7, seq),
        priority = 1, ageMs = 100, lifetimeMs = 60_000,
        hopCount = 1, hopLimit = 6,
        payloadType = MwSpec.PAYLOAD_TEXT,
        payload = text.toByteArray(),
    )

    @Test
    fun `半帧要等到后半截才出帧`() {
        val bytes = MwFrameCodec.encode(frame(1))
        val asm = MwFrameAssembler()
        val first = asm.feed(bytes.copyOfRange(0, 10))
        assertTrue(first.frames.isEmpty())
        assertTrue(asm.pendingBytes() > 0)

        val second = asm.feed(bytes.copyOfRange(10, bytes.size))
        assertEquals(1, second.frames.size)
        assertEquals(0, asm.pendingBytes())
    }

    @Test
    fun `一次收到三帧要全部切出来`() {
        val asm = MwFrameAssembler()
        val chunk = MwFrameCodec.encode(frame(1)) +
            MwFrameCodec.encode(frame(2)) +
            MwFrameCodec.encode(frame(3))
        val batch = asm.feed(chunk)
        assertEquals(3, batch.frames.size)
        assertEquals(listOf(1L, 2L, 3L), batch.frames.map { (it as MwFrame.Data).messageId.sequence })
    }

    @Test
    fun `帧前面有调试打印能跳到帧头`() {
        val asm = MwFrameAssembler()
        val garbage = "debug: hello\r\n".toByteArray()
        val batch = asm.feed(garbage + MwFrameCodec.encode(frame(9)))
        assertEquals(1, batch.frames.size)
        assertTrue(asm.badFrameCount() >= 1)     // 垃圾被记成坏帧，不静默吞掉
    }

    @Test
    fun `CRC 坏掉后还能接上后面的好帧`() {
        val asm = MwFrameAssembler()
        val broken = MwFrameCodec.encode(frame(4))
        broken[broken.size - 1] = (broken[broken.size - 1].toInt() xor 0xFF).toByte()
        val batch = asm.feed(broken + MwFrameCodec.encode(frame(5)))
        assertEquals(1, batch.frames.size)
        assertEquals(5L, (batch.frames[0] as MwFrame.Data).messageId.sequence)
        assertTrue(asm.badFrameCount() >= 1)
    }

    @Test
    fun `缓冲超上限且没有合法帧时清空并计数`() {
        // 造一个"声称正文 160 字节"的帧头，然后只喂一小截：
        // 解析器只能等（NeedMore），缓冲一超上限就必须放弃，不能无限吃内存。
        val asm = MwFrameAssembler(maxBufferBytes = 64)
        val header = byteArrayOf(0xA5.toByte(), 0x5A, 1, 1, 160.toByte(), 0)
        val batch = asm.feed(header + ByteArray(100) { 0x33 })
        assertTrue(batch.frames.isEmpty())
        assertTrue(asm.badFrameCount() >= 1)
        assertTrue(asm.droppedByteCount() >= 100)
        assertEquals(0, asm.pendingBytes())
    }

    @Test
    fun `纯垃圾字节逐个跳过并计数`() {
        val asm = MwFrameAssembler()
        val batch = asm.feed(ByteArray(50) { 0x11 })
        assertTrue(batch.frames.isEmpty())
        assertTrue(asm.badFrameCount() >= 40)
        assertTrue(asm.droppedByteCount() >= 40)
    }

    @Test
    fun `reset 之后计数归零`() {
        val asm = MwFrameAssembler()
        asm.feed(ByteArray(16) { 0x22 })
        asm.reset()
        assertEquals(0, asm.badFrameCount())
        assertEquals(0, asm.pendingBytes())
    }
}
