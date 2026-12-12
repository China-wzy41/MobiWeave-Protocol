package com.mobiweave.phone.protocol

import kotlin.random.Random

/**
 * 组网配置：一颗 64 位组号 + 本板的角色。
 *
 * 这是**手机与节点之间的本地配置**，不进无线帧——V1 帧已冻结，没有组号字段，
 * 组号只用于「同一组才允许配对」这一层判断。
 *
 * BLE 载荷固定 12 字节：
 * ```
 * 0..7   group_id  uint64 小端
 * 8      slot      1=A(节点1) 2=C(节点2) 3=B(节点3)
 * 9      role      1=队长 2=队员
 * 10     version   固定 1
 * 11     reserved  固定 0
 * ```
 * 写入后必须读回逐字节比对，一致才算保存成功。
 */
data class GroupConfig(
    val groupId: Long,
    val slot: Int,
    val role: Int,
) {
    fun encode(): ByteArray {
        val out = ByteArray(SIZE)
        var g = groupId
        for (i in 0 until 8) {
            out[i] = (g and 0xFF).toByte()
            g = g ushr 8
        }
        out[8] = slot.toByte()
        out[9] = role.toByte()
        out[10] = VERSION.toByte()
        out[11] = 0
        return out
    }

    /** 组号的显示形式：16 位十六进制，大写，按无符号解释。 */
    fun groupHex(): String = hex(groupId)

    companion object {
        const val SIZE = 12
        const val VERSION = 1

        const val SLOT_A = 1
        const val SLOT_C = 2
        const val SLOT_B = 3

        const val ROLE_LEADER = 1
        const val ROLE_MEMBER = 2

        fun slotName(slot: Int): String = when (slot) {
            SLOT_A -> "A（节点 1）"
            SLOT_C -> "C（节点 2，中继）"
            SLOT_B -> "B（节点 3）"
            else -> "未分配"
        }

        fun slotLetter(slot: Int): String = when (slot) {
            SLOT_A -> "A"
            SLOT_C -> "C"
            SLOT_B -> "B"
            else -> "?"
        }

        fun roleName(role: Int): String = when (role) {
            ROLE_LEADER -> "队长"
            ROLE_MEMBER -> "队员"
            else -> "未分配"
        }

        /** 解析节点回读的 12 字节；长度或版本不对返回 null。 */
        fun decode(bytes: ByteArray?): GroupConfig? {
            if (bytes == null || bytes.size < SIZE) return null
            if (bytes[10].toInt() and 0xFF != VERSION) return null
            var g = 0L
            for (i in 7 downTo 0) {
                g = (g shl 8) or (bytes[i].toLong() and 0xFF)
            }
            return GroupConfig(
                groupId = g,
                slot = bytes[8].toInt() and 0xFF,
                role = bytes[9].toInt() and 0xFF,
            )
        }

        /** 生成一个非零的 64 位组号。 */
        fun newGroupId(random: Random = Random.Default): Long {
            while (true) {
                val v = random.nextLong()
                if (v != 0L) return v
            }
        }

        fun hex(groupId: Long): String {
            val raw = java.lang.Long.toUnsignedString(groupId, 16).uppercase()
            return raw.padStart(16, '0')
        }

        /** 全零表示这块板还没被配置过。 */
        fun isBlank(bytes: ByteArray?): Boolean =
            bytes == null || bytes.size < SIZE || bytes.all { it == 0.toByte() }
    }
}
