package com.jiushuin.miniwindow.host.runtime

import android.os.IBinder
import android.view.TextureView
import android.view.View
import com.jiushuin.miniwindow.core.PreviewSubmission

/**
 * One owner for preview -> live content. The transfer and the first drawn frame have
 * different deadlines. A texture can receive empty buffers before a task is attached.
 * All events and callbacks run on the host UI thread.
 */
internal class SwipeWindowTransition(
    private val card: View,
    private val texture: View,
    private val staged: Boolean,
    private val waitingForTask: () -> Boolean,
    private val onReady: (fadeMs: Long) -> Unit,
    private val recoverTask: () -> Boolean,
    private val onEmpty: () -> Unit,
    private val wideTargetDrawn: (() -> Boolean?)? = null,
    private val portraitTargetDrawn: (() -> Boolean?)? = null,
) {
    companion object {
        // The launcher has a single foreground gesture. WMS reads the window
        // identity on its own thread, without looking up views or taking a lock.
        @Volatile var rotatingPreview: IBinder? = null
            private set
    }

    private var previewToken: IBinder? = null
    private enum class Phase { PREPARING, MOVING, WAITING_FRAME, SUBMITTING, LIVE, CANCELLED }
    private var phase = Phase.PREPARING
    private var requested = false
    private var preview = false
    // Binder can read the result without blocking either the host or the launcher UI.
    private val submission = PreviewSubmission()
    val previewSubmitted get() = submission.submitted
    private var pendingMove: (() -> Unit)? = null
    private val startMove = Runnable {
        val action = pendingMove
        pendingMove = null
        if (phase == Phase.MOVING) action?.invoke()
    }
    private var frames = 0
    private var earlyBuffer = false
    val live get() = phase == Phase.LIVE
    val acceptsPreview get() = phase <= Phase.WAITING_FRAME

    private val deadline = object : Runnable {
        override fun run() {
            when (phase) {
                Phase.MOVING -> {
                    // A delayed Shell transition is still using the original task.
                    when {
                        waitingForTask() -> mainHandler.postDelayed(this, 250L)
                        recoverTask() -> taskArrived()
                        else -> onEmpty()
                    }
                }
                // A static task may have drawn before the listener was registered.
                // Never invent a frame or displace a task still on the primary display.
                Phase.WAITING_FRAME -> if (recoverTask()) submitFrame() else onEmpty()
                Phase.SUBMITTING -> finish()
                else -> Unit
            }
        }
    }
    private var drawChecks = 0
    private val staticFrame = object : Runnable {
        override fun run() {
            if (phase != Phase.WAITING_FRAME) return
            // A portrait page may have produced its only buffer before routing, or
            // the ROM may own frame delivery. Query draw state only in that fallback.
            if (wideTargetDrawn == null && frames == 0 && portraitTargetDrawn?.invoke() == false) {
                if (drawChecks++ < 3) mainHandler.postDelayed(this, framesMs(3))
                return // A delayed producer can still arrive before the task deadline.
            }
            // During the move a landscape activity can briefly draw a letterboxed
            // copy of its previous buffer. Keep the preview until the new window
            // has drawn. Bound checks for platforms with unreliable draw state.
            if (wideTargetDrawn != null && drawChecks++ < 3 && wideTargetDrawn() == false) {
                mainHandler.postDelayed(this, framesMs(3))
            } else submitFrame()
        }
    }

    fun previewReady() {
        if (!acceptsPreview) return
        preview = true
        if (requested) requestPreview()
    }

    // On a fast swipe the system can collect the prewarmed surface for its
    // rotation fade before the user lifts their finger. Register on attachment,
    // independently of whether the snapshot or the reveal request arrived.
    fun previewAttached(trackRotation: Boolean = true) {
        if (trackRotation) registerRotationToken()
        if (requested && preview) requestPreview()
    }

    private fun registerRotationToken() {
        if (!staged || wideTargetDrawn == null || !acceptsPreview || previewToken != null) return
        val token = card.windowToken ?: return
        previewToken = token
        rotatingPreview = token
    }

    fun requestPreview(onSubmitted: (() -> Unit)? = null) {
        if (!staged || !acceptsPreview) return
        if (onSubmitted != null) submission.observe(onSubmitted)
        requested = true
        if (!preview) return
        registerRotationToken()
        // Early captures can precede attachment. Only reveal with a submission callback.
        if (!card.isAttachedToWindow || card.alpha == 1f) return
        card.alpha = 1f
        card.afterFrameSubmission {
            if (phase == Phase.CANCELLED) return@afterFrameSubmission
            submission.commit()
            mainHandler.removeCallbacks(startMove)
            startMove.run()
        }
    }

    fun beginMove(move: () -> Unit) {
        if (phase != Phase.PREPARING) return
        phase = Phase.MOVING
        requestPreview()
        mainHandler.postDelayed(deadline, 2750L)
        // Never block either UI thread. If Quickstep finished early, give the
        // pending preview at most two frames before proceeding without it.
        if (staged && !previewSubmitted && card.isAttachedToWindow) {
            pendingMove = move
            mainHandler.postDelayed(startMove, framesMs(2))
        } else move()
    }

    private fun framesMs(count: Int): Long {
        val hz = card.display?.refreshRate?.takeIf { it > 0f } ?: 60f
        return (1000f * count / hz).toLong().coerceIn(14L, 50L)
    }

    fun taskArrived() {
        if (phase != Phase.MOVING) return
        pendingMove = null
        mainHandler.removeCallbacks(startMove)
        phase = Phase.WAITING_FRAME
        texture.alpha = 1f
        // A nearly transparent card lets TextureView consume the first real buffer
        // without flashing an opaque empty display when no preview was available.
        if (staged) card.alpha = if (preview) 1f else .01f
        mainHandler.removeCallbacks(deadline)
        mainHandler.postDelayed(deadline, 1200L)
        // The only frame of a static page may already have arrived before routing.
        if (wideTargetDrawn != null || earlyBuffer ||
            (texture is TextureView && (texture.surfaceTexture as? WindowSurfaceTexture)?.tracksProducerFrames != true)
        ) mainHandler.postDelayed(staticFrame, 96L)
    }

    /** Only the first attached buffer may be compared with the gesture preview. */
    fun frameUpdated(produced: Boolean = true): Boolean {
        // Layout can update the texture before the app queues any content.
        if (!produced) return false
        if (phase == Phase.MOVING) earlyBuffer = true
        if (phase != Phase.WAITING_FRAME) return false
        if (frames == 0) mainHandler.removeCallbacks(staticFrame)
        if (wideTargetDrawn != null) {
            // Start the short settling interval once. Repeated frames from a
            // video must never postpone it, and a static page needs no retry.
            if (frames != 0) return false
            frames = 1
            mainHandler.postDelayed(staticFrame, framesMs(6))
            return true
        }
        if (++frames == 1) {
            // A static app may not produce a second buffer.
            mainHandler.postDelayed(staticFrame, framesMs(if (preview) 3 else 2))
            return true
        }
        submitFrame()
        return false
    }

    private fun submitFrame() {
        if (phase != Phase.WAITING_FRAME) return
        phase = Phase.SUBMITTING
        // With no snapshot, blend the first submitted buffer over the original
        // backdrop. The producer can still be entering its new display.
        if (staged) card.alpha = if (preview) 1f else .45f
        clearTimers()
        mainHandler.postDelayed(deadline, 120L)
        card.afterFrameSubmission { finish() }
    }

    private fun finish() {
        if (phase != Phase.SUBMITTING) return
        phase = Phase.LIVE
        // A missing snapshot can take the live fallback without a preview commit.
        submission.stopListening()
        releasePreviewToken()
        if (staged && !preview) card.alpha = 1f
        clearTimers()
        onReady(if (staged && preview) 0L else framesMs(3).coerceAtLeast(20L))
    }

    private fun clearTimers() {
        mainHandler.removeCallbacks(deadline)
        mainHandler.removeCallbacks(staticFrame)
        mainHandler.removeCallbacks(startMove)
        pendingMove = null
    }

    private fun releasePreviewToken() {
        val token = previewToken ?: return
        if (rotatingPreview === token) rotatingPreview = null
        previewToken = null
    }

    fun cancel() {
        phase = Phase.CANCELLED
        releasePreviewToken()
        submission.cancel()
        clearTimers()
    }
}
