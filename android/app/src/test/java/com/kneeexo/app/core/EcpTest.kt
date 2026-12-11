package com.kneeexo.app.core

import java.util.Properties
import org.junit.Assert.*
import org.junit.Test

class EcpTest {
    @Test fun powerStatusParsesRuntimeCurrentSnapshots() {
        val healthy = byteArrayOf(1, 13, 5, 0, 0xC0.toByte(), 0x5D, 0, 0)
        assertEquals(PowerStatus(true, 24_000, false), Ecp.decodePower(healthy))
        val latched = byteArrayOf(1, 13, 7, 0, 0x28, 0x55, 0, 0)
        assertEquals(PowerStatus(true, 21_800, true), Ecp.decodePower(latched))
        assertEquals(PowerStatus(true, null, true), Ecp.decodePower(byteArrayOf(1, 13, 6, 0, 0, 0, 0, 0)))
        assertEquals(PowerStatus(false, null, false), Ecp.decodePower(byteArrayOf(1, 13, 0, 0, 0, 0, 0, 0)))
        assertNull(Ecp.decodePower(healthy.copyOf(7)))
        assertNull(Ecp.decodePower(healthy.copyOf().apply { this[2] = 1 }))
        assertNull(Ecp.decodePower(healthy.copyOf().apply { this[2] = 4 }))
        assertNull(Ecp.decodePower(healthy.copyOf().apply { this[3] = 1 }))
    }

    @Test fun handoffConfigPairMatchesReadOnlyRevisionAndValues() {
        val ascent = requireNotNull(Ecp.decodeConfig(Ecp.ASCENT, fixture("ascent_config")))
        val descent = requireNotNull(Ecp.decodeConfig(Ecp.DESCENT, fixture("descent_config")))
        for (config in listOf(ascent, descent)) {
            assertEquals(0x76E9990BL, config.revision)
            assertEquals(0xFF, config.supportedMask)
            assertEquals(0, config.writableMask)
            assertEquals(1, config.permissions)
            assertEquals(0, RuntimeControl.usableMask(null, config))
            assertFalse(config.mismatch)
        }
        assertEquals(listOf(0.20f, 0.006f, 0f, 1f, 0f, 0.35f, 0.1f, 0.08f), (0..7).map(ascent::validValue))
        assertEquals(listOf(0f, 0.1f, 0f, 1f, 0f, 0.5f, 0.1f, 0.08f), (0..7).map(descent::validValue))
    }

    @Test fun nrfBenchConfigLogsKeepWriteMetadataButNeverEnableWrites() {
        val before = requireNotNull(Ecp.decodeConfig(Ecp.ASCENT, fixture("bench_ascent")))
        val after = requireNotNull(Ecp.decodeConfig(Ecp.ASCENT, fixture("bench_ascent_after_change")))
        assertEquals(0x11B99E61L, before.revision)
        assertEquals(0x0EEA1700L, after.revision)
        assertEquals(0xFF, before.supportedMask)
        assertEquals(8, before.writableMask)
        assertEquals(3, before.permissions)
        assertEquals(0, RuntimeControl.usableMask(null, before))
        assertEquals(0, RuntimeControl.usableMask(null, after))
        assertEquals(1f, before.validValue(3)!!, 0f)
        assertEquals(0.9f, after.validValue(3)!!, 0f)
        assertEquals(before.values, after.values.toMutableList().apply { set(3, 1f) })
    }

    @Test fun systemLayoutAndAppMetadataAreDifferentFromTheUartEnvelope() {
        val system = requireNotNull(Ecp.decodeFrame(Ecp.SYSTEM, fixture("system_status")))
        assertEquals(7, system.flags)
        assertEquals(101027L, system.sequence)
        assertEquals(1014596000L, system.timestampUs)
        assertEquals(0x76E9990BL, system.revision)
        assertEquals(0, system.terrain)
        assertTrue(system.assistEnabled)
        assertEquals(0xFCFF, system.faultMask)
        assertTrue(system.systemStatusFresh)
        assertTrue(system.systemAssistEnabled)
        assertEquals(0xFCFF, system.systemFaultMask)
        // The STM32 UART SYSTEM_STATUS sequence is not carried in the BLE value.
        assertEquals(listOf(6007L, 0, 0, 0, 100000, 0, 0, 0, 0, 0, 776, 41, 0, 0), system.counters)
        assertTrue(system.values.isEmpty())
        val stale = requireNotNull(Ecp.decodeFrame(Ecp.SYSTEM, fixture("system_status").apply { this[2] = 0 }))
        assertFalse(stale.telemetryFresh)
        assertFalse(stale.systemStatusFresh)
        assertEquals(system.counters.take(10), stale.counters.take(10))
        assertEquals(List(4) { 0L }, stale.counters.drop(10))
    }

    @Test fun malformedLayoutIsRejectedWithoutReadingPastEnd() {
        val system = fixture("system_status")
        assertNull(Ecp.decodeFrame(Ecp.SYSTEM, system.copyOf(91)))
        assertNull(Ecp.decodeFrame(Ecp.SYSTEM, system.copyOf(93)))
        assertNull(Ecp.decodeFrame(Ecp.THIGH, system))
        assertNull(Ecp.decodeFrame(Ecp.ASCENT, system))
        assertNull(Ecp.decodeFrame(Ecp.SYSTEM, system.copyOf().apply { this[0] = 2 }))
        assertNull(Ecp.decodeFrame(Ecp.SYSTEM, system.copyOf().apply { this[1] = 1 }))
        assertNull(Ecp.decodeFrame(Ecp.SYSTEM, system.copyOf().apply { this[2] = 4 }))
        assertNull(Ecp.decodeFrame(Ecp.SYSTEM, system.copyOf().apply { this[3] = 19 }))
        assertNull(Ecp.decodeFrame(Ecp.SYSTEM, system.copyOf().apply { this[20] = 4 }))
        val ascent = fixture("ascent_config")
        assertNull(Ecp.decodeConfig(Ecp.DESCENT, ascent))
        assertNull(Ecp.decodeConfig(Ecp.ASCENT, ascent.copyOf(43)))
        assertNull(Ecp.decodeConfig(Ecp.ASCENT, ascent.copyOf().apply { this[0] = 2 }))
        assertNull(Ecp.decodeConfig(Ecp.ASCENT, ascent.copyOf().apply { this[7] = 1 }))
    }

    @Test fun masksAndFiniteChecksFollowEachCharacteristicFieldOrder() {
        val thigh = decodeSample(Ecp.THIGH, 0x01)
        assertEquals(listOf(0.25f, 1.25f, 2.25f, 3.25f, null, null, null, null), thigh.validValues())
        val waist = decodeSample(Ecp.WAIST, 0x08)
        assertEquals(List(6) { null } + listOf(6.25f, 7.25f, 8.25f), waist.validValues())
        val motor = decodeSample(Ecp.MOTOR, (1 shl 6) or (1 shl 5))
        assertEquals(listOf(null, null, 2.25f, 3.25f, 4.25f, null), motor.validValues())
        val assist = decodeSample(Ecp.ASSIST, (1 shl 10) or (1 shl 9))
        assertEquals(listOf(0.25f, null, 2.25f, 3.25f, null, 5.25f, 6.25f), assist.validValues())
        val damaged = sample(Ecp.ASSIST).apply {
            this[22] = 0
            littleEndian().putFloat(28 + 2 * 4, Float.NaN).putFloat(28 + 4 * 4, Float.POSITIVE_INFINITY)
        }
        val gated = requireNotNull(Ecp.decodeFrame(Ecp.ASSIST, damaged))
        assertNull(gated.validValue(2))
        assertNull(gated.validValue(4))
        assertNull(gated.validValue(6))
        assertNull(gated.validValue(-1))
        assertNull(gated.validValue(7))
        val configBytes = fixture("ascent_config").apply {
            this[2] = 9
            this[5] = 1
            littleEndian().putFloat(12, Float.NEGATIVE_INFINITY)
        }
        val config = requireNotNull(Ecp.decodeConfig(Ecp.ASCENT, configBytes))
        assertTrue(config.mismatch)
        assertNull(config.validValue(0))
        assertNull(config.validValue(1))
        assertEquals(1f, config.validValue(3)!!, 0f)
        val unreadable = requireNotNull(Ecp.decodeConfig(Ecp.ASCENT, configBytes.apply { this[4] = 2 }))
        assertFalse(unreadable.readable)
        assertNull(unreadable.validValue(3))
    }

    @Test fun u32AndU64WireValuesAreNotLostOrSignExtendedIncorrectly() {
        val raw = fixture("system_status")
        raw.littleEndian().putInt(4, -1).putLong(8, Long.MIN_VALUE).putInt(16, -2).putInt(28, -3)
        val system = requireNotNull(Ecp.decodeFrame(Ecp.SYSTEM, raw))
        assertEquals(0xFFFF_FFFFL, system.sequence)
        assertEquals(Long.MIN_VALUE, system.timestampUs)
        assertEquals(0xFFFF_FFFEL, system.revision)
        assertEquals(0xFFFF_FFFDL, system.counters.first())
    }

    private fun Frame.validValues() = values.indices.map(::validValue)
    private fun decodeSample(id: Int, validMask: Int): Frame = requireNotNull(Ecp.decodeFrame(id, sample(id, validMask = validMask)))
}

internal const val FIXTURE_REVISION = 0x76E9990BL
private val fixtures by lazy {
    Properties().apply {
        requireNotNull(EcpTest::class.java.getResourceAsStream("/gatt-fixtures.properties")).use { load(it) }
    }
}

internal fun fixture(name: String): ByteArray = requireNotNull(fixtures.getProperty(name))
    .split(' ').map { it.toInt(16).toByte() }.toByteArray()

internal fun sample(
    id: Int,
    sequence: Long = 101027L,
    timestamp: Long = 1014596000L,
    revision: Long = FIXTURE_REVISION,
    flags: Int = 7,
    validMask: Int = 0xFFF,
): ByteArray {
    val bytes = ByteArray(when (id) {
        Ecp.THIGH -> 60
        Ecp.WAIST -> 64
        Ecp.MOTOR -> 52
        Ecp.ASSIST -> 56
        Ecp.SYSTEM -> 92
        else -> error("Not a frame characteristic: $id")
    })
    val b = bytes.littleEndian()
    b.put(0, 1).put(1, id.toByte()).put(2, flags.toByte()).put(3, 20)
    b.putInt(4, sequence.toInt()).putLong(8, timestamp).putInt(16, revision.toInt())
    if (flags and Ecp.FLAG_TELEMETRY_FRESH != 0) {
        b.put(20, 2).put(21, 1).put(22, 1).put(23, 1).putShort(24, validMask.toShort())
    }
    if (id != Ecp.SYSTEM) repeat((bytes.size - 28) / 4) { b.putFloat(28 + 4 * it, it + 0.25f) }
    return bytes
}

internal fun notification(value: ByteArray, mtu: Int, number: Long): List<ByteArray> {
    val chunk = mtu - 11
    val count = (value.size + chunk - 1) / chunk
    return (0 until count).map { index ->
        val offset = index * chunk
        val length = minOf(chunk, value.size - offset)
        ByteArray(8 + length).also { bytes ->
            bytes.littleEndian().put(0, 1).put(1, value[1]).put(2, index.toByte())
                .put(3, count.toByte()).putInt(4, number.toInt())
            value.copyInto(bytes, 8, offset, offset + length)
        }
    }
}
