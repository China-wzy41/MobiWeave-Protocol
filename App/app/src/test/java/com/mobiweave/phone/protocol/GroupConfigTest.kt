package com.mobiweave.phone.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GroupConfigTest {

    @Test
    fun `编码是 12 字节且字段位置固定`() {
        val cfg = GroupConfig(0x0102030405060708L, GroupConfig.SLOT_C, GroupConfig.ROLE_MEMBER)
        val bytes = cfg.encode()
        assertEquals(12, bytes.size)
        // 小端：最低字节在前
        assertEquals(0x08, bytes[0].toInt() and 0xFF)
        assertEquals(0x01, bytes[7].toInt() and 0xFF)
        assertEquals(GroupConfig.SLOT_C, bytes[8].toInt())
        assertEquals(GroupConfig.ROLE_MEMBER, bytes[9].toInt())
        assertEquals(GroupConfig.VERSION, bytes[10].toInt())
        assertEquals(0, bytes[11].toInt())
    }

    @Test
    fun `编码再解码能还原`() {
        val cfg = GroupConfig(0x7FFFFFFFFFFFFFFFL, GroupConfig.SLOT_A, GroupConfig.ROLE_LEADER)
        assertEquals(cfg, GroupConfig.decode(cfg.encode()))
    }

    @Test
    fun `负数组号也能原样往返`() {
        val cfg = GroupConfig(-1L, GroupConfig.SLOT_B, GroupConfig.ROLE_MEMBER)
        assertEquals(cfg, GroupConfig.decode(cfg.encode()))
        assertEquals("FFFFFFFFFFFFFFFF", cfg.groupHex())
    }

    @Test
    fun `长度不足或版本不对就拒绝`() {
        assertNull(GroupConfig.decode(null))
        assertNull(GroupConfig.decode(ByteArray(11)))
        val bad = GroupConfig(1L, 1, 1).encode().also { it[10] = 9 }
        assertNull(GroupConfig.decode(bad))
    }

    @Test
    fun `全零视为未配置`() {
        assertTrue(GroupConfig.isBlank(null))
        assertTrue(GroupConfig.isBlank(ByteArray(12)))
        assertTrue(!GroupConfig.isBlank(GroupConfig(1L, 1, 1).encode()))
    }

    @Test
    fun `生成的组号非零且能往返`() {
        repeat(200) {
            val g = GroupConfig.newGroupId(Random(it))
            assertTrue("组号不能为 0", g != 0L)
            val cfg = GroupConfig(g, GroupConfig.SLOT_A, GroupConfig.ROLE_LEADER)
            assertEquals(cfg, GroupConfig.decode(cfg.encode()))
        }
    }

    @Test
    fun `组号显示为 16 位十六进制`() {
        assertEquals("0000000000000001", GroupConfig.hex(1L))
        assertEquals(16, GroupConfig.hex(Long.MIN_VALUE).length)
    }

    @Test
    fun `角色与槽位名称`() {
        assertEquals("A（节点 1）", GroupConfig.slotName(GroupConfig.SLOT_A))
        assertEquals("队长", GroupConfig.roleName(GroupConfig.ROLE_LEADER))
        assertArrayEquals(byteArrayOf(), byteArrayOf())
    }
}
