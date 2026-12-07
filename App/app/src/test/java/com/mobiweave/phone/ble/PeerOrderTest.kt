package com.mobiweave.phone.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** 设备列表不能按 RSSI 排序，否则信号一抖就上下跳，点不中。 */
class PeerOrderTest {

    private data class Item(val name: String, val address: String, val rssi: Int)

    private val key: (Item) -> String = { it.address }

    @Test
    fun `新设备追加到末尾 顺序保持不变`() {
        val list = listOf(
            Item("A", "aa", -60),
            Item("B", "bb", -50),
        )
        val added = PeerOrder.upsert(list, Item("C", "cc", -30), key)
        assertEquals(listOf("aa", "bb", "cc"), added.map { it.address })
    }

    @Test
    fun `已有设备只更新内容 位置不动`() {
        val list = listOf(
            Item("A", "aa", -60),
            Item("B", "bb", -50),
        )
        // bb 信号变强，但绝不能跑到第一位去
        val updated = PeerOrder.upsert(list, Item("B", "bb", -20), key)
        assertEquals(listOf("aa", "bb"), updated.map { it.address })
        assertEquals(-20, updated[1].rssi)
    }

    @Test
    fun `信号强弱不影响顺序`() {
        var list = listOf(Item("A", "aa", -90))
        list = PeerOrder.upsert(list, Item("B", "bb", -40), key)
        list = PeerOrder.upsert(list, Item("A", "aa", -30), key)
        list = PeerOrder.upsert(list, Item("B", "bb", -95), key)
        assertEquals(listOf("aa", "bb"), list.map { it.address })
    }

    @Test
    fun `内容没变时返回同一个列表 不触发重组`() {
        val list = listOf(Item("A", "aa", -60))
        assertSame(list, PeerOrder.upsert(list, Item("A", "aa", -60), key))
    }
}
