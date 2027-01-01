package com.jiushuin.miniwindow.host.window

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.jiushuin.miniwindow.core.WindowGeometry
import com.jiushuin.miniwindow.host.runtime.PreviewAlignment
import com.jiushuin.miniwindow.host.runtime.VirtualDisplaySession
import com.jiushuin.miniwindow.host.runtime.mainHandler
import com.jiushuin.miniwindow.host.runtime.previewWorker
import kotlin.math.roundToInt

/** Holds the last submitted task image across swipe, rotation and fullscreen handoffs. */
internal class SnapshotBridgeView(
    context: Context,
    var aspectRatio: Float
) : View(context) {
    private var snapshot: Bitmap? = null
    private var recycleOwnedBitmap = false
    private var cropAnchorY = .5f
    private var cropAnchorX = .5f
    private var landscapePoints: FloatArray? = null
    private var landscapeTop = 0f
    private var landscapeProgress = 0f
    private var landscapeDuration = 0f
    private var lastDraw = 0L
    private var sample: PreviewAlignment? = null
    @Volatile private var sampleTask: Runnable? = null
    private var pan: ValueAnimator? = null
    private var releaseAfterPan = false
    val hasCenteredArtwork get() = sample?.centeredArtwork == true
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun cancelSample() {
        val task = sampleTask
        sampleTask = null
        if (task != null) previewWorker.remove(task)
        sample = null
    }

    fun setSnapshot(bmp: Bitmap, recycleOnClear: Boolean = false, anchorY: Float = .5f, anchorX: Float = .5f) {
        cancelPan()
        cancelSample()
        // The immutable task buffer stays owned by this preview. Publish it immediately,
        // then prepare a small reference off the host and launcher rendering threads.
        if (anchorY != .5f && bmp.config == Bitmap.Config.HARDWARE &&
            bmp.height > bmp.width && bmp.width > PreviewAlignment.WIDTH
        ) {
            val task = object : Runnable {
                override fun run() {
                    if (sampleTask !== this) return
                    val reference = PreviewAlignment.sample(bmp)
                    if (sampleTask !== this) return
                    mainHandler.post {
                        if (sampleTask === this) {
                            sampleTask = null
                            sample = reference
                        }
                    }
                }
            }
            sampleTask = task
            previewWorker.execute(task)
        }
        cropAnchorY = anchorY
        cropAnchorX = anchorX
        val prev = snapshot
        val prevOwned = recycleOwnedBitmap
        snapshot = bmp
        recycleOwnedBitmap = recycleOnClear
        alpha = 1f
        visibility = VISIBLE
        invalidate()
        if (prevOwned && prev != null && prev !== bmp && !prev.isRecycled && prev.config != Bitmap.Config.HARDWARE) {
            prev.recycle()
        }
    }

    // Compare only the first incoming buffer. The normal frame commit never waits for the copy.
    fun checkFirstFrame(session: VirtualDisplaySession, onMatch: (Boolean) -> Unit) {
        val reference = sample ?: return
        if (reference.centeredArtwork) return onMatch(true)
        val w = PreviewAlignment.WIDTH
        val h = (w / aspectRatio).roundToInt()
        if (h !in w..4 * w || session.capturing) return
        session.capture(w, h) { copy ->
            if (copy == null) return@capture
            try {
                if (sample === reference) onMatch(reference.prefersCenter(copy, cropAnchorY))
            } finally {
                copy.recycle()
            }
        }
    }

    // A known center can move while the task is still in transit. Keep the
    // aligned image until the live surface is ready, even if the pan ends first.
    fun panToCenter(releaseOnEnd: Boolean = true) {
        releaseAfterPan = releaseOnEnd
        if (pan != null) return
        if (cropAnchorY == .5f || !ValueAnimator.areAnimatorsEnabled()) {
            if (releaseOnEnd) return clear()
            cropAnchorY = .5f
            invalidate()
            return
        }
        val move = ValueAnimator.ofFloat(cropAnchorY, .5f).apply {
            duration = 112L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                cropAnchorY = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pan = null
                    if (releaseAfterPan) clear()
                }
            })
        }
        pan = move
        move.start()
    }

    // Start while WMS moves the task. The first live frame and the last
    // preview draw may arrive in either order. Never expose an empty texture.
    fun settleLandscape(topInset: Int, sourceHeight: Int, releaseOnEnd: Boolean) {
        releaseAfterPan = releaseOnEnd
        if (landscapePoints != null) {
            if (releaseOnEnd && landscapeProgress >= 1f) clear()
            return
        }
        val bmp = snapshot ?: return
        val scale = ValueAnimator.getDurationScale()
        if (height <= 0 || width <= height || sourceHeight <= 0 || scale <= 0f ||
            bmp.width.toFloat() / bmp.height < aspectRatio ||
            (topInset == 0 && bmp.width.toFloat() / bmp.height - aspectRatio < .01f)) {
            if (releaseOnEnd) clear()
            return
        }
        landscapeTop = topInset.toFloat().coerceIn(0f, sourceHeight * .3f) / sourceHeight
        landscapeDuration = 160f * scale
        landscapeProgress = 0f
        lastDraw = 0L
        landscapePoints = FloatArray(WindowGeometry.PREVIEW_COORDINATES)
        invalidate()
    }

    fun finishPan() {
        if (pan != null || landscapePoints != null) clear()
    }

    private fun cancelPan() {
        landscapePoints = null
        releaseAfterPan = false
        pan?.removeAllListeners()
        pan?.cancel()
        pan = null
    }

    fun clear() {
        cancelPan()
        cancelSample()
        val prev = snapshot
        val prevOwned = recycleOwnedBitmap
        snapshot = null
        recycleOwnedBitmap = false
        visibility = GONE
        alpha = 0f
        invalidate()
        if (prevOwned && prev != null && !prev.isRecycled && prev.config != Bitmap.Config.HARDWARE) {
            prev.recycle()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = snapshot ?: return
        if (bmp.isRecycled || width <= 0 || height <= 0) return
        landscapePoints?.let { points ->
            // Count rendered intervals only. A blocked rotation transaction
            // must not consume the whole animation before the next draw.
            val now = drawingTime
            if (lastDraw > 0L) {
                val dt = (now - lastDraw).coerceIn(0L, 18L)
                landscapeProgress = (landscapeProgress + dt / landscapeDuration).coerceAtMost(1f)
            }
            lastDraw = now
            val fullWidth = height * (bmp.width.toFloat() / bmp.height)
            WindowGeometry.landscapePreview(points, width.toFloat(), height.toFloat(),
                fullWidth, height * landscapeTop, cropAnchorX, landscapeProgress)
            val count = WindowGeometry.PREVIEW_DIVISIONS
            if (runCatching { canvas.drawBitmapMesh(bmp, count, count, points, 0, null, 0, paint) }.isSuccess) {
                if (landscapeProgress < 1f) postInvalidateOnAnimation()
                else if (releaseAfterPan) postOnAnimation { if (landscapePoints === points) clear() }
                return
            }
            landscapePoints = null
            if (releaseAfterPan) post { if (snapshot === bmp) clear() }
        }
        WindowGeometry.frameCrop(bmp.width.toFloat(), bmp.height.toFloat(), aspectRatio, 1f, cropAnchorY, cropAnchorX) { l, t, r, b ->
            srcRect.set(l.roundToInt(), t.roundToInt(), r.roundToInt(), b.roundToInt())
        }
        dstRect.set(0, 0, width, height)
        runCatching { canvas.drawBitmap(bmp, srcRect, dstRect, paint) }
    }
}
