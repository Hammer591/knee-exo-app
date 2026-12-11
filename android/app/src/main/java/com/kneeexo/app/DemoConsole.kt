package com.kneeexo.app

import com.kneeexo.app.core.ControlCapabilities
import com.kneeexo.app.core.DeviceMode
import com.kneeexo.app.core.Ecp
import com.kneeexo.app.core.RuntimeControl
import com.kneeexo.app.core.WindowPatch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

/** Local-only scenarios. No references to Android Bluetooth or a transport interface. */
internal class DemoConsole {
    private val a = Peer("KneeEXO A · 演示", "02:00:00:00:00:01", -46)
    private val b = Peer("KneeEXO B · 演示", "02:00:00:00:00:02", -61)
    private var selected = a
    private var peers = listOf(a, b)
    private var generation = 1L
    private var scene = DemoScene.STANDBY
    private var previous = DemoScene.STANDBY
    private var phase = LinkPhase.CONNECTED
    private var status = "离线演示 · 显示模拟台架数据"
    private var logs = listOf("演示数据与真实 BLE 会话完全隔离。")
    private var transitionAt: Long? = null
    private var lastRuntime: RuntimeState = RuntimeState.STANDBY
    private var scanUntil: Long? = null
    private var modeOverride: Int? = null
    private var pendingMode: Int? = null
    private var pendingPatch: WindowPatch? = null
    private var completeAt = 0L
    private var editEpoch = 0L
    private var controlText: String? = null
    private val deviceWindows = mutableMapOf<String, WindowPatch>()

    private fun clearControl() {
        modeOverride = null
        pendingMode = null
        pendingPatch = null
        controlText = null
        editEpoch++
    }

    fun requestMode(session: Long, target: Int, now: Long) {
        val state = snapshot(now)
        if (session != generation || !(target == RuntimeControl.ASSIST && state.canRequestAssist ||
            target == RuntimeControl.IDLE && state.canRequestIdle)) return
        pendingMode = target
        completeAt = now + 650L
        controlText = "演示 · 正在等待模拟确认…"
    }

    fun submitConfig(session: Long, revision: Long, readEpoch: Long, profile: Int, fields: Map<Int, String>, now: Long) {
        val state = snapshot(now)
        if (session != generation || readEpoch != editEpoch || revision != state.revision || !state.canSubmitConfig) return
        val config = state.configs[profile]
        val mask = RuntimeControl.usableMask(state.controlCapabilities, config)
        pendingPatch = RuntimeControl.validate(config, mask, fields).patch ?: return
        completeAt = now + 650L
        controlText = "演示 · 正在模拟 ACK 与两组回读…"
    }

    fun reset() {
        clearControl()
        deviceWindows.clear()
        selected = a
        peers = listOf(a, b)
        generation = 1L
        scene = DemoScene.STANDBY
        previous = DemoScene.STANDBY
        phase = LinkPhase.CONNECTED
        transitionAt = null
        scanUntil = null
        lastRuntime = RuntimeState.STANDBY
        status = "离线演示 · 显示模拟台架数据"
        logs = listOf("演示数据与真实 BLE 会话完全隔离。")
    }

    fun select(peer: Peer, now: Long) {
        val picked = peers.firstOrNull { it.address == peer.address } ?: return
        if (selected == picked && phase == LinkPhase.CONNECTED) return
        selected = picked
        startTransition(DemoScene.SWITCHED, now)
    }

    fun scan(now: Long) {
        scanUntil = now + 650L
        record("模拟扫描，不访问蓝牙。")
    }

    fun stopScan() {
        scanUntil = null
        record("发现 2 台模拟设备。")
    }

    fun disconnect() {
        clearControl()
        ++generation
        phase = LinkPhase.DISCONNECTED
        transitionAt = null
        scanUntil = null
        record("模拟断开，旧会话数据已清除。")
    }

    fun open(next: DemoScene, now: Long) {
        when (next) {
            DemoScene.RECONNECTING -> {
                if (scene !in listOf(DemoScene.RECONNECTING, DemoScene.SWITCHED)) previous = scene
                startTransition(next, now)
            }
            DemoScene.SWITCHED -> {
                selected = if (selected == a) b else a
                startTransition(next, now)
            }
            else -> {
                clearControl()
                if (phase != LinkPhase.CONNECTED) ++generation
                transitionAt = null
                scene = next
                previous = next
                phase = LinkPhase.CONNECTED
                record(when (next) {
                    DemoScene.STALE -> "模拟 STM32 停发：BLE 已连接，遥测过期。"
                    DemoScene.LEGACY -> "模拟旧固件：整机状态、标定能力与整机 ID 未提供。"
                    DemoScene.ACTIVE -> "模拟配置已生效 · 活动 revision 已更新。"
                    DemoScene.CONFIRMED -> "模拟候选已确认 · 尚未生效。"
                    DemoScene.READY -> "模拟候选就绪 · 尚未确认。"
                    DemoScene.FAULT -> "模拟整机故障 · 助力被抑制。"
                    else -> "已切换离线演示状态。"
                })
            }
        }
    }

    private fun startTransition(which: DemoScene, now: Long) {
        clearControl()
        ++generation
        scene = which
        if (which == DemoScene.SWITCHED) previous = DemoScene.STANDBY
        scanUntil = null
        phase = if (which == DemoScene.RECONNECTING) LinkPhase.RETRYING else LinkPhase.CONNECTING
        transitionAt = now + 1_150L
        record(if (which == DemoScene.RECONNECTING) "模拟重连，已清空快照。" else "模拟切机，已清空前一会话的配置、分片和标定状态。")
    }

    private fun record(text: String) {
        status = text
        logs = (listOf(text) + logs).take(16)
    }

    fun refresh() { record("模拟刷新 · 不发送 BLE 请求。") }

    fun snapshot(now: Long): ConsoleState {
        if (scanUntil?.let { now >= it } == true) stopScan()
        if (transitionAt?.let { now >= it } == true) {
            transitionAt = null
            phase = LinkPhase.CONNECTED
            if (scene == DemoScene.RECONNECTING) scene = previous
            record(if (scene == DemoScene.SWITCHED) "已连接另一台模拟设备，正在显示新会话数据。" else "模拟重连成功 · 已重新读取设备完整状态。")
        }
        val online = phase == LinkPhase.CONNECTED
        val fresh = online && scene != DemoScene.STALE
        if (fresh && now >= completeAt) {
            pendingMode?.let {
                modeOverride = it
                pendingMode = null
                controlText = "演示 · 模拟模式已确认"
            }
            pendingPatch?.let {
                deviceWindows[selected.address] = it
                pendingPatch = null
                editEpoch++
                controlText = "演示 · 模拟 ACK 与两组读回一致（未连接设备）"
            }
        }
        val alt = selected == b
        val window = deviceWindows[selected.address]?.takeIf { scene != DemoScene.ACTIVE }
        val revision = when {
            alt -> if (scene == DemoScene.ACTIVE) 0x207CD4B2L else 0x207CD4B1L
            scene == DemoScene.ACTIVE -> 0x76E99A0CL
            else -> 0x76E9990BL
        }.let { base -> if (window == null) base else {
            base xor (window.start.toRawBits().toLong() and 0xffffffffL) xor
                (java.lang.Integer.rotateLeft(window.end.toRawBits(), 11).toLong() and 0xffffffffL)
        } }
        val runtime = when {
            !online || scene in listOf(DemoScene.LEGACY, DemoScene.STALE) -> null
            scene == DemoScene.FAULT -> RuntimeState.FAULT
            modeOverride == RuntimeControl.IDLE -> RuntimeState.STANDBY
            scene == DemoScene.ACTIVE || modeOverride == RuntimeControl.ASSIST -> RuntimeState.ASSISTING
            scene in listOf(DemoScene.WAIT_STAND, DemoScene.COLLECT, DemoScene.READY, DemoScene.CONFIRMED) -> RuntimeState.CALIBRATING
            else -> RuntimeState.STANDBY
        }
        if (runtime != null) lastRuntime = runtime
        val calibration = if (!fresh) null else when (scene) {
            DemoScene.WAIT_STAND -> Calibration(scene, 0, 0, null, "等待双腿静立与传感器有效", false)
            DemoScene.COLLECT -> Calibration(scene, 9, 8, null, null, false)
            DemoScene.READY, DemoScene.CONFIRMED, DemoScene.ACTIVE -> Calibration(scene, 18, 17, "左 0.08–0.36 · 右 0.07–0.35", null, scene == DemoScene.ACTIVE)
            DemoScene.FAILED -> Calibration(scene, 4, 3, null, "有效步态周期不足，未保存候选", false)
            else -> null
        }
        val frameIds = if (fresh) listOf(1, 2, 3, 4, 7) else if (online) listOf(Ecp.SYSTEM) else emptyList()
        val frames = frameIds.associateWith { id -> checkNotNull(Ecp.decodeFrame(id, wireFrame(id, now, revision, fresh, alt))) }
        val configs = if (fresh) listOf(Ecp.ASCENT, Ecp.DESCENT).associateWith { id ->
            checkNotNull(Ecp.decodeConfig(id, wireConfig(id, revision, alt, window)))
        } else emptyMap()
        val capabilities = ControlCapabilities(generation, RuntimeControl.WINDOW_MASK).takeIf { online && scene != DemoScene.LEGACY }
        val actual = when (runtime) {
            RuntimeState.STANDBY -> RuntimeControl.IDLE
            RuntimeState.ASSISTING -> RuntimeControl.ASSIST
            RuntimeState.CALIBRATING -> 1
            else -> 255
        }
        val isBusy = pendingMode != null || pendingPatch != null
        val allowed = capabilities != null && fresh && !isBusy && actual != 255
        return ConsoleState(
            phase = phase, scanning = scanUntil != null, peers = peers, selected = selected, mtu = if (online) 247 else 23,
            session = generation, status = status, now = now, telemetryFresh = fresh,
            systemDiagnosticsFresh = online, systemStatusFresh = fresh, revision = revision.takeIf { fresh },
            frames = frames, ages = frames.keys.associateWith { if (it == Ecp.SYSTEM) 90L else 26L },
            configs = configs, configReady = fresh, demo = true, demoScene = scene, runtime = runtime,
            calibration = calibration, logs = logs,
            modeSupported = capabilities != null,
            deviceMode = DeviceMode(fresh, fresh && actual != 255 && !isBusy, pendingMode ?: actual, actual, RuntimeControl.OK)
                .takeIf { capabilities != null },
            controlCapabilities = capabilities, controlBusy = isBusy, pendingMode = pendingMode,
            controlMessage = controlText, canRequestAssist = allowed && actual == RuntimeControl.IDLE,
            canRequestIdle = allowed && actual != RuntimeControl.IDLE,
            canSubmitConfig = allowed && actual == RuntimeControl.IDLE, controlReadEpoch = editEpoch,
        )
    }

    private fun wireFrame(id: Int, now: Long, revision: Long, fresh: Boolean, alt: Boolean): ByteArray {
        val offset = if (alt) 10f else 0f
        val swing = sin((now % 5000L) / 5000.0 * 2 * Math.PI).toFloat()
        val assisting = fresh && lastRuntime == RuntimeState.ASSISTING
        val faulty = fresh && scene == DemoScene.FAULT
        val valid = if (!fresh) 0 else if (faulty) 0x0DCF else 0x0FFF
        val fault = if (!fresh) 0 else if (faulty) 0x1B30 else if (assisting) 0 else 0x1800
        val size = when (id) { 1 -> 60; 2 -> 64; 3 -> 52; 4 -> 56; else -> 92 }
        val out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        val seq = (101_027 + now / 10 % 20_000).toInt()
        val stamp = 1_014_596_000L + now % 1_000_000 * 1000L
        out.put(1).put(id.toByte()).put(if (fresh) 7 else 0).put(20)
        out.putInt(seq).putLong(stamp).putInt(revision.toInt())
        fun putStatus() {
            out.put(if (!fresh) 0 else if (assisting) 2 else 1)
            out.put(if (assisting) 1 else 0).put(if (fresh) 1 else 0).put(if (assisting) 1 else 0)
            out.putShort(valid.toShort()).putShort(fault.toShort())
        }
        putStatus()
        when (id) {
            1 -> floatArrayOf(17.8f + offset + swing, .02f, .13f, .98f, 14.4f + offset - swing, .03f, -.02f, .99f).forEach(out::putFloat)
            2 -> floatArrayOf(4.3f + swing, -1.0f, 10.3f, .05f, .08f, .99f, 100_185f, 100_183f, 9_481f).forEach(out::putFloat)
            3 -> floatArrayOf(.34f + swing / 20, 22.7f, 41.5f, .27f, 21.5f, 37.8f).forEach(out::putFloat)
            4 -> floatArrayOf(22.4f + swing, 19.8f - swing, if (assisting) 3.7f else 0f, if (assisting) 3.4f else 0f, .24f, .67f, if (assisting) .82f else 0f).forEach(out::putFloat)
            else -> {
                listOf(6_007 + (now % 50_000 / 10).toInt(), 0, 0, 0, if (fresh) 100_000 else 0, 0, 0, 0, 672, 0).forEach(out::putInt)
                if (fresh) { putStatus(); repeat(4) { out.putInt(0) } }
            }
        }
        return out.array()
    }

    private fun wireConfig(id: Int, revision: Long, alt: Boolean, window: WindowPatch?): ByteArray {
        val ascend = id == Ecp.ASCENT
        val out = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        val writes = ascend && scene != DemoScene.LEGACY
        out.put(1).put(if (ascend) 2 else 3).put(0xFF.toByte()).put(if (writes) 0x30 else 0)
            .put(if (writes) 3 else 1).put(0).put(0).put(0)
        out.putInt(revision.toInt())
        val k = if (!ascend) 0f else if (alt) .22f else .20f
        val start = if (ascend && scene == DemoScene.ACTIVE) .08f else if (ascend) window?.start ?: -0.02f else .05f
        val end = if (!ascend) .56f else if (scene == DemoScene.ACTIVE) .36f else window?.end ?: .35f
        floatArrayOf(k, if (ascend) .006f else .10f, 0f, 1f, start, end, .10f, .08f).forEach(out::putFloat)
        return out.array()
    }
}
