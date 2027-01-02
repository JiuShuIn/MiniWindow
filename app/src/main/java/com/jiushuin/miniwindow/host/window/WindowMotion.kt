package com.jiushuin.miniwindow.host.window

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import com.jiushuin.miniwindow.core.WindowSpring
import kotlin.math.abs

/** Frame-clock adapter for MiniWindow Core. Renders changed pixels only. */
class SpringAnimator(
    stiffness: Float = 200f,
    dampingRatio: Float = 0.75f,
    restOffset: Double = 0.25,
    restVelocity: Double = 1.0,
    private val onUpdate: (Float, Float) -> Unit,
    private val onEnd: () -> Unit = {}
) : Choreographer.FrameCallback {
    private val clock = Choreographer.getInstance()
    private val spring = WindowSpring(stiffness, dampingRatio, restOffset, restVelocity)
    private var startNanos = -1L
    private var firstFrame = -1L
    private var generation = 0
    private var lastX = 0f
    private var lastY = 0f
    var isRunning = false
        private set

    fun start(
        startX: Float, endX: Float, velocityX: Float,
        startY: Float, endY: Float, velocityY: Float
    ) {
        cancel()
        spring.reset(startX, endX, velocityX, startY, endY, velocityY)
        startNanos = System.nanoTime()
        firstFrame = -1L
        lastX = startX
        lastY = startY
        isRunning = true
        clock.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!isRunning) return
        if (firstFrame < 0L) {
            val lead = (frameTimeNanos - startNanos).coerceIn(0L, 32_000_000L)
            firstFrame = frameTimeNanos - lead
        }
        val token = generation
        val done = spring.sample((frameTimeNanos - firstFrame).coerceAtLeast(0) * 1e-9)
        if (done || abs(spring.x - lastX) >= 0.05f || abs(spring.y - lastY) >= 0.05f) {
            lastX = spring.x
            lastY = spring.y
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

/**
 * Resize and travel keep independent clocks. Send only the latest pair to the
 * scene before each draw. The scene owns the final layout and presentation.
 */
internal abstract class MiniWindowMotion(
    private val root: View,
    protected val shrinking: Boolean,
    fromW: Float, fromH: Float,
    protected val endW: Int, protected val endH: Int,
    protected val target: IntArray,
    curve: TimeInterpolator,
) : ViewTreeObserver.OnPreDrawListener {
    private var width = fromW
    private var height = fromH
    private var centerX = 0f
    private var centerY = 0f
    private var dirty = false
    private var resized = false
    private var arrived = false

    private val spring = SpringAnimator(
        stiffness = if (shrinking) 300f else 310f,
        dampingRatio = 0.85f,
        restOffset = 0.85,
        restVelocity = 18.0,
        onUpdate = { x, y ->
            centerX = x
            centerY = y
            scheduleDraw()
        },
        onEnd = {
            arrived = true
            if (resized) finish()
        },
    )
    private val resize = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 240L
        interpolator = curve
        addUpdateListener {
            val f = it.animatedValue as Float
            width = fromW + (endW - fromW) * f
            height = fromH + (endH - fromH) * f
            scheduleDraw()
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                resized = true
                if (arrived) finish()
            }
        })
    }

    fun start(x: Float, y: Float, vx: Float, vy: Float) {
        centerX = x
        centerY = y
        root.viewTreeObserver.addOnPreDrawListener(this)
        resize.start()
        spring.start(x, target[0].toFloat(), vx, y, target[1].toFloat(), vy)
    }

    private fun scheduleDraw() {
        if (dirty) return
        dirty = true
        root.invalidate()
    }

    protected abstract val canDraw: Boolean

    final override fun onPreDraw(): Boolean {
        if (dirty && canDraw) {
            dirty = false
            render(centerX, centerY, width, height)
        }
        return true
    }

    protected abstract fun render(cx: Float, cy: Float, w: Float, h: Float)

    /** The scene first releases ownership so cancelled callbacks cannot settle a new motion. */
    abstract fun finish(settle: Boolean = true)

    protected fun stop() {
        root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        spring.cancel()
        resize.removeAllListeners()
        if (resize.isStarted) resize.cancel()
    }
}

/** Top and bottom feedback may overlap when a drag crosses both thresholds. */
internal class DragFeedbackMotion(
    private val curve: TimeInterpolator,
    private val onFrame: DragFeedbackMotion.() -> Unit,
) {
    private inner class Factor {
        var value = 0f
        private var animator: ValueAnimator? = null

        fun animateTo(target: Float) {
            cancel()
            if (abs(value - target) < 0.005f) {
                value = target
                return
            }
            val motion = ValueAnimator.ofFloat(value, target).apply {
                duration = 140L
                interpolator = curve
                addUpdateListener {
                    value = it.animatedValue as Float
                    render()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (animator === animation) animator = null
                    }
                })
            }
            animator = motion
            motion.start()
        }

        fun cancel() {
            animator?.cancel()
            animator = null
        }
    }

    private val expand = Factor()
    private val close = Factor()
    val topExpandFactor get() = expand.value
    val bottomCloseFactor get() = close.value

    fun render() = onFrame()
    fun expandTo(value: Float) = expand.animateTo(value)
    fun closeTo(value: Float) = close.animateTo(value)

    fun cancel() {
        expand.cancel()
        close.cancel()
    }

    fun reset() {
        cancel()
        expand.value = 0f
        close.value = 0f
    }
}

/** Drag settling and resize snapping share timing but retain independent curves and cancellation. */
internal inline fun animateWindowSettle(
    curve: TimeInterpolator,
    crossinline onFrame: (Float) -> Unit,
    crossinline onRelease: () -> Unit,
    crossinline onFinish: () -> Unit,
): ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
    duration = 160L
    interpolator = curve
    addUpdateListener { onFrame(it.animatedValue as Float) }
    addListener(object : AnimatorListenerAdapter() {
        private var cancelled = false

        override fun onAnimationCancel(animation: Animator) {
            cancelled = true
            onRelease()
        }

        override fun onAnimationEnd(animation: Animator) {
            onRelease()
            if (!cancelled) onFinish()
        }
    })
    start()
}
