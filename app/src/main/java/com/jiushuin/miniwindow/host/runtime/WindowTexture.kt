package com.jiushuin.miniwindow.host.runtime

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.TextureView

/**
 * The virtual display owns the buffer size. The window can be much smaller.
 * A committed exit can reuse a presented GPU frame without waiting for PixelCopy.
 * Normal rendering and all listener changes run on the view's main looper.
 */
internal class WindowTexture(
    @Volatile private var bufferWidth: Int,
    @Volatile private var bufferHeight: Int,
) : SurfaceTexture(false) {
    private enum class Frame { EMPTY, QUEUED, PRESENTED, HELD }
    private var frame = Frame.EMPTY
    private var generation = 0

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
        frame = Frame.EMPTY
        bufferWidth = width
        bufferHeight = height
        super.setDefaultBufferSize(width, height)
    }

    override fun setOnFrameAvailableListener(listener: OnFrameAvailableListener?, handler: Handler?) {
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
        super.setOnFrameAvailableListener({ source ->
            if (registration == generation) {
                frame = Frame.QUEUED
                listener.onFrameAvailable(source)
            }
        }, handler)
    }

    fun presented() {
        if (frame == Frame.QUEUED) frame = Frame.PRESENTED
    }

    /**
     * One way only. The view must keep its measured size until teardown:
     * a TextureView resize would request a new buffer independently of the listener.
     */
    fun holdForExit(view: TextureView, width: Int, height: Int): Boolean {
        if (frame != Frame.PRESENTED || isReleased || !view.isAttachedToWindow ||
            !view.isHardwareAccelerated || !view.isShown || view.alpha != 1f ||
            view.width != width || view.height != height || width < 1 || height < 1 ||
            view.isLayoutRequested || view.surfaceTexture !== this) return false
        // Invalidate callbacks that the native producer already posted to the view handler.
        generation++
        frame = Frame.HELD
        super.setOnFrameAvailableListener(null, null)
        return true
    }
}
