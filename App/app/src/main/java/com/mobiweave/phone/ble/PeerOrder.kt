package com.mobiweave.phone.ble

/**
 * 设备列表的插入规则：**同一个地址只占一个位置，位置一旦确定就不再变**。
 *
 * 之前是按 RSSI 从强到弱排序，信号强度一直在变，列表就一秒上下跳好几次，
 * 想点某一台根本点不中。现在改成「先见先排、原地更新」：
 * 新设备追加到末尾，已经有的只更新名字和 RSSI，顺序不动。
 */
object PeerOrder {

    fun <T> upsert(existing: List<T>, item: T, address: (T) -> String): List<T> {
        val index = existing.indexOfFirst { address(it) == address(item) }
        if (index < 0) return existing + item
        if (existing[index] == item) return existing
        return existing.toMutableList().also { it[index] = item }
    }
}
