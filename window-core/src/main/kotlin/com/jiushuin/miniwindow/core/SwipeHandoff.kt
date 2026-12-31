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
 * Serializes launcher callbacks on the main thread. A gesture in the prepare
 * phase owns exactly one preview, even if Android delivers completion twice.
 */
class SwipeArbiter {
    class Gesture internal constructor() {
        internal var prepared: Int? = null
        internal var committed = false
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
data class HandoffKey(val taskId: Int, val app: WindowKey)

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
