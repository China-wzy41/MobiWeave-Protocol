package com.mobiweave.phone.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提交帧（手机 → 节点）：传输方式已定为 A 路——BLE 上写一整条 V1 DATA 帧，
 * 身份字段由节点覆盖，所以这里全是 0。
 *
 * 期望字节由仓库参考实现 `tools/mwframe.py` 生成，两边必须逐字节一致。
 */
class SubmissionTest {

    private fun hex(text: String): ByteArray =
        text.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    // python: encode_data(0,0,0,3,0,0,0,0,0,0,0, "A1 你好", payload_type=1)
    private val refText = hex(
        "A5 5A 01 01 25 00 00 00 00 00 00 00 03 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 01 41 31 20 E4 BD A0 E5 A5 BD 24 E6",
    )
    // python: encode_data(0,0,0,3,0,0,0,0,0,0,0, pos, payload_type=2)
    private val refPosition = hex(
        "A5 5A 01 01 24 00 00 00 00 00 00 00 03 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 02 80 61 9D 12 68 6A 67 48 4D 9F",
    )
    @Test
    fun `文本提交帧与参考实现逐字节一致`() {
        val frame = Submission.text(destination = 3, text = "A1 你好")
        val bytes = Submission.bytes(frame)
        assertEquals(45, bytes.size)
        assertArrayEquals(refText, bytes)
    }

    @Test
    fun `位置提交帧与参考实现逐字节一致`() {
        val frame = Submission.position(destination = 3, lat = 31.2304, lon = 121.4737)
        val bytes = Submission.bytes(frame)
        assertEquals(44, bytes.size)
        assertArrayEquals(refPosition, bytes)
    }

    @Test
    fun `提交帧的身份字段必须全为 0`() {
        val d = Submission.text(destination = 3, text = "hi")
        assertEquals(0, d.senderId)
        assertEquals(0, d.receiverId)
        assertEquals(0, d.sourceId)
        assertEquals(0L, d.messageId.bootCounter)
        assertEquals(0L, d.messageId.sequence)
        assertEquals(0, d.hopLimit)
        assertEquals(3, d.destinationId)
        assertEquals(MwSpec.PAYLOAD_TEXT, d.payloadType)
    }

    @Test
    fun `提交帧自己不能被严格解析器接受`() {
        // 这是设计使然：身份字段为 0，节点侧要走宽松校验，不能套用无线侧的严格检查。
        val bytes = Submission.bytes(Submission.text(destination = 3, text = "hi"))
        assertTrue(MwFrameCodec.parse(bytes) is MwFrameCodec.ParseResult.Bad)
    }

    @Test
    fun `文本超过 132 字节直接拒绝 不截断`() {
        var threw = false
        try {
            Submission.text(destination = 3, text = "a".repeat(133))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `目的地址 0 和 65535 是保留值`() {
        for (dest in listOf(0, 65535)) {
            var threw = false
            try {
                Submission.text(destination = dest, text = "x")
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("dest=$dest 应该被拒", threw)
        }
    }

    @Test
    fun `位置越界直接拒绝`() {
        var threw = false
        try {
            Submission.position(destination = 3, lat = 91.0, lon = 0.0)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `十六进制输出便于贴到串口工具`() {
        val bytes = Submission.bytes(Submission.text(destination = 3, text = "A"))
        assertTrue(Submission.hex(bytes).startsWith("A5 5A 01 01"))
    }
    // 集合点提交帧（payload_type=3）的黄金向量，由仓库参考实现 tools/mwframe.py 生成：
    // 目的地 3、身份字段全 0、坐标 31.2304/121.4737。
    private val rallyGolden = hex(
        "A5 5A 01 01 24 00 00 00 00 00 00 " +
            "00 03 00 00 00 00 00 00 00 00 00 " +
            "00 00 00 00 00 00 00 00 00 00 00 " +
            "03 80 61 9D 12 68 6A 67 48 6E 74 ",
    )

    @Test
    fun `集合点提交帧与参考实现逐字节一致`() {
        val bytes = Submission.bytes(Submission.rally(3, 31.2304, 121.4737))
        assertEquals(44, bytes.size)
        assertArrayEquals(rallyGolden, bytes)
    }

    @Test
    fun `集合点载荷类型是3`() {
        val frame = Submission.rally(3, 31.2304, 121.4737)
        assertEquals(3, frame.payloadType)
        assertEquals(8, frame.payload.size)
        assertEquals(3, frame.destinationId)
        // 身份字段必须全 0，由节点覆盖
        assertEquals(0, frame.senderId)
        assertEquals(0, frame.sourceId)
        assertEquals(0L, frame.messageId.bootCounter)
    }

    @Test
    fun `集合点坐标越界被拒`() {
        try {
            Submission.rally(3, 91.0, 121.4737)
            fail("纬度 91 应该被拒")
        } catch (_: IllegalArgumentException) {
            // 预期
        }
    }
}