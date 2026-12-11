package com.kneeexo.app.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Independent from legacy 0208/0209 (simulation). Unknown capabilities fail closed. */
object RuntimeControl {
    const val STATUS = 12
    const val CAP = 14
    const val COMMAND = 15
    const val RESULT = 16
    const val MODE = 1
    const val CONFIG = 2
    const val KEEPALIVE = 3
    const val IDLE = 0
    const val ASSIST = 2
    const val OK = 1 // STM32 mode result, not the BLE result code
    const val MTU = 27
    const val WINDOW_MASK = 0x30
    const val PROTECTION_MASK = 0x8f00
    const val POLL_MS = 300L
    const val STATUS_FRESH_MS = 650L
    const val ACK_TIMEOUT_MS = 2_700L
    const val READBACK_TIMEOUT_MS = 3_500L
    const val KEEPALIVE_MS = 500L
    const val LEASE_MS = 2_000

    fun status(bytes: ByteArray): DeviceMode? {
        if (bytes.size != 44) return null
        val b = bytes.littleEndian()
        val flags = b.u8(2)
        val requested = b.u8(4)
        val actual = b.u8(5)
        val result = b.u8(6)
        val fresh = flags and 1 != 0
        val confirmed = flags and 2 != 0
        if (b.u8(0) != 1 || b.u8(1) != STATUS || flags and 0xf0 != 0 ||
            requested !in 0..2 || result !in 0..3 || (fresh && actual !in 0..2) ||
            (!fresh && (actual != 255 || confirmed)) || (confirmed && (actual != requested || result != OK))) return null
        return DeviceMode(fresh, confirmed, requested, actual, result)
    }

    fun capabilities(bytes: ByteArray): ControlCapabilities? {
        if (bytes.size != 16) return null
        val b = bytes.littleEndian()
        val token = b.u32(4)
        val mask = b.u8(8)
        return if (b.u8(0) == 1 && b.u8(1) == CAP && b.u8(2) == 7 && b.u8(3) == MTU &&
            token != 0L && mask and WINDOW_MASK == mask && b.u8(9) == 0 && b.u8(10) == 1 &&
            b.u8(11) == 0 && b.u16(12) == LEASE_MS && b.u16(14) == 0) ControlCapabilities(token, mask) else null
    }

    fun result(bytes: ByteArray): ControlResult? {
        if (bytes.size != 20) return null
        val b = bytes.littleEndian()
        val op = b.u8(2)
        val code = b.u8(3)
        val token = b.u32(4)
        val id = b.u32(8)
        if (b.u8(0) != 1 || b.u8(1) != RESULT || op !in MODE..CONFIG || code !in 0..7 ||
            token == 0L || id == 0L || (17..19).any { b.u8(it) != 0 }) return null
        return ControlResult(op, code, token, id, b.u32(12), b.u8(16))
    }

    fun authorized(cap: ControlCapabilities?, mtu: Int): Boolean = cap != null && mtu >= MTU

    fun allowsMode(mode: DeviceMode?, target: Int, noFault: Boolean): Boolean = when (target) {
        ASSIST -> mode?.idle == true && noFault
        IDLE -> mode?.fresh == true && !mode.idle
        else -> false
    }

    fun allowsConfig(mode: DeviceMode?, noFault: Boolean, cap: ControlCapabilities?, revision: Long?, configs: Map<Int, Config>): Boolean =
        mode?.idle == true && noFault && coherent(revision, configs) && usableMask(cap, configs[Ecp.ASCENT]) != 0 &&
            configs.values.all { c -> !c.mismatch && (0..7).all { c.validValue(it) != null } } &&
            configs[Ecp.DESCENT]?.validValue(0) == 0f

    fun usableMask(cap: ControlCapabilities?, config: Config?): Int =
        if (cap == null || config == null || config.id != Ecp.ASCENT || !config.readable || config.mismatch ||
            config.permissions and Ecp.PERMISSION_WRITE == 0) 0
        else config.writableMask and config.supportedMask and cap.ascentMask and WINDOW_MASK

    fun modeCommand(token: Long, id: Long, target: Int): ByteArray =
        header(12, MODE, target, 0, token, id).array()

    fun keepalive(token: Long, id: Long): ByteArray = header(12, KEEPALIVE, 0, 0, token, id).array()

    fun configCommand(token: Long, id: Long, revision: Long, patch: WindowPatch): ByteArray =
        header(24, CONFIG, 2, patch.mask, token, id).putInt(revision.toInt())
            .putFloat(if (patch.mask and 0x10 != 0) patch.start else 0f)
            .putFloat(if (patch.mask and 0x20 != 0) patch.end else 0f).array()

    private fun header(size: Int, op: Int, arg: Int, mask: Int, token: Long, id: Long) =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).put(1).put(op.toByte()).put(arg.toByte())
            .put(mask.toByte()).putInt(token.toInt()).putInt(id.toInt())

    data class Edit(val patch: WindowPatch?, val errors: Map<Int, String>, val combinedError: String?)
    private val decimal = Regex("[+-]?(?:[0-9]{1,3}(?:\\.[0-9]{1,9})?|\\.[0-9]{1,9})")

    /** Ruleset 1: use the existing RuntimeCurrent KVPC window acceptance bounds, not the TEA envelope. */
    fun validate(config: Config?, mask: Int, inputs: Map<Int, String>): Edit {
        if (config == null || config.mismatch || !config.readable || config.id != Ecp.ASCENT ||
            (4..6).any { config.validValue(it) == null }) return Edit(null, emptyMap(), "设备窗口值不可用")
        val errors = mutableMapOf<Int, String>()
        val values = (4..6).associateWith { checkNotNull(config.validValue(it)) }.toMutableMap()
        var changed = 0
        for ((field, text) in inputs) {
            if (field !in 4..5 || mask and (1 shl field) == 0) {
                errors[field] = "此字段不可写"
                continue
            }
            val value = text.takeIf(decimal::matches)?.toDoubleOrNull()
            val f = value?.toFloat()
            val min = if (field == 4) -.08 else .24
            val max = if (field == 4) .15 else .48
            when {
                value == null || f == null || !f.isFinite() -> errors[field] = "请输入有限小数（小数点用 .，最多 9 位小数）"
                f == values[field] -> Unit // unchanged device value was not submitted
                value <= min || value >= max || f <= min.toFloat() || f >= max.toFloat() ->
                    errors[field] = "必须严格大于 $min 且小于 $max"
                else -> { values[field] = f; changed = changed or (1 shl field) }
            }
        }
        val start = values.getValue(4)
        val end = values.getValue(5)
        val width = values.getValue(6)
        val combo = when {
            !(start < end && width > 0f && width < end - start) -> "要求起点 < 终点，且 0 < 退出宽度 < 终点 − 起点"
            !(start > -.08f && start < .15f && end > .24f && end < .48f) -> "合并后的起点或终点超出台架允许范围"
            else -> null
        }
        val patch = WindowPatch(changed, start, end).takeIf { changed != 0 && errors.isEmpty() && combo == null }
        return Edit(patch, errors, combo)
    }

    fun coherent(revision: Long?, configs: Map<Int, Config>): Boolean = revision != null &&
        listOf(Ecp.ASCENT, Ecp.DESCENT).all { configs[it]?.let { c -> c.revision == revision && c.readable } == true }

    fun matchesReadback(revision: Long, expected: Map<Int, List<Float>>, actual: Map<Int, Config>): Boolean =
        coherent(revision, actual) && listOf(Ecp.ASCENT, Ecp.DESCENT).all { id ->
            val read = actual[id] ?: return@all false
            val expectedValues = expected[id] ?: return@all false
            !read.mismatch && read.values.size == expectedValues.size && expectedValues.indices.all { i ->
                val value = read.validValue(i)
                value != null && value == expectedValues[i]
            }
        }
}

data class DeviceMode(val fresh: Boolean, val confirmed: Boolean, val requested: Int, val actual: Int, val stmResult: Int) {
    val idle: Boolean get() = confirms(RuntimeControl.IDLE)
    fun confirms(target: Int): Boolean = fresh && confirmed && requested == target && actual == target && stmResult == RuntimeControl.OK
}
data class ControlCapabilities(val token: Long, val ascentMask: Int)
data class ControlResult(val op: Int, val code: Int, val token: Long, val id: Long, val revision: Long, val detail: Int)
data class WindowPatch(val mask: Int, val start: Float, val end: Float)
