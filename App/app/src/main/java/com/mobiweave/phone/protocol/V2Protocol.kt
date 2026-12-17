package com.mobiweave.phone.protocol

/**
 * MobiWeave V2 协议（`docs/protocol/protocol-v2-draft.md`）的帧与载荷编解码。
 *
 * 与 V1 的区别：
 * - 帧头版本字节是 `02`；
 * - DATA 正文固定 52 字节，比 V1 多了 `group_id`（8）和 `terminal_id`（16）；
 * - ACK 正文 23 字节；
 * - 类型 2 位置、类型 3 集合点都是 **16 字节**（8 字节坐标 + 8 字节 Unix 毫秒时间戳）；
 * - 类型 4 终端名称、类型 5 组名、类型 6 手机私聊。
 */
object V2Spec {
    val MAGIC = byteArrayOf(0xA5.toByte(), 0x5A.toByte())

    const val VERSION = 2
    const val TYPE_DATA = 1
    const val TYPE_ACK = 2

    const val FRAME_OVERHEAD = 8          // magic2 + ver1 + type1 + len2 + crc2
    const val DATA_FIXED = 52             // V2 DATA 正文固定部分
    const val DATA_BODY_MAX = 160
    const val ACK_BODY_LEN = 23
    const val FRAME_MAX = 168
    const val PAYLOAD_MAX = DATA_BODY_MAX - DATA_FIXED   // 108

    const val PAYLOAD_TEXT = 1
    const val PAYLOAD_POSITION = 2
    const val PAYLOAD_RALLY = 3
    const val PAYLOAD_TERMINAL_NAME = 4
    const val PAYLOAD_GROUP_NAME = 5
    const val PAYLOAD_PRIVATE = 6

    /** 广播本跳地址 / 全组最终目的地址。 */
    const val BROADCAST = 0xFFFF

    const val NODE_ID_MIN = 1
    const val NODE_ID_MAX = 254

    const val POSITION_PAYLOAD_LEN = 16
    const val TERMINAL_ID_LEN = 16
    const val NAME_MAX = 48
    const val PRIVATE_TEXT_MAX = 92

    fun validNodeId(id: Int): Boolean = id in NODE_ID_MIN..NODE_ID_MAX

    /** 本跳地址：节点号 1–254 或广播 0xFFFF。 */
    fun validHopAddress(id: Int): Boolean = validNodeId(id) || id == BROADCAST

    /** 最终目的地址：节点号 1–254 或全组 0xFFFF。 */
    fun validDestination(id: Int): Boolean = validNodeId(id) || id == BROADCAST

    fun validPayloadType(type: Int): Boolean = type in 1..6
}

/** V2 消息键：(group_id, source_id, boot_counter, sequence)。 */
data class V2MessageKey(
    val groupId: Long,
    val sourceId: Int,
    val bootCounter: Long,
    val sequence: Long,
) {
    override fun toString(): String =
        "${java.lang.Long.toUnsignedString(groupId, 16)}-$sourceId-$bootCounter-$sequence"
}

sealed interface V2Frame {
    val version: Int

    data class Data(
        val groupId: Long,
        val senderId: Int,
        val receiverId: Int,
        val sourceId: Int,
        val destinationId: Int,
        val messageId: MessageId,
        val priority: Int,
        val ageMs: Long,
        val lifetimeMs: Long,
        val hopCount: Int,
        val hopLimit: Int,
        val payloadType: Int,
        val terminalId: ByteArray,
        val payload: ByteArray,
        override val version: Int = V2Spec.VERSION,
    ) : V2Frame {
        val key: V2MessageKey
            get() = V2MessageKey(groupId, messageId.sourceId, messageId.bootCounter, messageId.sequence)

        fun payloadAsPosition(): V2Payloads.TimedPosition? = V2Payloads.decodeTimedPosition(payload)
        fun payloadAsText(): String? = V2Payloads.decodeText(payload)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Data) return false
            return groupId == other.groupId && senderId == other.senderId &&
                receiverId == other.receiverId && sourceId == other.sourceId &&
                destinationId == other.destinationId && messageId == other.messageId &&
                priority == other.priority && ageMs == other.ageMs &&
                lifetimeMs == other.lifetimeMs && hopCount == other.hopCount &&
                hopLimit == other.hopLimit && payloadType == other.payloadType &&
                terminalId.contentEquals(other.terminalId) && payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int = terminalId.contentHashCode() * 31 + payload.contentHashCode()
    }

    data class Ack(
        val groupId: Long,
        val senderId: Int,
        val receiverId: Int,
        val messageId: MessageId,
        val status: AckStatus,
        override val version: Int = V2Spec.VERSION,
    ) : V2Frame
}

sealed interface V2ParseResult {
    data class Ok(val frame: V2Frame) : V2ParseResult
    data object NeedMore : V2ParseResult
    data class Bad(val reason: String) : V2ParseResult
}

object V2FrameCodec {

    fun encode(frame: V2Frame): ByteArray {
        val body = when (frame) {
            is V2Frame.Data -> encodeDataBody(frame)
            is V2Frame.Ack -> encodeAckBody(frame)
        }
        require(body.size <= V2Spec.DATA_BODY_MAX) { "正文 ${body.size} 字节超过上限" }
        val type = if (frame is V2Frame.Data) V2Spec.TYPE_DATA else V2Spec.TYPE_ACK
        val out = ByteArray(V2Spec.FRAME_OVERHEAD + body.size)
        out[0] = V2Spec.MAGIC[0]
        out[1] = V2Spec.MAGIC[1]
        out[2] = V2Spec.VERSION.toByte()
        out[3] = type.toByte()
        out[4] = (body.size and 0xFF).toByte()
        out[5] = ((body.size shr 8) and 0xFF).toByte()
        System.arraycopy(body, 0, out, 6, body.size)
        val crc = MwCrc16.compute(out, 2, 6 + body.size)
        out[6 + body.size] = (crc and 0xFF).toByte()
        out[7 + body.size] = ((crc shr 8) and 0xFF).toByte()
        return out
    }

    fun parse(bytes: ByteArray): V2ParseResult {
        if (bytes.size < 2) return V2ParseResult.NeedMore
        if (bytes[0] != V2Spec.MAGIC[0] || bytes[1] != V2Spec.MAGIC[1]) {
            return V2ParseResult.Bad("BAD_MAGIC")
        }
        if (bytes.size < 6) return V2ParseResult.NeedMore
        val version = bytes[2].toInt() and 0xFF
        if (version != V2Spec.VERSION) return V2ParseResult.Bad("UNSUPPORTED_VERSION")
        val type = bytes[3].toInt() and 0xFF
        val len = (bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8)
        val total = 6 + len + 2
        if (bytes.size < total) return V2ParseResult.NeedMore
        if (bytes.size > total) return V2ParseResult.Bad("BAD_LENGTH")
        val crc = (bytes[total - 2].toInt() and 0xFF) or ((bytes[total - 1].toInt() and 0xFF) shl 8)
        if (crc != MwCrc16.compute(bytes, 2, total - 2)) return V2ParseResult.Bad("BAD_CRC")

        val body = bytes.copyOfRange(6, 6 + len)
        return when (type) {
            V2Spec.TYPE_DATA -> {
                val frame = parseDataBody(body) ?: return V2ParseResult.Bad("BAD_BODY")
                V2ParseResult.Ok(frame)
            }
            V2Spec.TYPE_ACK -> {
                val frame = parseAckBody(body) ?: return V2ParseResult.Bad("BAD_BODY")
                V2ParseResult.Ok(frame)
            }
            else -> V2ParseResult.Bad("UNSUPPORTED_TYPE")
        }
    }

    private fun encodeDataBody(f: V2Frame.Data): ByteArray {
        require(f.payload.size <= V2Spec.PAYLOAD_MAX) { "载荷 ${f.payload.size} 字节超过上限" }
        require(f.terminalId.size == V2Spec.TERMINAL_ID_LEN) { "terminal_id 必须 16 字节" }
        val body = ByteArray(V2Spec.DATA_FIXED + f.payload.size)
        var o = 0
        writeLongLe(body, o, f.groupId); o += 8
        writeU16Le(body, o, f.senderId); o += 2
        writeU16Le(body, o, f.receiverId); o += 2
        writeU16Le(body, o, f.sourceId); o += 2
        writeU16Le(body, o, f.destinationId); o += 2
        writeU32Le(body, o, f.messageId.bootCounter); o += 4
        writeU32Le(body, o, f.messageId.sequence); o += 4
        body[o++] = f.priority.toByte()
        writeU32Le(body, o, f.ageMs); o += 4
        writeU32Le(body, o, f.lifetimeMs); o += 4
        body[o++] = f.hopCount.toByte()
        body[o++] = f.hopLimit.toByte()
        body[o++] = f.payloadType.toByte()
        System.arraycopy(f.terminalId, 0, body, o, V2Spec.TERMINAL_ID_LEN); o += V2Spec.TERMINAL_ID_LEN
        System.arraycopy(f.payload, 0, body, o, f.payload.size)
        return body
    }

    private fun encodeAckBody(f: V2Frame.Ack): ByteArray {
        val body = ByteArray(V2Spec.ACK_BODY_LEN)
        var o = 0
        writeLongLe(body, o, f.groupId); o += 8
        writeU16Le(body, o, f.senderId); o += 2
        writeU16Le(body, o, f.receiverId); o += 2
        writeU16Le(body, o, f.messageId.sourceId); o += 2
        writeU32Le(body, o, f.messageId.bootCounter); o += 4
        writeU32Le(body, o, f.messageId.sequence); o += 4
        body[o] = f.status.code.toByte()
        return body
    }

    private fun parseDataBody(body: ByteArray): V2Frame.Data? {
        if (body.size < V2Spec.DATA_FIXED || body.size > V2Spec.DATA_BODY_MAX) return null
        var o = 0
        val groupId = readLongLe(body, o); o += 8
        val senderId = readU16Le(body, o); o += 2
        val receiverId = readU16Le(body, o); o += 2
        val sourceId = readU16Le(body, o); o += 2
        val destinationId = readU16Le(body, o); o += 2
        val boot = readU32Le(body, o); o += 4
        val seq = readU32Le(body, o); o += 4
        val priority = body[o++].toInt() and 0xFF
        val ageMs = readU32Le(body, o); o += 4
        val lifetimeMs = readU32Le(body, o); o += 4
        val hopCount = body[o++].toInt() and 0xFF
        val hopLimit = body[o++].toInt() and 0xFF
        val payloadType = body[o++].toInt() and 0xFF
        val terminalId = body.copyOfRange(o, o + V2Spec.TERMINAL_ID_LEN); o += V2Spec.TERMINAL_ID_LEN
        val payload = body.copyOfRange(o, body.size)
        return V2Frame.Data(
            groupId = groupId,
            senderId = senderId,
            receiverId = receiverId,
            sourceId = sourceId,
            destinationId = destinationId,
            messageId = MessageId(sourceId, boot, seq),
            priority = priority,
            ageMs = ageMs,
            lifetimeMs = lifetimeMs,
            hopCount = hopCount,
            hopLimit = hopLimit,
            payloadType = payloadType,
            terminalId = terminalId,
            payload = payload,
        )
    }

    private fun parseAckBody(body: ByteArray): V2Frame.Ack? {
        if (body.size != V2Spec.ACK_BODY_LEN) return null
        var o = 0
        val groupId = readLongLe(body, o); o += 8
        val senderId = readU16Le(body, o); o += 2
        val receiverId = readU16Le(body, o); o += 2
        val sourceId = readU16Le(body, o); o += 2
        val boot = readU32Le(body, o); o += 4
        val seq = readU32Le(body, o); o += 4
        val status = AckStatus.of(body[o].toInt() and 0xFF) ?: return null
        return V2Frame.Ack(
            groupId = groupId,
            senderId = senderId,
            receiverId = receiverId,
            messageId = MessageId(sourceId, boot, seq),
            status = status,
        )
    }

    internal fun writeU16Le(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    internal fun writeU32Le(buf: ByteArray, off: Int, v: Long) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    internal fun writeLongLe(buf: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) buf[off + i] = ((v ushr (8 * i)) and 0xFF).toByte()
    }

    internal fun readU16Le(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    internal fun readU32Le(buf: ByteArray, off: Int): Long =
        (buf[off].toLong() and 0xFF) or
            ((buf[off + 1].toLong() and 0xFF) shl 8) or
            ((buf[off + 2].toLong() and 0xFF) shl 16) or
            ((buf[off + 3].toLong() and 0xFF) shl 24)

    internal fun readLongLe(buf: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (buf[off + i].toLong() and 0xFF)
        return v
    }
}

/** V2 载荷（类型 1/2/3/4/5/6）的编解码。 */
object V2Payloads {

    /** 位置或集合点：坐标 + 时间戳（Unix 毫秒，0 = 未知）。 */
    data class TimedPosition(val lat: Double, val lon: Double, val atMs: Long)

    fun encodeText(text: String): ByteArray? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > V2Spec.PAYLOAD_MAX) return null
        return bytes
    }

    fun decodeText(payload: ByteArray): String? {
        if (payload.isEmpty() || payload.size > V2Spec.PAYLOAD_MAX) return null
        return String(payload, Charsets.UTF_8)
    }

    /**
     * 位置/集合点载荷，固定 16 字节：lat_e7(4) + lon_e7(4) + Unix 毫秒(8, uint64 小端)。
     * 坐标为 0 且时间戳为 0 也是合法载荷（(0,0) 是真实坐标）。
     */
    fun encodeTimedPosition(lat: Double, lon: Double, atMs: Long): ByteArray {
        val coord = PositionPayload.encode(GeoPosition(lat, lon))
        val out = ByteArray(V2Spec.POSITION_PAYLOAD_LEN)
        System.arraycopy(coord, 0, out, 0, 8)
        V2FrameCodec.writeLongLe(out, 8, atMs)
        return out
    }

    /** 解码；长度必须正好 16、坐标在范围内，否则返回 null（协议要求拒收 8 字节旧载荷）。 */
    fun decodeTimedPosition(payload: ByteArray): TimedPosition? {
        if (payload.size != V2Spec.POSITION_PAYLOAD_LEN) return null
        val coord = PositionPayload.decode(payload.copyOfRange(0, 8)) ?: return null
        val at = V2FrameCodec.readLongLe(payload, 8)
        return TimedPosition(coord.lat, coord.lon, at)
    }

    /** 终端名称 / 组名公告：版本(8 字节 uint64 小端) + 1–48 字节 UTF-8 名称。 */
    fun encodeAnnouncement(version: Long, name: String): ByteArray? {
        val bytes = name.toByteArray(Charsets.UTF_8)
        if (version == 0L || bytes.isEmpty() || bytes.size > V2Spec.NAME_MAX) return null
        val out = ByteArray(8 + bytes.size)
        V2FrameCodec.writeLongLe(out, 0, version)
        System.arraycopy(bytes, 0, out, 8, bytes.size)
        return out
    }

    data class Announcement(val version: Long, val name: String)

    fun decodeAnnouncement(payload: ByteArray): Announcement? {
        if (payload.size <= 8 || payload.size > 8 + V2Spec.NAME_MAX) return null
        val version = V2FrameCodec.readLongLe(payload, 0)
        if (version == 0L) return null
        return Announcement(version, String(payload, 8, payload.size - 8, Charsets.UTF_8))
    }

    /** 手机私聊：目标手机设备号(16 字节 UUID) + 1–92 字节 UTF-8 文本。 */
    fun encodePrivate(destinationTerminalId: ByteArray, text: String): ByteArray? {
        if (destinationTerminalId.size != V2Spec.TERMINAL_ID_LEN) return null
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > V2Spec.PRIVATE_TEXT_MAX) return null
        val out = ByteArray(16 + bytes.size)
        System.arraycopy(destinationTerminalId, 0, out, 0, 16)
        System.arraycopy(bytes, 0, out, 16, bytes.size)
        return out
    }

    data class PrivateText(val destinationTerminalId: ByteArray, val text: String)

    fun decodePrivate(payload: ByteArray): PrivateText? {
        if (payload.size <= 16 || payload.size > 16 + V2Spec.PRIVATE_TEXT_MAX) return null
        return PrivateText(
            destinationTerminalId = payload.copyOfRange(0, 16),
            text = String(payload, 16, payload.size - 16, Charsets.UTF_8),
        )
    }
}
