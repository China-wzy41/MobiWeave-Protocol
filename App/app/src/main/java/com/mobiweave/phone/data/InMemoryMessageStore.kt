package com.mobiweave.phone.data

/**
 * 内存实现：单测用，也方便在没有 Android SQLite 的环境里验证去重和裁剪逻辑。
 * 语义必须和 SQLite 实现一致，否则单测就没意义了。
 */
class InMemoryMessageStore(private val clock: () -> Long = System::currentTimeMillis) : MessageStore {

    private val messages = LinkedHashMap<String, StoredMessage>()
    private val ackList = ArrayList<StoredAck>()
    private var sessionSeq = 0L
    private val cursors = LinkedHashMap<String, InboxCursor>()
    private val privMessages = LinkedHashMap<String, StoredPrivateMessage>()

    private fun cursorKey(c: InboxCursor): String = "${c.groupId}/${c.deviceId}/${c.terminalHex}"

    override fun loadInboxCursor(groupId: Long, deviceId: Long, terminalHex: String): InboxCursor? =
        cursors["$groupId/$deviceId/$terminalHex"]

    override fun saveInboxItem(message: StoredMessage, cursor: InboxCursor): Boolean {
        // 内存实现里没有真正的事务，但语义上两条要么都做、要么都不做：
        // 这里先把要写的东西准备好，写游标失败的可能性不存在，顺序等价。
        val inserted = saveMessage(message)
        cursors[cursorKey(cursor)] = cursor
        return inserted
    }

    override fun saveMessage(message: StoredMessage): Boolean {
        if (messages.containsKey(message.key)) return false
        messages[message.key] = message
        return true
    }

    override fun saveAck(ack: StoredAck) {
        ackList.add(ack)
    }

    override fun savePrivateMessage(message: StoredPrivateMessage): Boolean {
        if (privMessages.containsKey(message.key)) return false
        privMessages[message.key] = message
        return true
    }

    override fun recentPrivateMessages(limit: Int): List<StoredPrivateMessage> =
        privMessages.values.sortedByDescending { it.receivedAt }.take(limit)

    override fun beginSession(session: SessionRecord): Long {
        sessionSeq += 1
        return sessionSeq
    }

    override fun recentMessages(limit: Int, payloadType: Int?): List<StoredMessage> =
        messages.values
            .asSequence()
            .filter { payloadType == null || it.payloadType == payloadType }
            .sortedByDescending { it.receivedAt }
            .take(limit)
            .toList()

    override fun recentAcks(limit: Int): List<StoredAck> =
        ackList.sortedByDescending { it.receivedAt }.take(limit)

    override fun prune(keepDays: Int, maxRows: Int): Int {
        val cutoff = clock() - keepDays.toLong() * 24 * 3600 * 1000
        var removed = 0
        messages.values.filter { it.receivedAt < cutoff }.forEach {
            messages.remove(it.key)
            removed += 1
        }
        if (messages.size > maxRows) {
            val excess = messages.size - maxRows
            messages.values.sortedBy { it.receivedAt }.take(excess).forEach {
                messages.remove(it.key)
                removed += 1
            }
        }
        return removed
    }

    override fun count(): Int = messages.size
}
