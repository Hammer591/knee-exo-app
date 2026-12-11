package com.kneeexo.app.core

/**
 * Cache for one GATT connection. Supply a new generation at connect, disconnect and device switch;
 * each callback must carry the generation captured when its GATT was created. All `now` values use
 * the phone's monotonic clock in milliseconds (e.g. SystemClock.elapsedRealtime on Android).
 */
class SessionStore {
    private data class Received(val frame: Frame, val at: Long)
    private data class ReceivedPower(val value: PowerStatus, val at: Long)
    private data class FragmentGroup(
        val mtu: Int,
        val startedAt: Long,
        val bytes: ByteArray,
        val received: BooleanArray,
        var remaining: Int,
    )
    private data class RebootCandidate(val frame: Frame, val at: Long)
    private data class BootFence(val timestampUs: Long, val at: Long, val allowableLeadUs: ULong)

    private var generation: Long? = null
    private val frames = arrayOfNulls<Received>(Ecp.SYSTEM + 1)
    private val lastReceived = arrayOfNulls<Long>(Ecp.SYSTEM + 1)
    private val pending = arrayOfNulls<FragmentGroup>(Ecp.SYSTEM + 1)
    private val lastNotification = arrayOfNulls<Long>(Ecp.SYSTEM + 1)
    private val lastLiveNotify = arrayOfNulls<Frame>(Ecp.SYSTEM + 1)
    private val stagedConfigs = mutableMapOf<Int, Config>()
    private var latest: Frame? = null
    private var power: ReceivedPower? = null
    private var latestAt = 0L
    private var recoveryFloor: Frame? = null // First live sample after stale/revision/reboot.
    private var live = false
    private var lastFastProgress: Long? = null
    private var lastSystemProgress: Long? = null
    private var reboot: RebootCandidate? = null
    private var bootFence: BootFence? = null

    @get:Synchronized
    var malformedCount: Long = 0
        private set

    @get:Synchronized
    var fragmentDropCount: Long = 0
        private set

    @Synchronized
    fun reset(generation: Long) {
        this.generation = generation
        frames.fill(null)
        lastReceived.fill(null)
        pending.fill(null)
        lastNotification.fill(null)
        lastLiveNotify.fill(null)
        stagedConfigs.clear()
        latest = null
        power = null
        latestAt = 0L
        recoveryFloor = null
        live = false
        lastFastProgress = null
        lastSystemProgress = null
        reboot = null
        bootFence = null
        malformedCount = 0
        fragmentDropCount = 0
    }

    /** True when a complete Read is accepted (including the first of two staged Config reads). */
    @Synchronized
    fun acceptRead(generation: Long, id: Int, bytes: ByteArray, now: Long): Boolean {
        if (this.generation != generation) return false
        maintain(now)
        if (id == Ecp.POWER) {
            val value = Ecp.decodePower(bytes) ?: return malformed()
            power = ReceivedPower(value, now)
            return true
        }
        if (id == Ecp.ASCENT || id == Ecp.DESCENT) {
            val config = Ecp.decodeConfig(id, bytes) ?: return malformed()
            if (!live || latest?.configAvailable != true || config.revision != latest?.revision || !config.readable) {
                return false
            }
            stagedConfigs[id] = config
            return true
        }
        return acceptFrame(id, bytes, now)
    }

    @Synchronized
    fun power(now: Long): PowerStatus? =
        power?.takeIf { isRecent(it.at, now, POWER_TIMEOUT_MS) }?.value

    /** True only when a complete reassembled value is accepted, not for individual partial fragments. */
    @Synchronized
    fun acceptNotify(generation: Long, id: Int, bytes: ByteArray, mtu: Int, now: Long): Boolean {
        if (this.generation != generation) return false
        maintain(now)
        val size = Ecp.frameSize(id) ?: return malformed()
        val headerSize = Ecp.FRAGMENT_HEADER_SIZE
        if (bytes.size < headerSize) return malformed()
        val b = bytes.littleEndian()
        if (b.u8(0) != Ecp.VERSION || b.u8(1) != id) {
            // If it identifies the active group on this characteristic, do not publish a partial
            // group even if a subsequent fragment supplies the bytes from this malformed one.
            if (b.u32(4) == lastNotification[id]) discardPending(id)
            return malformed()
        }
        val notification = b.u32(4)
        val previous = lastNotification[id]
        if (previous != null && notification != previous && !u32After(notification, previous)) return false
        if (notification != previous) {
            discardPending(id)
            lastNotification[id] = notification
        } else if (pending[id] == null) {
            return false // A completed, corrupt, or timed-out group cannot be replayed.
        }

        if (mtu !in 23..517) return rejectFragment(id)
        val chunk = mtu - 3 - headerSize
        val expectedCount = (size + chunk - 1) / chunk
        val index = b.u8(2)
        if (b.u8(3) != expectedCount || index >= expectedCount) return rejectFragment(id)
        val offset = index * chunk
        val length = minOf(chunk, size - offset)
        if (bytes.size != headerSize + length) return rejectFragment(id)

        val group = pending[id] ?: FragmentGroup(
            mtu, now, ByteArray(size), BooleanArray(expectedCount), expectedCount,
        ).also { pending[id] = it }
        if (group.mtu != mtu) return rejectFragment(id)
        if (group.received[index]) {
            if ((0 until length).any { group.bytes[offset + it] != bytes[headerSize + it] }) {
                return rejectFragment(id)
            }
            return false // Same payload is harmless, but cannot extend the group's lifetime.
        }
        bytes.copyInto(group.bytes, offset, headerSize, headerSize + length)
        group.received[index] = true
        group.remaining--
        if (group.remaining != 0) return false
        pending[id] = null
        return acceptFrame(id, group.bytes, now, notify = true)
    }

    /** Expire pending groups and live data even while no GATT callbacks arrive. */
    @Synchronized
    fun tick(now: Long) = maintain(now)

    /** System remains readable for historical diagnostics; check [systemDiagnosticsFresh] separately. */
    @Synchronized
    fun frame(id: Int, now: Long): Frame? {
        maintain(now)
        val received = frames.getOrNull(id) ?: return null
        return if (id == Ecp.SYSTEM || (live && isRecent(received.at, now, STREAM_TIMEOUT_MS))) {
            received.frame
        } else null
    }

    /** Time since the last distinct stream sample (or System diagnostics update), even if now stale. */
    @Synchronized
    fun age(id: Int, now: Long): Long? {
        maintain(now)
        return lastReceived.getOrNull(id)?.let { (now - it).coerceAtLeast(0L) }
    }

    @Synchronized
    fun telemetryFresh(now: Long): Boolean {
        maintain(now)
        return live
    }

    @Synchronized
    fun systemDiagnosticsFresh(now: Long): Boolean {
        maintain(now)
        return isRecent(frames[Ecp.SYSTEM]?.at, now, SYSTEM_TIMEOUT_MS)
    }

    @Synchronized
    fun systemStatusFresh(now: Long): Boolean {
        maintain(now)
        val system = frames[Ecp.SYSTEM] ?: return false
        return live && isRecent(system.at, now, SYSTEM_TIMEOUT_MS) && system.frame.systemStatusFresh &&
            latest?.systemStatusFresh == true && system.frame.revision == latest?.revision &&
            recoveryFloor?.let { sameSample(system.frame, it) || sampleAfter(system.frame, it) } != false
    }

    /** The latest live frame advertises config availability. This is the signal to schedule reads. */
    @Synchronized
    fun configReady(now: Long): Boolean {
        maintain(now)
        return live && latest?.configAvailable == true
    }

    @Synchronized
    fun revision(now: Long): Long? {
        maintain(now)
        return latest?.revision?.takeIf { live }
    }

    @Synchronized
    fun clearConfigs() { stagedConfigs.clear() }

    /** Publish atomically: never expose just one group or a pair for a previous revision. */
    @Synchronized
    fun configs(now: Long): Map<Int, Config> {
        maintain(now)
        if (!live || latest?.configAvailable != true) return emptyMap()
        val ascent = stagedConfigs[Ecp.ASCENT] ?: return emptyMap()
        val descent = stagedConfigs[Ecp.DESCENT] ?: return emptyMap()
        if (ascent.revision != latest?.revision || descent.revision != ascent.revision) return emptyMap()
        return mapOf(Ecp.ASCENT to ascent, Ecp.DESCENT to descent)
    }

    private fun maintain(now: Long) {
        for (id in pending.indices) {
            val group = pending[id] ?: continue
            if (!isRecent(group.startedAt, now, FRAGMENT_TIMEOUT_MS)) discardPending(id)
        }
        if (live && !isRecent(lastFastProgress, now, STREAM_TIMEOUT_MS) &&
            !isRecent(lastSystemProgress, now, SYSTEM_TIMEOUT_MS)
        ) invalidateTelemetry()
        if (reboot?.let { !isRecent(it.at, now, SYSTEM_TIMEOUT_MS) } == true) reboot = null
        if (bootFence?.let { !isRecent(it.at, now, SYSTEM_TIMEOUT_MS) } == true) bootFence = null
    }

    private fun acceptFrame(id: Int, bytes: ByteArray, now: Long, notify: Boolean = false): Boolean {
        val frame = Ecp.decodeFrame(id, bytes) ?: return malformed()
        val old = latest
        val previousNotify = lastLiveNotify[id]
        if (notify && frame.telemetryFresh && (previousNotify == null || sampleAfter(frame, previousNotify)) &&
            !aheadOfBootFence(frame, now)
        ) lastLiveNotify[id] = frame
        // Notifications on one characteristic were already ordered by the gateway's group ID.
        // A rollback on that stream can indicate a short-uptime restart, even inside 250 ms.
        val notifyRollback = notify && previousNotify != null &&
            frame.timestampUs.toULong() < previousNotify.timestampUs.toULong()
        if (!frame.telemetryFresh) {
            if (id != Ecp.SYSTEM) return false
            // Stale System still carries the latest *historical* telemetry position. Do not let a
            // delayed Read override newer telemetry. At the same position the stale flag wins.
            if (old != null) {
                val consistent = if (sameSample(frame, old)) frame.revision == old.revision else sampleAfter(frame, old)
                if (!consistent) return false
            }
            if (aheadOfBootFence(frame, now)) return false
            latest = frame
            if (live) invalidateTelemetry()
            saveFrame(frame, now)
            return true
        }

        if (old == null || sampleAfter(frame, old)) {
            if (aheadOfBootFence(frame, now)) return false
            reboot = null
            advance(frame, now)
            return true
        }
        if (sameSample(frame, old)) {
            if (frame.revision != old.revision) return false
            // A duplicate can update System's ESP32 diagnostics but cannot revive UART data or
            // extend the global or per-stream lifetime of the same STM32 sample.
            if (!live) {
                // A wire-stale System is newer than any same-sample capture claiming freshness.
                // Only a locally expired (not wire-stale) sample may update diagnostics here.
                if (id != Ecp.SYSTEM || !old.telemetryFresh) return false
                saveFrame(frame, now)
                return true
            }
            val previous = frames[id]?.frame
            if (id != Ecp.SYSTEM && previous != null && sameSample(frame, previous)) {
                if (frame.flags == previous.flags) return false
                // Capability bits can legitimately change between captures of the same sample.
                // Update the capability view without renewing the stream's sample receive time.
                latest = frame
                if (!frame.configAvailable) stagedConfigs.clear()
                frames[id] = frames[id]?.copy(frame = frame)
                return true
            }
            latest = frame
            if (!frame.configAvailable) stagedConfigs.clear()
            val progressed = previous == null || !previous.telemetryFresh || !sameSample(frame, previous)
            saveFrame(frame, now, if (id == Ecp.SYSTEM) now else latestAt)
            if (progressed) recordProgress(id, latestAt)
            return true
        }
        if (!notifyRollback && sampleAfter(old, frame) && live && frame.revision == old.revision &&
            old.timestampUs.toULong() - frame.timestampUs.toULong() <= FIRMWARE_FRESH_US
        ) {
            // Slightly older snapshots across distinct GATT characteristics are independent.
            // A Read/Notify race must not overwrite its own newer stream, nor global revision.
            val previous = frames[id]?.frame
            if (recoveryFloor?.let { !sameSample(frame, it) && !sampleAfter(frame, it) } == true) return false
            if (previous == null || sampleAfter(frame, previous)) {
                saveFrame(frame, now)
                return true
            }
            return false
        }
        val rebootAllowed = frame.timestampUs.toULong() < old.timestampUs.toULong() &&
            (notifyRollback || mayHaveRebooted(frame, old))
        if (rebootAllowed) {
            val candidate = reboot
            if (candidate != null && candidate.frame.id == frame.id && sampleAfter(frame, candidate.frame) &&
                frame.timestampUs.toULong() - candidate.frame.timestampUs.toULong() <=
                    (now - candidate.at).coerceAtLeast(0L).toULong() * 1_000uL + FIRMWARE_FRESH_US
            ) {
                // Two advancing samples on one stream confirm a new STM32 epoch. Clear all other
                // old boot snapshots, configs, and partial groups; retain ESP32 group watermarks.
                invalidateTelemetry()
                power = null
                for (stream in pending.indices) discardPending(stream)
                frames.fill(null)
                lastReceived.fill(null)
                lastLiveNotify.fill(null)
                if (notify) lastLiveNotify[id] = frame
                reboot = null
                val regression = old.timestampUs.toULong() - frame.timestampUs.toULong()
                bootFence = BootFence(frame.timestampUs, now, (regression / 2uL).coerceIn(10_000uL, FIRMWARE_FRESH_US))
                advance(frame, now)
                return true
            }
            if (candidate == null || (candidate.frame.id == frame.id && !sameSample(frame, candidate.frame))) {
                reboot = RebootCandidate(frame, now)
            }
        }
        return false
    }

    private fun mayHaveRebooted(frame: Frame, old: Frame): Boolean {
        if (frame.timestampUs.toULong() >= old.timestampUs.toULong() || frame.sequence >= old.sequence) return false
        val regression = old.timestampUs.toULong() - frame.timestampUs.toULong()
        // A live long read has a 1 s lease. Avoid mistaking a captive older snapshot for a reboot;
        // a return to early uptime is also a candidate, never sufficient by itself.
        return !live || regression >= 1_250_000uL ||
            (regression > FIRMWARE_FRESH_US && frame.timestampUs.toULong() <= 5_000_000uL)
    }

    private fun aheadOfBootFence(frame: Frame, now: Long): Boolean {
        val fence = bootFence ?: return false
        val timestamp = frame.timestampUs.toULong()
        return timestamp > fence.timestampUs.toULong() &&
            timestamp - fence.timestampUs.toULong() >
            (now - fence.at).coerceAtLeast(0L).toULong() * 1_000uL + fence.allowableLeadUs
    }

    private fun advance(frame: Frame, now: Long) {
        val revisionChanged = latest?.revision != frame.revision
        if (latest != null && (!live || revisionChanged)) recoveryFloor = frame
        if (revisionChanged) {
            stagedConfigs.clear()
            for (id in Ecp.THIGH..Ecp.ASSIST) frames[id] = null
        }
        if (!frame.configAvailable) stagedConfigs.clear()
        latest = frame
        latestAt = now
        live = true
        recordProgress(frame.id, now)
        saveFrame(frame, now)
    }

    private fun saveFrame(frame: Frame, now: Long, sampleAt: Long = now) {
        frames[frame.id] = Received(frame, sampleAt)
        lastReceived[frame.id] = now
    }

    private fun recordProgress(id: Int, now: Long) {
        if (id == Ecp.SYSTEM) lastSystemProgress = now else lastFastProgress = now
    }

    private fun invalidateTelemetry() {
        live = false
        lastFastProgress = null
        lastSystemProgress = null
        stagedConfigs.clear()
        for (id in Ecp.THIGH..Ecp.ASSIST) frames[id] = null
    }

    private fun discardPending(id: Int) {
        if (pending[id] != null) {
            pending[id] = null
            fragmentDropCount++
        }
    }

    private fun rejectFragment(id: Int): Boolean {
        // Includes a structurally invalid first fragment (no heap allocation/group created).
        pending[id] = null
        fragmentDropCount++
        return malformed()
    }

    private fun malformed(): Boolean {
        malformedCount++
        return false
    }

    companion object {
        const val STREAM_TIMEOUT_MS = 1_200L
        const val SYSTEM_TIMEOUT_MS = 2_500L
        const val FRAGMENT_TIMEOUT_MS = 500L
        private const val POWER_TIMEOUT_MS = 2_200L
        private const val FIRMWARE_FRESH_US = 250_000uL

        private fun isRecent(at: Long?, now: Long, timeout: Long): Boolean = at != null && now - at in 0L until timeout
        private fun sameSample(a: Frame, b: Frame): Boolean = a.timestampUs == b.timestampUs && a.sequence == b.sequence
        private fun sampleAfter(a: Frame, b: Frame): Boolean =
            a.timestampUs.toULong() > b.timestampUs.toULong() && u32After(a.sequence, b.sequence)

        private fun u32After(a: Long, b: Long): Boolean = ((a - b) and 0xFFFFFFFFL) in 1L..0x7FFFFFFFL
    }
}
