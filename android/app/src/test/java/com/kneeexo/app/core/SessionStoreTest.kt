package com.kneeexo.app.core

import org.junit.Assert.*
import org.junit.Test

class SessionStoreTest {
    @Test fun powerReadsExpireAndNeverCrossDeviceSessions() {
        val store = session()
        val valid = byteArrayOf(1, 13, 5, 0, 0xC0.toByte(), 0x5D, 0, 0)
        assertTrue(store.acceptRead(1, Ecp.POWER, valid, 50))
        assertEquals(24_000L, store.power(2_249)?.millivolts)
        assertNull(store.power(2_250))
        assertTrue(store.acceptRead(1, Ecp.POWER, byteArrayOf(1, 13, 0, 0, 0, 0, 0, 0), 2_300))
        assertNull(store.power(2_300)?.millivolts)
        store.reset(2)
        assertNull(store.power(2_301))
        assertFalse(store.acceptRead(1, Ecp.POWER, valid, 2_302))
        assertNull(store.power(2_302))
    }

    @Test fun replaysPublishedMtu23And247FixturesAndChecksOrderAndDuplicate() {
        val mtu23 = (0..7).map { fixture("notify_23_$it") }
        val expected = Ecp.decodeFrame(Ecp.SYSTEM, fixture("system_status"))
        assertEquals(mtu23.map { it.toList() }, notification(fixture("system_status"), 23, 1023).map { it.toList() })
        val store = session()
        val early = listOf(7, 0, 5, 1, 0, 2, 6, 4)
        early.forEachIndexed { time, index ->
            assertFalse(store.acceptNotify(1, Ecp.SYSTEM, mtu23[index], 23, time.toLong()))
        }
        assertTrue(store.acceptNotify(1, Ecp.SYSTEM, mtu23[3], 23, 8))
        assertEquals(expected, store.frame(Ecp.SYSTEM, 8))
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, mtu23[3], 23, 9))
        assertEquals(1L, store.age(Ecp.SYSTEM, 9))
        assertEquals(0L, store.fragmentDropCount)
        assertEquals(0L, store.malformedCount)

        val mtu247 = session()
        assertTrue(mtu247.acceptNotify(1, Ecp.SYSTEM, fixture("notify_247_0"), 247, 0))
        assertEquals(expected, mtu247.frame(Ecp.SYSTEM, 0))
        assertFalse(mtu247.acceptNotify(1, Ecp.SYSTEM, fixture("system_status"), 247, 1))
        assertEquals(1L, mtu247.malformedCount) // bare Read cannot be accepted as a Notify
    }

    @Test fun countsSplitByCharacteristicAndNegotiatedMtuIncludingTailLength() {
        val store = session()
        val ids = listOf(Ecp.THIGH, Ecp.WAIST, Ecp.MOTOR, Ecp.ASSIST, Ecp.SYSTEM)
        val groups = ids.map { notification(sample(it), 23, 21) }
        assertEquals(listOf(5, 6, 5, 5, 8), groups.map { it.size })
        assertEquals(listOf(20, 12, 12, 16, 16), groups.map { it.last().size })
        for (piece in 0..7) ids.forEachIndexed { i, id ->
            val group = groups[i]
            if (piece < group.size) assertEquals(piece == group.lastIndex, store.acceptNotify(1, id, group[piece], 23, piece.toLong()))
        }
        assertTrue(ids.all { store.frame(it, 8) != null })
        val medium = notification(sample(Ecp.SYSTEM, 101028L, 1014606000L), 64, 22)
        assertEquals(listOf(61, 47), medium.map { it.size })
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, medium[0], 64, 9))
        assertTrue(store.acceptNotify(1, Ecp.SYSTEM, medium[1], 64, 10))
    }

    @Test fun missingConflictingTimedOutAndBadSizedGroupsAreNeverCompleted() {
        val store = session()
        val raw = fixture("system_status")
        val first = notification(raw, 23, 10)
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, first[0], 23, 0))
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, first[2], 23, 1))
        val conflict = first[2].copyOf().apply { this[lastIndex] = 99 }
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, conflict, 23, 2))
        first.forEach { assertFalse(store.acceptNotify(1, Ecp.SYSTEM, it, 23, 3)) }
        assertEquals(1L, store.fragmentDropCount)
        assertEquals(1L, store.malformedCount)

        val missing = notification(raw, 23, 11)
        val next = notification(raw, 23, 12)
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, missing[0], 23, 4))
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, next[0], 23, 5))
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, missing[1], 23, 6))
        assertEquals(2L, store.fragmentDropCount)
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, next[0], 23, 504))
        store.tick(505)
        assertEquals(3L, store.fragmentDropCount)
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, next[1], 23, 506))
        assertNull(store.frame(Ecp.SYSTEM, 507))

        val malformed = notification(raw, 23, 13)
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, malformed[0].apply { this[3] = 7 }, 23, 508))
        val badIndex = notification(raw, 23, 14)
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, badIndex[0].apply { this[2] = 8 }, 23, 509))
        val badLength = notification(raw, 23, 15)
        assertFalse(store.acceptNotify(1, Ecp.SYSTEM, badLength[7].copyOf(15), 23, 510))
        assertEquals(6L, store.fragmentDropCount)
        assertEquals(4L, store.malformedCount)
        assertTrue(store.acceptNotify(1, Ecp.SYSTEM, notification(raw, 247, 16).single(), 247, 511))
    }

    @Test fun generationSwitchDiscardsQueuedCallbacksFramesAndPreviouslyStagedConfigs() {
        val store = session()
        assertTrue(store.acceptRead(1, Ecp.SYSTEM, fixture("system_status"), 5))
        assertTrue(store.acceptRead(1, Ecp.ASCENT, fixture("ascent_config"), 6))
        val old = notification(sample(Ecp.THIGH), 23, 9999)
        assertFalse(store.acceptNotify(1, Ecp.THIGH, old[0], 23, 7))
        store.reset(2)
        assertFalse(store.acceptRead(1, Ecp.SYSTEM, byteArrayOf(), 8))
        assertFalse(store.acceptNotify(1, Ecp.THIGH, old[1], 23, 9))
        assertFalse(store.acceptRead(1, Ecp.DESCENT, fixture("descent_config"), 10))
        assertNull(store.frame(Ecp.SYSTEM, 10))
        assertTrue(store.configs(10).isEmpty())
        assertFalse(store.telemetryFresh(10))
        assertEquals(0L, store.malformedCount)
        assertEquals(0L, store.fragmentDropCount)
        val b = sample(Ecp.THIGH, 2, 10000, revision = 91)
        assertTrue(store.acceptNotify(2, Ecp.THIGH, notification(b, 247, 2).single(), 247, 11))
        assertEquals(91L, store.revision(11))
        store.reset(3)
        assertFalse(store.acceptRead(2, Ecp.THIGH, b, 12))
        assertNull(store.age(Ecp.THIGH, 12))
        assertTrue(store.acceptRead(3, Ecp.SYSTEM, fixture("system_status"), 13))
    }

    @Test fun publishesRevisionMatchedPairOnlyAndClearsItOnRevisionOrCapabilityChange() {
        val store = session()
        val ascent = fixture("ascent_config")
        val descent = fixture("descent_config")
        assertFalse(store.acceptRead(1, Ecp.ASCENT, ascent, 0))
        assertTrue(store.acceptRead(1, Ecp.THIGH, sample(Ecp.THIGH), 1))
        assertTrue(store.configReady(1))
        assertTrue(store.acceptRead(1, Ecp.DESCENT, descent, 2))
        assertTrue(store.configs(2).isEmpty())
        assertTrue(store.acceptRead(1, Ecp.ASCENT, ascent, 3))
        assertEquals(setOf(Ecp.ASCENT, Ecp.DESCENT), store.configs(3).keys)

        val newRevision = 0x0EEA1700L
        assertTrue(store.acceptRead(1, Ecp.WAIST, sample(Ecp.WAIST, 101028L, 1014606000L, newRevision), 4))
        assertNull(store.frame(Ecp.THIGH, 4))
        assertEquals(newRevision, store.revision(4))
        assertFalse(store.acceptRead(1, Ecp.MOTOR, sample(Ecp.MOTOR), 5)) // old cross-characteristic frame
        assertFalse(store.acceptRead(1, Ecp.DESCENT, descent, 6))
        assertTrue(store.acceptRead(1, Ecp.ASCENT, fixture("bench_ascent_after_change"), 7))
        assertTrue(store.configs(7).isEmpty())
        val updatedDescent = descent.copyOf().apply { littleEndian().putInt(8, newRevision.toInt()) }
        assertTrue(store.acceptRead(1, Ecp.DESCENT, updatedDescent, 8))
        assertEquals(2, store.configs(8).size)

        // Availability may change between snapshots of the same STM32 sample.
        assertTrue(store.acceptRead(1, Ecp.WAIST, sample(Ecp.WAIST, 101028L, 1014606000L, newRevision, flags = 1), 9))
        assertFalse(store.configReady(9))
        assertTrue(store.configs(9).isEmpty())
        assertFalse(store.acceptRead(1, Ecp.DESCENT, updatedDescent, 10))
        assertTrue(store.acceptRead(1, Ecp.WAIST, sample(Ecp.WAIST, 101028L, 1014606000L, newRevision), 11))
        assertTrue(store.configReady(11))
        assertTrue(store.configs(11).isEmpty())
    }

    @Test fun firmwareStaleFlagClearsStreamsEvenThoughSystemStaysReadableAndRecoveryMustAdvance() {
        val store = session()
        val current = fixture("system_status")
        assertTrue(store.acceptRead(1, Ecp.SYSTEM, current, 0))
        assertTrue(store.acceptRead(1, Ecp.ASSIST, sample(Ecp.ASSIST), 1))
        assertTrue(store.acceptRead(1, Ecp.ASCENT, fixture("ascent_config"), 2))
        assertTrue(store.acceptRead(1, Ecp.DESCENT, fixture("descent_config"), 3))
        val stale = current.copyOf().apply { this[2] = 0; fill(0, 20, 28); fill(0, 68) }
        assertTrue(store.acceptRead(1, Ecp.SYSTEM, stale, 251))
        assertNotNull(store.frame(Ecp.SYSTEM, 251))
        assertTrue(store.systemDiagnosticsFresh(251))
        assertFalse(store.systemStatusFresh(251))
        assertNull(store.frame(Ecp.ASSIST, 251))
        assertEquals(250L, store.age(Ecp.ASSIST, 251))
        assertFalse(store.telemetryFresh(251))
        assertNull(store.revision(251))
        assertTrue(store.configs(251).isEmpty())
        assertFalse(store.acceptRead(1, Ecp.ASSIST, sample(Ecp.ASSIST), 252))
        assertFalse(store.acceptRead(1, Ecp.SYSTEM, current, 253)) // delayed Read cannot undo wire-stale
        assertFalse(store.telemetryFresh(253))
        assertTrue(store.acceptRead(1, Ecp.ASSIST, sample(Ecp.ASSIST, 101028L, 1014606000L), 254))
        assertTrue(store.telemetryFresh(254))
        assertFalse(store.acceptRead(1, Ecp.THIGH, sample(Ecp.THIGH), 255))
        assertFalse(store.acceptRead(1, Ecp.SYSTEM, stale, 256))
        assertTrue(store.telemetryFresh(256))
        assertFalse(store.systemStatusFresh(256)) // No current-epoch STM32 diagnostics yet.
        assertTrue(store.configs(256).isEmpty())
    }

    @Test fun independentAppTimeoutsDoNotRefreshFromDuplicateTelemetry() {
        val store = session()
        val thigh = sample(Ecp.THIGH)
        assertTrue(store.acceptRead(1, Ecp.THIGH, thigh, 100))
        assertFalse(store.acceptRead(1, Ecp.THIGH, thigh, 1_000))
        assertNotNull(store.frame(Ecp.THIGH, 1_299))
        assertNull(store.frame(Ecp.THIGH, 1_300))
        assertFalse(store.telemetryFresh(1_300))
        assertFalse(store.acceptRead(1, Ecp.THIGH, thigh, 1_301))
        assertTrue(store.acceptRead(1, Ecp.THIGH, sample(Ecp.THIGH, 101028, 1014606000), 1_302))
        assertTrue(store.telemetryFresh(1_302))

        val another = session()
        assertTrue(another.acceptRead(1, Ecp.THIGH, thigh, 0))
        assertTrue(another.acceptRead(1, Ecp.SYSTEM, fixture("system_status"), 1_100))
        assertTrue(another.telemetryFresh(2_499))
        assertFalse(another.telemetryFresh(2_500)) // System observed the same device sample, not a newer one.
        assertTrue(another.systemDiagnosticsFresh(2_500))
        assertFalse(another.systemStatusFresh(2_500))
        assertFalse(another.systemDiagnosticsFresh(3_600))
        assertNotNull(another.frame(Ecp.SYSTEM, 3_600))
    }

    @Test fun appIgnoresDelayedReadsAndHandlesDeviceResetAndU32Wrap() {
        val store = session()
        val old = sample(Ecp.THIGH, 11000, 110_000_000)
        assertTrue(store.acceptRead(1, Ecp.THIGH, old, 0))
        assertTrue(store.acceptRead(1, Ecp.DESCENT, fixture("descent_config"), 1))
        assertFalse(store.acceptRead(1, Ecp.THIGH, sample(Ecp.THIGH, 10999, 109_990_000), 10))
        // A nearby older snapshot on a separate char is independently useful.
        assertTrue(store.acceptRead(1, Ecp.WAIST, sample(Ecp.WAIST, 10999, 109_990_000), 11))
        assertEquals(11000L, store.frame(Ecp.THIGH, 11)?.sequence)
        assertEquals(10999L, store.frame(Ecp.WAIST, 11)?.sequence)
        val reset = sample(Ecp.THIGH, 1, 10000)
        assertFalse(store.acceptNotify(1, Ecp.THIGH, notification(reset, 247, 0xFFFF_FFFFL).single(), 247, 30))
        assertEquals(11000L, store.frame(Ecp.THIGH, 30)?.sequence)
        val confirmed = sample(Ecp.THIGH, 2, 20000)
        assertTrue(store.acceptNotify(1, Ecp.THIGH, notification(confirmed, 247, 0).single(), 247, 40))
        assertEquals(2L, store.frame(Ecp.THIGH, 40)?.sequence)
        assertNull(store.frame(Ecp.WAIST, 40))
        assertFalse(store.acceptRead(1, Ecp.THIGH, old, 41))
        assertTrue(store.acceptRead(1, Ecp.ASCENT, fixture("ascent_config"), 42))
        assertTrue(store.configs(42).isEmpty())

        val wrap = session()
        assertTrue(wrap.acceptRead(1, Ecp.MOTOR, sample(Ecp.MOTOR, 0xFFFF_FFFFL, 30000), 0))
        assertTrue(wrap.acceptRead(1, Ecp.MOTOR, sample(Ecp.MOTOR, 0, 40000), 1))
        assertEquals(0L, wrap.frame(Ecp.MOTOR, 1)?.sequence)
        assertFalse(wrap.acceptRead(1, Ecp.MOTOR, sample(Ecp.MOTOR, 0xFFFF_FFFFL, 30000), 2))
    }

    @Test fun shortUptimeResetIsDetectedWithinFirmwareFreshnessWindowByNotifyOrder() {
        val store = session()
        fun notify(seq: Long, id: Long, now: Long): Boolean = store.acceptNotify(
            1, Ecp.MOTOR, notification(sample(Ecp.MOTOR, seq, seq * 10000), 247, id).single(), 247, now,
        )
        assertTrue(notify(10, 10, 0))
        assertFalse(notify(1, 11, 10))
        assertTrue(notify(2, 12, 20))
        assertEquals(2L, store.frame(Ecp.MOTOR, 20)?.sequence)
        assertFalse(store.acceptRead(1, Ecp.MOTOR, sample(Ecp.MOTOR, 10, 100000), 21))
        assertTrue(notify(3, 13, 30))
        assertEquals(3L, store.frame(Ecp.MOTOR, 30)?.sequence)
    }

    private fun session() = SessionStore().apply { reset(1) }
}
