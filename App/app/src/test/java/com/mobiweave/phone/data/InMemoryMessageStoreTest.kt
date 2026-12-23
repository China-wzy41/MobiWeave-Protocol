package com.mobiweave.phone.data

import com.mobiweave.phone.protocol.MessageId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InMemoryMessageStoreTest {

    private fun msg(
        source: Int = 1,
        boot: Long = 7,
        seq: Long = 1,
        type: Int = 2,
        board: String? = "MobiWeave-A",
        at: Long = 1_000,
        payload: ByteArray = ByteArray(8),
    ) = StoredMessage(
        messageId = MessageId(source, boot, seq),
        senderId = 2,
        receiverId = 3,
        destinationId = 3,
        priority = 0,
        ageMs = 10,
        lifetimeMs = 60_000,
        hopCount = 1,
        hopLimit = 2,
        payloadType = type,
        payload = payload,
        boardName = board,
        receivedAt = at,
    )

    @Test
    fun `同一条消息重复写入只保留一份`() {
        val store = InMemoryMessageStore()
        assertTrue(store.saveMessage(msg()))
        assertFalse(store.saveMessage(msg()))
        assertEquals(1, store.count())
    }

    @Test
    fun `两块板各推一次算两条`() {
        val store = InMemoryMessageStore()
        assertTrue(store.saveMessage(msg(board = "MobiWeave-A")))
        assertTrue(store.saveMessage(msg(board = "MobiWeave-B")))
        assertEquals(2, store.count())
    }

    @Test
    fun `按类型过滤只返回该类型`() {
        val store = InMemoryMessageStore()
        store.saveMessage(msg(seq = 1, type = 1))
        store.saveMessage(msg(seq = 2, type = 2))
        val positions = store.recentMessages(10, payloadType = 2)
        assertEquals(1, positions.size)
        assertEquals(2, positions.first().payloadType)
    }

    @Test
    fun `最近的排在最前`() {
        val store = InMemoryMessageStore()
        store.saveMessage(msg(seq = 1, at = 1_000))
        store.saveMessage(msg(seq = 2, at = 3_000))
        store.saveMessage(msg(seq = 3, at = 2_000))
        assertEquals(listOf(2L, 3L, 1L), store.recentMessages(10).map { it.messageId.sequence })
    }

    @Test
    fun `超过行数上限时删最旧的`() {
        // 时间必须落在保留期内，否则会先被「按天数」清掉，测不到按行数裁剪
        val now = 1_000_000L
        val store = InMemoryMessageStore(clock = { now })
        repeat(5) { i -> store.saveMessage(msg(seq = i.toLong() + 1, at = now - (5 - i) * 1_000L)) }
        val removed = store.prune(keepDays = 7, maxRows = 3)
        assertEquals(2, removed)
        assertEquals(3, store.count())
        // 留下的应该是最新的三条：seq 3、4、5
        assertEquals(listOf(5L, 4L, 3L), store.recentMessages(10).map { it.messageId.sequence })
    }

    @Test
    fun `超过保留天数时按时间删`() {
        val now = 10L * 24 * 3600 * 1000
        val store = InMemoryMessageStore(clock = { now })
        store.saveMessage(msg(seq = 1, at = now - 8L * 24 * 3600 * 1000)) // 8 天前
        store.saveMessage(msg(seq = 2, at = now - 1L * 24 * 3600 * 1000)) // 1 天前
        val removed = store.prune(keepDays = 7, maxRows = 1000)
        assertEquals(1, removed)
        assertEquals(1, store.count())
    }

    @Test
    fun `空库裁剪不报错`() {
        assertEquals(0, InMemoryMessageStore().prune(7, 100))
    }
    @Test
    fun `收件箱游标随消息一起保存并能读回`() {
        val store = InMemoryMessageStore()
        val msg = msg(seq = 9)
        val cursor = InboxCursor(
            groupId = 0x0102030405060708L,
            deviceId = 0x1122334455667788L,
            terminalHex = "00112233445546778899aabbccddeeff",
            boot = 7,
            seq = 9,
        )
        assertTrue(store.saveInboxItem(msg, cursor))
        val read = store.loadInboxCursor(cursor.groupId, cursor.deviceId, cursor.terminalHex)
        assertEquals(cursor, read)
        // 重复消息不重复入库，但游标仍前进
        val cursor2 = cursor.copy(seq = 10)
        assertFalse(store.saveInboxItem(msg, cursor2))
        assertEquals(10L, store.loadInboxCursor(cursor.groupId, cursor.deviceId, cursor.terminalHex)?.seq)
    }

    @Test
    fun `游标按组号设备号终端号分开`() {
        val store = InMemoryMessageStore()
        val c1 = InboxCursor(1L, 2L, "aa", 1L, 1L)
        val c2 = InboxCursor(1L, 2L, "bb", 1L, 5L)
        store.saveInboxItem(msg(seq = 1), c1)
        store.saveInboxItem(msg(seq = 2), c2)
        assertEquals(1L, store.loadInboxCursor(1L, 2L, "aa")?.seq)
        assertEquals(5L, store.loadInboxCursor(1L, 2L, "bb")?.seq)
        assertEquals(null, store.loadInboxCursor(1L, 2L, "cc"))
    }

    @Test
    fun `私聊按时间倒序取回且重复 key 只存一条`() {
        val store = InMemoryMessageStore()
        val p1 = StoredPrivateMessage(
            key = "in:1-7-1", messageId = MessageId(1, 7, 1),
            fromTerminal = "aa", toTerminal = "bb", text = "你好",
            receivedAt = 1_000L, fromMe = false,
        )
        val p2 = StoredPrivateMessage(
            key = "out:1-7-2", messageId = MessageId(1, 7, 2),
            fromTerminal = "bb", toTerminal = "aa", text = "收到",
            receivedAt = 3_000L, fromMe = true,
        )
        assertTrue(store.savePrivateMessage(p1))
        assertFalse(store.savePrivateMessage(p1))
        assertTrue(store.savePrivateMessage(p2))
        val recent = store.recentPrivateMessages(10)
        assertEquals(listOf("收到", "你好"), recent.map { it.text })
        assertEquals(listOf(true, false), recent.map { it.fromMe })
    }
}
