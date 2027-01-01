package com.jiushuin.miniwindow.host.runtime

import android.graphics.Rect
import android.os.SystemClock
import com.jiushuin.miniwindow.core.Handoff
import com.jiushuin.miniwindow.core.SwipePrewarm
import com.jiushuin.miniwindow.ipc.WindowOpenRequest
import com.jiushuin.miniwindow.host.window.WindowScene

/** A launch is either staged, waiting for its first surface, or attached, never all three. */
internal object WindowLaunchController {
    private val staged = Handoff<WindowScene>()
    private val opening = mutableSetOf<WindowScene>()
    private val reopenAfterFrame = mutableMapOf<WindowScene, WindowOpenRequest>()
    private val previews = mutableMapOf<WindowScene, TaskPreview>()
    private var nextSlot = 0
    fun resetCascade() { nextSlot = 0 }

    private fun existing(request: WindowOpenRequest): WindowScene? {
        fun matches(scene: WindowScene): Boolean {
            if (!scene.active || request.userId != scene.userId) return false
            return if (request.component == null) request.taskId > 0 && scene.taskId == request.taskId
            else scene.componentName?.packageName == request.component.packageName
        }
        return WindowRuntime.windowRegistry.state.frontFirst.firstOrNull(::matches) ?: opening.firstOrNull(::matches)
    }

    private fun make(request: WindowOpenRequest, preview: Boolean): WindowScene {
        val offset = if (request.positioned || request.mini) 0 else nextSlot
        // The launcher has already mapped both axes for a prepared swipe. Home
        // can turn while the async request is queued, independently of the task.
        val landscape = if (preview && request.preferLandscape != null) request.preferLandscape
            else request.preferLandscape == true || SystemTaskController.isDefaultDisplayLandscape() ||
                (request.taskId > 0 && SystemTaskController.isTaskCurrentlyLandscape(request.taskId))
        val ax = if (request.explicitBounds != null && !request.explicitBounds.isEmpty) {
            request.explicitBounds.centerX()
        } else request.x
        val ay = if (request.explicitBounds != null && !request.explicitBounds.isEmpty) {
            request.explicitBounds.centerY()
        } else request.y
        return WindowScene(
            baseContext = AndroidHostServices.systemUiContext,
            componentName = request.component,
            userId = request.userId,
            taskId = request.taskId,
            config = WindowRuntime.options,
            directToMini = request.mini,
            anchorX = ax,
            anchorY = ay,
            cascadeIndex = offset,
            initialLandscape = landscape,
            startHiddenForHandoff = preview,
            explicitBounds = request.explicitBounds,
        )
    }

    fun open(request: WindowOpenRequest, swipe: Boolean) {
        if (!WindowRuntime.ready || !request.valid) return
        if (!swipe) AndroidHostServices.collapsePanel()
        val prepared = staged.pending?.takeIf { swipe && it.key == request.gesture }?.let(::takePreview)
        staged.pending?.takeIf { it.key.app == request.key }?.let(::discard)
        val scene = existing(request)
        if (scene != null) {
            prepared?.realDestroy()
            // Until first presentation the handoff owns both layout and touchability.
            if (scene in opening || !scene.hasLiveContent) reopenAfterFrame[scene] = request
            else reopen(scene, request)
            return
        }
        val ready = prepared?.takeIf { it.active && it.isPreparedForHandoff }
        val target = ready ?: make(request, preview = false)
        if (!request.positioned && !request.mini) nextSlot = (nextSlot + 1) % 4
        opening.add(target)
        // An unattached texture has no per-view callback queue yet.
        later(target, 3000L) { if (target in opening) target.realDestroy() }
        if (ready == null) {
            if (!request.mini && request.taskId > 0) snapshot(target)
            target.start()
        } else target.commitPreparedSwipeWindow()
    }

    private fun reopen(scene: WindowScene, request: WindowOpenRequest) {
        if (!scene.active || scene.isExpandingToFullscreen) return
        when {
            !request.mini -> scene.restoreToNormalView(request.x, request.y)
            scene.normal -> scene.enterMiniMode()
            else -> {
                if (scene.isHidden) scene.revealFromHidden()
                WindowRuntime.onWindowInteracted(scene.displayId)
            }
        }
    }

    fun presented(scene: WindowScene) {
        reopenAfterFrame.remove(scene)?.let { reopen(scene, it) }
    }

    fun attached(scene: WindowScene) {
        opening.remove(scene)
        mainHandler.removeCallbacksAndMessages(scene)
    }

    fun released(scene: WindowScene) {
        reopenAfterFrame.remove(scene)
        cancelPreview(scene)
        attached(scene)
        staged.pending?.takeIf { it.window === scene }?.let(::takePreview)
    }

    fun prepare(request: WindowOpenRequest) {
        if (!WindowRuntime.ready || !request.valid || request.taskId <= 0) return
        staged.pending?.let {
            if (request.gesture == it.key && it.window.active) {
                // The finger can move between arming the gesture and releasing it.
                it.window.updatePreparedBounds(request.explicitBounds)
                renewPreviewTimeout(it)
                return
            }
            discard(it)
        }
        if (existing(request) != null) return
        val preview = make(request, preview = true)
        val ticket = staged.stage(request.gesture, preview)
        // The worker can capture in parallel with view construction. Delivery is
        // posted back to this looper after start() has built the preview bridge.
        snapshot(preview, ticket)
        preview.start()
        if (!preview.active) return
        renewPreviewTimeout(ticket)
    }

    private fun renewPreviewTimeout(ticket: Handoff.Ticket<WindowScene>) {
        // Renew only the expiry. The scene may also have a snapshot retry queued.
        mainHandler.removeCallbacksAndMessages(ticket)
        later(ticket, SwipePrewarm.HOST_TIMEOUT_MS) { discard(ticket) }
    }

    /** A match is not a drawn preview. Only acknowledge the submitted frame of this ticket. */
    fun requestReveal(task: Int, bounds: Rect?, onSubmitted: (() -> Unit)? = null): Boolean {
        val ticket = staged.pending ?: return false
        if (ticket.key.taskId != task) return false
        if (onSubmitted == null && ticket.window.hasSubmittedPreview) return staged.pending === ticket
        runOnMainThread {
            if (staged.pending === ticket && ticket.window.active) {
                runCatching {
                    ticket.window.updatePreparedBounds(bounds)
                    ticket.window.revealPreparedOverlay(onSubmitted?.let { notify ->
                        { if (staged.pending === ticket && ticket.window.active) notify() }
                    })
                }.onFailure { discard(ticket) }
            }
        }
        return false
    }

    private fun later(owner: Any, delay: Long, action: () -> Unit) {
        mainHandler.postAtTime({ action() }, owner, SystemClock.uptimeMillis() + delay)
    }

    fun cancelPreview(scene: WindowScene) {
        previews.remove(scene)?.cancel()
    }

    private fun snapshot(scene: WindowScene, ticket: Handoff.Ticket<WindowScene>? = null, retried: Boolean = false) {
        val request = TaskPreview(scene.taskId, scene.userId, live = ticket != null) { image ->
            previews.remove(scene)
            // A commit may already have consumed the ticket. Its scene still
            // owns the preview until the first live frame or destruction.
            if (image != null) {
                scene.attachPreparedSnapshot(image)
            } else if (!retried && ticket != null && staged.pending === ticket && scene.active) {
                later(scene, 40L) {
                    if (staged.pending === ticket && scene.active) snapshot(scene, ticket, retried = true)
                }
            }
        }
        previews.put(scene, request)?.cancel()
        previewWorker.execute(request)
    }

    fun cancel(task: Int) {
        staged.pending?.takeIf { it.key.taskId == task }?.let(::discard)
    }

    private fun takePreview(ticket: Handoff.Ticket<WindowScene>): WindowScene? {
        val scene = staged.remove(ticket) ?: return null
        mainHandler.removeCallbacksAndMessages(ticket)
        mainHandler.removeCallbacksAndMessages(scene)
        return scene
    }

    private fun discard(ticket: Handoff.Ticket<WindowScene>) {
        takePreview(ticket)?.realDestroy()
    }

    fun closeAll() {
        staged.pending?.let(::discard)
        opening.toList().forEach { it.realDestroy() }
        HiddenDockController.dismissHiddenPicker(immediate = true)
        WindowRuntime.windowRegistry.state.frontFirst.forEach(SystemTaskController::closeWindowToBackground)
    }
}
