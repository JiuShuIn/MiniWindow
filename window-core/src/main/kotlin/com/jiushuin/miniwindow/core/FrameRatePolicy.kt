package com.jiushuin.miniwindow.core

enum class WindowFrameRole { FOCUSED, UNFOCUSED, MINI, HIDDEN, BYPASS }

fun WindowOptions.targetFps(role: WindowFrameRole): Int = when (role) {
    WindowFrameRole.FOCUSED -> focusedFps
    WindowFrameRole.UNFOCUSED -> unfocusedFps
    WindowFrameRole.MINI -> miniFps
    WindowFrameRole.HIDDEN -> miniFps
    WindowFrameRole.BYPASS -> 0
}

/** Presentation stops only after the dock animation has finished or the screen turns off.
 * Keep the display alive for video, audio and static frames. A visible sibling wins by UID. */
fun WindowOptions.producerFps(role: WindowFrameRole, paused: Boolean): Int =
    if (paused && role != WindowFrameRole.BYPASS) WindowOptions.FPS_RANGE.first else targetFps(role)

/** Timing of producer notifications for a single texture. All times share the same monotonic clock. */
class TextureFramePacer {
    var fps = 0
        private set
    private var periodNs = 0L
    private var slopNs = 0L
    private var lastDeliveredNs = 0L
    private var dueNs = 0L

    fun reset() {
        lastDeliveredNs = 0L
        dueNs = 0L
    }

    fun setRate(target: Int, pending: Boolean) {
        fps = WindowOptions.normalizeFps(target)
        periodNs = if (fps > 0) 1_000_000_000L / fps else 0L
        slopNs = minOf(periodNs / 8L, 2_000_000L)
        dueNs = if (pending && periodNs > 0L && lastDeliveredNs > 0L) lastDeliveredNs + periodNs else 0L
    }

    fun delayMs(nowNs: Long): Long {
        if (nowNs + slopNs >= dueNs) return 0L
        return ((dueNs - nowNs) / 1_000_000L).coerceAtLeast(1L)
    }

    fun delivered(nowNs: Long) {
        lastDeliveredNs = nowNs
        // Preserve cadence through minor jitter. After a stall, do not deliver two
        // buffers back to back trying to catch up with a missed deadline.
        dueNs = when {
            periodNs == 0L -> 0L
            dueNs == 0L || nowNs - dueNs >= periodNs - slopNs -> nowNs + periodNs
            else -> dueNs + periodNs
        }
    }
}

data class UidFrameDemand(val uid: Int, val targetFps: Int)

/** Aggregates per-window frame rate limits into safe UID-level overrides. */
object FrameRateAggregator {
    class Plan(val limits: Map<Int, Int>, val primaryBypass: Boolean)
    val EMPTY = Plan(emptyMap(), false)

    /** Only UIDs eligible for a cap need a primary-display visibility check.
     * The caller can remove each match without modifying the display snapshot. */
    fun primaryCandidates(
        displays: Map<Int, Set<Int>>,
        unrestricted: List<Int>,
    ): MutableSet<Int> {
        val candidates = hashSetOf<Int>()
        for (apps in displays.values) candidates.addAll(apps)
        for (id in unrestricted) candidates.removeAll(displays.getValue(id))
        return candidates
    }

    fun forDisplays(
        targets: Map<Int, Int>,
        uids: Map<Int, Set<Int>>?,
        primaryDisplay: Int,
    ): Map<Int, Int> = planForDisplays(targets, uids, primaryDisplay).limits

    /** An incomplete snapshot cannot prove that a UID is exclusive to a limited window. */
    fun planForDisplays(
        targets: Map<Int, Int>,
        uids: Map<Int, Set<Int>>?,
        primaryDisplay: Int,
    ): Plan {
        val primary = uids?.get(primaryDisplay) ?: return EMPTY
        val rates = linkedMapOf<Int, Int>()
        for ((display, target) in targets) {
            val apps = uids[display] ?: return EMPTY
            val fps = WindowOptions.normalizeFps(target)
            for (uid in apps) rates.record(uid, fps)
        }
        return resolve(rates, primary)
    }

    fun computeOverrides(
        demands: Iterable<UidFrameDemand>,
        bypassedUids: Set<Int> = emptySet(),
    ): Map<Int, Int> {
        val rates = linkedMapOf<Int, Int>()
        for (demand in demands) {
            rates.record(demand.uid, WindowOptions.normalizeFps(demand.targetFps))
        }
        return resolve(rates, bypassedUids).limits
    }

    // Zero wins over every positive demand, regardless of the order of the windows.
    private fun MutableMap<Int, Int>.record(uid: Int, fps: Int) {
        if (uid <= 0) return
        val previous = this[uid]
        if (previous == null || (previous > 0 && (fps == 0 || fps > previous))) this[uid] = fps
    }

    private fun resolve(rates: MutableMap<Int, Int>, primary: Set<Int>): Plan {
        var primaryBypass = false
        val entries = rates.entries.iterator()
        while (entries.hasNext()) {
            val (uid, fps) = entries.next()
            if (fps == 0) entries.remove()
            else if (uid in primary) {
                primaryBypass = true
                entries.remove()
            }
        }
        return Plan(rates, primaryBypass)
    }

    fun diff(previous: Map<Int, Int>, next: Map<Int, Int>): List<Pair<Int, Int>> {
        if (previous == next) return emptyList()
        val changes = mutableListOf<Pair<Int, Int>>()
        for ((uid, old) in previous) {
            if (old != 0 && uid !in next) changes.add(uid to 0)
        }
        for ((uid, fps) in next) {
            if ((previous[uid] ?: 0) != fps) changes.add(uid to fps)
        }
        changes.sortBy { it.first }
        return changes
    }
}

/** Only successful platform calls change the recorded limits. Retries never reapply an old limit. */
class FrameRateOverrides(private val apply: (uid: Int, fps: Int) -> Boolean) {
    private val applied = mutableMapOf<Int, Int>()
    private val pendingClears = mutableMapOf<Int, Int>()

    @Volatile var active = false
        private set
    val needsRetry get() = pendingClears.isNotEmpty()

    /** A foreground task is a reason to lift existing limits only. Applying any
     * new ones still requires a complete, consistent display snapshot. */
    fun releaseForForeground(uids: Set<Int>?): Boolean {
        if (!active) return false
        if (uids == null) {
            // The task disappeared or could not be queried. Favor foreground smoothness.
            update(emptyMap())
            return true
        }
        var matched = false
        for (uid in uids) {
            if (uid !in applied) continue
            matched = true
            if (uid !in pendingClears) clear(uid, retries = 2)
        }
        active = applied.isNotEmpty()
        return matched
    }

    fun update(targets: Map<Int, Int>) {
        for (uid in targets.keys) pendingClears.remove(uid)
        for ((uid, fps) in FrameRateAggregator.diff(applied, targets)) {
            if (fps == 0) {
                if (uid !in pendingClears) clear(uid, retries = 2)
            } else if (apply(uid, fps)) {
                applied[uid] = fps
            } else if (uid in applied) {
                // A failed switch must not leave the previous, possibly much lower rate in place.
                clear(uid, retries = 2)
            }
        }
        active = applied.isNotEmpty()
    }

    fun retryClears() {
        for ((uid, remaining) in pendingClears.toMap()) clear(uid, remaining - 1)
        active = applied.isNotEmpty()
    }

    private fun clear(uid: Int, retries: Int) {
        if (apply(uid, 0)) {
            applied.remove(uid)
            pendingClears.remove(uid)
        } else if (retries > 0) {
            pendingClears[uid] = retries
        } else {
            // Preserve the applied value so the next lifecycle change can try again.
            pendingClears.remove(uid)
        }
    }
}
