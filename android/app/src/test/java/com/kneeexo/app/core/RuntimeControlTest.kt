package com.kneeexo.app.core

import org.junit.Assert.*
import org.junit.Test

class RuntimeControlTest {
    private val token = 0x88776655L
    private val revision = 0xf0c0a001L
    private fun config(id: Int, rev: Long = revision, mask: Int = if (id == Ecp.ASCENT) 0x30 else 0) = Config(
        id, rev, 0xff, mask, if (mask == 0) 1 else 3, false,
        if (id == Ecp.ASCENT) listOf(.2f, .006f, 0f, 1f, -.02f, .35f, .1f, .08f)
        else listOf(0f, .1f, 0f, 1f, .05f, .56f, .1f, .08f),
    )
    private val idle = DeviceMode(true, true, 0, 0, 1)
    private val assist = DeviceMode(true, true, 2, 2, 1)
    private fun s() = ControlSession().apply { capability = ControlCapabilities(token, 0x30) }
    private fun pair() = listOf(Ecp.ASCENT, Ecp.DESCENT).associateWith { config(it) }

    @Test fun capabilityRequiresVersionMtuRulesetInhibitAndIndependentToken() {
        val bytes = hex("010e071b5566778830000100d0070000")
        assertEquals(ControlCapabilities(token, 0x30), RuntimeControl.capabilities(bytes))
        for (at in listOf(0, 1, 2, 3, 9, 10, 11, 12, 14)) {
            assertNull(RuntimeControl.capabilities(bytes.copyOf().apply { this[at] = 42 }))
        }
        assertNull(RuntimeControl.capabilities(bytes.copyOf().apply { fill(0, 4, 8) }))
        assertEquals(0, RuntimeControl.usableMask(null, config(Ecp.ASCENT)))
        assertEquals(0, RuntimeControl.usableMask(ControlCapabilities(token, 0x30), config(Ecp.DESCENT, mask = 255)))
        assertEquals(0x10, RuntimeControl.usableMask(ControlCapabilities(token, 0x30), config(Ecp.ASCENT, mask = 0x11)))
        assertEquals(0, RuntimeControl.usableMask(ControlCapabilities(token, 0x30), config(Ecp.ASCENT).copy(permissions = 1)))
    }

    @Test fun codecAcceptsOnlyAuthoritativeFreshModeAndLittleEndianCommand() {
        val raw = ByteArray(44).apply { this[0] = 1; this[1] = 12; this[2] = 3; this[6] = 1 }
        assertEquals(idle, RuntimeControl.status(raw))
        assertNull(RuntimeControl.status(raw.copyOf().apply { this[5] = 2 }))
        val stale = RuntimeControl.status(raw.copyOf().apply { this[2] = 0; this[5] = -1 })!!
        assertFalse(stale.idle)
        val bytes = RuntimeControl.configCommand(token, 7, revision, WindowPatch(0x20, -.02f, .375f))
        assertArrayEquals(hex("01020220556677880700000001a0c0f0000000000000c03e"), bytes)
        assertArrayEquals(hex("010102005566778807000000"), RuntimeControl.modeCommand(token, 7, 2))
        assertEquals(ControlResult(2, 0, token, 7, revision, 0),
            RuntimeControl.result(hex("01100200556677880700000001a0c0f000000000")))
    }

    @Test fun lowMtuStaleFaultAndRevisionDenyWrites() {
        val cap = ControlCapabilities(token, 0x30)
        assertFalse(RuntimeControl.authorized(cap, 26))
        assertTrue(RuntimeControl.authorized(cap, 27))
        assertFalse(RuntimeControl.authorized(null, 247))
        for (mode in listOf(null, idle.copy(fresh = false), idle.copy(confirmed = false), idle.copy(requested = 2), assist)) {
            assertFalse(RuntimeControl.allowsConfig(mode, true, cap, revision, pair()))
            assertFalse(RuntimeControl.allowsMode(mode, 2, true))
        }
        assertFalse(RuntimeControl.allowsConfig(idle, false, cap, revision, pair()))
        assertFalse(RuntimeControl.allowsMode(idle, 2, false))
        assertFalse(RuntimeControl.allowsConfig(idle, true, cap, revision - 1, pair()))
        assertFalse(RuntimeControl.allowsConfig(idle, true, cap, revision, mapOf(Ecp.ASCENT to config(Ecp.ASCENT))))
        assertTrue(RuntimeControl.allowsMode(assist, 0, false))
        assertTrue(RuntimeControl.allowsConfig(idle, true, cap, revision, pair()))
    }

    @Test fun inputRejectsMalformedPermissionsBoundsAndNarrowWindow() {
        val a = config(Ecp.ASCENT)
        fun patch(text: String) = RuntimeControl.validate(a, 0x30, mapOf(4 to text)).patch
        for (text in listOf("", "NaN", "Infinity", "1e-2", "1,0", "-0.08", ".15", "0.149999999", "0.2", " 0.1 ")) {
            assertNull(text, patch(text))
        }
        assertEquals(0x10, patch("-0.04")?.mask)
        assertNull(patch("-0.02"))
        assertNull(RuntimeControl.validate(a, 0x10, mapOf(5 to ".32")).patch)
        val combined = RuntimeControl.validate(a, 0x30, mapOf(4 to ".149", 5 to ".241"))
        assertNotNull(combined.combinedError)
        assertNull(combined.patch)
        assertNull(RuntimeControl.validate(config(Ecp.DESCENT), 0xff, mapOf(0 to ".02")).patch)
    }

    @Test fun modeNeedsAckThenStatusAndIgnoresForeignAndDuplicateResults() {
        val session = s()
        val command = session.startMode(2, 100)!!
        assertNull(session.startMode(0, 200))
        session.observeMode(assist, 250)
        assertTrue(session.busy)
        val ok = ControlResult(1, 0, token, command.id, revision, 1)
        session.acceptResult(ok.copy(token = 1), 300)
        session.acceptResult(ok.copy(id = command.id + 1), 301)
        assertTrue(session.wantsResult)
        session.acceptResult(ok, 350)
        assertFalse(session.wantsResult)
        session.observeMode(idle, 360)
        assertTrue(session.busy)
        session.observeMode(assist, 400)
        assertFalse(session.busy)
        session.acceptResult(ok, 401)
        assertTrue(session.leaseWanted)
        session.observeMode(idle, 900)
        assertFalse(session.leaseWanted)
    }

    @Test fun rejectedAndTimedOutModeStopsLeaseAndNeverRetries() {
        val session = s()
        val command = session.startMode(2, 10)!!
        session.acceptResult(ControlResult(1, 2, token, command.id, revision, 3), 100)
        assertFalse(session.busy)
        assertFalse(session.leaseWanted)
        assertTrue(session.message!!.contains("拒绝"))
        session.startMode(2, 200)
        session.timeout(200 + RuntimeControl.ACK_TIMEOUT_MS)
        assertFalse(session.busy)
        assertNull(session.heartbeat())
        assertTrue(session.message!!.contains("超时"))
    }

    @Test fun acceptedConfigRequiresBothProfilesAtAckRevisionAndExactValues() {
        val session = s()
        val updatedRev = 7L // content checksum may get smaller
        val patch = WindowPatch(0x10, -.04f, .35f)
        val cmd = session.startConfig(revision, pair(), patch, 100)!!
        assertNull(session.startMode(2, 150))
        session.acceptResult(ControlResult(2, 0, token, cmd.id, updatedRev, 0), 200)
        assertEquals(Ecp.ASCENT, session.nextReadback)
        val newA = config(Ecp.ASCENT, updatedRev).let { a -> a.copy(values = a.values.toMutableList().apply { set(4, -.04f) }) }
        session.acceptReadback(Ecp.ASCENT, newA, 201)
        assertTrue(session.busy)
        session.acceptReadback(Ecp.DESCENT, config(Ecp.DESCENT, updatedRev), 202)
        assertFalse(session.configBlocked)
        assertTrue(session.message!!.contains("已确认生效"))

        val second = session.startConfig(revision, pair(), patch, 300)!!
        session.acceptResult(ControlResult(2, 0, token, second.id, updatedRev, 0), 301)
        session.acceptReadback(Ecp.ASCENT, config(Ecp.ASCENT, updatedRev), 302)
        session.acceptReadback(Ecp.DESCENT, config(Ecp.DESCENT, updatedRev), 303)
        assertTrue(session.configBlocked)
        assertTrue(session.message!!.contains("不一致"))
    }

    @Test fun lostConfigAckRequiresReadbackWithoutClaimingSuccessOrResending() {
        val session = s()
        val cmd = session.startConfig(revision, pair(), WindowPatch(0x20, -.02f, .4f), 0)!!
        val now = RuntimeControl.ACK_TIMEOUT_MS
        session.timeout(now)
        assertTrue(session.configBlocked)
        assertEquals(Ecp.ASCENT, session.nextReadback)
        session.acceptResult(ControlResult(2, 0, token, cmd.id, 1, 0), now + 10)
        session.acceptReadback(Ecp.ASCENT, config(Ecp.ASCENT), now + 20)
        session.acceptReadback(Ecp.DESCENT, config(Ecp.DESCENT), now + 30)
        assertFalse(session.configBlocked)
        assertTrue(session.message!!.contains("结果未知"))
        assertFalse(session.message!!.contains("确认生效"))
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
