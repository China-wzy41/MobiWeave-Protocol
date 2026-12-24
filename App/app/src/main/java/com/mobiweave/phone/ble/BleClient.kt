package com.mobiweave.phone.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * BLE 客户端：扫描 → 连接 → 订阅 Notify → 收发。
 *
 * UUID 用的是 2026-11-25 A 验证过的那套 UART 服务（见 docs/ble-frame-v0.md）。
 * 这里**只管字节进出**，不解析协议——解析在 protocol/FrameCodec，界面在 ui/。
 */
@SuppressLint("MissingPermission")
class BleClient(private val context: Context) {

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E") // 手机 → 节点
        val TX_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E") // 节点 → 手机
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
        /** 目的节点特征：两字节小端。只对「纯文本写入」路径生效。 */
        val DEST_UUID: UUID = UUID.fromString("A1270001-6FAB-41A9-BCF1-E8A137970001")

        /**
         * 组网配置特征（组号 + 角色）。READ|WRITE，12 字节，见 [com.mobiweave.phone.protocol.GroupConfig]。
         * 固件目前还没有这个特征；没有时 App 会明确提示，而不是假装写成功。
         */
        val CONFIG_UUID: UUID = UUID.fromString("A1270001-6FAB-41A9-BCF1-E8A137970002")

        /** V2：出厂设备号，Read，8 字节小端。 */
        val DEVICE_ID_UUID: UUID = UUID.fromString("A1270001-6FAB-41A9-BCF1-E8A137970003")

        /** V2：清除组配置，Write，8 字节小端旧组号。 */
        val CLEAR_GROUP_UUID: UUID = UUID.fromString("A1270001-6FAB-41A9-BCF1-E8A137970004")

        /** V2：绑定本连接的手机终端，Write，16 字节 UUID。 */
        val BIND_TERMINAL_UUID: UUID = UUID.fromString("A1270001-6FAB-41A9-BCF1-E8A137970005")

        /** V2：业务封装能力版本，Read，1 字节（当前为 0x02）。 */
        val V2_CAP_UUID: UUID = UUID.fromString("A1270001-6FAB-41A9-BCF1-E8A137970006")

        const val REQUESTED_MTU = 247

        /** 板子的广播名各家不同：A 那边看到的是 "UART Service"，自己烧的可能是 node-1 / ESP32-S3。 */
        private val NAME_HINTS = listOf("uart", "mobi", "node", "esp", "lora")  // 已弃用，改用 DeviceFilter
    }

    data class Peer(val name: String?, val address: String, val rssi: Int)

    sealed interface State {
        data object Idle : State
        data object Scanning : State
        data class Connecting(val address: String) : State
        data class Connected(val address: String, val mtu: Int, val name: String? = null) : State
        data class Failed(val reason: String) : State
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = manager?.adapter

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val knownNames = mutableMapOf<String, String>()

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers

    /** 收到的原始文本块（还没按 \n 切）。用 SharedFlow，避免连续两条被覆盖。 */
    private val _incoming = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val incoming: SharedFlow<ByteArray> = _incoming

    private val _writeErrors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** 写入在 GATT 层失败（例如节点拒绝了这条 ATT 写）。 */
    val writeErrors: SharedFlow<String> = _writeErrors
    private val _warnings = MutableStateFlow<List<String>>(emptyList())
    val warnings: StateFlow<List<String>> = _warnings

    /** V2 业务记录（去掉 6 字节分片头、收齐后的整条记录）。 */
    private val _v2Records = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val v2Records: SharedFlow<ByteArray> = _v2Records

    /** 当前是否按 V2 业务封装收发。由 ViewModel 在读到能力版本 0x02 后打开。 */
    var v2Mode: Boolean = false
        private set

    private val v2Assembler = V2Ble.Reassembler()

    private var deviceIdChar: BluetoothGattCharacteristic? = null

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            if (device == null || device.address != gatt?.device?.address) return
            @Suppress("DEPRECATION")
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
            if (state == BluetoothDevice.BOND_BONDED) warn("系统配对完成")
        }
    }

    init {
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(bondReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(bondReceiver, filter)
        }
    }
    private var clearGroupChar: BluetoothGattCharacteristic? = null
    private var bindTerminalChar: BluetoothGattCharacteristic? = null
    private var capChar: BluetoothGattCharacteristic? = null

    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var destChar: BluetoothGattCharacteristic? = null
    private var configChar: BluetoothGattCharacteristic? = null
    private var pendingRead: kotlinx.coroutines.CancellableContinuation<ByteArray?>? = null
    /** 订阅通知（CCCD 写）完成后才发 State.Connected，避免能力特征读被 GATT 忙拒绝。 */
    private var pendingConnected: State.Connected? = null
    private val writeAcks = kotlinx.coroutines.flow.MutableSharedFlow<Boolean>(extraBufferCapacity = 8)
    private var scanning = false
    private var mtu = 23

    // GATT 一次只允许一个写操作在飞，所以自己排队；不然连写两次时第二次会直接返回 false。
    private data class PendingWrite(val ch: BluetoothGattCharacteristic, val data: ByteArray)
    private val writeQueue = ArrayDeque<PendingWrite>()
    private val writeLock = Any()
    private var writeInFlight = false
    private val retryHandler = Handler(Looper.getMainLooper())

    /** 调试开关：true 时把附近所有 BLE 设备都列出来；默认只列自己的节点。 */
    var showAllDevices = false
        set(value) {
            field = value
            if (value) _peers.value = emptyList()
        }

    val isBluetoothReady: Boolean
        get() = adapter?.isEnabled == true

    // ---------------- 扫描 ----------------

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord
            val name = record?.deviceName ?: result.device.name
            // 默认只留自己的节点：带 UART 服务 UUID，或名字以 MobiWeave- 开头。
            // 不能用「名字含 mobi」——会把共享单车 Mobike 全扫进来。
            if (!showAllDevices &&
                !DeviceFilter.isLikelyNode(name, record?.serviceUuids?.map { it.uuid })) return

            val peer = Peer(name, result.device.address, result.rssi)
            peer.name?.let { knownNames[peer.address] = it }
            _peers.value = PeerOrder.upsert(_peers.value, peer) { it.address }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            _state.value = State.Failed("扫描失败，错误码 $errorCode")
        }
    }

    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: run {
            _state.value = State.Failed("这台设备没有 BLE")
            return
        }
        if (scanning) return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        _peers.value = emptyList()
        _state.value = State.Scanning
        // 不过滤地扫：有些固件广播里不带 128 位服务 UUID，靠名字在回调里筛
        scanner.startScan(emptyList(), settings, scanCallback)
        scanning = true
    }

    fun stopScan() {
        if (!scanning) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        scanning = false
        if (_state.value is State.Scanning) _state.value = State.Idle
    }

    // ---------------- 连接 ----------------

    fun connect(address: String) {
        val device = adapter?.getRemoteDevice(address) ?: run {
            _state.value = State.Failed("拿不到设备 $address")
            return
        }
        stopScan()
        _state.value = State.Connecting(address)
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        rxChar = null
        txChar = null
        destChar = null
        configChar = null
        deviceIdChar = null
        clearGroupChar = null
        bindTerminalChar = null
        capChar = null
        v2Mode = false
        v2Assembler.reset()
        mtu = 23
        _state.value = State.Idle
    }

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                pendingConnected = null
                _state.value = State.Failed("连接失败，状态码 $status")
                g.close()
                gatt = null
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> g.requestMtu(REQUESTED_MTU)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    pendingConnected = null
                    g.close()
                    gatt = null
                    _state.value = State.Idle
                    warn("连接断开，需要重连")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            mtu = newMtu
            // 不管 MTU 协商成多少都要继续发现服务，否则连上了也收不到数据
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(SERVICE_UUID)
            if (service == null) {
                _state.value = State.Failed("这块设备没有 UART 服务（可能是别的固件）")
                return
            }
            rxChar = service.getCharacteristic(RX_UUID)
            txChar = service.getCharacteristic(TX_UUID)
            destChar = service.getCharacteristic(DEST_UUID)
            configChar = service.getCharacteristic(CONFIG_UUID)
            deviceIdChar = service.getCharacteristic(DEVICE_ID_UUID)
            clearGroupChar = service.getCharacteristic(CLEAR_GROUP_UUID)
            bindTerminalChar = service.getCharacteristic(BIND_TERMINAL_UUID)
            capChar = service.getCharacteristic(V2_CAP_UUID)
            val tx = txChar
            if (tx == null) {
                _state.value = State.Failed("没有 TX 特征，收不到数据")
                return
            }
            if (rxChar == null) warn("没有 RX 特征，只能收不能发")
            if (capChar == null) warn("这台设备没发现能力特征 A127…0006（旧固件，或手机缓存的 GATT 服务表过期）")
            val deviceName = runCatching { g.device.name }.getOrNull() ?: knownNames[g.device.address]
            val connected = State.Connected(g.device.address, mtu, deviceName)
            if (enableNotify(g, tx)) {
                // GATT 同一时刻只允许一个操作在飞：等 onDescriptorWrite 回来再报连接完成，
                // 否则 ViewModel 立刻读能力特征会被 reject（readCharacteristic 返回 false）。
                pendingConnected = connected
                retryHandler.postDelayed({
                    pendingConnected?.let {
                        pendingConnected = null
                        warn("等待通知订阅回调超时，继续连接")
                        _state.value = it
                    }
                }, 800)
            } else {
                _state.value = connected
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            onNotify(value)
        }

        @Deprecated("Android 12 及以下走这个重载")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            onNotify(value)
        }

        @Deprecated("Android 12 及以下走这个重载")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value
            if (value == null) {
                pendingRead?.resumeWith(Result.success(null))
                pendingRead = null
                return
            }
            onCharacteristicRead(g, characteristic, value, status)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                warn("读取特征失败，状态码 $status")
            }
            val result: ByteArray? = if (status == BluetoothGatt.GATT_SUCCESS) value else null
            pendingRead?.resumeWith(Result.success(result))
            pendingRead = null
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            onWriteCallback(status)
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            val connected = pendingConnected ?: return
            pendingConnected = null
            if (status != BluetoothGatt.GATT_SUCCESS) {
                warn("订阅通知失败，状态码 $status")
            }
            _state.value = connected
        }
    }

    private fun enableNotify(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic): Boolean {
        g.setCharacteristicNotification(characteristic, true)
        val descriptor = characteristic.getDescriptor(CCCD_UUID) ?: run {
            warn("没有 CCCD，订阅可能不稳")
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val rc = g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            if (rc != BluetoothStatusCodes.SUCCESS) {
                warn("订阅通知发起失败，状态码 $rc")
                return false
            }
            return true
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            return g.writeDescriptor(descriptor)
        }
    }

    // ---------------- 发 ----------------

    /** 发送一个 V1 帧（已编码的字节，不加任何换行）。返回是否成功入队。 */
    fun writeFrame(frame: com.mobiweave.phone.protocol.MwFrame): Boolean =
        writeBytes(com.mobiweave.phone.protocol.MwFrameCodec.encode(frame))

    /** 发送原始字节（入队，按 GATT 一次一个的顺序写出去）。
     *  一帧最长 168 字节；本阶段**不自动分片**，超过单次写入上限就拒发。 */
    fun writeBytes(payload: ByteArray): Boolean = enqueue(rxChar, payload, "RX")

    /**
     * 写「目的节点」特征（纯文本路径才用得到；提交帧自带 destination，会覆盖它）。
     * 两字节小端。
     */
    fun writeDestination(destination: Int): Boolean {
        val payload = byteArrayOf((destination and 0xFF).toByte(), ((destination ushr 8) and 0xFF).toByte())
        return enqueue(destChar, payload, "目的节点")
    }

    private fun enqueue(
        characteristic: BluetoothGattCharacteristic?,
        payload: ByteArray,
        label: String,
    ): Boolean {
        if (gatt == null) {
            warn("还没连上，发不出去")
            return false
        }
        if (characteristic == null) {
            warn("没有「$label」特征：固件可能不是 RelyV1.6，或服务还没发现完（先断开重连一次）")
            return false
        }
        if (payload.size > mtu - 3) {
            warn("${payload.size} 字节超过 MTU($mtu)-3，本阶段不分片，已拒发")
            return false
        }
        synchronized(writeLock) { writeQueue.addLast(PendingWrite(characteristic, payload)) }
        pumpWrites()
        return true
    }

    /** 一次只发一个写操作，等回调回来再发下一个。 */
    private fun pumpWrites() {
        synchronized(writeLock) {
            if (writeInFlight) return
            val next = writeQueue.firstOrNull() ?: return
            val g = gatt ?: run {
                writeQueue.clear()
                return
            }
            writeInFlight = true
            if (!writeRaw(g, next.ch, next.data)) {
                // GATT 忙（上一条还没回回调）或栈拒绝：退回去，稍后重试一次
                writeInFlight = false
                writeQueue.removeFirst()
                warn("写入被 GATT 拒绝（${next.data.size} 字节），稍后重试。若反复出现请断开重连")
                retryHandler.postDelayed({ pumpWrites() }, 150)
            }
        }
    }

    private fun onWriteCallback(status: Int) {
        writeAcks.tryEmit(status == BluetoothGatt.GATT_SUCCESS)
        if (status != BluetoothGatt.GATT_SUCCESS) {
            val text = "节点拒绝了这次写入（GATT 状态码 $status）——可能是固件不支持该特征/载荷，或当前不在配置模式"
            warn(text)
            _writeErrors.tryEmit(text)
        }
        synchronized(writeLock) {
            writeInFlight = false
            if (writeQueue.isNotEmpty()) writeQueue.removeFirst()
        }
        pumpWrites()
    }

    /** 真正往某个特征写一次。API 33 前后返回类型不同，这里是唯一的转换点。 */
    private fun writeRaw(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
    ): Boolean {
        // 注意：API 33 的 writeCharacteristic(char, byte[], int) 返回的是状态码 Int，
        // 而老 API 返回 Boolean——两个分支必须各自转成 Boolean，否则 Kotlin 会推成公共父类型。
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            characteristic.value = payload
            @Suppress("DEPRECATION")
            g.writeCharacteristic(characteristic)
        }
    }

    /** 固件是否提供了组网配置特征。 */
    fun hasConfigCharacteristic(): Boolean = configChar != null

    /**
     * 写入 12 字节组网配置，然后立刻读回比对。
     *
     * @return 读回的字节；特征不存在返回 [ConfigWriteResult.Unsupported]，读回失败返回 [ConfigWriteResult.ReadFailed]
     */
    suspend fun writeAndReadBackConfig(bytes: ByteArray): ConfigWriteResult {
        val characteristic = configChar ?: return ConfigWriteResult.Unsupported
        val g = gatt ?: return ConfigWriteResult.NotConnected

        // 一次只允许一个 GATT 写，所以走队列；等回调确认后再读
        if (!enqueue(characteristic, bytes, "组网配置")) return ConfigWriteResult.WriteRejected
        val ack = kotlinx.coroutines.withTimeoutOrNull(2_000) { writeAcks.first() }
        if (ack != true) return ConfigWriteResult.WriteRejected

        val readBack = readCharacteristic(g, characteristic) ?: return ConfigWriteResult.ReadFailed
        return ConfigWriteResult.Ok(readBack)
    }

    /** 单纯读一次配置（用于连接后显示当前状态）。 */
    suspend fun readConfig(): ByteArray? {
        val characteristic = configChar ?: return null
        val g = gatt ?: return null
        return readCharacteristic(g, characteristic)
    }

    // ---------------- V2 ----------------

    private fun onNotify(value: ByteArray) {
        if (!v2Mode) {
            _incoming.tryEmit(value)
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (v2Assembler.isStale(now)) v2Assembler.reset()
        val record = v2Assembler.feed(value, now)
        if (record != null) _v2Records.tryEmit(record)
    }

    /**
     * 确保与当前板子已完成系统配对（V2 固件的所有 GATT 写都要求「已配对 + 已认证」）。
     * 配对是数字比较：手机上看 6 位数字并确认，同时 30 秒内短按板上 BOOT。
     */
    suspend fun ensureBonded(timeoutMs: Long = 45_000): Boolean {
        val device = gatt?.device ?: return false
        if (device.bondState == BluetoothDevice.BOND_BONDED) return true
        val started = runCatching {
            if (device.bondState == BluetoothDevice.BOND_NONE) device.createBond() else true
        }.getOrDefault(false)
        if (!started) {
            warn("系统没有启动配对（检查蓝牙权限），配对未完成")
            return false
        }
        warn("开始配对：核对手机上的 6 位数字并确认，30 秒内短按板上 BOOT")
        val ok = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            var bonded = false
            while (!bonded) {
                bonded = device.bondState == BluetoothDevice.BOND_BONDED
                if (!bonded) delay(300)
            }
            true
        }
        if (ok != true) warn("配对未完成或超时：确认手机已点配对，并在 30 秒内短按板上 BOOT")
        return ok == true
    }

    /** ViewModel 在读到能力版本 0x02 后调用；退出连接时复位。 */
    fun enterV2Mode() {
        v2Mode = true
        v2Assembler.reset()
    }

    fun leaveV2Mode() {
        v2Mode = false
        v2Assembler.reset()
    }

    /** 读 V2 业务能力版本（特征 A127…0006）。旧固件没有这个特征时返回 null。 */
    suspend fun readCapabilityVersion(): Int? {
        val characteristic = capChar ?: return null
        val g = gatt ?: return null
        repeat(3) { attempt ->
            val bytes = readCharacteristic(g, characteristic)
            if (bytes != null) {
                return if (bytes.isNotEmpty()) bytes[0].toInt() and 0xFF else null
            }
            if (attempt < 2) delay(120)
        }
        return null
    }

    /** 读出厂设备号（8 字节小端，特征 A127…0003）。 */
    suspend fun readDeviceId(): Long? {
        val characteristic = deviceIdChar ?: return null
        val g = gatt ?: return null
        val bytes = readCharacteristic(g, characteristic) ?: return null
        if (bytes.size < 8) return null
        return com.mobiweave.phone.protocol.V2FrameCodec.readLongLe(bytes, 0)
    }

    /** 绑定本连接的手机终端号（16 字节 UUID）。 */
    suspend fun bindTerminal(terminalId: ByteArray): Boolean {
        if (terminalId.size != 16) return false
        val characteristic = bindTerminalChar ?: return false
        return writeAndAwait(characteristic, terminalId, "终端绑定")
    }

    /** 清除组配置：写 8 字节小端旧组号。 */
    suspend fun clearGroup(oldGroupId: Long): Boolean {
        val characteristic = clearGroupChar ?: return false
        val payload = ByteArray(8)
        com.mobiweave.phone.protocol.V2FrameCodec.writeLongLe(payload, 0, oldGroupId)
        return writeAndAwait(characteristic, payload, "清除组配置")
    }

    /**
     * 发一条 V2 业务记录：按 MTU 分片，逐片等 GATT 响应。
     * @return 是否全部分片写入成功（业务是否接受还要等 SUBMIT_RESULT）
     */
    suspend fun writeV2Record(record: ByteArray, transferId: Int): Boolean {
        val rx = rxChar ?: return false
        if (gatt == null) return false
        val maxChunk = (mtu - 3 - V2Ble.HEADER_LEN).coerceAtLeast(1)
        for (part in V2Ble.fragments(transferId, record, maxChunk)) {
            if (!enqueue(rx, part, "V2 记录")) return false
            val ack = kotlinx.coroutines.withTimeoutOrNull(2_000) { writeAcks.first() }
            if (ack != true) return false
        }
        return true
    }

    private suspend fun writeAndAwait(
        characteristic: BluetoothGattCharacteristic,
        data: ByteArray,
        label: String,
    ): Boolean {
        if (!enqueue(characteristic, data, label)) return false
        val ack = kotlinx.coroutines.withTimeoutOrNull(2_000) { writeAcks.first() }
        return ack == true
    }

    private suspend fun readCharacteristic(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ): ByteArray? = kotlinx.coroutines.withTimeoutOrNull(2_000) {
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            pendingRead = cont
            val issued = try {
                g.readCharacteristic(characteristic)
            } catch (e: SecurityException) {
                false
            }
            if (!issued) {
                pendingRead = null
                warn("GATT 正在忙，读取被拒，稍后重试")
                cont.resumeWith(Result.success(null))
            }
        }
    }

    private fun warn(message: String) {
        _warnings.value = (_warnings.value + message).takeLast(20)
    }
}
/** 写配置 + 读回的结果。 */
sealed interface ConfigWriteResult {
    /** 读回成功，带上固件实际存下的 12 字节。 */
    data class Ok(val readBack: ByteArray) : ConfigWriteResult

    /** 固件没有提供配置特征。 */
    data object Unsupported : ConfigWriteResult

    /** 没连上。 */
    data object NotConnected : ConfigWriteResult

    /** 写入被节点拒绝（或超时）。 */
    data object WriteRejected : ConfigWriteResult

    /** 写入成功但读回失败。 */
    data object ReadFailed : ConfigWriteResult
}
