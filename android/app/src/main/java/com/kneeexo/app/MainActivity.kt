package com.kneeexo.app

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import com.kneeexo.app.ble.BleAccess
import com.kneeexo.app.ble.BleConsole
import com.kneeexo.app.ui.KneeExoApp

class MainActivity : ComponentActivity() {
    private enum class Request { SCAN, CONNECT, RECONNECT }
    private lateinit var model: ConsoleModel
    private var pending: Request? = null
    private var pendingPeer: String? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (BleAccess.granted(this)) continueRequest()
        else rejectRequest("未授予蓝牙扫描/连接权限。可在系统设置 → 应用 → KneeEXO → 权限中修改。")
    }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (BleAccess.enabled(this)) continueRequest()
        else rejectRequest("系统蓝牙未开启，请开启后重试。")
    }
    private val enableLocation = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (BleAccess.legacyLocationEnabled(this)) continueRequest()
        else rejectRequest("此 Android 版本扫描 BLE 需要开启系统定位开关。")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = ViewModelProvider(this)[ConsoleModel::class.java]
        pending = savedInstanceState?.getString("pending")?.let { runCatching { Request.valueOf(it) }.getOrNull() }
        pendingPeer = savedInstanceState?.getString("pendingPeer")
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        val actions = object : ConsoleActions {
            override fun scan() = request(Request.SCAN)
            override fun stopScan() = model.stopScan()
            override fun connect(peer: Peer) = request(Request.CONNECT, peer)
            override fun disconnect() = model.disconnect()
            override fun reconnect() = request(Request.RECONNECT)
            override fun refresh() = model.refresh()
            override fun viewStream(id: Int?) = model.viewStream(id)
            override fun setDemo(enabled: Boolean) {
                pending = null
                pendingPeer = null
                model.setDemo(enabled)
            }
            override fun requestMode(session: Long, target: Int) = model.requestMode(session, target)
            override fun submitConfig(session: Long, revision: Long, readEpoch: Long, profile: Int, fields: Map<Int, String>) =
                model.submitConfig(session, revision, readEpoch, profile, fields)
            override fun demoScene(scene: DemoScene) = model.demoScene(scene)
        }
        setContent { KneeExoApp(model.state, actions) }
    }

    override fun onStart() {
        super.onStart()
        model.setVisible(true)
    }

    override fun onStop() {
        model.setVisible(false)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pending", pending?.name)
        outState.putString("pendingPeer", pendingPeer)
    }

    private fun request(request: Request, peer: Peer? = null) {
        if (model.state.demo) {
            when (request) {
                Request.SCAN -> model.scan()
                Request.CONNECT -> peer?.let(model::connect)
                Request.RECONNECT -> model.reconnect()
            }
            return
        }
        if (pending != null) return
        pending = request
        pendingPeer = peer?.address
        continueRequest()
    }

    @SuppressLint("MissingPermission")
    private fun continueRequest() {
        val request = pending ?: return
        if (model.state.demo) return rejectRequest(null)
        if (BleAccess.adapter(this) == null) return rejectRequest("本机未提供蓝牙适配器。可使用离线演示查看页面。")
        try {
            if (!BleAccess.granted(this)) {
                permission.launch(BleAccess.permissions())
                return
            }
            if (!BleAccess.enabled(this)) {
                enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                return
            }
            if (request == Request.SCAN && !BleAccess.legacyLocationEnabled(this)) {
                enableLocation.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                return
            }
        } catch (_: ActivityNotFoundException) {
            return rejectRequest("无法打开系统蓝牙/定位设置，请手动检查。")
        } catch (_: SecurityException) {
            return rejectRequest("系统拒绝了蓝牙操作，请检查权限。")
        }
        val address = pendingPeer
        pending = null
        pendingPeer = null
        when (request) {
            Request.SCAN -> model.scan()
            Request.CONNECT -> {
                val peer = (model.state.peers + listOfNotNull(model.state.selected)).firstOrNull { it.address == address }
                if (peer != null) model.connect(peer) else model.report("候选设备已重置，请重新扫描。")
            }
            Request.RECONNECT -> model.reconnect()
        }
    }

    private fun rejectRequest(message: String?) {
        if (pending == null) return
        pending = null
        pendingPeer = null
        if (message != null && !model.state.demo) model.report(message)
    }
}

/** Preserves one foreground console across Activity recreation; does not persist Bluetooth addresses. */
class ConsoleModel(app: Application) : AndroidViewModel(app) {
    private val handler = Handler(Looper.getMainLooper())
    private val ble = BleConsole(app, ::publish)
    private val demoSource = DemoConsole()
    private var inDemo = false
    private var visible = false
    var state by mutableStateOf(ConsoleState())
        private set

    private val ticker = object : Runnable {
        override fun run() {
            if (!visible) return
            if (!inDemo) ble.tick(SystemClock.elapsedRealtime())
            publish()
            handler.postDelayed(this, 250L)
        }
    }

    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        state = if (inDemo) demoSource.snapshot(now) else ble.snapshot(now)
    }

    fun setVisible(value: Boolean) {
        visible = value
        handler.removeCallbacks(ticker)
        ble.setForeground(value && !inDemo)
        if (value) handler.post(ticker)
    }

    fun scan() = runAndPublish { if (inDemo) demoSource.scan(SystemClock.elapsedRealtime()) else ble.startScan() }
    fun stopScan() = runAndPublish { if (inDemo) demoSource.stopScan() else ble.stopScan() }
    fun connect(peer: Peer) = runAndPublish { if (inDemo) demoSource.select(peer, SystemClock.elapsedRealtime()) else ble.select(peer) }
    fun disconnect() = runAndPublish { if (inDemo) demoSource.disconnect() else ble.disconnect() }
    fun reconnect() = runAndPublish { if (inDemo) demoSource.open(DemoScene.RECONNECTING, SystemClock.elapsedRealtime()) else ble.reconnect() }
    fun refresh() = runAndPublish { if (inDemo) demoSource.refresh() else ble.refresh() }
    fun viewStream(id: Int?) { ble.viewStream(id) }
    fun report(message: String) { if (!inDemo) ble.report(message) }

    fun setDemo(enabled: Boolean) {
        if (inDemo == enabled) return
        // Entering or leaving demo always retires any real session, discovery list and queued work.
        ble.resetForDemo()
        inDemo = enabled
        ble.setForeground(visible && !inDemo)
        if (enabled) demoSource.reset()
        publish()
    }

    fun requestMode(session: Long, target: Int) = runAndPublish {
        if (inDemo) demoSource.requestMode(session, target, SystemClock.elapsedRealtime()) else ble.requestMode(session, target)
    }

    fun submitConfig(session: Long, revision: Long, readEpoch: Long, profile: Int, fields: Map<Int, String>) = runAndPublish {
        if (inDemo) demoSource.submitConfig(session, revision, readEpoch, profile, fields, SystemClock.elapsedRealtime())
        else ble.submitConfig(session, revision, readEpoch, profile, fields)
    }

    fun demoScene(scene: DemoScene) {
        if (inDemo) runAndPublish { demoSource.open(scene, SystemClock.elapsedRealtime()) }
    }

    private inline fun runAndPublish(block: () -> Unit) { block(); publish() }

    override fun onCleared() {
        handler.removeCallbacks(ticker)
        ble.close()
        super.onCleared()
    }
}
