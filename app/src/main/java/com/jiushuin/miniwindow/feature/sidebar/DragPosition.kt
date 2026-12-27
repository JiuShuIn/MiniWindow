package com.jiushuin.miniwindow.feature.sidebar

import kotlin.math.roundToInt

/** Coordinates use the centered WindowManager origin, like the stored preferences. */
internal class DragPosition {
    private var originY = 0f
    private var originOffset = 0
    var pending = 0
        private set
    var scheduled = false
        private set

    fun begin(rawY: Float, offset: Int) {
        originY = rawY
        originOffset = offset
        pending = offset
    }

    /** Only the first change in a display frame needs a callback. */
    fun move(rawY: Float, limit: Int): Boolean {
        val next = (originOffset + (rawY - originY).roundToInt()).coerceIn(-limit, limit)
        if (next == pending) return false
        pending = next
        if (scheduled) return false
        scheduled = true
        return true
    }

    fun consume(): Int {
        scheduled = false
        return pending
    }
}
