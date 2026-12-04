package com.mobiweave.phone.protocol

/**
 * 把 BLE 收到的字节流切成完整帧。
 *
 * 实际情况：一次通知可能只有半帧，也可能一口气好几个帧；中间还可能夹着调试打印。
 * 所以必须有缓冲、有帧头重同步、有上限；上限之外还等不到合法帧头，就丢字节并计数，
 * 界面上把丢弃次数显示出来，不能假装没发生。
 */
class MwFrameAssembler(
    private val maxBufferBytes: Int = 2048,
) {
    private var buffer = ByteArray(256)
    private var size = 0

    private var badFrames = 0
    private var droppedBytes = 0

    data class Batch(val frames: List<MwFrame>, val errors: List<String>)

    /** 喂一段字节，返回这次凑出来的完整帧与解析错误。 */
    fun feed(chunk: ByteArray): Batch {
        append(chunk)
        val frames = ArrayList<MwFrame>(2)
        val errors = ArrayList<String>(0)

        while (true) {
            val result = MwFrameCodec.parse(buffer, 0, size)
            when (result) {
                is MwFrameCodec.ParseResult.Ok -> {
                    frames.add(result.frame)
                    drop(result.consumed)
                }
                is MwFrameCodec.ParseResult.NeedMore -> {
                    // 帧头都不对且缓冲已超上限，说明对面发的不是我们的协议
                    if (size > maxBufferBytes) {
                        badFrames++
                        droppedBytes += size
                        errors.add("缓冲超过 $maxBufferBytes 字节仍无合法帧，丢弃 $size 字节")
                        size = 0
                    }
                    break
                }
                is MwFrameCodec.ParseResult.Bad -> {
                    badFrames++
                    val skip = result.skip.coerceAtMost(size)
                    droppedBytes += skip
                    errors.add(result.reason)
                    drop(skip)
                }
            }
        }
        return Batch(frames, errors)
    }

    fun badFrameCount(): Int = badFrames

    fun droppedByteCount(): Int = droppedBytes

    fun pendingBytes(): Int = size

    fun reset() {
        size = 0
        badFrames = 0
        droppedBytes = 0
    }

    private fun append(chunk: ByteArray) {
        if (chunk.isEmpty()) return
        if (size + chunk.size > buffer.size) {
            var newSize = buffer.size
            while (newSize < size + chunk.size) newSize *= 2
            buffer = buffer.copyOf(newSize)
        }
        chunk.copyInto(buffer, size)
        size += chunk.size
    }

    private fun drop(count: Int) {
        if (count <= 0) return
        if (count >= size) {
            size = 0
            return
        }
        buffer.copyInto(buffer, 0, count, size)
        size -= count
    }
}
