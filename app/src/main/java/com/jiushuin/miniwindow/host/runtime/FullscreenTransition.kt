package com.jiushuin.miniwindow.host.runtime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.os.SystemClock
import android.view.Choreographer
import android.view.SurfaceControl
import android.view.animation.PathInterpolator
import com.jiushuin.miniwindow.core.ExpansionPath
import com.jiushuin.miniwindow.host.hook.HostLog

/** A single owner for task animation, timeout, cancellation and transaction cleanup. */
internal class FullscreenTransition(
    private val acquire: () -> SurfaceControl?,
    private val restore: () -> Unit,
    private val path: ExpansionPath,
    private val preview: (ExpansionPath) -> Unit,
    private val finish: () -> Unit,
) : Choreographer.FrameCallback {
    private val clock = Choreographer.getInstance()
    private val deadline = SystemClock.uptimeMillis() + 128L
    private val stop = Runnable { complete() }
    private val crop = Rect(0, 0, path.screenWidth, path.initialCrop)
    private var layer: SurfaceControl? = null
    private var transaction: SurfaceControl.Transaction? = null
    private var animation: ValueAnimator? = null
    private var started = false
    private var done = false

    fun play() {
        if (done || started) return
        started = true
        mainHandler.postDelayed(stop, 650L)
        doFrame(0)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (done) return
        val surface = runCatching(acquire).getOrNull()
        if (surface == null || !surface.isValid) {
            if (SystemClock.uptimeMillis() < deadline) clock.postFrameCallback(this) else complete()
            return
        }
        layer = surface
        val tx = SurfaceControl.Transaction()
        transaction = tx
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animation = animator
        animator.duration = 300L
        animator.interpolator = easing
        animator.addUpdateListener { render(surface, tx, it.animatedFraction) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { complete() }
        })
        animator.start()
    }

    private fun render(surface: SurfaceControl, tx: SurfaceControl.Transaction, fraction: Float) {
        if (done) return
        if (!surface.isValid) return complete()
        path.update(fraction)
        crop.bottom = path.crop
        runCatching {
            tx.setPosition(surface, path.x, path.y)
                .setScale(surface, path.scale, path.scale)
                .setCrop(surface, crop)
                .setAlpha(surface, 1f)
                .setVisibility(surface, true)
            runCatching { radius?.invoke(tx, surface, path.radius / path.scale) }
            tx.apply()
            preview(path)
        }.onFailure {
            HostLog.w("Ending fullscreen transition after a display change", it)
            complete()
        }
    }

    fun complete(notify: Boolean = true) {
        if (done) return
        done = true
        mainHandler.removeCallbacks(stop)
        clock.removeFrameCallback(this)
        animation?.run {
            removeAllListeners()
            removeAllUpdateListeners()
            if (isStarted) cancel()
        }
        animation = null
        val surface = layer
        transaction?.let { tx ->
            if (surface != null && surface.isValid) runCatching {
                tx.setCrop(surface, null)
                    .setScale(surface, 1f, 1f)
                    .setPosition(surface, 0f, 0f)
                    .setAlpha(surface, 1f)
                runCatching { radius?.invoke(tx, surface, 0f) }
                tx.apply()
            }
            tx.close()
        }
        transaction = null
        layer = null
        runCatching(restore).onFailure { HostLog.w("Unable to restore task layer", it) }
        if (notify) finish()
    }

    companion object {
        private val easing = PathInterpolator(0.2f, 0f, 0f, 1f)
        private val radius by lazy {
            runCatching {
                SurfaceControl.Transaction::class.java.getMethod("setCornerRadius",
                    SurfaceControl::class.java, Float::class.javaPrimitiveType)
            }.getOrNull()
        }
    }
}
