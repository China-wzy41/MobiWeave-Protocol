package com.mobiweave.phone.protocol

/**
 * 手机 → 节点的「提交帧」。
 *
 * 传输方式已定为 **A 路**：BLE 上写的就是一条完整的 V1 DATA 帧（不是文本行、不是 JSON）。
 * 但消息身份（sender/source/boot/seq/hop）**只能由节点给**——它持有自己的启动计数，
 * 手机不知道，也不该知道。所以提交帧里这些字段填 0，节点收到后覆盖。
 *
 * 因此节点侧解析这条链路时**不能**套用无线侧的严格校验：
 * - 要校验：帧头、version、frame_type=DATA、body_length、CRC、payload 自身合法性；
 * - 要跳过：sender_id/source_id 是否为合法地址、boot/seq 是否为 0。
 *
 * 载荷规则与协议一致：type 1 = UTF-8 文本（≤132 字节），type 2 = 8 字节经纬度。
 */
object Submission {

    const val DEST_UNSET = 0

    /** 文本提交。 */
    fun text(destination: Int, text: String): MwFrame.Data {
        val payload = text.toByteArray(Charsets.UTF_8)
        require(payload.size <= MwSpec.PAYLOAD_MAX) {
            "文本 ${payload.size} 字节超过载荷上限 ${MwSpec.PAYLOAD_MAX}，本阶段不截断"
        }
        return build(destination, MwSpec.PAYLOAD_TEXT, payload)
    }

    /** 位置提交。坐标越界会抛 IllegalArgumentException，调用方不要悄悄发出去。 */
    fun position(destination: Int, lat: Double, lon: Double): MwFrame.Data =
        build(destination, MwSpec.PAYLOAD_POSITION, PositionPayload.encode(GeoPosition(lat, lon)))

    /** 集合点提交。编码与位置相同（8 字节 WGS-84），但 payload_type=3，语义是「指定集合地点」。 */
    fun rally(destination: Int, lat: Double, lon: Double): MwFrame.Data =
        build(destination, MwSpec.PAYLOAD_RALLY, PositionPayload.encode(GeoPosition(lat, lon)))

    /** 通用构造：身份字段全填 0，由节点覆盖。 */
    fun build(destination: Int, payloadType: Int, payload: ByteArray): MwFrame.Data {
        require(
            payloadType == MwSpec.PAYLOAD_TEXT ||
                payloadType == MwSpec.PAYLOAD_POSITION ||
                payloadType == MwSpec.PAYLOAD_RALLY,
        ) { "不支持的载荷类型 $payloadType" }
        require(payload.size <= MwSpec.PAYLOAD_MAX) { "载荷 ${payload.size} 字节超过上限" }
        require(destination > 0 && destination < 0xFFFF) { "目的节点地址 $destination 不合法" }
        return MwFrame.Data(
            senderId = 0,          // 由节点填
            receiverId = 0,        // 由节点填
            sourceId = 0,          // 由节点填
            destinationId = destination,
            messageId = MessageId(0, 0, 0),  // 由节点填
            priority = 0,
            ageMs = 0,
            lifetimeMs = 0,
            hopCount = 0,
            hopLimit = 0,          // 由节点按路由填
            payloadType = payloadType,
            payload = payload,
        )
    }

    /** 提交帧的原始字节，直接写 BLE 的 RX 特征，一次写完。 */
    fun bytes(frame: MwFrame.Data): ByteArray = MwFrameCodec.encode(frame)

    /** 给界面显示用：十六进制。 */
    fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }
}
