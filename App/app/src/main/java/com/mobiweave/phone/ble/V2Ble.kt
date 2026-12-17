package com.mobiweave.phone.ble

import com.mobiweave.phone.protocol.V2FrameCodec
import com.mobiweave.phone.protocol.V2MessageKey
import com.mobiweave.phone.protocol.V2Spec

/**
 * V2 的 BLE 业务封装（`docs/protocol/protocol-v2-draft.md` 第 2 节）。
 *
 * 每次 GATT 写或通知承载一个分片，前 6 字节是分片头（transfer_id / total_len / offset，均小端 uint16），
 * 其余是该分片的数据。收齐一条记录后，第 0 字节是记录类型：
 */
object V2Ble {
    const val HEADER_LEN = 6
    const val MAX_RECORD = 177

    const val REC_SUBMIT = 1
    const val REC_SUBMIT_RESULT = 2
    const val REC_DATA_DELIVERY = 3
    const val REC_INBOX_SYNC = 4
    const val REC_INBOX_ITEM = 5
    const val REC_INBOX_ACK = 6
    const val REC_INBOX_STATUS = 7

    // ---- 分片 ----

    /** 把整条记录切成若干分片；每片 = 6 字节头 + ≤ maxChunk 字节数据。 */
    fun fragments(transferId: Int, record: ByteArray, maxChunk: Int): List<ByteArray> {
        require(record.size in 1..MAX_RECORD) { "记录长度 ${record.size} 超出 1..177" }
        require(maxChunk >= 1) { "分片可用字节数必须 >= 1" }
        val out = ArrayList<ByteArray>()
        var offset = 0
        while (offset < record.size) {
            val n = minOf(maxChunk, record.size - offset)
            val chunk = ByteArray(HEADER_LEN + n)
            V2FrameCodec.writeU16Le(chunk, 0, transferId and 0xFFFF)
            V2FrameCodec.writeU16Le(chunk, 2, record.size)
            V2FrameCodec.writeU16Le(chunk, 4, offset)
            System.arraycopy(record, offset, chunk, HEADER_LEN, n)
            out.add(chunk)
            offset += n
        }
        return out
    }

    data class Fragment(val transferId: Int, val totalLen: Int, val offset: Int, val data: ByteArray)

    fun parseFragment(bundle: ByteArray): Fragment? {
        if (bundle.size < HEADER_LEN) return null
        return Fragment(
            transferId = V2FrameCodec.readU16Le(bundle, 0),
            totalLen = V2FrameCodec.readU16Le(bundle, 2),
            offset = V2FrameCodec.readU16Le(bundle, 4),
            data = bundle.copyOfRange(HEADER_LEN, bundle.size),
        )
    }

    /**
     * 单条记录的组装器（一个方向一条）。规则来自协议：
     * 偏移 0 开启新记录并替换旧的未完成记录；偏移必须连续、不得越界；ID 不一致丢弃当前碎片。
     * 超时由调用方判断（距上次有效分片 5 秒），这里提供 [reset]。
     */
    class Reassembler {
        private var transferId = -1
        private var totalLen = 0
        private var buffer: ByteArray? = null
        private var received = 0

        var lastActivityMs: Long = 0
            private set

        fun feed(bundle: ByteArray, nowMs: Long): ByteArray? {
            val f = parseFragment(bundle) ?: run { reset(); return null }
            lastActivityMs = nowMs
            if (f.offset == 0) {
                if (f.totalLen < 1 || f.totalLen > MAX_RECORD || f.data.size > f.totalLen) {
                    reset(); return null
                }
                transferId = f.transferId
                totalLen = f.totalLen
                buffer = ByteArray(f.totalLen)
                received = 0
            }
            val buf = buffer ?: return null
            if (f.transferId != transferId || f.totalLen != totalLen) { reset(); return null }
            if (f.offset != received) { reset(); return null }
            if (f.offset + f.data.size > totalLen) { reset(); return null }
            System.arraycopy(f.data, 0, buf, f.offset, f.data.size)
            received += f.data.size
            if (received == totalLen) {
                val done = buf.copyOf(totalLen)
                reset()
                return done
            }
            return null
        }

        fun isStale(nowMs: Long): Boolean = buffer != null && nowMs - lastActivityMs >= 5_000

        fun reset() {
            transferId = -1
            totalLen = 0
            buffer = null
            received = 0
            lastActivityMs = 0
        }
    }

    // ---- 记录 ----

    /** 01 SUBMIT：目的节点(2) + payload_type(1) + payload(0..108)。 */
    fun encodeSubmit(destination: Int, payloadType: Int, payload: ByteArray): ByteArray {
        require(V2Spec.validDestination(destination)) { "目的地址不合法: $destination" }
        require(payload.size <= V2Spec.PAYLOAD_MAX) { "payload ${payload.size} 字节超过上限" }
        val out = ByteArray(4 + payload.size)
        out[0] = REC_SUBMIT.toByte()
        V2FrameCodec.writeU16Le(out, 1, destination)
        out[3] = payloadType.toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    data class SubmitResult(val transferId: Int, val result: Int, val key: V2MessageKey?)

    /** 02 SUBMIT_RESULT：原请求 transfer_id(2) + 结果(1) + 可选消息键(18)。 */
    fun encodeSubmitResult(
        transferId: Int,
        result: Int,
        key: V2MessageKey? = null,
    ): ByteArray {
        val out = ByteArray(4 + if (key == null) 0 else 18)
        out[0] = REC_SUBMIT_RESULT.toByte()
        V2FrameCodec.writeU16Le(out, 1, transferId)
        out[3] = result.toByte()
        if (key != null) {
            V2FrameCodec.writeLongLe(out, 4, key.groupId)
            V2FrameCodec.writeU16Le(out, 12, key.sourceId)
            V2FrameCodec.writeU32Le(out, 14, key.bootCounter)
            V2FrameCodec.writeU32Le(out, 18, key.sequence)
        }
        return out
    }

    /** 04 INBOX_SYNC：启动计数(4) + 已保存的本地收件序号(4)。 */
    fun encodeInboxSync(boot: Long, seq: Long): ByteArray {
        val out = ByteArray(9)
        out[0] = REC_INBOX_SYNC.toByte()
        V2FrameCodec.writeU32Le(out, 1, boot)
        V2FrameCodec.writeU32Le(out, 5, seq)
        return out
    }

    /** 05 INBOX_ITEM：令牌(启动计数 4 + 本地收件序号 4) + 完整 V2 DATA 帧。 */
    fun encodeInboxItem(tokenBoot: Long, tokenSeq: Long, dataFrame: ByteArray): ByteArray {
        val out = ByteArray(9 + dataFrame.size)
        out[0] = REC_INBOX_ITEM.toByte()
        V2FrameCodec.writeU32Le(out, 1, tokenBoot)
        V2FrameCodec.writeU32Le(out, 5, tokenSeq)
        System.arraycopy(dataFrame, 0, out, 9, dataFrame.size)
        return out
    }

    /** 06 INBOX_ACK：令牌 8 字节原样回送。 */
    fun encodeInboxAck(tokenBoot: Long, tokenSeq: Long): ByteArray {
        val out = ByteArray(9)
        out[0] = REC_INBOX_ACK.toByte()
        V2FrameCodec.writeU32Le(out, 1, tokenBoot)
        V2FrameCodec.writeU32Le(out, 5, tokenSeq)
        return out
    }

    /** 07 INBOX_STATUS：当前启动计数(4) + 已清除的最高本地收件序号(4)。 */
    fun encodeInboxStatus(boot: Long, cleared: Long): ByteArray {
        val out = ByteArray(9)
        out[0] = REC_INBOX_STATUS.toByte()
        V2FrameCodec.writeU32Le(out, 1, boot)
        V2FrameCodec.writeU32Le(out, 5, cleared)
        return out
    }

    fun recordType(record: ByteArray): Int = if (record.isEmpty()) -1 else record[0].toInt() and 0xFF

    fun parseSubmitResult(record: ByteArray): SubmitResult? {
        if (record.size < 4 || recordType(record) != REC_SUBMIT_RESULT) return null
        val transferId = V2FrameCodec.readU16Le(record, 1)
        val result = record[3].toInt() and 0xFF
        val key = if (record.size >= 22) {
            V2MessageKey(
                groupId = V2FrameCodec.readLongLe(record, 4),
                sourceId = V2FrameCodec.readU16Le(record, 12),
                bootCounter = V2FrameCodec.readU32Le(record, 14),
                sequence = V2FrameCodec.readU32Le(record, 18),
            )
        } else null
        return SubmitResult(transferId, result, key)
    }

    data class InboxItem(val tokenBoot: Long, val tokenSeq: Long, val dataFrame: ByteArray)

    fun parseInboxItem(record: ByteArray): InboxItem? {
        if (record.size < 10 || recordType(record) != REC_INBOX_ITEM) return null
        return InboxItem(
            tokenBoot = V2FrameCodec.readU32Le(record, 1),
            tokenSeq = V2FrameCodec.readU32Le(record, 5),
            dataFrame = record.copyOfRange(9, record.size),
        )
    }

    data class InboxStatus(val boot: Long, val cleared: Long)

    fun parseInboxStatus(record: ByteArray): InboxStatus? {
        if (record.size < 9 || recordType(record) != REC_INBOX_STATUS) return null
        return InboxStatus(
            boot = V2FrameCodec.readU32Le(record, 1),
            cleared = V2FrameCodec.readU32Le(record, 5),
        )
    }

    fun parseInboxAck(record: ByteArray): Pair<Long, Long>? {
        if (record.size < 9 || recordType(record) != REC_INBOX_ACK) return null
        return V2FrameCodec.readU32Le(record, 1) to V2FrameCodec.readU32Le(record, 5)
    }
}
