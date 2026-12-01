package com.mobiweave.phone.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 JVM 测试，不需要手机也不需要板子。跑 `gradlew test` 就行。 */
class FrameCodecTest {

    @Test
    fun `pos 帧编解码往返一致`() {
        val frame = PosFrame(src = 3, seq = 42, ts = 1733000000123L, lat = 30.274084, lon = 120.15507, acc = 8.5, fix = "gnss")
        val line = FrameCodec.encode(frame)
        val decoded = FrameCodec.decode(line)
        assertTrue("应当解析成功: $line", decoded is DecodeResult.Ok)
        val pos = (decoded as DecodeResult.Ok).frame as PosFrame
        assertEquals(3, pos.src)
        assertEquals(42, pos.seq)
        assertEquals(30.274084, pos.lat, 1e-9)
        assertEquals(120.15507, pos.lon, 1e-9)
        assertEquals(8.5, pos.acc!!, 1e-9)
        assertEquals("gnss", pos.fix)
    }

    @Test
    fun `没有精度的坐标不能被当成 0 米精度`() {
        val frame = PosFrame(src = 1, seq = 1, ts = 1L, lat = 30.0, lon = 120.0, acc = null)
        val decoded = FrameCodec.decode(FrameCodec.encode(frame)) as DecodeResult.Ok
        val pos = decoded.frame as PosFrame
        assertEquals(null, pos.acc)
    }

    @Test
    fun `坏 JSON 不抛异常`() {
        val result = FrameCodec.decode("{这个不是 json")
        assertTrue(result is DecodeResult.Fail)
        assertEquals("bad_json", (result as DecodeResult.Fail).reason)
    }

    @Test
    fun `版本不认识就拒绝`() {
        val result = FrameCodec.decode("""{"v":2,"t":"pos","src":1,"seq":1,"ts":1,"lat":30,"lon":120}""")
        assertEquals("bad_version", (result as DecodeResult.Fail).reason)
    }

    @Test
    fun `坐标越界要拒绝`() {
        val result = FrameCodec.decode("""{"v":1,"t":"pos","src":1,"seq":1,"ts":1,"lat":91,"lon":120}""")
        assertEquals("bad_coord", (result as DecodeResult.Fail).reason)
    }

    @Test
    fun `未知类型保留原文不猜测`() {
        val result = FrameCodec.decode("""{"v":1,"t":"ping","src":9,"seq":1,"ts":1,"x":1}""")
        val frame = (result as DecodeResult.Ok).frame
        assertTrue(frame is UnknownFrame)
        assertEquals("ping", frame.t)
    }

    @Test
    fun `ack 的 for 字段必须存在`() {
        val bad = FrameCodec.decode("""{"v":1,"t":"ack","src":1,"seq":0,"ts":1}""")
        assertEquals("no_for", (bad as DecodeResult.Fail).reason)

        val ok = FrameCodec.decode("""{"v":1,"t":"ack","src":1,"seq":0,"ts":1,"for":42}""")
        assertEquals(42, ((ok as DecodeResult.Ok).frame as AckFrame).forSeq)
    }

    @Test
    fun `超长的一行在解析前就被拒绝`() {
        val long = """{"v":1,"t":"txt","src":1,"seq":1,"ts":1,"text":"${"啊".repeat(200)}"}"""
        val result = FrameCodec.decode(long)
        assertEquals("too_long", (result as DecodeResult.Fail).reason)
    }

    @Test
    fun `文字超过 120 字节要拒绝`() {
        val text = "a".repeat(121)
        val line = """{"v":1,"t":"txt","src":1,"seq":1,"ts":1,"text":"$text"}"""
        assertEquals("text_too_long", (FrameCodec.decode(line) as DecodeResult.Fail).reason)
    }
}
