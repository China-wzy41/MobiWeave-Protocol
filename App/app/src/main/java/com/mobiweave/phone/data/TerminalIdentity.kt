package com.mobiweave.phone.data

import android.content.Context
import java.util.UUID

/**
 * 手机设备号（V2 `terminal_id`）：首次运行时随机生成 UUID v4，**按通常 UUID 字符串顺序编码为 16 字节**，
 * 持久保存。重启 App / 重连 / 换板子都继续用同一个号；换手机或重装生成新号。
 *
 * 同时保存收件箱读取进度（boot_counter + 本地收件序号），按 (group_id, device_id, terminal_id) 分开。
 */
object TerminalIdentity {
    private const val PREFS = "mobiweave_v2"
    private const val KEY_TERMINAL = "terminal_id"

    /** 读取或首次生成终端号（16 字节 UUID 原始字节）。 */
    fun ensure(context: Context): ByteArray {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_TERMINAL, null)
        if (saved != null && saved.length == 32) {
            val bytes = hexToBytes(saved)
            if (bytes.size == 16) return bytes
        }
        val bytes = newUuidV4Bytes()
        prefs.edit().putString(KEY_TERMINAL, bytesToHex(bytes)).apply()
        return bytes
    }

    /** 把 16 字节格式化成标准 UUID 字符串（8-4-4-4-12）。 */
    fun formatUuid(bytes: ByteArray): String {
        if (bytes.size != 16) return bytesToHex(bytes)
        val h = bytesToHex(bytes)
        return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-" +
            "${h.substring(16, 20)}-${h.substring(20, 32)}"
    }

    fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun hexToBytes(hex: String): ByteArray {
        val out = ArrayList<Byte>()
        var hi = -1
        for (c in hex) {
            val d = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> -1
            }
            if (d < 0) { hi = -1; continue }
            if (hi < 0) hi = d else { out.add(((hi shl 4) or d).toByte()); hi = -1 }
        }
        return out.toByteArray()
    }

    /** 随机 UUID v4 的 16 字节，字节顺序与 UUID 字符串一致。 */
    fun newUuidV4Bytes(): ByteArray {
        val u = UUID.randomUUID()
        val out = ByteArray(16)
        var msb = u.mostSignificantBits
        var lsb = u.leastSignificantBits
        for (i in 7 downTo 0) {
            out[i] = (msb and 0xFF).toByte()
            msb = msb ushr 8
        }
        for (i in 15 downTo 8) {
            out[i] = (lsb and 0xFF).toByte()
            lsb = lsb ushr 8
        }
        return out
    }

    // ---- 收件箱游标（按 组号+设备号+终端号 分开） ----

    private fun cursorKey(groupId: Long?, deviceId: Long?, terminalId: ByteArray): String =
        "cursor_${groupId ?: 0}_${deviceId ?: 0}_${bytesToHex(terminalId)}"

    fun loadCursor(
        context: Context,
        groupId: Long?,
        deviceId: Long?,
        terminalId: ByteArray,
    ): Pair<Long, Long> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(cursorKey(groupId, deviceId, terminalId), null) ?: return 0L to 0L
        val parts = raw.split(':')
        if (parts.size != 2) return 0L to 0L
        return (parts[0].toLongOrNull() ?: 0L) to (parts[1].toLongOrNull() ?: 0L)
    }

    fun saveCursor(
        context: Context,
        groupId: Long?,
        deviceId: Long?,
        terminalId: ByteArray,
        boot: Long,
        seq: Long,
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(cursorKey(groupId, deviceId, terminalId), "$boot:$seq").apply()
    }
}
