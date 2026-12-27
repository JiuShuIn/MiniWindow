package com.jiushuin.miniwindow.core

/** Scale only the pixels covered by the input method into the app's buffer. */
object ImeProjection {
    fun height(contentTop: Int, contentBottom: Int, keyboardTop: Int, keyboardBottom: Int,
        bufferHeight: Int, displayHeight: Int): Int {
        val span = contentBottom.toLong() - contentTop
        if (span <= 0 || bufferHeight <= 0 || displayHeight <= 0) return 0
        val intersection = minOf(contentBottom, keyboardBottom).toLong() - maxOf(contentTop, keyboardTop)
        if (intersection <= 0) return 0
        val pixels = (intersection * bufferHeight + span / 2) / span
        return pixels.coerceAtMost(displayHeight.toLong()).toInt()
    }
}
