package com.mobiweave.phone.protocol

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 位置载荷（payload_type = 2），协议 V1 规定固定 8 字节：
 *
 * ```
 * 偏移 0..3  lat_e7  int32 小端   −900000000 .. 900000000
 * 偏移 4..7  lon_e7  int32 小端   −1800000000 .. 1800000000
 * ```
 *
 * 编码 = 十进制度 × 10⁷ 取最近整数，正好在中间时**向远离零的方向**取整。
 * 没有有效定位时不发这种载荷；(0,0) 是合法坐标，不能当成"无定位"。
 */
object PositionPayload {

    const val LAT_LIMIT = 900_000_000L
    const val LON_LIMIT = 1_800_000_000L
    private const val SCALE = 1e7

    /** 编码；坐标越界直接抛错，由调用方决定是拒发还是记日志。 */
    fun encode(pos: GeoPosition): ByteArray {
        val latE7 = toE7(pos.lat)
        val lonE7 = toE7(pos.lon)
        require(latE7 in -LAT_LIMIT..LAT_LIMIT) { "纬度越界: ${pos.lat}" }
        require(lonE7 in -LON_LIMIT..LON_LIMIT) { "经度越界: ${pos.lon}" }
        return ByteArray(8).also {
            writeIntLe(it, 0, latE7.toInt())
            writeIntLe(it, 4, lonE7.toInt())
        }
    }

    /** 解码；长度不是 8 或字段越界返回 null（协议要求接收端拒收）。 */
    fun decode(payload: ByteArray): GeoPosition? {
        if (payload.size != MwSpec.POSITION_PAYLOAD_LEN) return null
        val latE7 = readIntLe(payload, 0).toLong()
        val lonE7 = readIntLe(payload, 4).toLong()
        if (latE7 < -LAT_LIMIT || latE7 > LAT_LIMIT) return null
        if (lonE7 < -LON_LIMIT || lonE7 > LON_LIMIT) return null
        return GeoPosition(latE7 / SCALE, lonE7 / SCALE)
    }

    /** 十进制度 → ×10⁷ 的整数，半数远离零。 */
    fun toE7(value: Double): Long {
        require(!value.isNaN() && !value.isInfinite()) { "坐标不是有限数: $value" }
        val scaled = value * SCALE
        return if (scaled >= 0) floor(scaled + 0.5).toLong() else ceil(scaled - 0.5).toLong()
    }

    fun fromE7(e7: Long): Double = e7 / SCALE

    private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readIntLe(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)

    @Suppress("unused")
    private fun absRound(value: Double): Long = abs(value).toLong()
}
