package com.mobiweave.phone.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineAssemblerTest {

    @Test
    fun `一次收到半行 后续补齐才能解析`() {
        val asm = LineAssembler()
        assertTrue(asm.feed("""{"v":1,"t":"pos","src":1""").isEmpty())
        val lines = asm.feed(""","seq":1,"ts":1,"lat":30,"lon":120}""" + "\n")
        assertEquals(1, lines.size)
        assertTrue(FrameCodec.decode(lines[0]) is DecodeResult.Ok)
    }

    @Test
    fun `一次收到多行能全部切开`() {
        val asm = LineAssembler()
        val lines = asm.feed("a\nb\nc\n")
        assertEquals(listOf("a", "b", "c"), lines)
    }

    @Test
    fun `CRLF 也认`() {
        val asm = LineAssembler()
        assertEquals(listOf("hello"), asm.feed("hello\r\n"))
    }

    @Test
    fun `一直不给换行就丢弃并计数`() {
        val asm = LineAssembler(maxBufferBytes = 32)
        asm.feed("x".repeat(40))
        assertEquals(1, asm.droppedCount())
        assertEquals(0, asm.pendingChars())
    }

    @Test
    fun `空行不产生内容`() {
        val asm = LineAssembler()
        assertTrue(asm.feed("\n\n\n").isEmpty())
    }
}
