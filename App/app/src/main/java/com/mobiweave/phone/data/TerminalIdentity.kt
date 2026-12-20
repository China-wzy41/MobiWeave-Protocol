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

    // ---- 协议模式：auto / V1 / V2（连接时强制指定） ----

    fun protocolMode(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("protocol_mode", "auto") ?: "auto"

    fun saveProtocolMode(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("protocol_mode", value).apply()
    }

    // ---- 终端名与组名（V2 类型 4/5 公告）：名称持久保存，版本号用于按新旧应用 ----

    /** 终端名称；没设过时给一个默认名（用终端号后 4 位）。 */
    fun terminalName(context: Context, terminalId: ByteArray): String {
        val hex = bytesToHex(terminalId)
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("terminal_name_$hex", null)
        if (!saved.isNullOrBlank()) return saved
        return "手机-" + hex.takeLast(4).uppercase()
    }

    /** 改名，同时把该 (组号, 终端号) 的名称版本号 +1；返回新版本（首次为 1）。 */
    fun renameTerminal(context: Context, groupId: Long, terminalId: ByteArray, name: String): Long {
        val hex = bytesToHex(terminalId)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "terminal_name_ver_${groupId}_$hex"
        val next = (prefs.getLong(key, 0L)).let { if (it <= 0L) 1L else it + 1 }
        prefs.edit()
            .putString("terminal_name_$hex", name)
            .putLong(key, next)
            .apply()
        return next
    }

    fun terminalNameVersion(context: Context, groupId: Long, terminalId: ByteArray): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("terminal_name_ver_${groupId}_${bytesToHex(terminalId)}", 0L)

    fun setTerminalNameVersion(context: Context, groupId: Long, terminalId: ByteArray, version: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("terminal_name_ver_${groupId}_${bytesToHex(terminalId)}", version)
            .apply()
    }

    fun groupName(context: Context, groupId: Long): String? {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("group_name_$groupId", null)
        return saved
    }

    /** 改组名，版本从 1 开始递增；返回新版本。 */
    fun renameGroup(context: Context, groupId: Long, name: String): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "group_name_ver_$groupId"
        val next = prefs.getLong(key, 0L).let { if (it <= 0L) 1L else it + 1 }
        prefs.edit().putString("group_name_$groupId", name).putLong(key, next).apply()
        return next
    }

    fun groupNameVersion(context: Context, groupId: Long): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("group_name_ver_$groupId", 0L)

    fun setGroupNameVersion(context: Context, groupId: Long, version: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("group_name_ver_$groupId", version).apply()
    }
}
