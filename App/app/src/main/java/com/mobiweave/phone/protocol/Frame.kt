package com.mobiweave.phone.protocol

/**
 * BLE 上一条消息的模型。格式见 docs/ble-frame-v0.md。
 *
 * 约定：**一条消息 = 一行 JSON**，`\n` 结尾。这里只管内容，不管分帧（分帧见 [LineAssembler]）。
 */
sealed interface Frame {
    val v: Int
    val t: String
    val src: Int
    val seq: Int
    val ts: Long
}

/** 坐标。lat/lon 是 WGS-84 十进制度。acc 未知时必须是 null，不能填 0。 */
data class PosFrame(
    override val v: Int = 1,
    override val src: Int,
    override val seq: Int,
    override val ts: Long,
    val lat: Double,
    val lon: Double,
    val acc: Double? = null,
    val fix: String? = null,
    val alt: Double? = null,
    val spd: Double? = null,
) : Frame {
    override val t: String get() = TYPE
    companion object { const val TYPE = "pos" }
}

/** 短文字。text 按 UTF-8 计长度，上限 120 字节。 */
data class TxtFrame(
    override val v: Int = 1,
    override val src: Int,
    override val seq: Int,
    override val ts: Long,
    val text: String,
) : Frame {
    override val t: String get() = TYPE
    companion object { const val TYPE = "txt" }
}

/** 集合点标注。 */
data class MarkFrame(
    override val v: Int = 1,
    override val src: Int,
    override val seq: Int,
    override val ts: Long,
    val lat: Double,
    val lon: Double,
    val label: String? = null,
) : Frame {
    override val t: String get() = TYPE
    companion object { const val TYPE = "mark" }
}

/** 本跳确认：只证明「节点收到了」，**不是**「队友收到了」。 */
data class AckFrame(
    override val v: Int = 1,
    override val src: Int,
    override val seq: Int = 0,
    override val ts: Long,
    val forSeq: Int,
) : Frame {
    override val t: String get() = TYPE
    companion object { const val TYPE = "ack" }
}

data class HelloFrame(
    override val v: Int = 1,
    override val src: Int,
    override val seq: Int = 0,
    override val ts: Long,
    val name: String? = null,
) : Frame {
    override val t: String get() = TYPE
    companion object { const val TYPE = "hello" }
}

data class ErrFrame(
    override val v: Int = 1,
    override val src: Int,
    override val seq: Int = 0,
    override val ts: Long,
    val forSeq: Int? = null,
    val code: String,
) : Frame {
    override val t: String get() = TYPE
    companion object { const val TYPE = "err" }
}

/** 不认识的类型：保留原文，界面显示成「未知消息」，绝不猜它的含义。 */
data class UnknownFrame(
    override val v: Int = 1,
    override val src: Int = 0,
    override val seq: Int = 0,
    override val ts: Long = 0L,
    override val t: String,
    val raw: String,
) : Frame
