package com.mobiweave.phone.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 导出成 CSV。选 CSV 不选 JSONL 的原因：不依赖任何日志规范的约定，
 * 谁都能用 Excel 打开看；将来要出 v1 JSONL 再接一层就行（那是 `channel` 名定下来之后的事）。
 */
object CsvExporter {

    const val HEADER =
        "received_at,board,source_id,boot_counter,sequence,sender_id,receiver_id," +
            "destination_id,priority,payload_type,age_ms,lifetime_ms,hop_count,hop_limit,payload_hex,source_kind"

    fun export(messages: List<StoredMessage>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA)
        val sb = StringBuilder(HEADER)
        sb.append('\n')
        messages.sortedBy { it.receivedAt }.forEach { m ->
            sb.append(fmt.format(Date(m.receivedAt))).append(',')
            sb.append(m.boardName ?: "-").append(',')
            sb.append(m.messageId.sourceId).append(',')
            sb.append(m.messageId.bootCounter).append(',')
            sb.append(m.messageId.sequence).append(',')
            sb.append(m.senderId).append(',')
            sb.append(m.receiverId).append(',')
            sb.append(m.destinationId).append(',')
            sb.append(m.priority).append(',')
            sb.append(m.payloadType).append(',')
            sb.append(m.ageMs).append(',')
            sb.append(m.lifetimeMs).append(',')
            sb.append(m.hopCount).append(',')
            sb.append(m.hopLimit).append(',')
            sb.append(m.payload.joinToString("") { "%02X".format(it) })
            sb.append(',').append(m.sourceKind.name)
            sb.append('\n')
        }
        return sb.toString()
    }
}
