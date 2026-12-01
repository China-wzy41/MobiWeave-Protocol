package com.mobiweave.phone.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobiweave.phone.ble.BleClient
import com.mobiweave.phone.protocol.AckFrame
import com.mobiweave.phone.protocol.DecodeResult
import com.mobiweave.phone.protocol.ErrFrame
import com.mobiweave.phone.protocol.Frame
import com.mobiweave.phone.protocol.FrameCodec
import com.mobiweave.phone.protocol.HelloFrame
import com.mobiweave.phone.protocol.LineAssembler
import com.mobiweave.phone.protocol.MarkFrame
import com.mobiweave.phone.protocol.PosFrame
import com.mobiweave.phone.protocol.TxtFrame
import com.mobiweave.phone.protocol.UnknownFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一个节点的位置，以及它「新不新」。按 #20：过期位置不能显示成当前有效。 */
data class PeerPosition(
    val src: Int,
    val lat: Double,
    val lon: Double,
    val acc: Double?,
    val fix: String?,
    val ts: Long,
    val receivedAt: Long,
    val samples: Int,
) {
    fun ageMs(now: Long): Long = now - receivedAt

    fun freshness(now: Long): Freshness = when {
        ageMs(now) <= FRESH_MS -> Freshness.FRESH
        ageMs(now) <= STALE_MS -> Freshness.STALE
        else -> Freshness.EXPIRED
    }

    companion object {
        const val FRESH_MS = 30_000L    // 与 v1 的 T_down 默认值一致
        const val STALE_MS = 120_000L
    }
}

enum class Freshness { FRESH, STALE, EXPIRED }

data class LogLine(val at: Long, val level: Level, val text: String) {
    enum class Level { INFO, WARN, ERROR }
}

data class UiState(
    val ble: BleClient.State = BleClient.State.Idle,
    val peersFound: List<BleClient.Peer> = emptyList(),
    val positions: List<PeerPosition> = emptyList(),
    val marks: List<MarkFrame> = emptyList(),
    val texts: List<TxtFrame> = emptyList(),
    val log: List<LogLine> = emptyList(),
    val problems: List<String> = emptyList(),
    val now: Long = System.currentTimeMillis(),
    val receivedFrames: Int = 0,
    val badLines: Int = 0,
)

/**
 * 接收界面的大脑：BLE 字节 → 行 → 帧 → 状态。
 *
 * 这里刻意**不做**「已送达」：BLE 这一跳只证明节点收到了（见 docs/ble-frame-v0.md §四）。
 */
class ReceiveViewModel(app: Application) : AndroidViewModel(app) {

    private val ble = BleClient(app)
    private val assembler = LineAssembler()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val positions = LinkedHashMap<Int, PeerPosition>()
    private val marks = ArrayList<MarkFrame>()
    private val texts = ArrayList<TxtFrame>()
    private val log = ArrayDeque<LogLine>()
    private val problems = ArrayDeque<String>()

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.CHINA)

    init {
        viewModelScope.launch {
            ble.state.collect { s ->
                _state.value = _state.value.copy(ble = s)
                when (s) {
                    is BleClient.State.Connecting -> addLog(LogLine.Level.INFO, "正在连接 ${s.address}")
                    is BleClient.State.Connected -> addLog(LogLine.Level.INFO, "已连接，MTU=${s.mtu}")
                    is BleClient.State.Failed -> addLog(LogLine.Level.ERROR, s.reason)
                    else -> Unit
                }
            }
        }
        viewModelScope.launch {
            ble.peers.collect { list -> _state.value = _state.value.copy(peersFound = list) }
        }
        viewModelScope.launch {
            ble.warnings.collect { list ->
                list.lastOrNull()?.let { addLog(LogLine.Level.WARN, it) }
            }
        }
        viewModelScope.launch {
            ble.incoming.collect { chunk ->
                for (line in assembler.feed(chunk)) {
                    handleLine(line)
                }
                if (assembler.droppedCount() > 0) {
                    addProblem("有 ${assembler.droppedCount()} 段数据超过缓冲还没换行，已丢弃")
                }
            }
        }
        // 每秒刷新一次「多久没更新」，界面上才能看出过期
        viewModelScope.launch {
            while (true) {
                delay(1_000)
                _state.value = _state.value.copy(now = System.currentTimeMillis())
            }
        }
    }

    // ---------------- 对外动作 ----------------

    fun startScan() = ble.startScan()

    fun stopScan() = ble.stopScan()

    fun connect(address: String) = ble.connect(address)

    fun disconnect() {
        ble.disconnect()
        assembler.reset()
    }

    fun clearProblems() {
        problems.clear()
        _state.value = _state.value.copy(problems = emptyList())
    }

    /** 发一条测试坐标给自己，用来在没有板子的时候验证界面。 */
    fun injectDemo() {
        val baseLat = 30.2741
        val baseLon = 120.1551
        val n = (_state.value.receivedFrames % 5)
        val frame = PosFrame(
            src = 1 + n % 3,
            seq = _state.value.receivedFrames + 1,
            ts = System.currentTimeMillis(),
            lat = baseLat + 0.0004 * n,
            lon = baseLon + 0.0006 * n,
            acc = 8.0 + n,
            fix = "manual",
        )
        handleFrame(frame)
        addLog(LogLine.Level.INFO, "注入测试坐标 #${frame.src}")
    }

    // ---------------- 内部 ----------------

    private fun handleLine(line: String) {
        when (val result = FrameCodec.decode(line)) {
            is DecodeResult.Ok -> handleFrame(result.frame)
            is DecodeResult.Fail -> {
                _state.value = _state.value.copy(badLines = _state.value.badLines + 1)
                addProblem("坏行（${result.reason}）：${result.raw.take(80)}")
                addLog(LogLine.Level.WARN, "无法解析：${result.reason}")
            }
        }
    }

    private fun handleFrame(frame: Frame) {
        val now = System.currentTimeMillis()
        when (frame) {
            is PosFrame -> {
                val prev = positions[frame.src]
                positions[frame.src] = PeerPosition(
                    src = frame.src,
                    lat = frame.lat,
                    lon = frame.lon,
                    acc = frame.acc,
                    fix = frame.fix,
                    ts = frame.ts,
                    receivedAt = now,
                    samples = (prev?.samples ?: 0) + 1,
                )
                addLog(
                    LogLine.Level.INFO,
                    "节点 ${frame.src} 坐标 ${"%.6f".format(frame.lat)}, ${"%.6f".format(frame.lon)}" +
                        (frame.acc?.let { " ±${it}m" } ?: " 精度未知")
                )
            }
            is TxtFrame -> {
                texts.add(frame)
                if (texts.size > 50) texts.removeAt(0)
                addLog(LogLine.Level.INFO, "节点 ${frame.src} 文字：${frame.text}")
            }
            is MarkFrame -> {
                marks.add(frame)
                if (marks.size > 20) marks.removeAt(0)
                addLog(LogLine.Level.INFO, "新增集合点「${frame.label ?: "未命名"}」")
            }
            is AckFrame -> addLog(LogLine.Level.INFO, "本跳确认 seq=${frame.forSeq}（只到节点，不是送达）")
            is HelloFrame -> addLog(LogLine.Level.INFO, "节点 ${frame.src} 上线 ${frame.name ?: ""}")
            is ErrFrame -> addLog(LogLine.Level.WARN, "节点报错 ${frame.code}")
            is UnknownFrame -> {
                addProblem("未知类型 ${frame.t}：${frame.raw.take(80)}")
                addLog(LogLine.Level.WARN, "不认识的类型 ${frame.t}，已忽略")
            }
        }
        _state.value = _state.value.copy(
            positions = positions.values.sortedBy { it.src },
            marks = marks.toList(),
            texts = texts.toList(),
            log = log.toList(),
            problems = problems.toList(),
            receivedFrames = _state.value.receivedFrames + 1,
            now = now,
        )
    }

    private fun addLog(level: LogLine.Level, text: String) {
        log.addLast(LogLine(System.currentTimeMillis(), level, text))
        while (log.size > 200) log.removeFirst()
        _state.value = _state.value.copy(log = log.toList())
    }

    private fun addProblem(text: String) {
        problems.addLast("[${timeFmt.format(Date())}] $text")
        while (problems.size > 100) problems.removeFirst()
        _state.value = _state.value.copy(problems = problems.toList())
    }
}
