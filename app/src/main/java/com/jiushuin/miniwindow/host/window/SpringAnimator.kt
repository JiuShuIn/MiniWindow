package com.jiushuin.miniwindow.host.window

import android.view.Choreographer
import com.jiushuin.miniwindow.core.WindowSpring
import kotlin.math.roundToInt

/** Frame-clock adapter for MiniWindow Core. Renders changed pixels only. */
class SpringAnimator(
    stiffness: Float = 200f,
    dampingRatio: Float = 0.75f,
    private val onUpdate: (Float, Float) -> Unit,
    private val onEnd: () -> Unit = {}
) : Choreographer.FrameCallback {
    private val clock = Choreographer.getInstance()
    private val spring = WindowSpring(stiffness, dampingRatio)
    private var firstFrame = -1L
    private var generation = 0
    private var lastX = 0
    private var lastY = 0
    var isRunning = false
        private set

    fun start(
        startX: Float, endX: Float, velocityX: Float,
        startY: Float, endY: Float, velocityY: Float
    ) {
        cancel()
        spring.reset(startX, endX, velocityX, startY, endY, velocityY)
        firstFrame = -1L
        lastX = startX.roundToInt()
        lastY = startY.roundToInt()
        isRunning = true
        clock.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!isRunning) return
        if (firstFrame < 0L) firstFrame = frameTimeNanos
        val token = generation
        val done = spring.sample((frameTimeNanos - firstFrame).coerceAtLeast(0) * 1e-9)
        val px = spring.x.roundToInt()
        val py = spring.y.roundToInt()
        // Consumers only move integer WindowManager coordinates.
        if (done || lastX != px || lastY != py) {
            lastX = px
            lastY = py
            onUpdate(spring.x, spring.y)
        }
        if (token != generation) return
        if (done) {
            isRunning = false
            onEnd()
        } else {
            clock.postFrameCallback(this)
        }
    }

    fun cancel() {
        generation++
        if (isRunning) clock.removeFrameCallback(this)
        isRunning = false
    }
}
