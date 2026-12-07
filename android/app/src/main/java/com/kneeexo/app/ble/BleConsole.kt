package com.kneeexo.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.text.format.DateFormat
import com.kneeexo.app.ConsoleState
import com.kneeexo.app.LinkPhase
import com.kneeexo.app.Peer
import com.kneeexo.app.core.Ecp
import com.kneeexo.app.core.SessionStore
import java.util.UUID

internal object BleAccess {
    fun permissions() = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun adapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    fun granted(context: Context) = permissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    @SuppressLint("MissingPermission")
    fun enabled(context: Context) = granted(context) && runCatching { adapter(context)?.isEnabled == true }.getOrDefault(false)

    @Suppress("DEPRECATION")
    fun legacyLocationEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 31) return true
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }
}

/** The sole owner of a real BluetoothGatt; all state and operation scheduling run on the main looper. */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal class BleConsole(private val context: Context, private val changed: () -> Unit) {
    private companion object {
        const val SCAN_MS = 12_000L
        const val CONNECT_MS = 16_000L
        const val DISCOVER_MS = 12_000L
        const val MTU_MS = 6_000L
        const val OP_MS = 10_000L
        const val RELEASE_MS = 450L
        const val CONFIG_STABLE_MS = 450L
        const val CONFIG_RETRY_MS = 1_400L
        const val SINGLE_SYSTEM_MTU = 103 // 3 ATT + 8 fragment header + 92 System Status
        val RETRIES_MS = listOf(1_000L, 2_500L, 5_000L)
        val STREAMS = listOf(Ecp.THIGH, Ecp.WAIST, Ecp.MOTOR, Ecp.ASSIST)
        val FRAME_IDS = STREAMS + Ecp.SYSTEM
        val CONFIG_IDS = listOf(Ecp.ASCENT, Ecp.DESCENT)
        val M1: UUID = uuidFor("0001")
        val ECP_SERVICE: UUID = uuidFor("0200")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val UUIDS = (1..7).associateWith { uuidFor("020$it") }
        fun uuidFor(tail: String) = UUID.fromString("7b1e$tail-9c42-4b21-a8e1-37d4b1234567")
    }

    private enum class Stage { NONE, CONNECT, SERVICES, MTU, READY }
    private enum class OpKind { READ, SUBSCRIBE, UNSUBSCRIBE }
    private data class Op(val kind: OpKind, val id: Int, val revision: Long? = null)
    private data class Scan(val scanner: BluetoothLeScanner, val callback: ScanCallback, val timeout: Runnable)

    private val handler = Handler(Looper.getMainLooper())
    private val store = SessionStore()
    private val peers = linkedMapOf<String, Peer>()
    private val logs = ArrayDeque<String>()
    private var selected: Peer? = null
    private var scan: Scan? = null
    private var phase = LinkPhase.IDLE
    private var stage = Stage.NONE
    private var status = "扫描并选择附近的 KneeEXO 台架设备"
    private var generation = 0L
    private var retiredAt: Long? = null
    private var gatt: BluetoothGatt? = null
    private var mtu = 23
    private var foreground = false
    private var closed = false
    private var retries = 0
    private var connectTask: Runnable? = null
    private var deadline: Runnable? = null
    private var op: Op? = null
    private val characteristics = mutableMapOf<Int, BluetoothGattCharacteristic>()
    private val subscribed = mutableSetOf<Int>()
    private val blocked = mutableSetOf<Int>()
    private var requestedStream: Int? = null
    private val readStreams = linkedSetOf<Int>()
    private var needSystem = false
    private var lastSystemPoll: Long? = null
    private var lastStreamPoll: Long? = null
    private var configKey: Long? = null
    private var configStableSince = 0L
    private var nextConfigAttempt = 0L
    private var configTarget: Long? = null
    private var configStep = 0
    private var forceConfig = false
    private var linkReadyAt = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED || !BleAccess.granted(context)) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    if (scan != null || gatt != null || connectTask != null || selected != null) {
                        stopScan(false)
                        endSession()
                        phase = LinkPhase.DISCONNECTED
                        report("系统蓝牙已关闭。打开蓝牙后可手动重连。")
                    }
                }
                else -> Unit
            }
        }
    }

    init {
        store.reset(generation)
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        // Bluetooth system broadcasts may originate from the privileged Bluetooth UID, not the app UID.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    fun snapshot(now: Long): ConsoleState = ConsoleState(
        phase = phase, scanning = scan != null, peers = peers.values.sortedByDescending { it.rssi },
        selected = selected, mtu = mtu, session = generation, status = status, now = now,
        telemetryFresh = store.telemetryFresh(now), systemDiagnosticsFresh = store.systemDiagnosticsFresh(now),
        systemStatusFresh = store.systemStatusFresh(now), revision = store.revision(now),
        frames = FRAME_IDS.mapNotNull { id -> store.frame(id, now)?.let { id to it } }.toMap(),
        ages = FRAME_IDS.mapNotNull { id -> store.age(id, now)?.let { id to it } }.toMap(),
        configs = store.configs(now), configReady = store.configReady(now),
        malformedCount = store.malformedCount, fragmentDropCount = store.fragmentDropCount,
        logs = logs.toList(),
    )

    fun setForeground(visible: Boolean) {
        foreground = visible
        if (!visible) {
            stopScan(true)
            if (phase == LinkPhase.RETRYING) {
                endSession()
                phase = LinkPhase.DISCONNECTED
                report("自动重连已暂停。回到前台后可手动重连。")
            }
        } else if (!BleAccess.enabled(context) && gatt != null) {
            stopScan(false)
            endSession()
            phase = LinkPhase.DISCONNECTED
            report("蓝牙未就绪，请检查系统蓝牙与权限。")
        }
    }

    fun tick(now: Long) {
        if (stage != Stage.READY || !foreground) return
        if (retries > 0 && now - linkReadyAt >= 6_000) retries = 0
        if ((store.age(Ecp.SYSTEM, now) ?: Long.MAX_VALUE) >= 2_200 && expired(lastSystemPoll, now, 1_800)) {
            needSystem = true
        }
        val stream = requestedStream
        if (stream != null && (store.age(stream, now) ?: Long.MAX_VALUE) >= 1_250 && expired(lastStreamPoll, now, 1_500)) {
            readStreams.add(stream)
        }
        pump()
    }

    private fun expired(last: Long?, now: Long, timeout: Long) = last == null || now - last >= timeout

    fun report(message: String) {
        status = message
        log(message)
        changed()
    }

    private fun log(message: String) {
        val t = DateFormat.format("HH:mm:ss", System.currentTimeMillis())
        if (logs.size == 30) logs.removeLast()
        logs.addFirst("$t  $message")
    }

    fun startScan() {
        if (scan != null) return
        if (!BleAccess.enabled(context)) return report("无法扫描：蓝牙尚未开启或权限未授予。")
        if (!BleAccess.legacyLocationEnabled(context)) return report("此 Android 版本扫描时需开启系统定位开关。")
        val scanner = BleAccess.adapter(context)?.bluetoothLeScanner ?: return report("本机没有可用的 BLE 扫描器。")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = enqueue(listOf(result))
            override fun onBatchScanResults(results: MutableList<ScanResult>) = enqueue(results.toList())
            private fun enqueue(results: List<ScanResult>) {
                handler.post {
                    if (scan?.callback !== this || !BleAccess.granted(context)) return@post
                    for (r in results) {
                        if (r.scanRecord?.serviceUuids?.contains(ParcelUuid(M1)) != true) continue
                        val address = r.device.address ?: continue
                        val name = r.scanRecord?.deviceName ?: runCatching { r.device.name }.getOrNull() ?: "KneeEXO"
                        if (address !in peers && peers.size >= 64) continue
                        peers[address] = Peer(name.take(42), address, r.rssi)
                    }
                    changed()
                }
            }
            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    if (scan?.callback !== this) return@post
                    stopScan(false)
                    report("BLE 扫描失败（$errorCode），请稍后再试。")
                }
            }
        }
        val timeout = Runnable { if (scan?.callback === callback) stopScan(true) }
        peers.clear()
        scan = Scan(scanner, callback, timeout)
        try {
            scanner.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(M1)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                callback,
            )
            handler.postDelayed(timeout, SCAN_MS)
            report("正在扫描 M1 广播（12 秒）。")
        } catch (e: RuntimeException) {
            stopScan(false)
            report("扫描未启动：${e.javaClass.simpleName}。")
        }
    }

    fun stopScan(announce: Boolean = true) {
        val old = scan ?: return
        scan = null
        handler.removeCallbacks(old.timeout)
        runCatching { old.scanner.stopScan(old.callback) }
        if (announce) report(if (peers.isEmpty()) "未发现 KneeEXO。请确认台架广播已启动。" else "发现 ${peers.size} 台候选设备。")
    }

    fun select(peer: Peer) {
        val candidate = peers[peer.address] ?: selected?.takeIf { it.address == peer.address }
            ?: return report("设备不在本次发现列表，请重新扫描。")
        if (selected?.address == candidate.address && phase in listOf(LinkPhase.CONNECTING, LinkPhase.DISCOVERING, LinkPhase.CONNECTED)) return
        if (!BleAccess.enabled(context)) return report("无法连接：蓝牙尚未开启或权限未授予。")
        val switching = selected?.address?.let { it != candidate.address } == true
        if (switching) logs.clear()
        selected = candidate
        retries = 0
        begin(candidate, if (switching) "正在切换设备，已清除上一个会话的数据。" else "正在连接 ${candidate.name}。")
    }

    fun disconnect() {
        stopScan(false)
        endSession()
        phase = LinkPhase.DISCONNECTED
        report("已主动断开，旧会话数据已清除。")
    }

    fun reconnect() {
        val peer = selected ?: return report("请先扫描并选择设备。")
        if (!BleAccess.enabled(context)) return report("无法重连：请检查蓝牙和权限。")
        retries = 0
        begin(peer, "正在重新连接 ${peer.name}。")
    }

    fun resetForDemo() {
        stopScan(false)
        endSession()
        selected = null
        peers.clear()
        logs.clear()
        phase = LinkPhase.IDLE
        report("扫描并选择附近的 KneeEXO 台架设备")
    }

    fun viewStream(id: Int?) {
        val new = id?.takeIf { it in STREAMS }
        if (new == requestedStream) return
        requestedStream = new
        readStreams.retainAll(setOfNotNull(new))
        if (new != null && stage == Stage.READY) {
            blocked.remove(new)
            if (store.frame(new, SystemClock.elapsedRealtime()) == null) readStreams.add(new)
        }
        pump()
    }

    fun refresh() {
        if (stage != Stage.READY) return report("当前未连接，无法读取设备。")
        needSystem = true
        blocked.clear()
        requestedStream?.let { readStreams.add(it) }
        forceConfig = true
        nextConfigAttempt = 0L
        report("正在刷新系统状态及可读配置。")
        pump()
    }

    private fun begin(peer: Peer, message: String) {
        stopScan(false)
        endSession()
        val token = generation
        phase = LinkPhase.CONNECTING
        stage = Stage.CONNECT
        report(message)
        val now = SystemClock.elapsedRealtime()
        val wait = retiredAt?.let { (RELEASE_MS - (now - it)).coerceAtLeast(0) } ?: 0L
        val start = Runnable {
            connectTask = null
            if (token != generation || closed) return@Runnable
            val adapter = BleAccess.adapter(context)
            if (adapter == null || !BleAccess.enabled(context)) {
                fail("无法连接：蓝牙或权限不可用。", retry = false)
                return@Runnable
            }
            gatt = runCatching {
                val remote = adapter.getRemoteDevice(peer.address)
                remote.connectGatt(context, false, Callbacks(token), BluetoothDevice.TRANSPORT_LE)
            }.getOrNull()
            if (gatt == null) fail("未能创建 GATT 连接。", retry = true)
            else arm(CONNECT_MS, "GATT 连接超时。")
        }
        connectTask = start
        handler.postDelayed(start, wait)
    }

    private fun fail(message: String, retry: Boolean) {
        val peer = selected
        endSession()
        if (!closed && retry && peer != null && foreground && retries < RETRIES_MS.size && BleAccess.enabled(context)) {
            val wait = RETRIES_MS[retries++]
            phase = LinkPhase.RETRYING
            report("$message 自动重连 $retries/${RETRIES_MS.size}。")
            val token = generation
            val task = Runnable {
                connectTask = null
                if (token == generation && foreground && !closed) begin(peer, "正在重新发现 ${peer.name} 的服务。")
            }
            connectTask = task
            handler.postDelayed(task, wait)
        } else {
            phase = if (retry) LinkPhase.DISCONNECTED else LinkPhase.ERROR
            report(message)
        }
    }

    private fun endSession() {
        ++generation
        store.reset(generation)
        connectTask?.let(handler::removeCallbacks)
        connectTask = null
        disarm()
        op = null
        stage = Stage.NONE
        val old = gatt
        gatt = null
        if (old != null) {
            runCatching { old.disconnect() }
            runCatching { old.close() }
            retiredAt = SystemClock.elapsedRealtime()
        }
        characteristics.clear()
        subscribed.clear()
        blocked.clear()
        readStreams.clear()
        mtu = 23
        needSystem = false
        lastSystemPoll = null
        lastStreamPoll = null
        configKey = null
        configStableSince = 0L
        configTarget = null
        configStep = 0
        nextConfigAttempt = 0L
        forceConfig = false
    }

    private fun arm(millis: Long, message: String) {
        disarm()
        val token = generation
        val timer = Runnable { if (token == generation) fail(message, retry = true) }
        deadline = timer
        handler.postDelayed(timer, millis)
    }

    private fun disarm() {
        deadline?.let(handler::removeCallbacks)
        deadline = null
    }

    private fun linkOnline(mtuValue: Int) {
        disarm()
        mtu = mtuValue.coerceIn(23, 517)
        stage = Stage.READY
        phase = LinkPhase.CONNECTED
        linkReadyAt = SystemClock.elapsedRealtime()
        needSystem = true
        requestedStream?.let { readStreams.add(it) }
        report("ECP-V1 已连接 · ATT MTU $mtu · 整机 ID 未提供。")
        pump()
    }

    private fun desired(): Set<Int> = if (mtu >= SINGLE_SYSTEM_MTU) FRAME_IDS.toSet() else setOfNotNull(Ecp.SYSTEM, requestedStream)

    /** Reconcile subscriptions first; never issue overlapping platform GATT operations. */
    private fun pump() {
        if (stage != Stage.READY || op != null) return
        val active = gatt ?: return
        if (!BleAccess.enabled(context)) return fail("蓝牙不可用，连接已结束。", retry = false)
        val now = SystemClock.elapsedRealtime()
        val desired = desired()
        val available = store.revision(now)?.takeIf { store.configReady(now) }
        if (available != configKey) {
            configKey = available
            configStableSince = now
            configTarget = null
            configStep = 0
            nextConfigAttempt = 0L
        }
        val remove = (subscribed - desired).firstOrNull()
        val add = (desired - subscribed - blocked).firstOrNull()
        val job = when {
            needSystem -> {
                needSystem = false
                lastSystemPoll = now
                Op(OpKind.READ, Ecp.SYSTEM)
            }
            remove != null -> Op(OpKind.UNSUBSCRIBE, remove)
            add != null -> Op(OpKind.SUBSCRIBE, add)
            readStreams.isNotEmpty() -> {
                val id = readStreams.first()
                readStreams.remove(id)
                lastStreamPoll = now
                Op(OpKind.READ, id)
            }
            available != null && now - configStableSince >= CONFIG_STABLE_MS && now >= nextConfigAttempt &&
                (configTarget != null || forceConfig || store.configs(now).size < CONFIG_IDS.size) -> {
                if (configTarget == null) {
                    configTarget = available
                    configStep = 0
                }
                Op(OpKind.READ, CONFIG_IDS[configStep], available)
            }
            else -> return
        }
        val characteristic = characteristics.getValue(job.id)
        op = job
        val started = runCatching {
            when (job.kind) {
                OpKind.READ -> active.readCharacteristic(characteristic)
                OpKind.SUBSCRIBE, OpKind.UNSUBSCRIBE -> {
                    val enable = job.kind == OpKind.SUBSCRIBE
                    val descriptor = checkNotNull(characteristic.getDescriptor(CCCD))
                    (!enable || active.setCharacteristicNotification(characteristic, true)) &&
                        if (Build.VERSION.SDK_INT >= 33) {
                            active.writeDescriptor(descriptor, if (enable) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                        } else {
                            descriptor.value = if (enable) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                            active.writeDescriptor(descriptor)
                        }
                }
            }
        }.getOrDefault(false)
        if (started) arm(OP_MS, "GATT ${label(job.id)} ${operationLabel(job.kind)}超时。")
        else {
            // No callback is expected when the synchronous API rejects the operation.
            finishOp(job, -1, null)
        }
    }

    private fun finishOp(job: Op, result: Int, value: ByteArray?) {
        disarm()
        op = null
        val success = result == BluetoothGatt.GATT_SUCCESS
        val characteristic = characteristics[job.id]
        when (job.kind) {
            OpKind.SUBSCRIBE -> {
                if (success) subscribed.add(job.id) else {
                    blocked.add(job.id)
                    if (characteristic != null) runCatching { gatt?.setCharacteristicNotification(characteristic, false) }
                    report("${label(job.id)} 订阅失败（$result），当前页面将尝试直接读取。")
                }
            }
            OpKind.UNSUBSCRIBE -> {
                if (!success) {
                    // We cannot know whether the peripheral stopped a high-rate stream. Do not layer another on top.
                    fail("取消 ${label(job.id)} 订阅失败（$result）。", retry = true)
                    return
                }
                subscribed.remove(job.id)
                if (characteristic != null) runCatching { gatt?.setCharacteristicNotification(characteristic, false) }
            }
            OpKind.READ -> {
                val hadMalformed = store.malformedCount
                val now = SystemClock.elapsedRealtime()
                val accepted = success && value != null &&
                    (job.revision == null || store.revision(now) == job.revision && store.configReady(now)) &&
                    store.acceptRead(generation, job.id, value, now)
                if (job.revision != null) {
                    if (accepted && configTarget == job.revision && configStep == 0) configStep = 1
                    else {
                        val pair = accepted && configTarget == job.revision && configStep == 1 && store.configs(now).size == 2
                        configTarget = null
                        configStep = 0
                        nextConfigAttempt = now + CONFIG_RETRY_MS
                        if (pair) {
                            forceConfig = false
                            log("两组只读配置已核对，revision 0x${job.revision.toString(16).uppercase()}。")
                        } else if (!success && result != 14) log("${label(job.id)} 读取失败（$result）；等待配置版本稳定后重试。")
                    }
                } else if (!success && result != 14 && job.id == Ecp.SYSTEM) {
                    log("System Status 读取失败（$result）。")
                }
                if (store.malformedCount > hadMalformed) log("${label(job.id)} Read 值校验失败。")
            }
        }
        changed()
        // The GATT callback completes before the next operation enters Android's queue.
        handler.post { pump() }
    }

    private fun label(id: Int) = when (id) {
        Ecp.THIGH -> "大腿 IMU"
        Ecp.WAIST -> "腰部 IMU"
        Ecp.MOTOR -> "电机"
        Ecp.ASSIST -> "助力"
        Ecp.ASCENT -> "上升配置"
        Ecp.DESCENT -> "下降配置"
        else -> "系统状态"
    }
    private fun operationLabel(kind: OpKind) = if (kind == OpKind.READ) "读取" else "订阅"

    private inner class Callbacks(private val token: Long) : BluetoothGattCallback() {
        private fun dispatch(link: BluetoothGatt, event: () -> Unit) {
            handler.post { if (!closed && generation == token && gatt === link) event() }
        }

        override fun onConnectionStateChange(link: BluetoothGatt, result: Int, newState: Int) = dispatch(link) {
            if (result != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail("BLE 链路已断开（GATT $result）。", retry = true)
            } else if (newState == BluetoothProfile.STATE_CONNECTED && stage == Stage.CONNECT) {
                stage = Stage.SERVICES
                phase = LinkPhase.DISCOVERING
                report("BLE 已连接，正在发现 ECP 服务。")
                if (runCatching { link.discoverServices() }.getOrDefault(false)) arm(DISCOVER_MS, "ECP 服务发现超时。")
                else fail("无法启动服务发现。", retry = true)
            }
        }

        override fun onServicesDiscovered(link: BluetoothGatt, result: Int) = dispatch(link) {
            if (stage != Stage.SERVICES) return@dispatch
            if (result != BluetoothGatt.GATT_SUCCESS) return@dispatch fail("服务发现失败（GATT $result）。", retry = true)
            val service = link.getService(ECP_SERVICE) ?: return@dispatch fail("未找到 ECP-V1 服务，设备不兼容。", retry = false)
            for ((id, uuid) in UUIDS) {
                val item = service.getCharacteristic(uuid)
                if (item == null || (item.properties and BluetoothGattCharacteristic.PROPERTY_READ) == 0 ||
                    (id in FRAME_IDS && ((item.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0 || item.getDescriptor(CCCD) == null))
                ) return@dispatch fail("ECP-V1 ${label(id)} 特征或能力缺失，设备不兼容。", retry = false)
                characteristics[id] = item
            }
            stage = Stage.MTU
            if (runCatching { link.requestMtu(247) }.getOrDefault(false)) {
                arm(MTU_MS, "MTU 协商无响应。")
            } else {
                log("MTU 请求未开始，使用保守 MTU 23。")
                linkOnline(23)
            }
        }

        override fun onMtuChanged(link: BluetoothGatt, negotiated: Int, result: Int) = dispatch(link) {
            if (stage == Stage.MTU) linkOnline(if (result == BluetoothGatt.GATT_SUCCESS) negotiated else 23)
            else if (stage == Stage.READY && result == BluetoothGatt.GATT_SUCCESS) {
                mtu = negotiated.coerceIn(23, 517)
                pump()
            }
        }

        override fun onServiceChanged(link: BluetoothGatt) = dispatch(link) {
            fail("设备服务已变化，需重新发现。", retry = true)
        }

        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) =
            notification(link, characteristic.uuid, value.copyOf())

        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.copyOf()?.let { notification(link, characteristic.uuid, it) }
        }

        private fun notification(link: BluetoothGatt, uuid: UUID, value: ByteArray) {
            val arrived = SystemClock.elapsedRealtime()
            dispatch(link) {
                val now = SystemClock.elapsedRealtime()
                if (now - arrived >= SessionStore.STREAM_TIMEOUT_MS) return@dispatch
                val id = UUIDS.entries.firstOrNull { it.value == uuid }?.key ?: return@dispatch
                if (stage != Stage.READY || id !in desired() || (id !in subscribed && op != Op(OpKind.SUBSCRIBE, id))) return@dispatch
                store.acceptNotify(token, id, value, mtu, now)
            }
        }

        override fun onCharacteristicRead(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, result: Int) =
            gotRead(link, characteristic.uuid, value.copyOf(), result)

        override fun onCharacteristicRead(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, result: Int) =
            gotRead(link, characteristic.uuid, characteristic.value?.copyOf(), result)

        private fun gotRead(link: BluetoothGatt, uuid: UUID, value: ByteArray?, result: Int) {
            val arrived = SystemClock.elapsedRealtime()
            dispatch(link) {
                val job = op ?: return@dispatch
                val recent = SystemClock.elapsedRealtime() - arrived < SessionStore.STREAM_TIMEOUT_MS
                if (job.kind == OpKind.READ && UUIDS[job.id] == uuid) finishOp(job, result, value.takeIf { recent })
            }
        }

        override fun onDescriptorWrite(link: BluetoothGatt, descriptor: BluetoothGattDescriptor, result: Int) = dispatch(link) {
            val job = op ?: return@dispatch
            if (job.kind != OpKind.READ && descriptor.uuid == CCCD && UUIDS[job.id] == descriptor.characteristic.uuid) {
                finishOp(job, result, null)
            }
        }
    }

    fun close() {
        closed = true
        stopScan(false)
        endSession()
        context.unregisterReceiver(receiver)
    }
}
