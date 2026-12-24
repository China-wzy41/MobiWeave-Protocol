package com.mobiweave.phone.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mobiweave.phone.protocol.MessageId

/**
 * SQLite 实现。故意不用 Room：Room 要引 KSP 插件，这台机器上已经踩过 AGP/中文路径/JDK 版本的坑，
 * 为了一个本地存储再引编译期插件不划算。手写 SQL 麻烦一点，但零新依赖、构建不会炸。
 *
 * 三张表：
 * - `messages`：收到的原始消息（载荷存 blob，不解码）
 * - `acks`：本跳确认
 * - `sessions`：每次连上某块板的记录
 */
class SqliteMessageStore(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION), MessageStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE messages (
                source_id       INTEGER NOT NULL,
                boot_counter    INTEGER NOT NULL,
                sequence        INTEGER NOT NULL,
                board_name      TEXT    NOT NULL DEFAULT '-',
                sender_id       INTEGER NOT NULL,
                receiver_id     INTEGER NOT NULL,
                destination_id  INTEGER NOT NULL,
                priority        INTEGER NOT NULL,
                age_ms          INTEGER NOT NULL,
                lifetime_ms     INTEGER NOT NULL,
                hop_count       INTEGER NOT NULL,
                hop_limit       INTEGER NOT NULL,
                payload_type    INTEGER NOT NULL,
                payload         BLOB    NOT NULL,
                received_at     INTEGER NOT NULL,
                PRIMARY KEY (source_id, boot_counter, sequence, board_name)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_messages_received ON messages(received_at)")
        db.execSQL("CREATE INDEX idx_messages_type ON messages(payload_type, received_at)")

        db.execSQL(
            """
            CREATE TABLE acks (
                id           INTEGER PRIMARY KEY AUTOINCREMENT,
                peer_id      INTEGER NOT NULL,
                source_id    INTEGER NOT NULL,
                boot_counter INTEGER NOT NULL,
                sequence     INTEGER NOT NULL,
                status       INTEGER NOT NULL,
                status_text  TEXT    NOT NULL,
                board_name   TEXT    NOT NULL DEFAULT '-',
                received_at  INTEGER NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE sessions (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                board_name  TEXT,
                started_at  INTEGER NOT NULL,
                mtu         INTEGER NOT NULL
            )
            """.trimIndent(),
        )

        createInboxCursor(db)
        createPrivateMessages(db)
    }

    /** V2 收件箱游标表：(组号, 设备号, 终端号) 唯一。 */
    private fun createInboxCursor(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS inbox_cursor (
                group_id    INTEGER NOT NULL,
                device_id   INTEGER NOT NULL,
                terminal_id TEXT    NOT NULL,
                boot        INTEGER NOT NULL,
                seq         INTEGER NOT NULL,
                PRIMARY KEY (group_id, device_id, terminal_id)
            )
            """.trimIndent(),
        )
    }

    /** V2 私聊表：和 messages 分开，收发方是手机终端号而不是节点号。 */
    private fun createPrivateMessages(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS private_messages (
                dedupe_key     TEXT    PRIMARY KEY,
                source_id      INTEGER NOT NULL,
                boot_counter   INTEGER NOT NULL,
                sequence       INTEGER NOT NULL,
                from_terminal  TEXT    NOT NULL,
                to_terminal    TEXT    NOT NULL,
                text           TEXT    NOT NULL,
                received_at    INTEGER NOT NULL,
                from_me        INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_private_received ON private_messages(received_at)")
    }

    /** SQLiteOpenHelper 和 MessageStore 都声明了 close，必须显式收敛到一处。 */
    override fun close() {
        super<SQLiteOpenHelper>.close()
    }

    // 另一版 v3 只增加了来源字段，同版本打开时不会触发 onUpgrade。
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) createPrivateMessages(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // V2 新增 inbox_cursor 表；已有库升级时补建。
        if (oldVersion < 2) createInboxCursor(db)
        // V3 新增 private_messages 表。
        if (oldVersion < 3) createPrivateMessages(db)
    }

    /** 往 messages 表写一行（可传入事务中的 db）。返回 true 表示新插入。 */
    private fun insertMessage(db: SQLiteDatabase, message: StoredMessage): Boolean {
        val values = ContentValues().apply {
            put("source_id", message.messageId.sourceId)
            put("boot_counter", message.messageId.bootCounter)
            put("sequence", message.messageId.sequence)
            put("board_name", message.boardName ?: "-")
            put("sender_id", message.senderId)
            put("receiver_id", message.receiverId)
            put("destination_id", message.destinationId)
            put("priority", message.priority)
            put("age_ms", message.ageMs)
            put("lifetime_ms", message.lifetimeMs)
            put("hop_count", message.hopCount)
            put("hop_limit", message.hopLimit)
            put("payload_type", message.payloadType)
            put("payload", message.payload)
            put("received_at", message.receivedAt)
        }
        // CONFLICT_IGNORE：同 key 重复就跳过，正好实现去重
        return db.insertWithOnConflict(
            "messages", null, values, SQLiteDatabase.CONFLICT_IGNORE,
        ) != -1L
    }

    override fun saveMessage(message: StoredMessage): Boolean =
        insertMessage(writableDatabase, message)

    override fun loadInboxCursor(groupId: Long, deviceId: Long, terminalHex: String): InboxCursor? {
        readableDatabase.query(
            "inbox_cursor", null,
            "group_id=? AND device_id=? AND terminal_id=?",
            arrayOf(groupId.toString(), deviceId.toString(), terminalHex),
            null, null, null, "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            return InboxCursor(
                groupId = groupId,
                deviceId = deviceId,
                terminalHex = terminalHex,
                boot = c.getLong(c.getColumnIndexOrThrow("boot")),
                seq = c.getLong(c.getColumnIndexOrThrow("seq")),
            )
        }
    }

    override fun saveInboxItem(message: StoredMessage, cursor: InboxCursor): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val inserted = insertMessage(db, message)
            val values = ContentValues().apply {
                put("group_id", cursor.groupId)
                put("device_id", cursor.deviceId)
                put("terminal_id", cursor.terminalHex)
                put("boot", cursor.boot)
                put("seq", cursor.seq)
            }
            db.insertWithOnConflict("inbox_cursor", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
            return inserted
        } finally {
            db.endTransaction()
        }
    }

    override fun saveAck(ack: StoredAck) {
        val values = ContentValues().apply {
            put("peer_id", ack.peerId)
            put("source_id", ack.messageId.sourceId)
            put("boot_counter", ack.messageId.bootCounter)
            put("sequence", ack.messageId.sequence)
            put("status", ack.status)
            put("status_text", ack.statusText)
            put("board_name", ack.boardName ?: "-")
            put("received_at", ack.receivedAt)
        }
        writableDatabase.insert("acks", null, values)
    }

    override fun savePrivateMessage(message: StoredPrivateMessage): Boolean {
        val values = ContentValues().apply {
            put("dedupe_key", message.key)
            put("source_id", message.messageId.sourceId)
            put("boot_counter", message.messageId.bootCounter)
            put("sequence", message.messageId.sequence)
            put("from_terminal", message.fromTerminal)
            put("to_terminal", message.toTerminal)
            put("text", message.text)
            put("received_at", message.receivedAt)
            put("from_me", if (message.fromMe) 1 else 0)
        }
        return writableDatabase.insertWithOnConflict(
            "private_messages", null, values, SQLiteDatabase.CONFLICT_IGNORE,
        ) != -1L
    }

    override fun recentPrivateMessages(limit: Int): List<StoredPrivateMessage> {
        val out = ArrayList<StoredPrivateMessage>()
        readableDatabase.query(
            "private_messages", null, null, null, null, null,
            "received_at DESC", limit.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StoredPrivateMessage(
                        key = c.getString(c.getColumnIndexOrThrow("dedupe_key")),
                        messageId = MessageId(
                            c.getInt(c.getColumnIndexOrThrow("source_id")),
                            c.getLong(c.getColumnIndexOrThrow("boot_counter")),
                            c.getLong(c.getColumnIndexOrThrow("sequence")),
                        ),
                        fromTerminal = c.getString(c.getColumnIndexOrThrow("from_terminal")),
                        toTerminal = c.getString(c.getColumnIndexOrThrow("to_terminal")),
                        text = c.getString(c.getColumnIndexOrThrow("text")),
                        receivedAt = c.getLong(c.getColumnIndexOrThrow("received_at")),
                        fromMe = c.getInt(c.getColumnIndexOrThrow("from_me")) != 0,
                    ),
                )
            }
        }
        return out
    }

    override fun beginSession(session: SessionRecord): Long {
        val values = ContentValues().apply {
            put("board_name", session.boardName)
            put("started_at", session.startedAt)
            put("mtu", session.mtu)
        }
        return writableDatabase.insert("sessions", null, values)
    }

    override fun recentMessages(limit: Int, payloadType: Int?): List<StoredMessage> {
        val where = if (payloadType == null) null else "payload_type = ?"
        val args = if (payloadType == null) null else arrayOf(payloadType.toString())
        val out = ArrayList<StoredMessage>()
        readableDatabase.query(
            "messages", null, where, args, null, null, "received_at DESC", limit.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StoredMessage(
                        messageId = MessageId(
                            c.getInt(c.getColumnIndexOrThrow("source_id")),
                            c.getLong(c.getColumnIndexOrThrow("boot_counter")),
                            c.getLong(c.getColumnIndexOrThrow("sequence")),
                        ),
                        senderId = c.getInt(c.getColumnIndexOrThrow("sender_id")),
                        receiverId = c.getInt(c.getColumnIndexOrThrow("receiver_id")),
                        destinationId = c.getInt(c.getColumnIndexOrThrow("destination_id")),
                        priority = c.getInt(c.getColumnIndexOrThrow("priority")),
                        ageMs = c.getLong(c.getColumnIndexOrThrow("age_ms")),
                        lifetimeMs = c.getLong(c.getColumnIndexOrThrow("lifetime_ms")),
                        hopCount = c.getInt(c.getColumnIndexOrThrow("hop_count")),
                        hopLimit = c.getInt(c.getColumnIndexOrThrow("hop_limit")),
                        payloadType = c.getInt(c.getColumnIndexOrThrow("payload_type")),
                        payload = c.getBlob(c.getColumnIndexOrThrow("payload")),
                        boardName = c.getString(c.getColumnIndexOrThrow("board_name")).takeIf { it != "-" },
                        receivedAt = c.getLong(c.getColumnIndexOrThrow("received_at")),
                    ),
                )
            }
        }
        return out
    }

    override fun recentAcks(limit: Int): List<StoredAck> {
        val out = ArrayList<StoredAck>()
        readableDatabase.query(
            "acks", null, null, null, null, null, "received_at DESC", limit.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StoredAck(
                        peerId = c.getInt(c.getColumnIndexOrThrow("peer_id")),
                        messageId = MessageId(
                            c.getInt(c.getColumnIndexOrThrow("source_id")),
                            c.getLong(c.getColumnIndexOrThrow("boot_counter")),
                            c.getLong(c.getColumnIndexOrThrow("sequence")),
                        ),
                        status = c.getInt(c.getColumnIndexOrThrow("status")),
                        statusText = c.getString(c.getColumnIndexOrThrow("status_text")),
                        receivedAt = c.getLong(c.getColumnIndexOrThrow("received_at")),
                        boardName = c.getString(c.getColumnIndexOrThrow("board_name")).takeIf { it != "-" },
                    ),
                )
            }
        }
        return out
    }

    override fun prune(keepDays: Int, maxRows: Int): Int {
        val db = writableDatabase
        val cutoff = System.currentTimeMillis() - keepDays.toLong() * 24 * 3600 * 1000
        val byAge = db.delete("messages", "received_at < ?", arrayOf(cutoff.toString()))
        val total = count()
        var byCount = 0
        if (total > maxRows) {
            byCount = db.delete(
                "messages",
                "received_at < (SELECT received_at FROM messages ORDER BY received_at DESC LIMIT 1 OFFSET ?)",
                arrayOf(maxRows.toString()),
            )
        }
        return byAge + byCount
    }

    override fun count(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM messages", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }

    companion object {
        private const val DB_NAME = "mobiweave.db"
        private const val DB_VERSION = 3
    }
}
