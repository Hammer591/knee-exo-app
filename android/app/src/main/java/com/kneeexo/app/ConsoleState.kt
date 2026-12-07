package com.kneeexo.app

import com.kneeexo.app.core.Config
import com.kneeexo.app.core.Frame

enum class LinkPhase { IDLE, CONNECTING, DISCOVERING, CONNECTED, RETRYING, DISCONNECTED, ERROR }
data class Peer(val name: String, val address: String, val rssi: Int)
enum class DemoScene { STANDBY, WAIT_STAND, COLLECT, READY, CONFIRMED, ACTIVE, FAILED, FAULT, RECONNECTING, SWITCHED, LEGACY, STALE }
enum class RuntimeState { INITIALIZING, STANDBY, CALIBRATING, ASSISTING, FAULT }
data class Calibration(val stage: DemoScene, val leftCycles: Int, val rightCycles: Int, val candidate: String?, val reason: String?, val applied: Boolean)

data class ConsoleState(
    val phase: LinkPhase = LinkPhase.IDLE,
    val scanning: Boolean = false,
    val peers: List<Peer> = emptyList(),
    val selected: Peer? = null,
    val mtu: Int = 23,
    val session: Long = 0,
    val status: String = "扫描并选择附近的 KneeEXO 台架设备",
    val now: Long = 0,
    val telemetryFresh: Boolean = false,
    val systemDiagnosticsFresh: Boolean = false,
    val systemStatusFresh: Boolean = false,
    val revision: Long? = null,
    val frames: Map<Int, Frame> = emptyMap(),
    val ages: Map<Int, Long> = emptyMap(),
    val configs: Map<Int, Config> = emptyMap(),
    val configReady: Boolean = false,
    val malformedCount: Long = 0,
    val fragmentDropCount: Long = 0,
    val demo: Boolean = false,
    val demoScene: DemoScene = DemoScene.STANDBY,
    val runtime: RuntimeState? = null,
    val calibration: Calibration? = null,
    val logs: List<String> = emptyList(),
)

interface ConsoleActions {
    fun scan()
    fun stopScan()
    fun connect(peer: Peer)
    fun disconnect()
    fun reconnect()
    fun refresh()
    fun viewStream(id: Int?)
    fun setDemo(enabled: Boolean)
    fun demoScene(scene: DemoScene)
}
