package com.mobiweave.phone.data

import com.mobiweave.phone.protocol.MessageId

/**
 * 手机本地数据库里存的「一条收到的消息」。
 *
 * 字段全部来自协议 V1 的 DATA 帧头/帧体，不是自己编的：
 * `sender_id` / `receiver_id` 是本跳收发方，`source_id` / `boot_counter` / `sequence`
 * 是消息唯一编号三元组，后面几个是时效、跳数与载荷。
 * 只有 `receivedAt` 和 `boardName` 是手机侧补的。
 *
 * **载荷存原始字节，不解码**——位置要查的时候从 [payload] 解 8 字节，
 * 避免「坐标一列、原始帧一列」两份真相打架。
 */
data class StoredMessage(
    val messageId: MessageId,
    val senderId: Int,
    val receiverId: Int,
    val destinationId: Int,
    val priority: Int,
    val ageMs: Long,
    val lifetimeMs: Long,
    val hopCount: Int,
    val hopLimit: Int,
    val payloadType: Int,
    val payload: ByteArray,
    /** 这条是从哪块板推过来的（BLE 名，如 MobiWeave-A）。 */
    val boardName: String?,
    /** 手机收到它的本地时间（毫秒）。 */
    val receivedAt: Long,
) {
    /** 去重键：同一条消息可能被两块板各推一次，所以带上板名。 */
    val key: String
        get() = "${messageId.sourceId}/${messageId.bootCounter}/${messageId.sequence}@${boardName ?: "-"}"

    override fun equals(other: Any?): Boolean =
        other is StoredMessage && key == other.key && receivedAt == other.receivedAt

    override fun hashCode(): Int = key.hashCode()
}

/** 本跳确认。注意：ACK 只代表这一跳收到了，不代表对端手机看到。 */
data class StoredAck(
    val peerId: Int,
    val messageId: MessageId,
    val status: Int,
    val statusText: String,
    val receivedAt: Long,
    val boardName: String?,
)

/** 一次「手机连上某块板」的会话，等价的就是 log-v1 里的 session 概念。 */
data class SessionRecord(
    val boardName: String?,
    val startedAt: Long,
    val mtu: Int,
)

/**
 * V2 收件箱读取进度（`INBOX_SYNC` / `INBOX_ACK` 的游标），按 (组号, 设备号, 终端号) 分开。
 * 存在 SQLite 里是为了能和「消息入库」放进同一个事务，避免 ACK 丢了却已经推进游标。
 */
data class InboxCursor(
    val groupId: Long,
    val deviceId: Long,
    val terminalHex: String,
    val boot: Long,
    val seq: Long,
)

/**
 * V2 手机私聊（payload_type=6）的本地副本。
 *
 * 和 `messages` 表分开存：私聊的收发方是**手机终端号**，不是节点号；而且「我发出的」
 * 只在 SUBMIT_RESULT 后才知道，`messages` 表里根本没有。key 用于去重：
 * 收到的用消息编号，我发出的用 终端对 + 时间。
 */
data class StoredPrivateMessage(
    val key: String,
    val messageId: MessageId,
    val fromTerminal: String,
    val toTerminal: String,
    val text: String,
    val receivedAt: Long,
    val fromMe: Boolean,
)

/**
 * 本地存储的口子。真正的实现是 SQLite；单测用内存实现。
 * 逻辑（去重、裁剪、导出）都写在这里能被 JVM 单测覆盖，不依赖 Android。
 */
interface MessageStore {
    /** 返回 true 表示新插入，false 表示已存过（同 key 重复）。 */
    fun saveMessage(message: StoredMessage): Boolean

    fun saveAck(ack: StoredAck)

    fun beginSession(session: SessionRecord): Long

    /** 按收到时间倒序取最近若干条；[payloadType] 为空表示不过滤类型。 */
    fun recentMessages(limit: Int, payloadType: Int? = null): List<StoredMessage>

    fun recentAcks(limit: Int): List<StoredAck>

    /** 超过保留策略的旧数据删掉，返回删除条数。 */
    fun prune(keepDays: Int, maxRows: Int): Int

    fun count(): Int

    /** 读 V2 收件箱游标；没有记录返回 null。 */
    fun loadInboxCursor(groupId: Long, deviceId: Long, terminalHex: String): InboxCursor?

    /**
     * V2 收件箱一条记录：**消息入库 + 更新该终端的读取进度在同一个事务里**。
     * 返回 true 表示消息是新插入的（同键重复仍会推进游标）。
     */
    fun saveInboxItem(message: StoredMessage, cursor: InboxCursor): Boolean

    /** 保存一条 V2 私聊（含本机发出的）；同 key 重复返回 false。 */
    fun savePrivateMessage(message: StoredPrivateMessage): Boolean

    /** 按收到时间倒序取最近若干条私聊。 */
    fun recentPrivateMessages(limit: Int): List<StoredPrivateMessage>

    fun close() {}
}
