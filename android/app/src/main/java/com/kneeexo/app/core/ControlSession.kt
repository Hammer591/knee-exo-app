package com.kneeexo.app.core

/** One instance per GATT generation. All method calls are serialized on the console owner. */
internal class ControlSession {
    internal data class Command(val op: Int, val id: Long, val bytes: ByteArray)
    private data class Pending(
        val op: Int, val token: Long, val id: Long, val target: Int, val deadline: Long,
        val expected: Map<Int, List<Float>> = emptyMap(), val modeAcknowledged: Boolean = false,
    )
    private data class Readback(val revision: Long?, val expected: Map<Int, List<Float>>, val deadline: Long, val reason: String)

    var capability: ControlCapabilities? = null
    private var nextId = 1L
    private var pending: Pending? = null
    private var readback: Readback? = null
    private val readPair = mutableMapOf<Int, Config>()
    private var recoveryBlocked = false
    var readbackEpoch = 0L
        private set
    var message: String? = null
        private set
    var leaseWanted = false
        private set
    val busy: Boolean get() = pending != null || readback != null
    val configBlocked: Boolean get() = busy || recoveryBlocked
    val wantsResult: Boolean get() = pending?.modeAcknowledged == false
    val isModeWaiting: Boolean get() = pending?.op == RuntimeControl.MODE
    val pendingTarget: Int? get() = pending?.takeIf { it.op == RuntimeControl.MODE }?.target
    val nextReadback: Int? get() = if (readback == null) null else if (Ecp.ASCENT !in readPair) Ecp.ASCENT else Ecp.DESCENT

    fun startMode(target: Int, now: Long): Command? {
        val cap = capability ?: return null
        if (busy || target !in listOf(RuntimeControl.IDLE, RuntimeControl.ASSIST) || nextId > 0xffffffffL) return null
        val id = nextId++
        pending = Pending(RuntimeControl.MODE, cap.token, id, target, now + RuntimeControl.ACK_TIMEOUT_MS)
        leaseWanted = target == RuntimeControl.ASSIST
        message = "等待 STM32 确认${if (leaseWanted) "助力" else " Idle"}…"
        return Command(RuntimeControl.MODE, id, RuntimeControl.modeCommand(cap.token, id, target))
    }

    fun startConfig(revision: Long, configs: Map<Int, Config>, patch: WindowPatch, now: Long): Command? {
        val cap = capability ?: return null
        if (configBlocked || !RuntimeControl.coherent(revision, configs) || nextId > 0xffffffffL) return null
        val expected = configs.mapValues { (id, config) ->
            config.values.mapIndexed { index, value -> when {
                id == Ecp.ASCENT && index == 4 && patch.mask and 0x10 != 0 -> patch.start
                id == Ecp.ASCENT && index == 5 && patch.mask and 0x20 != 0 -> patch.end
                else -> value
            } }
        }
        val id = nextId++
        pending = Pending(RuntimeControl.CONFIG, cap.token, id, 0, now + RuntimeControl.ACK_TIMEOUT_MS, expected)
        message = "等待设备确认配置事务…"
        return Command(RuntimeControl.CONFIG, id, RuntimeControl.configCommand(cap.token, id, revision, patch))
    }

    fun heartbeat(): Command? {
        val cap = capability ?: return null
        if (!leaseWanted || nextId > 0xffffffffL) return null
        val id = nextId++
        return Command(RuntimeControl.KEEPALIVE, id, RuntimeControl.keepalive(cap.token, id))
    }

    fun stopLease() { leaseWanted = false }

    fun timeout(now: Long) {
        pending?.takeIf { now >= it.deadline }?.let { uncertain("等待设备确认超时", now) }
        if (readback?.let { now >= it.deadline } == true) {
            finishReadback(false, "回读超时；请刷新或重连，不会自动重发")
        }
    }

    fun transportFailure(command: Command, now: Long) {
        if (command.op == RuntimeControl.KEEPALIVE) {
            stopLease()
            if (pending?.op == RuntimeControl.MODE) uncertain("保活发送失败", now)
            else message = "保活发送失败，等待设备自动回 Idle"
        } else if (pending?.id == command.id) {
            uncertain("GATT 未确认传输", now)
        }
    }

    private fun uncertain(reason: String, now: Long) {
        val p = pending ?: return
        pending = null
        if (p.op == RuntimeControl.CONFIG) beginReadback(null, emptyMap(), now, "$reason；结果未知")
        else {
            stopLease()
            message = "$reason；请以重读的实际模式为准，不会自动重发"
        }
    }

    fun acceptResult(result: ControlResult, now: Long) {
        timeout(now)
        val p = pending ?: return
        if (result.token != p.token || result.id != p.id || result.op != p.op || result.code == 1) return
        if (result.code == 0) {
            if (p.op == RuntimeControl.MODE) {
                pending = p.copy(modeAcknowledged = true)
                message = "收到设备结果，正在核对 STM32 实际模式…"
            } else {
                pending = null
                beginReadback(result.revision, p.expected, now, "收到 ACK，正在重新读取两组配置")
            }
        } else {
            pending = null
            val reason = when (result.code) {
                2 -> "设备拒绝：当前模式、状态或保护条件不允许"
                3 -> "设备等待 STM32 确认超时"
                4 -> "设备拒绝：配置 revision 已变更"
                5 -> "设备拒绝：字段或值不合法"
                6 -> "设备忙：有其他操作正在执行"
                else -> "设备会话已失效"
            } + "（详情 ${result.detail}）"
            if (p.op == RuntimeControl.CONFIG) beginReadback(null, emptyMap(), now, reason)
            else { stopLease(); message = reason }
        }
    }

    fun observeMode(mode: DeviceMode?, now: Long) {
        timeout(now)
        val p = pending
        if (p?.modeAcknowledged == true && mode?.confirms(p.target) == true) {
            pending = null
            message = if (p.target == RuntimeControl.IDLE) "STM32 已确认 Idle" else "STM32 已确认助力 · 台架输出禁能"
        } else if (p == null && leaseWanted && mode?.fresh == true &&
            (mode.requested != RuntimeControl.ASSIST || mode.stmResult != RuntimeControl.OK)) {
            stopLease()
            message = "设备已退出手机助力会话，以实际模式为准"
        }
    }

    fun refreshRecovery(now: Long) {
        if (!busy && recoveryBlocked) beginReadback(null, emptyMap(), now, "重新读取设备配置")
    }

    private fun beginReadback(revision: Long?, expected: Map<Int, List<Float>>, now: Long, reason: String) {
        readPair.clear()
        readback = Readback(revision, expected, now + RuntimeControl.READBACK_TIMEOUT_MS, reason)
        readbackEpoch++
        message = if (revision == null) "$reason；正在读取两组配置…" else "$reason…"
    }

    fun acceptReadback(id: Int, result: Config?, now: Long) {
        timeout(now)
        val q = readback ?: return
        if (id != nextReadback || result == null || !result.readable) {
            finishReadback(false, "两组配置回读失败；请刷新或重连，不会自动重发")
            return
        }
        readPair[id] = result
        if (id != Ecp.DESCENT) return
        if (!RuntimeControl.coherent(result.revision, readPair)) {
            finishReadback(false, "上升与下降回读 revision 不一致；请刷新或重连")
        } else if (q.revision == null) {
            finishReadback(true, "${q.reason}；已重读设备当前值，未自动重发")
        } else if (!RuntimeControl.matchesReadback(q.revision, q.expected, readPair)) {
            finishReadback(false, "ACK 与设备回读不一致；未确认生效，请刷新或重连")
        } else {
            finishReadback(true, "两组配置回读一致，已确认生效（仅本次上电）")
        }
    }

    private fun finishReadback(ok: Boolean, text: String) {
        recoveryBlocked = !ok
        readback = null
        readPair.clear()
        message = text
    }
}
