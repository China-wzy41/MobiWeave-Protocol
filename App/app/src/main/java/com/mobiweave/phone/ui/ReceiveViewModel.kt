package com.mobiweave.phone.ui

import android.annotation.SuppressLint
import android.app.Application
import android.location.LocationListener
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.Manifest
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.ContextCompat
import com.mobiweave.phone.ble.BleClient
import com.mobiweave.phone.ble.ConfigWriteResult
import com.mobiweave.phone.ble.V2Ble
import com.mobiweave.phone.data.TerminalIdentity
import com.mobiweave.phone.protocol.V2Frame
import com.mobiweave.phone.protocol.V2FrameCodec
import com.mobiweave.phone.protocol.V2MessageKey
import com.mobiweave.phone.protocol.V2ParseResult
import com.mobiweave.phone.protocol.V2Payloads
import com.mobiweave.phone.protocol.V2Spec
import com.mobiweave.phone.protocol.AckStatus
import com.mobiweave.phone.protocol.GeoPosition
import com.mobiweave.phone.protocol.MessageId
import com.mobiweave.phone.protocol.MwFrame
import com.mobiweave.phone.protocol.MwFrameAssembler
import com.mobiweave.phone.protocol.MwFrameCodec
import com.mobiweave.phone.protocol.GroupConfig
import com.mobiweave.phone.protocol.MwSpec
import com.mobiweave.phone.data.CsvExporter
import com.mobiweave.phone.data.V1LogExporter
import com.mobiweave.phone.data.InboxCursor
import com.mobiweave.phone.data.MessageStore
import com.mobiweave.phone.data.SessionRecord
import com.mobiweave.phone.data.SqliteMessageStore
import com.mobiweave.phone.data.StoredAck
import com.mobiweave.phone.data.StoredMessage
import com.mobiweave.phone.data.StoredPrivateMessage
import com.mobiweave.phone.protocol.PositionPayload
import com.mobiweave.phone.protocol.Submission
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一条位置。**采样时间是推算的**：协议里没有绝对时钟，只有发送时的 age_ms，
 * 所以 采样时刻 ≈ 收到时刻 − age_ms − 本帧在空中的时间（未知）。界面必须标"推算"。
 */
data class PeerPosition(
    val sourceId: Int,
    val lat: Double,
    val lon: Double,
    val receivedAt: Long,
    val ageMs: Long,
    val lifetimeMs: Long,
    val priority: Int,
    val hopCount: Int,
    val hopLimit: Int,
    val viaSender: Int,
    val samples: Int,
    /** V2：发件手机设备号（16 字节 UUID 的十六进制）。 */
    val terminalId: String? = null,
    /** V2：载荷里带的真实采样时刻（Unix 毫秒）；null 表示没有。 */
    val sampledAtMs: Long? = null,
) {
    /** 采样时刻：V2 用载荷里的 sampled_at_ms，没有时回退到 V1 的 age_ms 推算。 */
    val sampleAt: Long? get() = sampledAtMs ?: if (ageMs > 0) receivedAt - ageMs else null

    fun ageSinceSampleMs(now: Long): Long = (now - (sampleAt ?: receivedAt)).coerceAtLeast(0)

    /** 按协议 lifetime_ms 判断是不是已经是历史位置。lifetime 为 0 表示未声明有效期。 */
    fun expired(now: Long): Boolean = lifetimeMs > 0 && ageSinceSampleMs(now) > lifetimeMs

    fun stale(now: Long): Boolean = (now - receivedAt) > STALE_AFTER_MS

    fun state(now: Long): PositionState = when {
        expired(now) -> PositionState.EXPIRED
        stale(now) -> PositionState.STALE
        else -> PositionState.FRESH
    }

    companion object {
        /** 超过这个时间没收到更新就标"未更新"（不是过期——过期看 lifetime_ms）。 */
        const val STALE_AFTER_MS = 30_000L
    }
}

/** 集合点（payload_type=3）：与位置同编码，但语义是「指定的集合地点」。 */
data class RallyPoint(
    val sourceId: Int,
    val lat: Double,
    val lon: Double,
    val receivedAt: Long,
    val ageMs: Long,
    val lifetimeMs: Long,
    val viaSender: Int,
    /** V2：发布时刻（Unix 毫秒，0/缺省表示未知）。 */
    val publishedAtMs: Long? = null,
)

enum class PositionState { FRESH, STALE, EXPIRED }

data class TextMessage(
    val sourceId: Int,
    val destinationId: Int,
    val messageId: MessageId,
    val text: String,
    val receivedAt: Long,
    val hopCount: Int,
)

data class AckRecord(
    val senderId: Int,
    val messageId: MessageId,
    val status: AckStatus,
    val receivedAt: Long,
)

data class SendAttempt(
    val label: String,
    val hex: String,
    val ok: Boolean,
    val note: String,
)

/** 组网配置界面的状态。 */
data class ConfigUi(
    val boardConfig: GroupConfig? = null,
    val readable: Boolean = false,
    val groupId: Long? = null,
    /** 板上当前配置的展示文字。 */
    val boardText: String = "未连接",
    /** 一次性提示（成功/失败原因）。 */
    val message: String? = null,
    val busy: Boolean = false,
    /** 读回一致、确认已保存。 */
    val saved: Boolean = false,
)

data class LogLine(val level: Level, val text: String) {
    enum class Level { INFO, WARN, ERROR }
}

/** V2 手机私聊（payload_type=6）的一条消息。终端号用 16 字节十六进制表示。 */
data class PrivateMessage(
    val messageId: MessageId,
    val fromTerminal: String,
    val toTerminal: String,
    val text: String,
    val receivedAt: Long,
    val fromMe: Boolean,
)

/** 同组终端（来自类型 4 名称公告）。nodeId 取公告 DATA 的 source_id，私聊寻址用。 */
data class Contact(
    val terminalHex: String,
    val name: String?,
    val nodeId: Int?,
    val version: Long,
)

/** V2 会话状态（能力版本、组号、设备号、终端号、收件箱等）。 */
data class V2Ui(
    val active: Boolean = false,
    val capability: Int? = null,
    val groupId: Long? = null,
    val nodeId: Int? = null,
    val role: Int? = null,
    val deviceId: Long? = null,
    val terminalId: String = "",
    val bound: Boolean = false,
    val groupName: String? = null,
    val groupNameVersion: Long = 0,
    /** 本机终端名称（类型 4 公告用）。 */
    val myTerminalName: String = "",
    val inboxNote: String? = null,
    val lastSubmit: String? = null,
)

/** 连接时使用的协议模式：自动按能力特征判断，或强制 V1 / V2。 */
enum class ProtocolMode(val label: String) {
    AUTO("自动"),
    V1("V1（旧固件）"),
    V2("V2"),
}

data class UiState(
    val ble: BleClient.State = BleClient.State.Idle,
    val peersFound: List<BleClient.Peer> = emptyList(),
    val positions: List<PeerPosition> = emptyList(),
    val texts: List<TextMessage> = emptyList(),
    val rallyPoints: List<RallyPoint> = emptyList(),
    val acks: List<AckRecord> = emptyList(),
    val log: List<LogLine> = emptyList(),
    val problems: List<String> = emptyList(),
    val now: Long = System.currentTimeMillis(),
    val framesOk: Int = 0,
    val framesBad: Int = 0,
    val droppedBytes: Int = 0,
    val pendingBytes: Int = 0,
    val showAllDevices: Boolean = false,
    val lastSend: SendAttempt? = null,
    val sharing: Boolean = false,
    val lastLocation: String? = null,
    val config: ConfigUi = ConfigUi(),
    val v2: V2Ui = V2Ui(),
    val protocolMode: ProtocolMode = ProtocolMode.AUTO,
    val privateMessages: List<PrivateMessage> = emptyList(),
    val contacts: List<Contact> = emptyList(),
)

/**
 * 接收界面的大脑：BLE 字节 → V1 帧 → 状态。
 *
 * 只做「本跳收到」这一层：收到 ACK 也只代表节点收下了，不叫送达。
 */
class ReceiveViewModel(app: Application) : AndroidViewModel(app) {

    private val ble = BleClient(app)
    private val assembler = MwFrameAssembler()
    private val store: MessageStore = SqliteMessageStore(app)
    private var currentBoard: String? = null
    private var sharingJob: Job? = null

    // ---- V2 会话 ----
    private var v2GroupId: Long? = null
    private var v2NodeId: Int? = null
    private var v2Role: Int? = null
    private var v2DeviceId: Long? = null
    private var v2TerminalId: ByteArray = ByteArray(0)
    private var v2TransferSeq = 0
    private val v2PendingSubmits = HashMap<Int, String>()
    private val v2Seen = HashSet<V2MessageKey>()
    private var v2InboxBoot = 0L
    private var v2InboxSeq = 0L
    private val v2TerminalNames = HashMap<String, Pair<Long, String>>()
    private val privMessages = ArrayList<PrivateMessage>()
    private val contacts = LinkedHashMap<String, Contact>()
    private val v2PendingPrivate = HashMap<Int, Pair<String, String>>()
    private val positions = LinkedHashMap<String, PeerPosition>()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val texts = ArrayList<TextMessage>()
    private val rallies = LinkedHashMap<String, RallyPoint>()
    private val acks = ArrayList<AckRecord>()
    private val log = ArrayDeque<LogLine>()
    private val problems = ArrayDeque<String>()

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.CHINA)

    init {
        _state.value = _state.value.copy(
            protocolMode = runCatching {
                ProtocolMode.valueOf(TerminalIdentity.protocolMode(app))
            }.getOrDefault(ProtocolMode.AUTO),
        )
        viewModelScope.launch {
            ble.state.collect { s ->
                _state.value = if (s is BleClient.State.Connected) _state.value.copy(ble = s)
                else _state.value.copy(ble = s, config = ConfigUi(), v2 = V2Ui())
                when (s) {
                    is BleClient.State.Connecting -> addLog(LogLine.Level.INFO, "正在连接 ${s.address}")
                    is BleClient.State.Connected -> {
                        currentBoard = s.name ?: s.address
                        _state.value = _state.value.copy(config = ConfigUi(boardText = "正在读取节点…"), v2 = V2Ui())
                        addLog(LogLine.Level.INFO, "已连接 ${s.name ?: s.address}，MTU=${s.mtu}")
                        store.beginSession(SessionRecord(s.name, System.currentTimeMillis(), s.mtu))
                        onConnected()
                    }
                    is BleClient.State.Failed -> addLog(LogLine.Level.ERROR, s.reason)
                    else -> Unit
                }
            }
        }
        viewModelScope.launch {
            ble.peers.collect { list -> _state.value = _state.value.copy(peersFound = list) }
        }
        viewModelScope.launch {
            ble.warnings.collect { list -> list.lastOrNull()?.let { addLog(LogLine.Level.WARN, it) } }
        }
        viewModelScope.launch {
            ble.writeErrors.collect { text ->
                addProblem(text)
                val last = _state.value.lastSend
                if (last != null && last.ok) {
                    _state.value = _state.value.copy(
                        lastSend = last.copy(ok = false, note = "节点拒绝了：$text"),
                    )
                }
            }
        }
        viewModelScope.launch {
            ble.incoming.collect { chunk ->
                val batch = assembler.feed(chunk)
                batch.frames.forEach(::handleFrame)
                batch.errors.forEach { addProblem(it) }
                _state.value = _state.value.copy(
                    framesBad = assembler.badFrameCount(),
                    droppedBytes = assembler.droppedByteCount(),
                    pendingBytes = assembler.pendingBytes(),
                )
            }
        }
        viewModelScope.launch {
            ble.v2Records.collect { record -> handleV2Record(record) }
        }
        viewModelScope.launch {
            while (true) {
                delay(1_000)
                _state.value = _state.value.copy(now = System.currentTimeMillis())
            }
        }
        viewModelScope.launch { loadHistory() }
    }

    /** 开机把库里的历史读回来：位置取每个来源节点最新的一条，文字取最近 50 条。 */
    private fun loadHistory() {
        runCatching {
            store.prune(KEEP_DAYS, MAX_ROWS)
            val stored = store.recentMessages(300)
            // 位置：按来源节点只保留最新的那条
            stored.filter { it.payloadType == MwSpec.PAYLOAD_POSITION || it.payloadType == V2Spec.PAYLOAD_POSITION }
                .sortedByDescending { it.receivedAt }
                .forEach { m ->
                    val key = "node-${m.messageId.sourceId}"
                    if (positions.containsKey(key)) return@forEach
                    // V2 位置载荷是 16 字节（带采样时间），V1 是 8 字节
                    val pos: GeoPosition
                    var sampledAt: Long? = null
                    if (m.payload.size == V2Spec.POSITION_PAYLOAD_LEN) {
                        val tp = V2Payloads.decodeTimedPosition(m.payload) ?: return@forEach
                        pos = GeoPosition(tp.lat, tp.lon)
                        sampledAt = tp.atMs.takeIf { it > 0 }
                    } else {
                        pos = PositionPayload.decode(m.payload) ?: return@forEach
                    }
                    positions[key] = PeerPosition(
                        sourceId = m.messageId.sourceId,
                        lat = pos.lat,
                        lon = pos.lon,
                        receivedAt = m.receivedAt,
                        ageMs = m.ageMs,
                        lifetimeMs = m.lifetimeMs,
                        priority = m.priority,
                        hopCount = m.hopCount,
                        hopLimit = m.hopLimit,
                        viaSender = m.senderId,
                        samples = 1,
                        sampledAtMs = sampledAt,
                    )
                }
            // 文字：时间正序
            stored.filter { it.payloadType == MwSpec.PAYLOAD_TEXT }
                .sortedBy { it.receivedAt }
                .forEach { m ->
                    val text = runCatching { String(m.payload, Charsets.UTF_8) }.getOrNull() ?: return@forEach
                    texts.add(
                        TextMessage(m.messageId.sourceId, m.destinationId, m.messageId, text, m.receivedAt, m.hopCount),
                    )
                }
            // 私聊：单独一张表；messages 表里没有终端号，也没有「我发出的」那部分
            store.recentPrivateMessages(200).sortedBy { it.receivedAt }.forEach { p ->
                if (privMessages.size >= 200) return@forEach
                privMessages.add(
                    PrivateMessage(
                        messageId = p.messageId,
                        fromTerminal = p.fromTerminal,
                        toTerminal = p.toTerminal,
                        text = p.text,
                        receivedAt = p.receivedAt,
                        fromMe = p.fromMe,
                    ),
                )
                val other = if (p.fromMe) p.toTerminal else p.fromTerminal
                if (other.isNotEmpty() && !contacts.containsKey(other)) {
                    contacts[other] = Contact(other, null, null, 0)
                }
            }
            if (stored.isNotEmpty() || privMessages.isNotEmpty()) {
                addLog(
                    LogLine.Level.INFO,
                    "从本地库恢复 ${positions.size} 个节点位置、${texts.size} 条文字、${privMessages.size} 条私聊",
                )
                _state.value = _state.value.copy(
                    positions = positions.values.sortedBy { it.sourceId },
                    texts = texts.toList(),
                    privateMessages = privMessages.toList(),
                    contacts = contacts.values.toList(),
                )
            }
        }.onFailure { addLog(LogLine.Level.WARN, "读本地库失败：${it.message}") }
    }


    // ---------------- V2 ----------------

    /** 连接后先读能力版本：0x02 走 V2 业务封装，没有该特征或不是 02 就回退 V1。 */
    private fun onConnected() {
        val link = _state.value.ble as? BleClient.State.Connected ?: return
        _state.value = _state.value.copy(config = ConfigUi(boardText = "正在识别节点…", busy = true))
        viewModelScope.launch {
            val cap = runCatching { ble.readCapabilityVersion() }.getOrNull()
            if (_state.value.ble !== link) return@launch
            val mode = _state.value.protocolMode
            val useV2 = when (mode) {
                ProtocolMode.AUTO -> cap == V2Spec.VERSION
                ProtocolMode.V2 -> true
                ProtocolMode.V1 -> false
            }
            if (useV2) {
                ble.enterV2Mode()
                addLog(
                    LogLine.Level.INFO,
                    if (mode == ProtocolMode.V2 && cap != V2Spec.VERSION) "按手动选择进入 V2（能力版本未读到）"
                    else "检测到 V2 固件，检查系统配对",
                )
                val bonded = runCatching { ble.ensureBonded() }.getOrDefault(false)
                if (!bonded) {
                    addLog(
                        LogLine.Level.WARN,
                        "配对未完成：请在手机上确认配对（核对 6 位数字），30 秒内短按板上 BOOT；随后重连或到「配置」页点「重新同步」",
                    )
                }
                if (_state.value.ble === link) startV2(bonded, cap)
            } else {
                ble.leaveV2Mode()
                _state.value = _state.value.copy(v2 = V2Ui(active = false, capability = cap))
                if (mode == ProtocolMode.V1 && cap == V2Spec.VERSION) {
                    addLog(LogLine.Level.WARN, "手动强制 V1：这块板读到的能力版本是 0x02（V2），V1 帧大概率被拒")
                } else if (mode == ProtocolMode.AUTO && cap == null) {
                    addLog(LogLine.Level.WARN, "未读到能力版本（A127…0006）：按 V1 模式处理；看上面是否有 GATT 忙/读失败/没有该特征的提示")
                }
                _state.value = _state.value.copy(config = ConfigUi())
                refreshBoardConfig()
            }
        }
    }

    private suspend fun startV2(bonded: Boolean, detectedCapability: Int? = null) {
        val link = _state.value.ble as? BleClient.State.Connected ?: return
        val board = currentBoard ?: "板子"
        val cfgRaw = runCatching { ble.readConfig() }.getOrNull()
        val snapshot = describeConfig(board, cfgRaw)
        val cfg = snapshot.boardConfig
        val deviceId = runCatching { ble.readDeviceId() }.getOrNull()
        if (_state.value.ble !== link) return
        val terminal = TerminalIdentity.ensure(getApplication())
        v2TerminalId = terminal
        v2DeviceId = deviceId
        v2GroupId = cfg?.groupId
        v2NodeId = cfg?.slot
        v2Role = cfg?.role
        val bound = if (bonded) bindWithRetry() else false
        // 收件箱游标存在 SQLite 里，和消息入库同一个事务，避免"消息没存却推进了游标"
        val cursor = if (cfg != null && deviceId != null) {
            runCatching {
                store.loadInboxCursor(cfg.groupId, deviceId, TerminalIdentity.bytesToHex(terminal))
            }.getOrNull()
        } else null
        v2InboxBoot = cursor?.boot ?: 0L
        v2InboxSeq = cursor?.seq ?: 0L
        sendInboxSync()
        if (_state.value.ble !== link) return
        val groupText = if (cfg == null) snapshot.boardText
        else "组号 ${cfg.groupHex()} · ${GroupConfig.slotName(cfg.slot)} · ${GroupConfig.roleName(cfg.role)}"
        _state.value = _state.value.copy(
            v2 = V2Ui(
                active = true,
                capability = detectedCapability,
                groupId = cfg?.groupId,
                nodeId = cfg?.slot,
                role = cfg?.role,
                deviceId = deviceId,
                terminalId = TerminalIdentity.formatUuid(terminal),
                bound = bound,
                inboxNote = if (!snapshot.readable) snapshot.message else if (cfg == null) "未配组，请在配置页选择身份和组号" else null,
                groupName = TerminalIdentity.groupName(getApplication(), cfg?.groupId ?: 0L)
                    ?: _state.value.v2.groupName,
                myTerminalName = TerminalIdentity.terminalName(getApplication(), terminal),
            ),
            config = snapshot,
        )
        addLog(
            LogLine.Level.INFO,
            "V2 模式：$groupText；设备号 ${deviceId?.let { GroupConfig.hex(it) } ?: "未知"}；" +
                "终端 ${TerminalIdentity.formatUuid(terminal)}；已绑定=$bound",
        )
        // 连上并绑定后自动把本机终端名（和队长的组名）发给同组；之前漏了这一步，导致私聊找不到联系人
        if (bound) publishAnnouncements()
    }

    /** 切换协议模式：自动 / 强制 V1 / 强制 V2；已连接时立刻按新模式重新识别。 */
    fun setProtocolMode(mode: ProtocolMode) {
        TerminalIdentity.saveProtocolMode(getApplication(), mode.name)
        _state.value = _state.value.copy(protocolMode = mode)
        addLog(LogLine.Level.INFO, "协议模式设为：${mode.label}")
        if (_state.value.ble is BleClient.State.Connected) onConnected()
    }

    /** 手动重新同步：重新检查配对 → 读配置/设备号 → 绑定 → 重发公告 → 收件箱同步。 */
    fun resyncV2() {
        if (!_state.value.v2.active) {
            record(SendAttempt("重新同步", "-", false, "当前不是 V2 模式"))
            return
        }
        val link = _state.value.ble as? BleClient.State.Connected ?: return
        if (_state.value.config.busy) return
        _state.value = _state.value.copy(config = _state.value.config.copy(busy = true))
        viewModelScope.launch {
            addLog(LogLine.Level.INFO, "重新同步 V2：检查配对、绑定、公告、收件箱")
            val bonded = runCatching { ble.ensureBonded() }.getOrDefault(false)
            if (_state.value.ble === link) startV2(bonded, _state.value.v2.capability)
        }
    }

    /** 首次绑定被拒时按协议提示：短按 BOOT 授权后重写同一个 UUID。 */
    private suspend fun bindWithRetry(): Boolean {
        repeat(8) { i ->
            if (runCatching { ble.bindTerminal(v2TerminalId) }.getOrDefault(false)) return true
            if (i < 7) {
                addLog(
                    LogLine.Level.WARN,
                    "绑定未完成（第 ${i + 1} 次）。首次登记需在 30 秒内短按板上 BOOT，App 稍后自动重试",
                )
                delay(3_000)
            }
        }
        return false
    }

    private fun publishAnnouncements() {
        publishTerminalName()
        if (v2Role == GroupConfig.ROLE_LEADER) publishGroupName()
    }

    /** 发布本机终端名（类型 4，发往全组 0xFFFF）。版本号不改，重连时原样重发。 */
    fun publishTerminalName() {
        if (!_state.value.v2.active) return
        val ctx = getApplication<Application>()
        val group = v2GroupId ?: run {
            record(SendAttempt("终端名公告", "-", false, "还没配组，不能发布终端名"))
            return
        }
        val name = TerminalIdentity.terminalName(ctx, v2TerminalId)
        var version = TerminalIdentity.terminalNameVersion(ctx, group, v2TerminalId)
        if (version <= 0L) {
            version = 1L
            TerminalIdentity.setTerminalNameVersion(ctx, group, v2TerminalId, version)
        }
        val payload = V2Payloads.encodeAnnouncement(version, name) ?: run {
            record(SendAttempt("终端名公告", "-", false, "终端名为空或超过 48 字节"))
            return
        }
        _state.value = _state.value.copy(v2 = _state.value.v2.copy(myTerminalName = name))
        v2Submit(V2Spec.BROADCAST, V2Spec.PAYLOAD_TERMINAL_NAME, payload, "终端名公告（$name）")
    }

    /** 改名：持久保存并把该组的名称版本号 +1，然后发布。 */
    fun updateTerminalName(name: String) {
        if (!_state.value.v2.active) return
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.toByteArray(Charsets.UTF_8).size > V2Spec.NAME_MAX) {
            record(SendAttempt("终端名公告", "-", false, "名称要 1–48 字节（UTF-8）"))
            return
        }
        val group = v2GroupId ?: run {
            record(SendAttempt("终端名公告", "-", false, "还没配组"))
            return
        }
        val ctx = getApplication<Application>()
        val version = TerminalIdentity.renameTerminal(ctx, group, v2TerminalId, trimmed)
        val payload = V2Payloads.encodeAnnouncement(version, trimmed) ?: return
        _state.value = _state.value.copy(v2 = _state.value.v2.copy(myTerminalName = trimmed))
        v2Submit(V2Spec.BROADCAST, V2Spec.PAYLOAD_TERMINAL_NAME, payload, "终端名公告（$trimmed）")
    }

    /** 发布组名（类型 5，只有队长能发、发往全组 0xFFFF）。 */
    fun publishGroupName() {
        if (!_state.value.v2.active) return
        if (v2Role != GroupConfig.ROLE_LEADER) {
            record(SendAttempt("组名公告", "-", false, "只有队长（节点 1）能发布组名"))
            return
        }
        val ctx = getApplication<Application>()
        val group = v2GroupId ?: return
        val name = TerminalIdentity.groupName(ctx, group) ?: run {
            record(SendAttempt("组名公告", "-", false, "还没设置组名"))
            return
        }
        var version = TerminalIdentity.groupNameVersion(ctx, group)
        if (version <= 0L) {
            version = 1L
            TerminalIdentity.setGroupNameVersion(ctx, group, version)
        }
        val payload = V2Payloads.encodeAnnouncement(version, name) ?: run {
            record(SendAttempt("组名公告", "-", false, "组名为空或超过 48 字节"))
            return
        }
        v2Submit(V2Spec.BROADCAST, V2Spec.PAYLOAD_GROUP_NAME, payload, "组名公告（$name）")
    }

    /** 改组名：队长操作，保存并版本 +1 后发布。 */
    fun updateGroupName(name: String) {
        if (v2Role != GroupConfig.ROLE_LEADER) {
            record(SendAttempt("组名公告", "-", false, "只有队长（节点 1）能发布组名"))
            return
        }
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.toByteArray(Charsets.UTF_8).size > V2Spec.NAME_MAX) {
            record(SendAttempt("组名公告", "-", false, "组名要 1–48 字节（UTF-8）"))
            return
        }
        val group = v2GroupId ?: run {
            record(SendAttempt("组名公告", "-", false, "还没配组"))
            return
        }
        val ctx = getApplication<Application>()
        val version = TerminalIdentity.renameGroup(ctx, group, trimmed)
        val payload = V2Payloads.encodeAnnouncement(version, trimmed) ?: return
        _state.value = _state.value.copy(
            v2 = _state.value.v2.copy(groupName = trimmed, groupNameVersion = version),
        )
        v2Submit(V2Spec.BROADCAST, V2Spec.PAYLOAD_GROUP_NAME, payload, "组名公告（$trimmed）")
    }

    private fun nextTransferId(): Int {
        v2TransferSeq = (v2TransferSeq + 1) and 0xFFFF
        return v2TransferSeq
    }

    private fun sendInboxSync() {
        val tid = nextTransferId()
        val record = V2Ble.encodeInboxSync(v2InboxBoot, v2InboxSeq)
        viewModelScope.launch { ble.writeV2Record(record, tid) }
    }

    private fun handleV2Record(record: ByteArray) {
        when (V2Ble.recordType(record)) {
            V2Ble.REC_INBOX_ITEM -> V2Ble.parseInboxItem(record)?.let(::handleV2InboxItem)
            V2Ble.REC_INBOX_STATUS -> V2Ble.parseInboxStatus(record)?.let { s ->
                _state.value = _state.value.copy(
                    v2 = _state.value.v2.copy(
                        inboxNote = if (s.cleared > v2InboxSeq) "部分离线历史可能已过期（已清除到第 ${s.cleared} 条）" else null,
                    ),
                )
            }
            V2Ble.REC_SUBMIT_RESULT -> V2Ble.parseSubmitResult(record)?.let(::handleV2SubmitResult)
        }
    }

    private fun handleV2InboxItem(item: V2Ble.InboxItem) {
        val parsed = V2FrameCodec.parse(item.dataFrame)
        if (parsed is V2ParseResult.Ok && parsed.frame is V2Frame.Data) {
            val f = parsed.frame
            val now = System.currentTimeMillis()
            val groupOk = v2GroupId == null || f.groupId == v2GroupId
            if (!groupOk) {
                addProblem("收到异组 V2 帧（组号不匹配），已丢弃")
            } else {
                // 协议要求：消息入库与读取进度更新在同一个事务里，之后才回 INBOX_ACK
                val cursor = InboxCursor(
                    groupId = v2GroupId ?: f.groupId,
                    deviceId = v2DeviceId ?: 0L,
                    terminalHex = TerminalIdentity.bytesToHex(v2TerminalId),
                    boot = item.tokenBoot,
                    seq = item.tokenSeq,
                )
                val saved = runCatching {
                    store.saveInboxItem(toStored(f, now), cursor)
                }.onFailure { addLog(LogLine.Level.WARN, "写本地库失败：${it.message}") }.getOrDefault(false)
                if (saved) {
                    handleV2Data(f)
                }
            }
        } else {
            addProblem("V2 收件箱记录解析失败：$parsed")
        }
        // 读取进度只前进不后退；已经连同消息写进事务，这里同步内存状态
        if (item.tokenBoot > v2InboxBoot ||
            (item.tokenBoot == v2InboxBoot && item.tokenSeq > v2InboxSeq)
        ) {
            v2InboxBoot = item.tokenBoot
            v2InboxSeq = item.tokenSeq
        }
        val tid = nextTransferId()
        val ack = V2Ble.encodeInboxAck(item.tokenBoot, item.tokenSeq)
        viewModelScope.launch { ble.writeV2Record(ack, tid) }
    }

    private fun toStored(f: V2Frame.Data, now: Long): StoredMessage = StoredMessage(
        messageId = f.messageId,
        senderId = f.senderId,
        receiverId = f.receiverId,
        destinationId = f.destinationId,
        priority = f.priority,
        ageMs = f.ageMs,
        lifetimeMs = f.lifetimeMs,
        hopCount = f.hopCount,
        hopLimit = f.hopLimit,
        payloadType = f.payloadType,
        payload = f.payload,
        boardName = currentBoard,
        receivedAt = now,
    )

    private fun handleV2Data(frame: V2Frame.Data) {
        if (v2GroupId != null && frame.groupId != v2GroupId) {
            addProblem("收到异组 V2 帧（组号不匹配），已丢弃")
            return
        }
        if (!v2Seen.add(frame.key)) return
        val now = System.currentTimeMillis()
        val terminalHex = TerminalIdentity.bytesToHex(frame.terminalId)
        when (frame.payloadType) {
            V2Spec.PAYLOAD_TEXT -> {
                val text = V2Payloads.decodeText(frame.payload) ?: run {
                    addProblem("V2 文本载荷不合法"); return
                }
                texts.add(TextMessage(frame.sourceId, frame.destinationId, frame.messageId, text, now, frame.hopCount))
                if (texts.size > 50) texts.removeAt(0)
                addLog(LogLine.Level.INFO, "节点${frame.sourceId} 文字：$text")
            }
            V2Spec.PAYLOAD_POSITION -> {
                val p = V2Payloads.decodeTimedPosition(frame.payload) ?: run {
                    addProblem("V2 位置载荷不合法（要求 16 字节）"); return
                }
                val k = if (frame.terminalId.any { it != 0.toByte() }) terminalHex else "node-${frame.sourceId}"
                val prev = positions[k]
                positions[k] = PeerPosition(
                    sourceId = frame.sourceId,
                    lat = p.lat,
                    lon = p.lon,
                    receivedAt = now,
                    ageMs = frame.ageMs,
                    lifetimeMs = frame.lifetimeMs,
                    priority = frame.priority,
                    hopCount = frame.hopCount,
                    hopLimit = frame.hopLimit,
                    viaSender = frame.senderId,
                    samples = (prev?.samples ?: 0) + 1,
                    terminalId = terminalHex,
                    sampledAtMs = p.atMs.takeIf { it > 0 },
                )
                addLog(
                    LogLine.Level.INFO,
                    "V2 位置：%.6f, %.6f（采样 %s）".format(
                        p.lat, p.lon, if (p.atMs > 0) timeFmt.format(Date(p.atMs)) else "未知",
                    ),
                )
            }
            V2Spec.PAYLOAD_RALLY -> {
                val p = V2Payloads.decodeTimedPosition(frame.payload) ?: run {
                    addProblem("V2 集合点载荷不合法（要求 16 字节）"); return
                }
                rallies["v2:$terminalHex:${frame.messageId}"] = RallyPoint(
                    sourceId = frame.sourceId,
                    lat = p.lat,
                    lon = p.lon,
                    receivedAt = now,
                    ageMs = frame.ageMs,
                    lifetimeMs = frame.lifetimeMs,
                    viaSender = frame.senderId,
                    publishedAtMs = p.atMs.takeIf { it > 0 },
                )
                addLog(
                    LogLine.Level.INFO,
                    "V2 集合点：%.6f, %.6f（发布 %s）".format(
                        p.lat, p.lon, if (p.atMs > 0) timeFmt.format(Date(p.atMs)) else "未知",
                    ),
                )
            }
            V2Spec.PAYLOAD_TERMINAL_NAME -> {
                val a = V2Payloads.decodeAnnouncement(frame.payload) ?: return
                val prev = v2TerminalNames[terminalHex]
                if (prev == null || a.version > prev.first) {
                    v2TerminalNames[terminalHex] = a.version to a.name
                    contacts[terminalHex] = Contact(terminalHex, a.name, frame.sourceId, a.version)
                    addLog(LogLine.Level.INFO, "终端名称：${a.name}（v${a.version}）")
                }
            }
            V2Spec.PAYLOAD_GROUP_NAME -> {
                val a = V2Payloads.decodeAnnouncement(frame.payload) ?: return
                if (a.version > _state.value.v2.groupNameVersion) {
                    _state.value = _state.value.copy(
                        v2 = _state.value.v2.copy(groupName = a.name, groupNameVersion = a.version),
                    )
                    addLog(LogLine.Level.INFO, "组名：${a.name}（v${a.version}）")
                }
            }
            V2Spec.PAYLOAD_PRIVATE -> {
                val p = V2Payloads.decodePrivate(frame.payload) ?: run {
                    addProblem("V2 私聊载荷不合法"); return
                }
                if (!p.destinationTerminalId.contentEquals(v2TerminalId)) {
                    addLog(LogLine.Level.WARN, "私聊不是发给本机终端的，已忽略")
                    return
                }
                if (privMessages.none { !it.fromMe && it.messageId == frame.messageId }) {
                    privMessages.add(
                        PrivateMessage(
                            messageId = frame.messageId,
                            fromTerminal = terminalHex,
                            toTerminal = TerminalIdentity.bytesToHex(p.destinationTerminalId),
                            text = p.text,
                            receivedAt = now,
                            fromMe = false,
                        ),
                    )
                    if (privMessages.size > 200) privMessages.removeAt(0)
                }
                runCatching {
                    store.savePrivateMessage(
                        StoredPrivateMessage(
                            key = "in:${frame.messageId}",
                            messageId = frame.messageId,
                            fromTerminal = terminalHex,
                            toTerminal = TerminalIdentity.bytesToHex(p.destinationTerminalId),
                            text = p.text,
                            receivedAt = now,
                            fromMe = false,
                        ),
                    )
                }.onFailure { addLog(LogLine.Level.WARN, "私聊写本地库失败：${it.message}") }
                val known = contacts[terminalHex]
                contacts[terminalHex] = if (known != null) {
                    known.copy(nodeId = frame.sourceId)
                } else {
                    val ann = v2TerminalNames[terminalHex]
                    Contact(terminalHex, ann?.second, frame.sourceId, ann?.first ?: 0)
                }
                addLog(LogLine.Level.INFO, "私聊来自 ${terminalHex.take(8)}…：${p.text}")
            }
        }
        _state.value = _state.value.copy(
            positions = positions.values.sortedBy { it.sourceId },
            texts = texts.toList(),
            rallyPoints = rallies.values.sortedBy { it.sourceId },
            privateMessages = privMessages.toList(),
            contacts = contacts.values.toList(),
            now = now,
        )
    }

    private fun handleV2SubmitResult(r: V2Ble.SubmitResult) {
        val label = v2PendingSubmits.remove(r.transferId) ?: "V2 提交"
        val ok = r.result == 0
        val text = when (r.result) {
            0 -> "本机已纳入处理"
            1 -> "未配组"
            2 -> "未绑定终端"
            3 -> "目的地或载荷无效"
            4 -> "发布权限不足（只有队长能发）"
            5 -> "队列满"
            6 -> "配置中"
            else -> "未知结果 ${r.result}"
        }
        record(
            SendAttempt(
                label = label,
                hex = "-",
                ok = ok,
                note = if (ok) "SUBMIT_RESULT：$text" + (r.key?.let { " · $it" } ?: "") else "节点拒绝：$text",
            ),
        )
        if (ok) {
            val pending = v2PendingPrivate.remove(r.transferId)
            if (pending != null) {
                val mid = r.key?.let { MessageId(it.sourceId, it.bootCounter, it.sequence) }
                    ?: MessageId(v2NodeId ?: 0, 0, 0)
                val at = System.currentTimeMillis()
                val fromHex = TerminalIdentity.bytesToHex(v2TerminalId)
                privMessages.add(
                    PrivateMessage(
                        messageId = mid,
                        fromTerminal = fromHex,
                        toTerminal = pending.first,
                        text = pending.second,
                        receivedAt = at,
                        fromMe = true,
                    ),
                )
                if (privMessages.size > 200) privMessages.removeAt(0)
                runCatching {
                    store.savePrivateMessage(
                        StoredPrivateMessage(
                            key = "out:$mid:${pending.first}:$at:${pending.second.hashCode()}",
                            messageId = mid,
                            fromTerminal = fromHex,
                            toTerminal = pending.first,
                            text = pending.second,
                            receivedAt = at,
                            fromMe = true,
                        ),
                    )
                }.onFailure { addLog(LogLine.Level.WARN, "私聊写本地库失败：${it.message}") }
                _state.value = _state.value.copy(privateMessages = privMessages.toList())
            }
        }
        _state.value = _state.value.copy(v2 = _state.value.v2.copy(lastSubmit = text))
    }

    /** 发一条 V2 私聊：需要对方当前节点号（来自类型 4 名称公告）。 */
    fun sendPrivateMessage(targetTerminalHex: String, text: String) {
        if (!_state.value.v2.active) {
            record(SendAttempt("私聊", "-", false, "当前不是 V2 模式"))
            return
        }
        val norm = targetTerminalHex.trim().lowercase()
        val targetBytes = TerminalIdentity.hexToBytes(norm)
        if (targetBytes.size != 16) {
            record(SendAttempt("私聊", "-", false, "终端号要 32 位十六进制"))
            return
        }
        val contact = contacts[norm]
        val nodeId = contact?.nodeId
        if (nodeId == null) {
            record(SendAttempt("私聊", "-", false, "还不知道对方当前节点号（等对方发类型 4 名称公告）"))
            return
        }
        val payload = V2Payloads.encodePrivate(targetBytes, text) ?: run {
            record(SendAttempt("私聊", "-", false, "文本为空或超过 ${V2Spec.PRIVATE_TEXT_MAX} 字节"))
            return
        }
        val tid = nextTransferId()
        val label = "V2 私聊 → ${contact.name ?: norm.take(8)}"
        v2PendingSubmits[tid] = label
        v2PendingPrivate[tid] = norm to text
        val rec = V2Ble.encodeSubmit(nodeId, V2Spec.PAYLOAD_PRIVATE, payload)
        _state.value = _state.value.copy(v2 = _state.value.v2.copy(lastSubmit = "私聊已发出，等 SUBMIT_RESULT"))
        viewModelScope.launch {
            val ok = ble.writeV2Record(rec, tid)
            if (!ok) {
                v2PendingSubmits.remove(tid)
                v2PendingPrivate.remove(tid)
                record(SendAttempt("私聊", "-", false, "分片写入失败"))
            } else {
                record(SendAttempt("私聊", "-", true, "已写入 BLE，等 SUBMIT_RESULT"))
            }
        }
    }

    private fun v2Submit(destination: Int, payloadType: Int, payload: ByteArray, label: String) {
        if (!_state.value.v2.active) {
            record(SendAttempt(label, "-", false, "当前不是 V2 模式"))
            return
        }
        if (!V2Spec.validDestination(destination)) {
            record(SendAttempt(label, "-", false, "目的地址不合法：$destination（1–254 或 65535）"))
            return
        }
        val tid = nextTransferId()
        val rec = V2Ble.encodeSubmit(destination, payloadType, payload)
        v2PendingSubmits[tid] = label
        _state.value = _state.value.copy(v2 = _state.value.v2.copy(lastSubmit = "已发出，等待 SUBMIT_RESULT"))
        viewModelScope.launch {
            val ok = ble.writeV2Record(rec, tid)
            if (!ok) {
                v2PendingSubmits.remove(tid)
                record(SendAttempt(label, "-", false, "分片写入失败（可能断开或 MTU 不够）"))
            } else {
                record(SendAttempt(label, "-", true, "已写入 BLE，等 SUBMIT_RESULT（GATT 成功不等于已提交）"))
            }
        }
    }



    // ---------------- 对外动作 ----------------

    fun startScan() = ble.startScan()

    /** 调试用：把附近所有 BLE 设备都列出来（默认只列自己的节点）。 */
    fun setShowAllDevices(value: Boolean) {
        ble.showAllDevices = value
        _state.value = _state.value.copy(showAllDevices = value)
    }

    fun stopScan() = ble.stopScan()

    fun connect(address: String) = ble.connect(address)

    fun disconnect() {
        ble.disconnect()
        ble.leaveV2Mode()
        assembler.reset()
        v2PendingSubmits.clear()
        _state.value = _state.value.copy(v2 = V2Ui())
    }

    fun clearProblems() {
        problems.clear()
        _state.value = _state.value.copy(problems = emptyList())
    }

    /**
     * 联调用：走「提交帧」路径（A5 5A 开头），节点会用 parseSubmitFrame 解析。
     * 与队友正在做的正式发送侧是同一条路，这里只是拿固定文本验证固件。
     */
    fun sendSubmitFrame(destination: Int, text: String) {
        if (_state.value.v2.active) {
            val payload = V2Payloads.encodeText(text)
            if (payload == null) {
                record(SendAttempt("V2 文本", "-", false, "文本为空或超过 ${V2Spec.PAYLOAD_MAX} 字节"))
                return
            }
            v2Submit(destination, V2Spec.PAYLOAD_TEXT, payload, "V2 文本（$destination）")
            return
        }
        val bytes = try {
            Submission.bytes(Submission.text(destination, text))
        } catch (e: IllegalArgumentException) {
            record(SendAttempt("提交帧", "-", false, e.message ?: "参数不合法"))
            return
        }
        val ok = ble.writeBytes(bytes)
        record(
            SendAttempt(
                label = "提交帧（A5 5A）",
                hex = Submission.hex(bytes),
                ok = ok,
                note = if (ok) "已写入 RX 特征，等节点 ACK" else "写入失败：看界面上的告警",
            ),
        )
    }

    /**
     * 联调用：走「纯文本」路径（不带帧头），节点把它当 UTF-8，目的节点取目的特征的当前值。
     */
    fun sendPlaintext(destination: Int, text: String) {
        if (_state.value.v2.active) {
            record(SendAttempt("纯文本", "-", false, "V2 固件不接受 RX 上的裸文本，请用文本提交（类型 1）"))
            return
        }
        val payload = text.toByteArray(Charsets.UTF_8)
        if (payload.isEmpty()) {
            record(SendAttempt("纯文本", "-", false, "文本为空"))
            return
        }
        if (payload.size > MwSpec.PAYLOAD_MAX) {
            record(SendAttempt("纯文本", Submission.hex(payload), false,
                "${payload.size} 字节超过载荷上限 ${MwSpec.PAYLOAD_MAX}"))
            return
        }
        val destOk = ble.writeDestination(destination)
        if (!destOk) {
            record(SendAttempt("纯文本", Submission.hex(payload), false, "写目的节点特征失败，没发出去"))
            return
        }
        val ok = ble.writeBytes(payload)
        record(
            SendAttempt(
                label = "纯文本（目的 $destination）",
                hex = Submission.hex(payload),
                ok = ok,
                note = if (ok) "已写入 RX 特征，等节点 ACK" else "写入失败：看界面上的告警",
            ),
        )
    }

    private fun record(attempt: SendAttempt) {
        _state.value = _state.value.copy(lastSend = attempt)
        addLog(
            if (attempt.ok) LogLine.Level.INFO else LogLine.Level.WARN,
            "发送[${attempt.label}] ${if (attempt.ok) "已提交" else "失败"}：${attempt.note}",
        )
    }

    // ---------------- 组网配置 ----------------

    /** 读回当前连着的板子上的配置。 */
    fun refreshBoardConfig() {
        val link = _state.value.ble as? BleClient.State.Connected ?: return
        if (_state.value.config.busy) return
        viewModelScope.launch {
            val board = currentBoard ?: "未连接"
            if (currentBoard == null) {
                _state.value = _state.value.copy(
                    config = _state.value.config.copy(boardText = "未连接", message = "先连上一块板子"),
                )
                return@launch
            }
            if (!ble.hasConfigCharacteristic()) {
                _state.value = _state.value.copy(
                    config = _state.value.config.copy(
                        boardText = "$board：固件未提供配置特征",
                        message = "固件还没有 ${"A127…0002"} 配置特征（READ|WRITE，12 字节），需要固件先加",
                        saved = false,
                    ),
                )
                return@launch
            }
            _state.value = _state.value.copy(config = _state.value.config.copy(busy = true, message = null))
            val raw = runCatching { ble.readConfig() }.getOrNull()
            if (_state.value.ble !== link) return@launch
            _state.value = _state.value.copy(config = describeConfig(board, raw))
        }
    }

    /** 写入组号 + 角色，然后读回逐字节比对。 */
    fun writeBoardConfig(intent: GroupConfig) {
        val link = _state.value.ble as? BleClient.State.Connected ?: return
        val previous = _state.value.config
        if (!previous.readable || previous.busy || !NodeSetup.valid(intent)) return
        val pending = intent.groupId
        _state.value = _state.value.copy(config = previous.copy(busy = true, saved = false, message = null))
        viewModelScope.launch {
            val result = ble.writeAndReadBackConfig(intent.encode())
            if (_state.value.ble !== link) return@launch
            val board = currentBoard ?: "板子"
            val cfg = when (result) {
                is ConfigWriteResult.Ok -> {
                    val read = GroupConfig.decode(result.readBack)
                    // V2 要求：读回长度恰好 12 且全部字节与写入相同（含版本和保留字节）才算保存
                    val exact = result.readBack.size == GroupConfig.SIZE &&
                        result.readBack.contentEquals(intent.encode())
                    if (exact && read != null) {
                        ConfigUi(
                            boardConfig = read, readable = true, groupId = pending,
                            boardText = "$board：组号 ${read.groupHex()} · ${GroupConfig.slotName(read.slot)} · ${GroupConfig.roleName(read.role)}",
                            message = if (_state.value.v2.active) "配置已保存。长按 BOOT 退出配置模式后点「重新同步」" else "配置已保存，读回一致",
                            busy = false,
                            saved = true,
                        )
                    } else {
                        ConfigUi(
                            groupId = pending,
                            boardText = "$board：读回 ${read?.groupHex() ?: "无法解析"}",
                            message = "读回与写入不一致，未保存",
                            busy = false,
                            saved = false,
                        )
                    }
                }
                ConfigWriteResult.Unsupported -> ConfigUi(
                    groupId = pending,
                    boardText = "$board：固件未提供配置特征",
                    message = "固件还没有配置特征，写不进去（需要 A 在 UART 服务里加 A127…0002）",
                    busy = false,
                )
                ConfigWriteResult.NotConnected -> ConfigUi(
                    groupId = pending, boardText = "未连接", message = "连接已断开", busy = false,
                )
                ConfigWriteResult.WriteRejected -> previous.copy(
                    saved = false, message = "写入被拒：确认板子在配置模式（长按 BOOT 约 3 秒）；不是本机管理或别人的旧组时，需在板上短按 BOOT 授权后再试", busy = false,
                )
                ConfigWriteResult.ReadFailed -> ConfigUi(
                    groupId = pending, boardText = "$board：读回失败", message = "写入成功但读回失败，未确认保存", busy = false,
                )
            }
            _state.value = _state.value.copy(config = cfg)
        }
    }

    private fun describeConfig(board: String, raw: ByteArray?): ConfigUi {
        if (raw == null || raw.size != GroupConfig.SIZE) {
            return ConfigUi(boardText = "$board · 读取失败", message = "请检查配对后重新读取节点")
        }
        if (GroupConfig.isBlank(raw)) {
            return ConfigUi(
                readable = true,
                boardText = "$board：未配置（全零）",
                message = null,
                saved = false,
            )
        }
        val cfg = GroupConfig.decode(raw)?.takeIf(NodeSetup::valid)
            ?: return ConfigUi(boardText = "$board：配置无法解析", message = "请核对组号、身份、槽位和配置版本", saved = false)
        return ConfigUi(
            boardConfig = cfg, readable = true, groupId = cfg.groupId,
            boardText = "$board：组号 ${cfg.groupHex()} · ${GroupConfig.slotName(cfg.slot)} · ${GroupConfig.roleName(cfg.role)}",
            message = null,
            saved = false,
        )
    }

    // ---------------- 位置发送 ----------------'

    /** 直接发一个位置提交帧。V1 是 8 字节 payload_type=2；V2 是 16 字节带采样时间。 */
    fun sendPosition(destination: Int, lat: Double, lon: Double, sampledAtMs: Long = 0) {
        if (_state.value.v2.active) {
            val payload = try {
                V2Payloads.encodeTimedPosition(lat, lon, sampledAtMs)
            } catch (e: IllegalArgumentException) {
                record(SendAttempt("V2 位置", "-", false, e.message ?: "坐标不合法"))
                return
            }
            v2Submit(destination, V2Spec.PAYLOAD_POSITION, payload, "V2 位置（$destination）")
            _state.value = _state.value.copy(lastLocation = "%.6f, %.6f".format(lat, lon))
            return
        }
        val bytes = try {
            Submission.bytes(Submission.position(destination, lat, lon))
        } catch (e: IllegalArgumentException) {
            record(SendAttempt("位置", "-", false, e.message ?: "坐标不合法"))
            return
        }
        val ok = ble.writeBytes(bytes)
        record(
            SendAttempt(
                label = "位置（$destination）",
                hex = Submission.hex(bytes),
                ok = ok,
                note = if (ok) "已写入 RX 特征，等节点 ACK" else "写入失败：看界面上的告警",
            ),
        )
        _state.value = _state.value.copy(lastLocation = "%.6f, %.6f".format(lat, lon))
    }

    /** 发一个集合点（payload_type=3）：V1 8 字节；V2 16 字节带发布时间。 */
    fun sendRally(destination: Int, lat: Double, lon: Double) {
        if (_state.value.v2.active) {
            val session = _state.value.v2
            val board = _state.value.config.boardConfig
            if (!NodeSetup.canPublish(session.role ?: 0, board, board, session)) {
                record(SendAttempt("V2 集合点", "-", false, "只有队长（节点 1）能发布集合点"))
                return
            }
            val payload = try {
                V2Payloads.encodeTimedPosition(lat, lon, System.currentTimeMillis())
            } catch (e: IllegalArgumentException) {
                record(SendAttempt("V2 集合点", "-", false, e.message ?: "坐标不合法"))
                return
            }
            // 协议要求类型 3 发往默认群聊（0xFFFF）
            v2Submit(V2Spec.BROADCAST, V2Spec.PAYLOAD_RALLY, payload, "V2 集合点")
            return
        }
        val bytes = try {
            Submission.bytes(Submission.rally(destination, lat, lon))
        } catch (e: IllegalArgumentException) {
            record(SendAttempt("集合点", "-", false, e.message ?: "坐标不合法"))
            return
        }
        val ok = ble.writeBytes(bytes)
        record(
            SendAttempt(
                label = "集合点（$destination）",
                hex = Submission.hex(bytes),
                ok = ok,
                note = if (ok) "已写入 RX 特征，等节点 ACK" else "写入失败：看界面上的告警",
            ),
        )
    }

    /** 取一次本机位置并发送。没有新鲜定位就报错，让用户走手动坐标。 */
    @SuppressLint("MissingPermission")
    fun sendCurrentPosition(destination: Int) {
        viewModelScope.launch { sendCurrentPositionNow(destination) }
    }

    /** 先主动要一次新鲜定位；拿不到再退回 5 分钟内的 last known。 */
    private suspend fun sendCurrentPositionNow(destination: Int) {
        val loc = fetchCurrentLocation()
        if (loc == null) {
            record(SendAttempt("位置", "-", false, "没有定位：定位服务未开 / 未授权 / 室内无信号。请用「发送此坐标」手动给"))
            return
        }
        // V2 用采样时刻（Location.time），V1 忽略这个参数
        sendPosition(destination, loc.latitude, loc.longitude, loc.time)
    }

    /** 每隔 [intervalMs] 毫秒取一次当前位置并发送，直到 stopSharing()。 */
    fun startSharing(destination: Int, intervalMs: Long = 5_000L) {
        if (_state.value.sharing) return
        _state.value = _state.value.copy(sharing = true)
        sharingJob = viewModelScope.launch {
            while (isActive) {
                sendCurrentPositionNow(destination)
                delay(intervalMs)
            }
        }
    }

    fun stopSharing() {
        sharingJob?.cancel()
        sharingJob = null
        _state.value = _state.value.copy(sharing = false)
    }

    private fun locationPermissionGranted(): Boolean {
        val app = getApplication<Application>()
        val fine = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private val providerCandidates: List<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }

    /**
     * 主动拿一次当前位置：优先 FUSED，其次 GPS / NETWORK，逐个带超时；
     * 全都失败再退回 [lastKnownLocation]（5 分钟内）。
     */
    @SuppressLint("MissingPermission")
    private suspend fun fetchCurrentLocation(totalTimeoutMs: Long = 8_000L): Location? {
        val app = getApplication<Application>()
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        if (!locationPermissionGranted()) return null
        val enabled = providerCandidates.filter { p ->
            runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)
        }
        if (enabled.isEmpty()) return lastKnownLocation()
        val deadline = System.currentTimeMillis() + totalTimeoutMs
        for (provider in enabled) {
            val remain = deadline - System.currentTimeMillis()
            if (remain <= 50) break
            val loc = requestCurrentLocation(lm, provider, remain)
            if (loc != null) return loc
        }
        return lastKnownLocation()
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestCurrentLocation(
        lm: LocationManager,
        provider: String,
        timeoutMs: Long,
    ): Location? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Location?> { cont ->
            val cancel = CancellationSignal()
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (cont.isActive) cont.resume(location)
                }

                @Deprecated("Android 10 及以下")
                override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}

                @Deprecated("Android 10 及以下")
                override fun onProviderEnabled(provider: String) {}

                @Deprecated("Android 10 及以下")
                override fun onProviderDisabled(provider: String) {}
            }
            cont.invokeOnCancellation {
                cancel.cancel()
                runCatching { lm.removeUpdates(listener) }
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    lm.getCurrentLocation(provider, cancel, ContextCompat.getMainExecutor(getApplication())) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                }
            } catch (e: SecurityException) {
                if (cont.isActive) cont.resume(null)
            } catch (e: IllegalArgumentException) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun lastKnownLocation(): Location? {
        val lm = getApplication<Application>().getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null
        val candidates = providerCandidates
            .mapNotNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }
        val best = candidates.maxByOrNull { it.time } ?: return null
        // 超过 5 分钟算过期，别把陈旧坐标当成当前位置
        return best.takeIf { System.currentTimeMillis() - it.time < 300_000L }
    }

    /** 造一条协议合法的 DATA 帧（位置）喂给解析器，用来在没有板子时验界面。 */
    fun injectDemo() {
        val n = _state.value.framesOk % 5
        val frame = MwFrame.Data(
            senderId = 1,
            receiverId = 2,
            sourceId = 1 + n % 3,
            destinationId = 2,
            messageId = MessageId(1 + n % 3, 7, 100L + n),
            priority = 2,
            ageMs = 1_500,
            lifetimeMs = 300_000,
            hopCount = 1,
            hopLimit = 6,
            payloadType = MwSpec.PAYLOAD_POSITION,
            payload = com.mobiweave.phone.protocol.PositionPayload.encode(
                GeoPosition(30.2741 + 0.0004 * n, 120.1551 + 0.0006 * n),
            ),
        )
        val bytes = MwFrameCodec.encode(frame)
        val batch = assembler.feed(bytes)
        batch.frames.forEach(::handleFrame)
        addLog(LogLine.Level.INFO, "注入一帧测试位置（${bytes.size} 字节）")
    }

    // ---------------- 内部 ----------------

    private fun handleFrame(frame: MwFrame) {
        val now = System.currentTimeMillis()
        when (frame) {
            is MwFrame.Data -> handleData(frame, now)
            is MwFrame.Ack -> {
                acks.add(AckRecord(frame.senderId, frame.messageId, frame.status, now))
                runCatching {
                    store.saveAck(
                        StoredAck(
                            peerId = frame.senderId,
                            messageId = frame.messageId,
                            status = frame.status.code,
                            statusText = frame.status.text,
                            receivedAt = now,
                            boardName = currentBoard,
                        ),
                    )
                }
                if (acks.size > 30) acks.removeAt(0)
                addLog(
                    LogLine.Level.INFO,
                    "ACK ${frame.status.text} ← 节点${frame.senderId}（消息 ${frame.messageId}）" +
                        "—— 只代表本跳收到",
                )
            }
        }
        _state.value = _state.value.copy(
            positions = positions.values.sortedBy { it.sourceId },
            texts = texts.toList(),
            rallyPoints = rallies.values.sortedBy { it.sourceId },
            acks = acks.toList(),
            log = log.toList(),
            problems = problems.toList(),
            framesOk = _state.value.framesOk + 1,
            now = now,
        )
    }

    private fun handleData(frame: MwFrame.Data, now: Long) {
        when (frame.payloadType) {
            MwSpec.PAYLOAD_POSITION -> {
                val pos = frame.payloadAsPosition()
                if (pos == null) {
                    addProblem("位置载荷不合法（长度 ${frame.payload.size} 字节，要求 8）：已拒收")
                    return
                }
                val posKey = "node-${frame.sourceId}"
                val prev = positions[posKey]
                positions[posKey] = PeerPosition(
                    sourceId = frame.sourceId,
                    lat = pos.lat,
                    lon = pos.lon,
                    receivedAt = now,
                    ageMs = frame.ageMs,
                    lifetimeMs = frame.lifetimeMs,
                    priority = frame.priority,
                    hopCount = frame.hopCount,
                    hopLimit = frame.hopLimit,
                    viaSender = frame.senderId,
                    samples = (prev?.samples ?: 0) + 1,
                )
                persist(frame, now)
                addLog(
                    LogLine.Level.INFO,
                    "节点${frame.sourceId} 位置 %.6f, %.6f（age %d ms，%d 跳）".format(
                        pos.lat, pos.lon, frame.ageMs, frame.hopCount,
                    ),
                )
            }
            MwSpec.PAYLOAD_RALLY -> {
                val p = PositionPayload.decode(frame.payload)
                if (p == null) {
                    addProblem("集合点载荷不合法（长度 ${frame.payload.size} 字节，要求 8）：已拒收")
                    return
                }
                rallies["${frame.sourceId}-${frame.messageId}"] = RallyPoint(
                    sourceId = frame.sourceId,
                    lat = p.lat,
                    lon = p.lon,
                    receivedAt = now,
                    ageMs = frame.ageMs,
                    lifetimeMs = frame.lifetimeMs,
                    viaSender = frame.senderId,
                )
                persist(frame, now)
                addLog(
                    LogLine.Level.INFO,
                    "节点${frame.sourceId} 集合点 %.6f, %.6f".format(p.lat, p.lon),
                )
            }
            MwSpec.PAYLOAD_TEXT -> {
                val text = frame.payloadAsText() ?: return
                if (!isValidUtf8(frame.payload)) {
                    addProblem("文字载荷不是合法 UTF-8：已拒收")
                    return
                }
                texts.add(TextMessage(frame.sourceId, frame.destinationId, frame.messageId, text, now, frame.hopCount))
                if (texts.size > 50) texts.removeAt(0)
                persist(frame, now)
                addLog(LogLine.Level.INFO, "节点${frame.sourceId} 文字：$text")
            }
            else -> {
                addProblem("载荷类型 ${frame.payloadType} 未定义（自己拟的 1/2 之外的都拒绝）")
            }
        }
    }

    /** 收到一条合法消息就写进本地库；写失败只记日志，不影响界面显示。 */
    private fun persist(frame: MwFrame.Data, now: Long) {
        runCatching {
            store.saveMessage(
                StoredMessage(
                    messageId = frame.messageId,
                    senderId = frame.senderId,
                    receiverId = frame.receiverId,
                    destinationId = frame.destinationId,
                    priority = frame.priority,
                    ageMs = frame.ageMs,
                    lifetimeMs = frame.lifetimeMs,
                    hopCount = frame.hopCount,
                    hopLimit = frame.hopLimit,
                    payloadType = frame.payloadType,
                    payload = frame.payload,
                    boardName = currentBoard,
                    receivedAt = now,
                ),
            )
        }.onFailure { addLog(LogLine.Level.WARN, "写本地库失败：${it.message}") }
    }

    /** 把库里最近的消息导成 CSV，返回文件；失败返回 null。 */
    fun exportCsv(): File? = runCatching {
        val rows = store.recentMessages(MAX_EXPORT)
        // 优先写到外部私有目录：插 USB 就能拷出来，不用配 FileProvider
        val dir = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir
        val file = File(dir, "mobiweave-${System.currentTimeMillis()}.csv")
        file.writeText(CsvExporter.export(rows), Charsets.UTF_8)
        addLog(LogLine.Level.INFO, "已导出 ${rows.size} 条到 ${file.name}")
        file
    }.onFailure { addLog(LogLine.Level.WARN, "导出失败：${it.message}") }.getOrNull()

    /** 导出日志 V1 的 JSONL（channel="ble"）。文件同样落在外部私有目录。 */
    fun exportJsonl(appVersion: String?): File? = runCatching {
        val msgs = store.recentMessages(MAX_EXPORT)
        val acks = store.recentAcks(MAX_EXPORT)
        val runId = "app-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(Date())
        val text = V1LogExporter.export(msgs, acks, runId, appVersion)
        if (text.isEmpty()) {
            addLog(LogLine.Level.WARN, "本地库没有可导出的记录")
            return@runCatching null
        }
        val dir = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir
        val file = File(dir, "mobiweave-$runId.jsonl")
        file.writeText(text, Charsets.UTF_8)
        addLog(LogLine.Level.INFO, "已导出 ${text.lines().size - 1} 条日志到 ${file.name}")
        file
    }.onFailure { addLog(LogLine.Level.WARN, "导出 JSONL 失败：${it.message}") }.getOrNull()

    private fun isValidUtf8(bytes: ByteArray): Boolean = try {
        String(bytes, Charsets.UTF_8).toByteArray(Charsets.UTF_8).contentEquals(bytes)
    } catch (_: Exception) {
        false
    }

    companion object {
        /** 保留天数：超过就删，避免库无限涨。 */
        private const val KEEP_DAYS = 7
        /** 最多保留多少条。 */
        private const val MAX_ROWS = 5_000
        /** 单次导出上限。 */
        private const val MAX_EXPORT = 5_000
    }

    private fun addLog(level: LogLine.Level, text: String) {
        log.addLast(LogLine(level, text))
        while (log.size > 200) log.removeFirst()
        _state.value = _state.value.copy(log = log.toList())
    }

    private fun addProblem(text: String) {
        problems.addLast("[${timeFmt.format(Date())}] $text")
        while (problems.size > 100) problems.removeFirst()
        _state.value = _state.value.copy(problems = problems.toList())
    }
}
