package com.kneeexo.app.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

/** The ECP-V1 GATT values, not the UART envelope. All offsets are byte offsets. */
object Ecp {
    const val THIGH = 1
    const val WAIST = 2
    const val MOTOR = 3
    const val ASSIST = 4
    const val ASCENT = 5
    const val DESCENT = 6
    const val SYSTEM = 7
    const val POWER = 13

    const val FLAG_TELEMETRY_FRESH = 1
    const val FLAG_CONFIG_AVAILABLE = 2
    const val FLAG_SYSTEM_STATUS_FRESH = 4
    const val PERMISSION_READ = 1
    const val PERMISSION_WRITE = 2
    internal const val VERSION = 1
    internal const val FRAGMENT_HEADER_SIZE = 8
    private const val FRAME_HEADER_SIZE = 20
    private const val CONFIG_SIZE = 44

    internal fun frameSize(id: Int): Int? = when (id) {
        THIGH -> 60
        WAIST -> 64
        MOTOR -> 52
        ASSIST -> 56
        SYSTEM -> 92
        else -> null
    }

    fun decodeFrame(id: Int, bytes: ByteArray): Frame? {
        val size = frameSize(id) ?: return null
        if (bytes.size != size) return null
        val b = bytes.littleEndian()
        if (b.u8(0) != VERSION || b.u8(1) != id || b.u8(3) != FRAME_HEADER_SIZE) return null
        val flags = b.u8(2)
        if (flags and 7 != flags || (flags != 0 && flags and FLAG_TELEMETRY_FRESH == 0)) return null
        val telemetry = if (flags and FLAG_TELEMETRY_FRESH != 0) {
            b.state(20) ?: return null
        } else {
            State()
        }
        val system = if (id == SYSTEM && flags and FLAG_SYSTEM_STATUS_FRESH != 0) {
            b.state(68) ?: return null
        } else {
            State()
        }
        val counters = if (id == SYSTEM) immutableList(14) { i ->
            when {
                i < 10 -> b.u32(28 + 4 * i)
                flags and FLAG_SYSTEM_STATUS_FRESH != 0 -> b.u32(76 + 4 * (i - 10))
                else -> 0L
            }
        } else emptyList()
        return Frame(
            id, flags, b.u32(4), b.getLong(8), b.u32(16),
            telemetry.terrain, telemetry.event, telemetry.terrainValid, telemetry.assistEnabled,
            telemetry.validMask, telemetry.faultMask,
            if (id == SYSTEM) emptyList() else immutableList((size - 28) / 4) { b.getFloat(28 + 4 * it) },
            counters, system.terrain, system.event, system.terrainValid, system.assistEnabled,
            system.validMask, system.faultMask,
        )
    }

    fun decodeConfig(id: Int, bytes: ByteArray): Config? {
        val terrain = when (id) {
            ASCENT -> 2
            DESCENT -> 3
            else -> return null
        }
        if (bytes.size != CONFIG_SIZE) return null
        val b = bytes.littleEndian()
        if (b.u8(0) != VERSION || b.u8(1) != terrain || b.u8(5) > 1 || b.u16(6) != 0) return null
        // Keep the wire capability metadata, including M2C bit 1/WRITE, Control authorization additionally requires the independent Runtime control service capability.
        return Config(id, b.u32(8), b.u8(2), b.u8(3), b.u8(4), b.u8(5) != 0,
            immutableList(8) { b.getFloat(12 + 4 * it) })
    }

    fun decodePower(bytes: ByteArray): PowerStatus? {
        if (bytes.size != 8) return null
        val b = bytes.littleEndian()
        if (b.u8(0) != VERSION || b.u8(1) != POWER || b.u8(3) != 0) return null
        val flags = b.u8(2)
        val fresh = flags and 4 != 0
        val valid = flags and 1 != 0
        val millivolts = b.u32(4)
        if (flags and 7 != flags || (!fresh && flags != 0) || (!valid && millivolts != 0L)) return null
        return PowerStatus(fresh, millivolts.takeIf { valid }, flags and 2 != 0)
    }

    private data class State(
        val terrain: Int = 0,
        val event: Int = 0,
        val terrainValid: Boolean = false,
        val assistEnabled: Boolean = false,
        val validMask: Int = 0,
        val faultMask: Int = 0,
    )

    private fun ByteBuffer.state(offset: Int): State? {
        val terrain = u8(offset)
        val event = u8(offset + 1)
        val terrainValid = u8(offset + 2)
        val assistEnabled = u8(offset + 3)
        val validMask = u16(offset + 4)
        if (terrain > 3 || event > 3 || terrainValid > 1 || assistEnabled > 1 || validMask > 0x0FFF) return null
        return State(terrain, event, terrainValid != 0, assistEnabled != 0, validMask, u16(offset + 6))
    }
}

data class PowerStatus(val frameFresh: Boolean, val millivolts: Long?, val undervoltageLatched: Boolean)

/** u32 fields are widened losslessly. Timestamp retains the u64 bit pattern in a Long. */
data class Frame(
    val id: Int,
    val flags: Int,
    val sequence: Long,
    val timestampUs: Long,
    val revision: Long,
    val terrain: Int,
    val terrainEvent: Int,
    val terrainValid: Boolean,
    val assistEnabled: Boolean,
    val validMask: Int,
    val faultMask: Int,
    val values: List<Float>,
    /** SYSTEM only: ten ESP32 counters, then four STM32 counters. */
    val counters: List<Long>,
    val systemTerrain: Int = 0,
    val systemTerrainEvent: Int = 0,
    val systemTerrainValid: Boolean = false,
    val systemAssistEnabled: Boolean = false,
    val systemValidMask: Int = 0,
    val systemFaultMask: Int = 0,
) {
    val telemetryFresh: Boolean get() = flags and Ecp.FLAG_TELEMETRY_FRESH != 0
    val configAvailable: Boolean get() = flags and Ecp.FLAG_CONFIG_AVAILABLE != 0
    val systemStatusFresh: Boolean get() = flags and Ecp.FLAG_SYSTEM_STATUS_FRESH != 0

    /** Apply source validity and a finite-value check; [values] are raw and are not for display. */
    fun validValue(index: Int): Float? {
        if (!telemetryFresh) return null
        val value = values.getOrNull(index)?.takeIf { it.isFinite() } ?: return null
        val bit = when (id) {
            Ecp.THIGH -> if (index < 4) 0 else 1
            Ecp.WAIST -> if (index < 6) 2 else 3
            Ecp.MOTOR -> when (index) {
                0, 1 -> 4
                2 -> 6
                3, 4 -> 5
                else -> 7
            }
            Ecp.ASSIST -> when (index) {
                0 -> 10
                1 -> 11
                // Target torque is a controller setpoint; it does not have a validity bit.
                2, 3 -> return value
                4 -> 8
                5 -> 9
                6 -> return value.takeIf { terrainValid }
                else -> return null
            }
            else -> return null
        }
        return value.takeIf { validMask and (1 shl bit) != 0 }
    }
}

data class Config(
    val id: Int,
    val revision: Long,
    val supportedMask: Int,
    /** Wire-reported only; legacy/simulator metadata cannot authorize Runtime writes. */
    val writableMask: Int,
    val permissions: Int,
    val mismatch: Boolean,
    val values: List<Float>,
) {
    val readable: Boolean get() = permissions and Ecp.PERMISSION_READ != 0

    fun validValue(index: Int): Float? {
        val value = values.getOrNull(index) ?: return null
        return value.takeIf { readable && supportedMask and (1 shl index) != 0 && it.isFinite() }
    }
}

internal fun ByteArray.littleEndian(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
internal fun ByteBuffer.u8(offset: Int): Int = get(offset).toInt() and 0xFF
internal fun ByteBuffer.u16(offset: Int): Int = getShort(offset).toInt() and 0xFFFF
internal fun ByteBuffer.u32(offset: Int): Long = getInt(offset).toLong() and 0xFFFFFFFFL
private fun <T> immutableList(size: Int, value: (Int) -> T): List<T> = Collections.unmodifiableList(List(size, value))
