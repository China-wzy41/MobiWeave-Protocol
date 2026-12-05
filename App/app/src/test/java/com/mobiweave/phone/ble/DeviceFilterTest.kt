package com.mobiweave.phone.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * 设备过滤：只留自己的节点，别把共享单车扫进来。
 * 之前用「名字含 mobi」，结果 `Mobike 1234` 全被当成节点。
 */
class DeviceFilterTest {

    private val otherUuid = UUID.fromString("0000feaa-0000-1000-8000-00805f9b34fb")

    @Test
    fun `共享单车不能被当成节点`() {
        assertFalse(DeviceFilter.isLikelyNode("Mobike 2026", null))
        assertFalse(DeviceFilter.isLikelyNode("mobike-1234", emptyList()))
        assertFalse(DeviceFilter.isLikelyNode("Mobike", listOf(otherUuid)))
    }

    @Test
    fun `固件的节点名要能认出来`() {
        assertTrue(DeviceFilter.isLikelyNode("MobiWeave-A", null))
        assertTrue(DeviceFilter.isLikelyNode("MobiWeave-B", emptyList()))
        assertTrue(DeviceFilter.isLikelyNode("mobiweave-c", null))
    }

    @Test
    fun `广播带 UART 服务 UUID 就算不认识名字也认`() {
        assertTrue(DeviceFilter.isLikelyNode(null, listOf(DeviceFilter.SERVICE_UUID)))
        assertTrue(DeviceFilter.isLikelyNode("随便什么名字", listOf(otherUuid, DeviceFilter.SERVICE_UUID)))
    }

    @Test
    fun `官方 UART 示例名也认`() {
        assertTrue(DeviceFilter.isLikelyNode("UART Service", null))
    }

    @Test
    fun `没名字又没 UUID 就跳过`() {
        assertFalse(DeviceFilter.isLikelyNode(null, null))
        assertFalse(DeviceFilter.isLikelyNode("", emptyList()))
        assertFalse(DeviceFilter.isLikelyNode("   ", emptyList()))
    }

    @Test
    fun `名字必须以前缀开头 子串不算`() {
        // 名字里含 MobiWeave 但不在开头，不算
        assertFalse(DeviceFilter.isLikelyNode("My-MobiWeave", null))
    }
}
