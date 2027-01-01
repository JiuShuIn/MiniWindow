package com.jiushuin.miniwindow.core

import kotlin.math.abs

/** Skip tiny updates within a single gesture state, even on high-refresh displays.
 * Crossing a boundary must still update the state before Quickstep handles release.
 */
object SwipeProgress {
    const val SHOW = 1.48f
    const val HIDE = SHOW - 0.15f
    const val ENTER = 2.45f
    const val EXIT = 2.10f

    private fun region(value: Float) = when {
        value >= ENTER -> 4
        value >= EXIT -> 3
        value >= SHOW -> 2
        value >= HIDE -> 1
        else -> 0
    }

    fun shouldUpdate(previous: Float, current: Float) =
        current.isFinite() && (abs(current - previous) >= 0.004f || region(previous) != region(current))
}

/**
 * The system host drops an orphaned preview after HOST_TIMEOUT_MS. The launcher
 * renews only during a held gesture. Both clocks use Android uptime.
 */
class SwipePrewarm(startMs: Long) {
    companion object {
        const val HOST_TIMEOUT_MS = 2_200L
        private const val RENEW_MS = 1_500L
        private const val RETREAT_MS = 160L
        // Bound a missing touch-up even when Quickstep leaves the handler alive.
        private const val MAX_HOLD_MS = 12_000L
    }

    private val deadline = startMs + MAX_HOLD_MS
    private var sentAt = startMs
    private var retreatUntil = Long.MAX_VALUE

    val nextCheckMs: Long
        get() = if (retreatUntil != Long.MAX_VALUE) minOf(retreatUntil, deadline)
        else minOf(sentAt + RENEW_MS, deadline)

    fun expired(nowMs: Long) = nowMs >= deadline || nowMs >= retreatUntil ||
        nowMs - sentAt >= HOST_TIMEOUT_MS

    fun retreat(nowMs: Long) {
        retreatUntil = minOf(retreatUntil, nowMs + RETREAT_MS)
    }

    fun rearm(nowMs: Long): Boolean {
        if (expired(nowMs)) return false
        retreatUntil = Long.MAX_VALUE
        return true
    }

    fun renew(nowMs: Long): Boolean {
        if (expired(nowMs) || retreatUntil != Long.MAX_VALUE || nowMs < nextCheckMs) return false
        sentAt = nowMs
        return true
    }
}

/**
 * Serializes launcher callbacks on the main thread. A gesture in the prepare
 * phase owns exactly one preview, even if Android delivers completion twice.
 */
class SwipeArbiter {
    class Gesture internal constructor() {
        internal var prepared: Int? = null
        internal var committed = false
        private var wideTouch: Boolean? = null

        // Home can rotate independently of the app. Only a change in the
        // gesture's own input axes can clear an observed wide touch.
        fun sourceWide(touchWide: Boolean?, startedWide: Boolean): Boolean {
            if (touchWide == true || (wideTouch != null && touchWide != null)) wideTouch = touchWide
            return wideTouch ?: startedWide
        }
    }

    @Volatile private var latest: Gesture? = null
    fun current(gesture: Gesture) = latest === gesture

    fun begin(): Gesture {
        check(latest == null)
        return Gesture().also { latest = it }
    }

    fun prepare(gesture: Gesture, task: Int): Boolean {
        if (!current(gesture) || gesture.committed || gesture.prepared != null) return false
        gesture.prepared = task
        return true
    }

    fun commit(gesture: Gesture): Boolean {
        if (!current(gesture) || gesture.prepared == null || gesture.committed) return false
        gesture.prepared = null
        gesture.committed = true
        return true
    }

    fun cancel(): Int? {
        val old = latest ?: return null
        latest = null
        return old.prepared?.takeIf { it > 0 }
    }
}

data class WindowKey(val packageName: String, val userId: Int)
// The task axes determine the virtual display and first-frame policy. Launcher
// bounds can change as home turns without the source task changing orientation.
data class HandoffKey(val taskId: Int, val app: WindowKey, val wide: Boolean = false)

/** One owner thread. Only the legacy synchronous Binder reader needs a volatile snapshot. */
class PreviewSubmission {
    @Volatile var submitted = false
        private set
    private var listener: (() -> Unit)? = null
    private var closed = false

    fun observe(action: () -> Unit) {
        if (closed || listener != null) return
        if (submitted) {
            closed = true
            action()
        } else listener = action
    }

    fun commit() {
        if (closed || submitted) return
        submitted = true
        val notify = listener ?: return
        listener = null
        closed = true
        notify()
    }

    fun stopListening() {
        listener = null
        closed = true
    }

    fun cancel() {
        stopListening()
        submitted = false
    }
}

/** Only the currently staged gesture can commit. Identity guards against a late timer. */
class Handoff<T : Any> {
    class Ticket<T : Any>(val key: HandoffKey, val window: T)
    @Volatile var pending: Ticket<T>? = null
        private set

    fun stage(key: HandoffKey, window: T): Ticket<T> {
        check(pending == null)
        return Ticket(key, window).also { pending = it }
    }

    fun take(key: HandoffKey): T? {
        val ticket = pending ?: return null
        return if (ticket.key == key) remove(ticket) else null
    }

    fun remove(ticket: Ticket<T>): T? {
        if (ticket !== pending) return null
        pending = null
        return ticket.window
    }
}
