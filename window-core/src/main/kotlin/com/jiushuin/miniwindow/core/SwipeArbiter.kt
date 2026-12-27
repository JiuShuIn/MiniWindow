package com.jiushuin.miniwindow.core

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
