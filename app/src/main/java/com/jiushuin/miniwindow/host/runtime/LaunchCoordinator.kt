package com.jiushuin.miniwindow.host.runtime

import android.content.ComponentName
import android.graphics.Rect
import android.os.SystemClock
import com.jiushuin.miniwindow.core.Handoff
import com.jiushuin.miniwindow.core.HandoffKey
import com.jiushuin.miniwindow.core.WindowKey
import com.jiushuin.miniwindow.host.window.WindowScene

internal data class Launch(
    val component: ComponentName?,
    val user: Int,
    val task: Int,
    val x: Int = -1,
    val y: Int = -1,
    val landscape: Boolean = false,
    val mini: Boolean = false,
    val explicitBounds: Rect? = null,
) {
    val key = WindowKey(component?.packageName.orEmpty(), user)
    val gesture = HandoffKey(task, key)
    val valid get() = user >= 0 && (task > 0 || component != null)
    val positioned get() = (explicitBounds != null && !explicitBounds.isEmpty) || (x >= 0 && y >= 0)
}

/** A launch is either staged, waiting for its first surface, or attached, never all three. */
internal object LaunchCoordinator {
    private val staged = Handoff<WindowScene>()
    private val opening = mutableSetOf<WindowScene>()
    private var nextSlot = 0
    fun resetCascade() { nextSlot = 0 }

    private fun existing(request: Launch): WindowScene? {
        fun matches(scene: WindowScene): Boolean {
            if (!scene.active || request.user != scene.userId) return false
            return if (request.component == null) request.task > 0 && scene.taskId == request.task
            else scene.componentName?.packageName == request.component.packageName
        }
        return WindowRuntime.book.state.frontFirst.firstOrNull(::matches) ?: opening.firstOrNull(::matches)
    }

    private fun make(request: Launch, preview: Boolean): WindowScene {
        val offset = if (request.positioned || request.mini) 0 else nextSlot
        val landscape = request.landscape || AndroidTasks.isDefaultDisplayLandscape() ||
            (request.task > 0 && AndroidTasks.isTaskCurrentlyLandscape(request.task))
        val ax = if (request.explicitBounds != null && !request.explicitBounds.isEmpty) {
            request.explicitBounds.centerX()
        } else request.x
        val ay = if (request.explicitBounds != null && !request.explicitBounds.isEmpty) {
            request.explicitBounds.centerY()
        } else request.y
        return WindowScene(
            baseContext = AndroidHost.systemUiContext,
            componentName = request.component,
            userId = request.user,
            taskId = request.task,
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

    fun open(request: Launch, swipe: Boolean) {
        if (!WindowRuntime.ready || !request.valid) return
        if (!swipe) AndroidHost.collapsePanel()
        val prepared = staged.take(request.gesture)?.also { mainHandler.removeCallbacksAndMessages(it) }
        staged.pending?.takeIf { it.key.app == request.key }?.let(::discard)
        val scene = existing(request)
        if (scene != null) {
            prepared?.realDestroy()
            when {
                scene in opening -> return
                request.mini && scene.normal -> scene.enterMiniMode()
                request.mini -> scene.raiseWindowInWms()
                scene.isFloating || scene.isHidden -> scene.restoreToNormalView(request.x, request.y)
                else -> {
                    if (request.positioned) scene.moveToAnchor(request.x, request.y)
                    WindowRuntime.onWindowInteracted(scene.displayId)
                }
            }
            return
        }
        val ready = prepared?.takeIf { it.active && it.isPreparedForHandoff }
        val target = ready ?: make(request, preview = false)
        if (!request.positioned && !request.mini) nextSlot = (nextSlot + 1) % 4
        opening.add(target)
        // An unattached texture has no per-view callback queue yet.
        later(target, 3000L) { if (target in opening) target.realDestroy() }
        if (ready == null) target.start() else target.commitPreparedSwipeWindow()
    }

    fun attached(scene: WindowScene) {
        opening.remove(scene)
        mainHandler.removeCallbacksAndMessages(scene)
    }

    fun released(scene: WindowScene) {
        attached(scene)
        staged.pending?.takeIf { it.window === scene }?.let { staged.remove(it) }
    }

    fun prepare(request: Launch) {
        if (!WindowRuntime.ready || !request.valid || request.task <= 0) return
        staged.pending?.let {
            if (request.gesture == it.key && it.window.active) return
            discard(it)
        }
        if (existing(request) != null) return
        val preview = make(request, preview = true)
        val ticket = staged.stage(request.gesture, preview)
        preview.start()
        if (!preview.active) return
        later(preview, 2200L) { discard(ticket) }
        snapshot(ticket, retried = false)
    }

    fun reveal(task: Int, bounds: Rect?): WindowScene? {
        val ticket = staged.pending ?: return null
        if (task > 0 && ticket.key.taskId != task) return null
        val scene = ticket.window
        if (!scene.active || !scene.isPreparedForHandoff) return null
        return if (scene.revealPreparedOverlay(bounds)) scene else null
    }

    private fun later(owner: WindowScene, delay: Long, action: () -> Unit) {
        mainHandler.postAtTime({ action() }, owner, SystemClock.uptimeMillis() + delay)
    }

    private fun snapshot(ticket: Handoff.Ticket<WindowScene>, retried: Boolean) {
        previewWorker.execute {
            if (ticket !== staged.pending) return@execute
            val task = ticket.key.taskId
            val image = AndroidTasks.captureLiveTaskPreview(task, ticket.key.app.userId)
            mainHandler.post {
                if (staged.pending !== ticket) {
                    if (image != null && image.bitmap.config != android.graphics.Bitmap.Config.HARDWARE) {
                        image.bitmap.recycle()
                    }
                    return@post
                }
                if (image != null) {
                    ticket.window.attachPreparedSnapshot(image.bitmap)
                } else if (!retried) {
                    later(ticket.window, 40L) { snapshot(ticket, retried = true) }
                }
            }
        }
    }

    fun cancel(task: Int) {
        staged.pending?.takeIf { it.key.taskId == task }?.let(::discard)
    }

    private fun discard(ticket: Handoff.Ticket<WindowScene>) {
        staged.remove(ticket)?.realDestroy()
    }

    fun closeAll() {
        staged.pending?.let(::discard)
        opening.toList().forEach { it.realDestroy() }
        HiddenDock.dismissHiddenPicker(immediate = true)
        WindowRuntime.book.state.frontFirst.forEach(AndroidTasks::closeWindowToBackground)
    }
}
