package com.mobiweave.phone.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** 纯字节逻辑：UUID v4 生成、UUID 字符串格式、十六进制往返。 */
class TerminalIdentityTest {

    @Test
    fun `UUID v4 16 字节，版本和变体位正确`() {
        val b = TerminalIdentity.newUuidV4Bytes()
        assertEquals(16, b.size)
        assertEquals(4, (b[6].toInt() ushr 4) and 0x0F)
        assertEquals(2, (b[8].toInt() ushr 6) and 0x03)
    }

    @Test
    fun `标准 UUID 字符串顺序编码`() {
        val b = TerminalIdentity.hexToBytes("00112233445546778899aabbccddeeff")
        assertEquals(16, b.size)
        assertEquals("00112233-4455-4677-8899-aabbccddeeff", TerminalIdentity.formatUuid(b))
        assertEquals("00112233445546778899aabbccddeeff", TerminalIdentity.bytesToHex(b))
    }
}
