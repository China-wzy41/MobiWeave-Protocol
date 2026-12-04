package com.mobiweave.phone.protocol

/**
 * V1 帧的编码与解析。
 *
 * 单帧布局见 [MwSpec]；这里只处理"一个完整帧"，流式分帧交给 [MwFrameAssembler]。
 * 解析失败不抛异常，返回 [ParseResult.Bad] 并告诉调用方该跳过几个字节——
 * BLE 上什么脏数据都有，不能因为一帧坏了就崩。
 */
object MwFrameCodec {

    sealed interface ParseResult {
        data class Ok(val frame: MwFrame, val consumed: Int) : ParseResult

        /** 数据还不够，等更多字节。 */
        data object NeedMore : ParseResult

        /** 这帧不合法；从缓冲区头部丢掉 [skip] 个字节后重新找帧头。 */
        data class Bad(val reason: String, val skip: Int = 1) : ParseResult
    }

    // ---------------- 编码 ----------------

    fun encode(frame: MwFrame): ByteArray {
        val body = when (frame) {
            is MwFrame.Data -> encodeDataBody(frame)
            is MwFrame.Ack -> encodeAckBody(frame)
        }
        val type = if (frame is MwFrame.Data) MwSpec.TYPE_DATA else MwSpec.TYPE_ACK
        require(body.size <= 0xFFFF) { "正文太长: ${body.size}" }

        // CRC 覆盖 version 起到 body 末尾
        val crcInput = ByteArray(4 + body.size)
        crcInput[0] = frame.version.toByte()
        crcInput[1] = type.toByte()
        crcInput[2] = (body.size and 0xFF).toByte()
        crcInput[3] = ((body.size ushr 8) and 0xFF).toByte()
        body.copyInto(crcInput, 4)

        val crc = MwCrc16.compute(crcInput)
        return ByteArray(MwSpec.FRAME_OVERHEAD + body.size).also { out ->
            out[0] = MwSpec.MAGIC[0]
            out[1] = MwSpec.MAGIC[1]
            crcInput.copyInto(out, 2)
            out[out.size - 2] = (crc and 0xFF).toByte()
            out[out.size - 1] = ((crc ushr 8) and 0xFF).toByte()
        }
    }

    private fun encodeDataBody(f: MwFrame.Data): ByteArray {
        require(f.payload.size <= MwSpec.PAYLOAD_MAX) { "载荷太长: ${f.payload.size}" }
        val body = ByteArray(MwSpec.DATA_FIXED + f.payload.size)
        writeU16(body, 0, f.senderId)
        writeU16(body, 2, f.receiverId)
        writeU16(body, 4, f.sourceId)
        writeU16(body, 6, f.destinationId)
        writeU32(body, 8, f.messageId.bootCounter)
        writeU32(body, 12, f.messageId.sequence)
        body[16] = f.priority.toByte()
        writeU32(body, 17, f.ageMs)
        writeU32(body, 21, f.lifetimeMs)
        body[25] = f.hopCount.toByte()
        body[26] = f.hopLimit.toByte()
        body[27] = f.payloadType.toByte()
        f.payload.copyInto(body, MwSpec.DATA_FIXED)
        return body
    }

    private fun encodeAckBody(f: MwFrame.Ack): ByteArray {
        val body = ByteArray(MwSpec.ACK_BODY_LEN)
        writeU16(body, 0, f.senderId)
        writeU16(body, 2, f.receiverId)
        writeU16(body, 4, f.messageId.sourceId)
        writeU32(body, 6, f.messageId.bootCounter)
        writeU32(body, 10, f.messageId.sequence)
        body[14] = f.status.code.toByte()
        return body
    }

    // ---------------- 解析 ----------------

    /** 尝试从 [buf] 的 [offset] 开始解析一帧。 */
    fun parse(buf: ByteArray, offset: Int = 0, size: Int = buf.size - offset): ParseResult {
        if (size < MwSpec.FRAME_OVERHEAD) return ParseResult.NeedMore
        if (buf[offset] != MwSpec.MAGIC[0] || buf[offset + 1] != MwSpec.MAGIC[1]) {
            return ParseResult.Bad("帧头不对", skip = 1)
        }
        val version = buf[offset + 2].toInt() and 0xFF
        if (version != MwSpec.VERSION) {
            // 版本不认识：整帧长度没法定，只能丢两个字节继续找下一个帧头
            return ParseResult.Bad("版本 $version 不支持", skip = 2)
        }
        val type = buf[offset + 3].toInt() and 0xFF
        val bodyLen = readU16(buf, offset + 4)
        val okLength = when (type) {
            MwSpec.TYPE_DATA -> bodyLen in MwSpec.DATA_BODY_MIN..MwSpec.DATA_BODY_MAX
            MwSpec.TYPE_ACK -> bodyLen == MwSpec.ACK_BODY_LEN
            else -> return ParseResult.Bad("帧类型 $type 不认识", skip = 2)
        }
        if (!okLength) return ParseResult.Bad("正文长度 $bodyLen 不合法", skip = 2)

        val total = MwSpec.FRAME_OVERHEAD + bodyLen
        if (size < total) return ParseResult.NeedMore

        val crcRead = readU16(buf, offset + total - 2)
        val crcCalc = MwCrc16.compute(buf, offset + 2, offset + total - 2)
        if (crcRead != crcCalc) return ParseResult.Bad("CRC 对不上（读到 %04X，算出 %04X）".format(crcRead, crcCalc), skip = 2)

        val bodyStart = offset + 6
        val frame = when (type) {
            MwSpec.TYPE_DATA -> parseDataBody(buf, bodyStart, bodyLen) ?: return ParseResult.Bad("DATA 正文不合法", skip = 2)
            else -> parseAckBody(buf, bodyStart, bodyLen) ?: return ParseResult.Bad("ACK 正文不合法", skip = 2)
        }
        return ParseResult.Ok(frame, total)
    }

    private fun parseDataBody(buf: ByteArray, start: Int, bodyLen: Int): MwFrame.Data? {
        val sender = readU16(buf, start)
        val receiver = readU16(buf, start + 2)
        val source = readU16(buf, start + 4)
        val destination = readU16(buf, start + 6)
        // 地址 0 与 65535 是保留值
        if (!MwSpec.validAddress(sender) || !MwSpec.validAddress(source)) return null
        val boot = readU32(buf, start + 8)
        val seq = readU32(buf, start + 12)
        if (boot == 0L || seq == 0L) return null

        val payload = buf.copyOfRange(start + MwSpec.DATA_FIXED, start + bodyLen)
        return MwFrame.Data(
            senderId = sender,
            receiverId = receiver,
            sourceId = source,
            destinationId = destination,
            messageId = MessageId(source, boot, seq),
            priority = buf[start + 16].toInt() and 0xFF,
            ageMs = readU32(buf, start + 17),
            lifetimeMs = readU32(buf, start + 21),
            hopCount = buf[start + 25].toInt() and 0xFF,
            hopLimit = buf[start + 26].toInt() and 0xFF,
            payloadType = buf[start + 27].toInt() and 0xFF,
            payload = payload,
        )
    }

    private fun parseAckBody(buf: ByteArray, start: Int, bodyLen: Int): MwFrame.Ack? {
        if (bodyLen != MwSpec.ACK_BODY_LEN) return null
        val sender = readU16(buf, start)
        val receiver = readU16(buf, start + 2)
        val source = readU16(buf, start + 4)
        if (!MwSpec.validAddress(sender) || !MwSpec.validAddress(source)) return null
        val boot = readU32(buf, start + 6)
        val seq = readU32(buf, start + 10)
        if (boot == 0L || seq == 0L) return null
        val status = AckStatus.of(buf[start + 14].toInt() and 0xFF) ?: return null
        return MwFrame.Ack(
            senderId = sender,
            receiverId = receiver,
            messageId = MessageId(source, boot, seq),
            status = status,
        )
    }

    // ---------------- 小工具 ----------------

    fun readU16(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    fun readU32(buf: ByteArray, offset: Int): Long =
        ((buf[offset].toLong() and 0xFF)) or
            ((buf[offset + 1].toLong() and 0xFF) shl 8) or
            ((buf[offset + 2].toLong() and 0xFF) shl 16) or
            ((buf[offset + 3].toLong() and 0xFF) shl 24)

    private fun writeU16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeU32(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
