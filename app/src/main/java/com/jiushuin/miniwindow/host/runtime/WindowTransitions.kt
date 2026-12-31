package com.jiushuin.miniwindow.host.runtime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.IBinder
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import com.jiushuin.miniwindow.core.FullscreenGeometry
import com.jiushuin.miniwindow.core.WindowGeometry
import kotlin.math.floor
import kotlin.math.roundToInt

internal val windowExpandCurve = PathInterpolator(0.30f, 0f, 0.16f, 1f)

/** A submitted frame is a rendering boundary, not a promise the display has scanned it out.
 * Each owner also has a deadline and rejects callbacks after cancellation.
 */
internal fun View.afterFrameSubmission(action: () -> Unit) {
    if (!isAttachedToWindow) return
    val observer = viewTreeObserver
    if (isHardwareAccelerated && observer.isAlive) {
        observer.registerFrameCommitCallback { mainHandler.post { action() } }
    } else {
        postOnAnimation { post { action() } }
    }
    invalidate()
}

/**
 * Both textures use the same origin throughout the fullscreen handoff. A virtual
 * display has no status bar, so extend only the first texel behind the real icons.
 * The normal window draws once and needs no extra view, surface or bitmap.
 */
internal class WindowCard(context: Context) : FrameLayout(context) {
    private var offset = 0f
    private var halfTexel = 0f

    fun setStatusSpace(space: Float, pixelHeight: Float) {
        if (offset == space && halfTexel == pixelHeight * .5f) return
        offset = space
        halfTexel = pixelHeight * .5f
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (offset <= 0f || halfTexel <= 0f) return super.dispatchDraw(canvas)
        // The overlap avoids a seam at fractional coordinates without sampling
        // any text or other pixels from lower down the toolbar.
        canvas.withClip(0f, 0f, width.toFloat(), offset + 1f) {
            scale(1f, (offset + 1f) / halfTexel)
            super@WindowCard.dispatchDraw(this)
        }
        canvas.withTranslation(0f, offset) { super@WindowCard.dispatchDraw(this) }
    }
}

/** The task stays live on the original display while the transparent overlay expands.
 * Never shrink a fullscreen WMS task: its background may already have been occluded.
 */
internal class FullscreenTransition(
    private val card: WindowCard,
    private val path: FullscreenGeometry,
    private val freeze: (ready: (Boolean) -> Unit) -> Unit,
    private val transfer: (coveredTurn: Boolean) -> Boolean,
    private val targetDrawn: () -> Boolean?,
    private val finish: (Boolean) -> Unit,
    private val immersive: Boolean = false,
) : ViewOutlineProvider() {
    private enum class State { NEW, EXPANDING, COVERING, MOVED, SETTLING, DONE }
    private var state = State.NEW
    private var animator: ValueAnimator? = null
    private var checkDelay = 16L
    private val deadline = Runnable { complete() }
    private val checkTarget = Runnable { checkFrame() }
    private val width = card.width.coerceAtLeast(1)
    private val height = card.height.coerceAtLeast(1)
    private var insetX = 0f
    private var insetY = 0f
    private var radius = 0f
    private var destination: TextureView? = null
    private var insetInBuffer = false
    private val centerTurn get() = insetInBuffer && path.turns
    // A landscape buffer with native insets already contains the status area.
    // Keep the old and new layers on the same pivot while the card rotates.
    private val centerBuffer get() = insetInBuffer && (path.startsWide || path.turns)
    private var elapsed = 0f
    private var readyAt = Float.POSITIVE_INFINITY
    private var coverToken: IBinder? = null
    private var coverOrdered = false

    val awaitingLandscape get() = path.quarterTurn != 0 && (state == State.MOVED || state == State.SETTLING)

    // Switch axes in the *same* layout pass as the new display size. A display
    // listener can arrive several frames before or after the first landscape draw.
    private val alignCover = if (path.quarterTurn == 0) null else
        View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val host = card.parent as? View
            if (awaitingLandscape && host != null && host.width > host.height) card.rotation = 0f
        }

    /**
     * Keep the original texture attached. The same task draws at primary resolution
     * on another output of the same display before the system moves it. This avoids
     * magnifying the compact layout beyond the final width and snapping back.
     */
    fun prepareLayout(session: VirtualDisplaySession, density: Int): Boolean {
        if (state != State.NEW || destination != null || !card.isAttachedToWindow) return false
        val output = WindowSurfaceTexture(path.screenWidth, path.screenHeight)
        val layer = TextureView(card.context)
        return try {
            layer.alpha = .01f // Let TextureView acquire buffers without obscuring the old frame.
            layer.setSurfaceTexture(output)
            layer.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture) = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                    if (!output.presented() || readyAt.isFinite() || state != State.EXPANDING) return
                    readyAt = elapsed
                }
            }
            card.addView(layer, minOf(card.childCount, 1), FrameLayout.LayoutParams(-1, -1))
            val wideTurn = if (path.wideToWide) path.quarterTurn else null
            if (session.prepareFullscreen(output, path.screenWidth, path.screenHeight, density, path.contentTop, wideTurn)) {
                insetInBuffer = session.providesStatusInset
                if (path.contentTop > 0 && !centerBuffer) {
                    layer.pivotX = width * .5f
                    layer.pivotY = 0f
                }
                destination = layer
                true
            } else false
        } finally {
            if (destination == null) {
                if (layer.parent === card) card.removeView(layer)
                if (!output.isReleased) output.release()
            }
        }
    }

    override fun getOutline(view: View, outline: Outline) {
        val x = floor(insetX).toInt()
        val y = floor(insetY).toInt()
        outline.setRoundRect(x, y, width - x, height - y, radius)
    }

    fun play() {
        if (state != State.NEW) return
        state = State.EXPANDING
        mainHandler.postDelayed(deadline, 800L)
        card.pivotX = if (path.quarterTurn == 0) 0f else width * .5f
        card.pivotY = if (path.quarterTurn == 0) 0f else height * .5f
        alignCover?.let(card::addOnLayoutChangeListener)
        card.outlineProvider = this
        card.clipToOutline = true
        card.alpha = 1f
        render(0f)
        if (path.wideToWide && path.quarterTurn != 0) {
            // Wait for the non-touchable fullscreen layout, but order the
            // surface before the rotating card reaches the launcher's bar.
            card.afterFrameSubmission {
                if (state == State.EXPANDING) coverOrdered = OverlayLayout.orderRotationCover(card)
            }
        }
        animator = ValueAnimator.ofFloat(0f, 1f).also { animation ->
            animation.duration = 300L
            animation.interpolator = linear
            animation.addUpdateListener { render(it.animatedFraction) }
            animation.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = covered()
            })
            animation.start()
        }
    }

    private fun render(fraction: Float) {
        // One animation clock controls translation, clipping and the new texture.
        // Opening the longer axis too early magnifies the old frame before the swap.
        elapsed = fraction
        val progress = if (path.startsWide) path.wideProgress(fraction)
            else windowExpandCurve.getInterpolation(fraction)
        if (destination == null || centerTurn) path.update(progress)
        else path.update(progress, path.revealProgress(fraction, readyAt))
        val scale = path.frameScale(width, height)
        insetX = ((width - path.visibleWidth / scale) * .5f).coerceAtLeast(0f)
        insetY = ((height - path.frameHeight / scale) * .5f).coerceAtLeast(0f)
        radius = path.radius / scale
        if (path.quarterTurn == 0) {
            card.translationX = path.x - insetX * scale
            card.translationY = path.frameTop - insetY * scale
        } else {
            card.rotation = path.quarterTurn * progress
            // A centered child stays centered while WindowManager swaps axes.
            card.translationX = path.x + (path.visibleWidth - path.displayHeight) * .5f
            card.translationY = path.frameTop + (path.frameHeight - path.screenWidth) * .5f
        }
        card.scaleX = scale
        card.scaleY = scale
        val bufferHeight = if (insetInBuffer) path.displayHeight else path.screenHeight
        val fit = if (centerBuffer) path.frameScale(path.screenWidth, bufferHeight) / scale
            else path.coverScale(path.screenWidth, path.screenHeight) / scale
        val offset = insetY + path.statusHeight / scale
        destination?.let { layer ->
            if (readyAt.isFinite()) {
                // When swapping axes, the full layouts have the same scale
                // at the square crop. Switch once without superimposing text.
                layer.alpha = if (centerTurn) {
                    if ((path.visibleWidth > path.frameHeight) == (path.screenWidth > bufferHeight)) 1f else .01f
                } else .01f + .99f * path.layoutOpacity(fraction, readyAt)
            }
            // Compensate the parent transform. Both buffers keep square pixels.
            layer.scaleX = path.screenWidth * fit / width
            layer.scaleY = bufferHeight * fit / height
            if (insetInBuffer && !centerBuffer) layer.translationY = offset - path.contentTop * fit
        }
        if (path.contentTop > 0 && !centerBuffer) {
            // Only extend the old buffer. The new one already contains its status area.
            if (insetInBuffer && destination?.alpha == 1f) card.setStatusSpace(0f, 0f)
            else card.setStatusSpace(offset, minOf(fit, height.toFloat() / bufferHeight))
        }
        card.invalidateOutline()
    }

    private fun covered() {
        if (state != State.EXPANDING) return
        state = State.COVERING
        val layer = destination
        if (layer == null) {
            freeze(::submitCover)
        } else {
            // A delayed task can still be drawing. Never swap in an empty layer.
            layer.alpha = if (readyAt.isFinite()) 1f else 0f
            (layer.surfaceTexture as? WindowSurfaceTexture)?.setPresentationPaused(true)
            submitCover(true)
        }
    }

    private fun submitCover(kept: Boolean) {
        if (state != State.COVERING) return
        if (!kept || !card.isAttachedToWindow) return complete()
        card.afterFrameSubmission {
            if (state == State.COVERING && moveOnce(covered = true)) {
                mainHandler.postDelayed(checkTarget, checkDelay)
            }
        }
    }

    private fun moveOnce(covered: Boolean = false): Boolean {
        if (state == State.DONE) return false
        if (state == State.MOVED || state == State.SETTLING) return true
        state = State.MOVED
        val rotating = covered && path.quarterTurn != 0
        if (rotating && path.wideToWide) {
            coverToken = card.windowToken
            rotatingCover = coverToken
        }
        if (runCatching { transfer(rotating) }.getOrDefault(false)) return true
        close(false)
        return false
    }

    private fun checkFrame() {
        if (state != State.MOVED) return
        // Unavailable WMS query on an older ROM: give it several display frames.
        val ready = if (awaitingLandscape && card.rotation != 0f) false
            else runCatching(targetDrawn).getOrNull()
        if (ready == true || (ready == null && checkDelay >= 48L)) {
            state = State.SETTLING
            // WMS can report drawn one frame before the app consumes the
            // primary insets. Keep the prepared layout opaque for that frame.
            if (immersive && coverOrdered) {
                // SystemUI finishes the bar animation independently of the
                // task's first draw. Keep the existing 800 ms hard deadline.
                val tail = (160L * ValueAnimator.getDurationScale()).toLong().coerceIn(28L, 280L)
                mainHandler.postDelayed(deadline, tail)
            } else if (path.wideToWide || (ready == true && readyAt.isFinite())) mainHandler.postDelayed(deadline, 28L)
            else card.animate().alpha(0f).setDuration(28L).withEndAction { complete() }.start()
        } else {
            checkDelay = (checkDelay + 16L).coerceAtMost(80L)
            mainHandler.postDelayed(checkTarget, checkDelay)
        }
    }

    /** Rotation/timeout commits the exit. Destruction alone must never start a new transfer. */
    fun complete() {
        if (moveOnce()) close(true)
    }

    fun cancel() = close(null)

    private fun close(moved: Boolean?) {
        if (state == State.DONE) return
        state = State.DONE
        if (coverToken != null && rotatingCover === coverToken) rotatingCover = null
        coverToken = null
        mainHandler.removeCallbacks(deadline)
        mainHandler.removeCallbacks(checkTarget)
        animator?.run {
            removeAllListeners()
            removeAllUpdateListeners()
            cancel()
        }
        animator = null
        alignCover?.let(card::removeOnLayoutChangeListener)
        card.animate().cancel()
        if (moved != null) finish(moved)
    }

    companion object {
        @Volatile var rotatingCover: IBinder? = null
            private set
        private val linear = LinearInterpolator()
    }
}

/**
 * A single, fixed-size card clips two independently scaled buffers while an
 * app changes orientation. Neither its TextureView nor the display is resized
 * by animation callbacks. The owner supplies the start and end layouts once.
 */
internal class WindowRotationTransition(
    private val card: WindowCard,
    private val texture: View,
    private val preview: View?,
    private val from: Rect,
    private val to: Rect,
    private val cornerFraction: Float,
    private val onFrame: (Int, Int, Float) -> Unit,
    private val onEnd: () -> Unit,
) : ViewOutlineProvider() {
    val width = maxOf(from.width(), to.width())
    val height = maxOf(from.height(), to.height())
    private val original = card.outlineProvider
    private val animator = ValueAnimator.ofFloat(0f, 1f)
    private var visibleWidth = from.width()
    private var visibleHeight = from.height()
    private var radius = 0f
    private var finished = false
    private var settled = false
    private var submitted = false
    private var requested = false
    private val release = Runnable { finish() }
    private val begin = Runnable {
        if (!finished && !animator.isStarted && !settled) animator.start()
    }

    override fun getOutline(view: View, outline: Outline) {
        outline.setRoundRect(0, 0, visibleWidth, visibleHeight, radius)
    }

    fun play() {
        card.outlineProvider = this
        draw(0f)
        animator.duration = 300L
        animator.interpolator = windowExpandCurve
        animator.addUpdateListener { draw(it.animatedFraction) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                settled = true
                if (preview == null || submitted) finish()
                else mainHandler.postDelayed(release, 150L)
            }
        })
        // Keep t=0 visible while the window changes size. A delayed traversal
        // must not advance the clock past the first part of the motion.
        mainHandler.postDelayed(begin, 48L)
        card.afterFrameSubmission {
            mainHandler.removeCallbacks(begin)
            begin.run()
        }
    }

    /** A layout pass also updates TextureView. Only accept a queued producer buffer. */
    fun frameArrived() {
        if (requested || finished || preview == null) return
        requested = true
        card.afterFrameSubmission {
            if (finished) return@afterFrameSubmission
            submitted = true
            if (settled) finish()
        }
    }

    private fun draw(t: Float) {
        val w = WindowGeometry.turningSide(from.width(), to.width(), t)
        val h = WindowGeometry.turningSide(from.height(), to.height(), t)
        visibleWidth = w.roundToInt()
        visibleHeight = h.roundToInt()
        radius = WindowGeometry.radius(w, h, cornerFraction)
        card.translationX = from.exactCenterX() + (to.exactCenterX() - from.exactCenterX()) * t - w * .5f
        card.translationY = from.exactCenterY() + (to.exactCenterY() - from.exactCenterY()) * t - h * .5f
        fit(texture, to, w, h)
        if (preview != null) {
            fit(preview, from, w, h)
            val blend = if (submitted) WindowGeometry.rotationBlend(w, h, to.width() > to.height()) else 0f
            preview.alpha = 1f - blend
        }
        onFrame(visibleWidth, visibleHeight, radius)
        card.invalidateOutline()
    }

    private fun fit(layer: View, source: Rect, w: Float, h: Float) {
        val scale = WindowGeometry.coverScale(w, h, source.width(), source.height())
        val drawnW = source.width() * scale
        val drawnH = source.height() * scale
        layer.pivotX = 0f
        layer.pivotY = 0f
        layer.scaleX = drawnW / width
        layer.scaleY = drawnH / height
        layer.translationX = (w - drawnW) * .5f
        layer.translationY = (h - drawnH) * .5f
    }

    private fun reset(layer: View) {
        layer.scaleX = 1f
        layer.scaleY = 1f
        layer.translationX = 0f
        layer.translationY = 0f
        layer.resetPivot()
    }

    fun finish() {
        if (finished) return
        finished = true
        mainHandler.removeCallbacks(begin)
        mainHandler.removeCallbacks(release)
        animator.removeAllListeners()
        animator.removeAllUpdateListeners()
        animator.cancel()
        reset(texture)
        preview?.let(::reset)
        card.outlineProvider = original
        onEnd()
    }
}
