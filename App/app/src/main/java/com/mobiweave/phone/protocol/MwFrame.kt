package com.mobiweave.phone.protocol

/**
 * MobiWeave 无线协议 V1 的帧模型。
 *
 * 格式以仓库 `docs/protocol/protocol-v1.md` 第 0 节（冻结部分）+ 第五节为准：
 *
 * ```
 * A5 5A | version | frame_type | body_length(LE,2) | body | crc16(LE,2)
 * ```
 *
 * CRC 覆盖 version 到 body 末尾，CRC 参数为 CRC-16/IBM-3740（= CCITT-FALSE）。
 * 所有多字节整数小端序。
 */
object MwSpec {
    val MAGIC = byteArrayOf(0xA5.toByte(), 0x5A.toByte())
    const val VERSION = 1

    const val TYPE_DATA = 1
    const val TYPE_ACK = 2

    const val FRAME_OVERHEAD = 8          // magic2 + ver1 + type1 + len2 + crc2
    const val DATA_FIXED = 28             // DATA 正文固定部分
    const val DATA_BODY_MIN = 28
    const val DATA_BODY_MAX = 160
    const val ACK_BODY_LEN = 15
    const val FRAME_MAX = FRAME_OVERHEAD + DATA_BODY_MAX   // 168
    const val PAYLOAD_MAX = DATA_BODY_MAX - DATA_FIXED     // 132

    const val PAYLOAD_TEXT = 1
    const val PAYLOAD_POSITION = 2
    /** 集合点：与位置同编码（8 字节 lat_e7/lon_e7，WGS-84），语义不同。2026-12-10 冻结。 */
    const val PAYLOAD_RALLY = 3
    const val POSITION_PAYLOAD_LEN = 8

    /** 地址 0 与 65535 是保留值，不能当作有效节点编号。 */
    fun validAddress(id: Int): Boolean = id > 0 && id < 0xFFFF
}

/** ACK 四状态，取值冻结。 */
enum class AckStatus(val code: Int, val text: String) {
    ACCEPTED(0, "ACCEPTED"),
    ALREADY_HAVE(1, "ALREADY_HAVE"),
    BUSY(2, "BUSY"),
    EXPIRED(3, "EXPIRED");

    companion object {
        fun of(code: Int): AckStatus? = entries.firstOrNull { it.code == code }
    }
}

/** 消息唯一编号：source_id + boot_counter + sequence。 */
data class MessageId(val sourceId: Int, val bootCounter: Long, val sequence: Long) {
    /** 与 v1 日志里的 `message_id.text` 同形：`source-boot-sequence`。 */
    override fun toString(): String = "$sourceId-$bootCounter-$sequence"
}

sealed interface MwFrame {
    val version: Int

    data class Data(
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
        val payload: ByteArray,
        override val version: Int = MwSpec.VERSION,
    ) : MwFrame {
        fun payloadAsText(): String? = String(payload, Charsets.UTF_8)

        fun payloadAsPosition(): GeoPosition? = PositionPayload.decode(payload)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Data) return false
            return senderId == other.senderId && receiverId == other.receiverId &&
                sourceId == other.sourceId && destinationId == other.destinationId &&
                messageId == other.messageId && priority == other.priority &&
                ageMs == other.ageMs && lifetimeMs == other.lifetimeMs &&
                hopCount == other.hopCount && hopLimit == other.hopLimit &&
                payloadType == other.payloadType && payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int = payload.contentHashCode() * 31 + messageId.hashCode()
    }

    data class Ack(
        val senderId: Int,
        val receiverId: Int,
        val messageId: MessageId,
        val status: AckStatus,
        override val version: Int = MwSpec.VERSION,
    ) : MwFrame
}

/** 位置载荷解出来的坐标。lat/lon 是 WGS-84 十进制度。 */
data class GeoPosition(val lat: Double, val lon: Double)
