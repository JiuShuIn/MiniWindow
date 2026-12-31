package com.jiushuin.miniwindow.host.runtime

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.TextureView
import com.jiushuin.miniwindow.core.TextureFramePacer
import com.jiushuin.miniwindow.core.WindowOptions

/**
 * The virtual display owns the buffer size. The window can be much smaller.
 * A committed exit can reuse a presented GPU frame without waiting for PixelCopy.
 * Normal rendering and all listener changes run on the view's main looper.
 */
internal class WindowSurfaceTexture(
    @Volatile private var bufferWidth: Int,
    @Volatile private var bufferHeight: Int,
) : SurfaceTexture(false) {
    private enum class Frame { EMPTY, QUEUED, PRESENTED, HELD }
    private var frame = Frame.EMPTY
    private var generation = 0
    private var paused = false
    private val pacing = TextureFramePacer()
    private var throttledPending = false
    private var flushScheduled = false
    private var followVsync = false
    private var pendingVsync: Choreographer? = null
    private var activeListener: OnFrameAvailableListener? = null
    private var activeHandler: Handler? = null
    private var deferred: OnFrameAvailableListener? = null
    private var delivery: Handler? = null

    private val flushRunnable = Runnable {
        flushScheduled = false
        if (isReleased || paused || frame == Frame.HELD || !throttledPending) return@Runnable
        val listener = activeListener ?: return@Runnable
        deliverThrottled(listener, SystemClock.elapsedRealtimeNanos())
    }

    // At most one notification per host frame. TextureView latches the newest buffer.
    // A static mini window schedules no callbacks until the producer has new content.
    private val frameCallback = Choreographer.FrameCallback {
        pendingVsync = null
        flushRunnable.run()
    }

    init {
        if (bufferWidth > 0 && bufferHeight > 0) super.setDefaultBufferSize(bufferWidth, bufferHeight)
    }

    override fun setDefaultBufferSize(width: Int, height: Int) {
        val w = bufferWidth
        val h = bufferHeight
        if (w > 0 && h > 0) super.setDefaultBufferSize(w, h) else super.setDefaultBufferSize(width, height)
    }

    fun applyFixedSize(width: Int, height: Int) {
        if (isReleased || width <= 0 || height <= 0 || frame == Frame.HELD) return
        if (bufferWidth == width && bufferHeight == height) return
        cancelPendingFlush()
        // The first frame at the new size completes rotation. Give it its own deadline.
        pacing.reset()
        frame = Frame.EMPTY
        bufferWidth = width
        bufferHeight = height
        super.setDefaultBufferSize(width, height)
    }

    private fun cancelPendingFlush() {
        pendingVsync?.removeFrameCallback(frameCallback)
        pendingVsync = null
        if (flushScheduled) {
            activeHandler?.removeCallbacks(flushRunnable)
            delivery?.removeCallbacks(flushRunnable)
            flushScheduled = false
        }
        throttledPending = false
    }

    private fun deliverThrottled(listener: OnFrameAvailableListener, nowNs: Long) {
        throttledPending = false
        pacing.delivered(nowNs)
        frame = Frame.QUEUED
        listener.onFrameAvailable(this)
    }

    private fun paceFrame(listener: OnFrameAvailableListener, handler: Handler) {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val delayMs = pacing.delayMs(nowNs)
        if (delayMs == 0L) {
            if (throttledPending) cancelPendingFlush()
            deliverThrottled(listener, nowNs)
        } else {
            throttledPending = true
            if (!flushScheduled) flushScheduled = handler.postDelayed(flushRunnable, delayMs)
        }
    }

    override fun setOnFrameAvailableListener(listener: OnFrameAvailableListener?, handler: Handler?) {
        cancelPendingFlush()
        activeListener = null
        activeHandler = null
        deferred = null
        delivery = null
        pacing.reset()
        val registration = ++generation
        if (frame == Frame.HELD) {
            super.setOnFrameAvailableListener(null, null)
            return
        }
        frame = Frame.EMPTY
        // Unknown delivery threads keep standard rendering and the copy fallback.
        if (listener == null || handler?.looper !== Looper.getMainLooper()) {
            super.setOnFrameAvailableListener(listener, handler)
            return
        }
        activeListener = listener
        activeHandler = handler
        super.setOnFrameAvailableListener({ source ->
            if (registration == generation) {
                if (paused) {
                    deferUntilVisible(listener, handler)
                } else if (followVsync) {
                    if (pendingVsync == null) {
                        throttledPending = true
                        pendingVsync = Choreographer.getInstance().also { it.postFrameCallback(frameCallback) }
                    }
                } else if (pacing.fps == 0) {
                    // Unlimited ordinary windows have no pending deadline to advance.
                    frame = Frame.QUEUED
                    listener.onFrameAvailable(source)
                } else {
                    paceFrame(listener, handler)
                }
            }
        }, handler)
    }

    fun setTargetFrameRate(fps: Int, mini: Boolean = false) {
        val next = WindowOptions.normalizeFps(fps)
        val sync = mini && next == 0
        if (isReleased || frame == Frame.HELD || (pacing.fps == next && followVsync == sync)) return
        followVsync = sync
        pacing.setRate(next, pending = !paused && throttledPending)
        if (paused || !throttledPending) return
        val listener = activeListener ?: return
        val handler = activeHandler ?: return
        cancelPendingFlush()
        paceFrame(listener, handler)
    }

    private fun deferUntilVisible(listener: OnFrameAvailableListener, handler: Handler) {
        cancelPendingFlush()
        generation++
        deferred = listener
        delivery = handler
        super.setOnFrameAvailableListener(null, null)
    }

    fun setPresentationPaused(value: Boolean) {
        if (isReleased || frame == Frame.HELD || paused == value) return
        paused = value
        if (value) {
            // Also preserve the final static buffer if we hide between its arrival and vsync.
            val listener = activeListener
            val handler = activeHandler
            if (throttledPending && listener != null && handler != null) deferUntilVisible(listener, handler)
            return
        }
        val listener = deferred ?: return
        setOnFrameAvailableListener(listener, delivery)
        // Replaying this notification is necessary for apps with a static last frame.
        deliverThrottled(listener, SystemClock.elapsedRealtimeNanos())
    }

    /** TextureView also calls onSurfaceTextureUpdated on the first empty draw. */
    fun presented(): Boolean {
        if (frame != Frame.QUEUED) return false
        frame = Frame.PRESENTED
        return true
    }

    /**
     * One way only. The view must keep its measured size until teardown:
     * a TextureView resize would request a new buffer independently of the listener.
     */
    fun holdForExit(view: TextureView, width: Int, height: Int): Boolean {
        if (paused || throttledPending || frame != Frame.PRESENTED || isReleased || !view.isAttachedToWindow ||
            !view.isHardwareAccelerated || !view.isShown || view.alpha != 1f ||
            view.width != width || view.height != height || width < 1 || height < 1 ||
            view.isLayoutRequested || view.surfaceTexture !== this) return false
        // Invalidate callbacks that the native producer already posted to the view handler.
        cancelPendingFlush()
        generation++
        frame = Frame.HELD
        super.setOnFrameAvailableListener(null, null)
        return true
    }

    override fun release() {
        generation++
        cancelPendingFlush()
        activeListener = null
        activeHandler = null
        deferred = null
        delivery = null
        super.release()
    }
}
