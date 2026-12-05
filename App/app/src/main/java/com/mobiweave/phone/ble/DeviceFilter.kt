package com.mobiweave.phone.ble

import java.util.UUID

/**
 * 判断扫到的一台 BLE 设备是不是我们自己的节点。
 *
 * 之前的规则是「名字里含 mobi/node/esp/uart」，结果把共享单车 `Mobike` 全扫出来了——
 * 因为 "Mobike" 里含 "mobi"。所以改成两条硬条件：
 *
 * 1. **广播里带 UART 服务 UUID** —— 最可靠，固件本来就在广播这个；
 * 2. 名字**以**节点名前缀开头（`MobiWeave-…`），或正好是 `UART Service`。
 *
 * 只用前缀匹配，不用子串匹配。
 */
object DeviceFilter {

    val SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")

    /** 必须以这些开头（忽略大小写）。固件里端点板叫 MobiWeave-A / MobiWeave-B。 */
    private val NAME_PREFIXES = listOf(
        "mobiweave",   // 当前固件
        "uart service", // 官方 UART 示例的默认名
        "node-",
        "mwnode",
    )

    fun isLikelyNode(name: String?, advertisedServiceUuids: List<UUID>?): Boolean {
        if (advertisedServiceUuids?.any { it == SERVICE_UUID } == true) return true
        val trimmed = name?.trim() ?: return false
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        return NAME_PREFIXES.any { lower.startsWith(it) }
    }
}
