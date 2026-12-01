package com.mobiweave.phone.protocol

/**
 * 把 BLE 通知的字节流切成行。
 *
 * 真实情况：一次通知可能只有半行（MTU 小），也可能一口气塞了三行。
 * 所以必须有缓冲区；缓冲超过上限还没等到 `\n`，说明发过来的不是我们的协议，
 * 直接丢弃并计数，不能无限吃内存。
 */
class LineAssembler(private val maxBufferBytes: Int = 4096) {

    private val buffer = StringBuilder()
    private var dropped = 0

    /** 喂一段文本，返回这次凑出来的完整行（不含换行符）。 */
    fun feed(chunk: String): List<String> {
        if (chunk.isEmpty()) return emptyList()
        buffer.append(chunk)
        val out = ArrayList<String>(2)
        while (true) {
            val idx = buffer.indexOf("\n")
            if (idx < 0) break
            val line = buffer.substring(0, idx).trimEnd('\r')
            buffer.delete(0, idx + 1)
            if (line.isNotBlank()) out.add(line)
        }
        if (buffer.length > maxBufferBytes) {
            // 一直等不到换行：判定为脏数据
            dropped++
            buffer.setLength(0)
        }
        return out
    }

    /** 已经因为超长被丢掉的次数，界面上要显示出来，不能假装没发生。 */
    fun droppedCount(): Int = dropped

    fun pendingChars(): Int = buffer.length

    fun reset() {
        buffer.setLength(0)
        dropped = 0
    }
}
