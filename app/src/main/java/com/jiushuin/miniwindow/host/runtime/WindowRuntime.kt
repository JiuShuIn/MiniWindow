package com.jiushuin.miniwindow.host.runtime

import android.app.ActivityManager
import android.app.TaskStackListener
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.core.EdgePlacement
import com.jiushuin.miniwindow.core.WindowBook
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.host.hook.HookReload
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.window.WindowScene
import kotlin.math.roundToInt

internal val WindowScene.active get() = !isClosing && !isDestroyed
internal val WindowScene.normal get() = active && !isHidden && !isFloating && !isExpandingToFullscreen

/** All mutations, including changes from the task stack and Binder, run on the WM UI thread. */
internal object WindowRuntime {
    val book = WindowBook<WindowScene>()
    val hasActiveWindows get() = book.state.size != 0
    val backTarget get() = book.state.focusTarget?.takeIf { it.normal }

    @Volatile var ready = false
        private set
    @Volatile var preferredPortraitWidthPx = 0
    @Volatile var options = WindowOptions()
        private set
    private var lastInteraction = 0L
    private val transfers = mutableMapOf<Int, Transfer>()

    fun systemReady(ams: Any) {
        if (ready) return
        AndroidHost.bind(ams)
        XposedHelpers.callMethod(AndroidHost.activityTaskManager, "registerTaskStackListener", Tasks)
        ready = true
    }

    private object Tasks : TaskStackListener() {
        override fun onTaskDisplayChanged(taskId: Int, newDisplayId: Int) {
            if (!hasActiveWindows) return
            runOnMainThread { route(taskId, newDisplayId) }
        }

        override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
            if (!hasActiveWindows) return
            val task = taskInfo.taskId
            val display = runCatching { XposedHelpers.getIntField(taskInfo, "displayId") }.getOrNull() ?: return
            val target = getWindow(display) ?: return
            runOnMainThread {
                if (target === getWindow(display)) route(task, display, front = true)
            }
        }

        override fun onTaskRemovalStarted(taskInfo: ActivityManager.RunningTaskInfo) {
            if (!hasActiveWindows) return
            val task = taskInfo.taskId
            runOnMainThread { route(task, Display.INVALID_DISPLAY) }
        }

        override fun onTaskRemoved(taskId: Int) {
            if (hasActiveWindows) runOnMainThread { route(taskId, Display.INVALID_DISPLAY) }
        }

        override fun onActivityRequestedOrientationChanged(taskId: Int, requestedOrientation: Int) =
            rotate(taskId, requestedOrientation)

        override fun onTaskRequestedOrientationChanged(taskId: Int, requestedOrientation: Int) =
            rotate(taskId, requestedOrientation)

        private fun rotate(task: Int, request: Int) {
            if (!hasActiveWindows) return
            runOnMainThread {
                book.ownerOf(task)?.let { getWindow(it) }?.setVirtualDisplayRotation(request)
            }
        }
    }

    private fun route(task: Int, display: Int, front: Boolean = false) {
        val emptied = book.route(task, display, front)
        getWindow(display)?.let { target ->
            transfers[task]?.takeIf { it.scene === target }?.cancel()
            target.markTaskArrivedOnDisplay()
        }
        val former = emptied?.let(::getWindow) ?: return
        if (!former.active || former.isExpandingToFullscreen) return
        former.realDestroy()
        if (display == Display.DEFAULT_DISPLAY) {
            HookReload.markTaskTracked(task)
            AndroidTasks.restoreTaskSurfaceLayerAndFocus(task)
        }
    }

    fun attach(scene: WindowScene): Boolean {
        val oldFocus = book.state.focusTarget
        if (!scene.active || !book.attach(scene.displayId, scene, scene.normal)) return false
        WindowEndpoint.presenceChanged()
        LaunchCoordinator.attached(scene)
        reflectFocusChange(oldFocus)
        HiddenDock.raiseHiddenDockInWms()
        // Wait for successful display creation before evicting a healthy window.
        book.overflow(options.limit) { it.active }.forEach(AndroidTasks::closeWindowToBackground)
        return true
    }

    fun detach(scene: WindowScene) {
        LaunchCoordinator.released(scene)
        com.jiushuin.miniwindow.host.hook.KeyboardBridge.forget(scene)
        if (!book.detach(scene.displayId, scene)) return
        WindowEndpoint.presenceChanged()
        transfers.values.filter { it.scene === scene }.forEach { it.cancel() }
    }

    fun getWindow(displayId: Int) = book.state[displayId]
    fun isManagedDisplay(displayId: Int) = displayId > 0 && getWindow(displayId) != null
    fun getManagedDisplayIds() = book.state.displays()
    fun hasTaskOnDisplay(displayId: Int) = book.hasTasks(displayId)
    fun hasPendingMove(task: Int) = task in transfers
    fun getTopTaskIdOnDisplay(displayId: Int) = book.topTask(displayId) ?: -1

    fun onWindowInteracted(displayId: Int) = runOnMainThread {
        val window = getWindow(displayId)?.takeIf { it.active } ?: return@runOnMainThread
        lastInteraction = SystemClock.uptimeMillis()
        HiddenDock.dismissHiddenPicker()
        val previous = book.state.focusTarget
        if (book.promote(displayId, window.normal)) {
            window.raiseWindowInWms()
            HiddenDock.raiseHiddenDockInWms()
        }
        reflectFocusChange(previous)
    }

    fun clearBackFocusIfMatches(displayId: Int) {
        if (book.blur(displayId)) getWindow(displayId)?.setFocusedHighlight(false)
    }

    private fun reflectFocusChange(previous: WindowScene?) {
        val current = book.state.focusTarget
        if (previous !== current) {
            previous?.setFocusedHighlight(false)
            current?.setFocusedHighlight(true)
        }
    }

    fun touchDown(x: Float, y: Float) {
        if (book.state.focused < 0 && !HiddenDock.showing) return
        runOnMainThread {
            HiddenDock.dismissHiddenPicker()
            val state = book.state
            if (state.focused < 0 || SystemClock.uptimeMillis() - lastInteraction < 120L) return@runOnMainThread
            val metrics = AndroidHost.systemUiContext.resources.displayMetrics
            val edge = 42f * metrics.density
            if (x <= edge || x >= ScreenMonitor.width - edge) return@runOnMainThread
            val slop = (8f * metrics.density).roundToInt()
            val hit = state.frontFirst.any { scene ->
                scene.normal && scene.getScreenBounds().let { rect ->
                    x >= rect.left - slop && x < rect.right + slop &&
                        y >= rect.top - slop && y < rect.bottom + slop
                }
            }
            if (!hit) clearBackFocusIfMatches(state.focused)
        }
    }

    fun back(scene: WindowScene) = runOnMainThread {
        if (scene !== backTarget) return@runOnMainThread
        val pressed = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = KeyEvent(pressed, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK,
                0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            AndroidHost.sendToWindow(event, scene.displayId)
        }
        runCatching {
            send(KeyEvent.ACTION_DOWN)
            send(KeyEvent.ACTION_UP)
        }.onFailure { HostLog.w("MiniWindow back dispatch failed", it) }
    }

    fun resolveNonOverlappingMiniSlot(
        requester: WindowScene, preferLeft: Boolean, preferredY: Int,
        reqHeight: Int, minY: Int, maxY: Int,
    ): Pair<Boolean, Int> {
        val occupied = book.state.frontFirst.mapNotNull {
            if (it === requester || !it.active || it.isHidden || !it.isFloating) return@mapNotNull null
            val (left, y, h) = it.getMiniSlotMetrics()
            EdgePlacement.Slot(left, y, h)
        }
        val slot = EdgePlacement.choose(EdgePlacement.Slot(preferLeft, preferredY, reqHeight),
            minY, maxY, (12 * AndroidHost.systemUiContext.resources.displayMetrics.density).roundToInt(), occupied)
        return slot.left to slot.center
    }

    fun updateOptions(requested: WindowOptions, reset: Boolean = false) {
        val next = requested.normalized()
        if (next == options && !reset) return
        if (reset || next.portrait != options.portrait) preferredPortraitWidthPx = 0
        if (reset) LaunchCoordinator.resetCascade()
        val relayout = reset || options.copy(limit = next.limit) != next
        options = next
        if (relayout) ScreenMonitor.applyOptions(next, reset)
    }

    fun moveTaskToDisplay(task: Int, display: Int) {
        val target = getWindow(display)?.takeIf { it.active && it.taskId == task } ?: return
        if (task <= 0 || transfers[task]?.scene === target) return
        transfers[task]?.cancel()
        val next = Transfer(task, target)
        transfers[task] = next
        next.run()
    }

    private class Transfer(val task: Int, val scene: WindowScene) : Runnable {
        private val startedAt = SystemClock.uptimeMillis()
        private val deadline = startedAt + 1920L
        fun cancel() {
            if (transfers[task] === this) transfers.remove(task)
            mainHandler.removeCallbacks(this)
        }
        override fun run() {
            if (transfers[task] !== this) return
            val destination = scene.displayId
            if (!scene.active || getWindow(destination) !== scene) return cancel()
            val now = SystemClock.uptimeMillis()
            val remaining = deadline - now
            if (remaining > 0L && AndroidTasks.isTaskInActiveTransition(task)) {
                val step = if (now - startedAt < 200L) 8L else 16L
                mainHandler.postDelayed(this, minOf(step, remaining))
                return
            }
            cancel()
            runCatching {
                HookReload.markTaskTracked(task)
                AndroidHost.moveTask(task, destination)
                scene.markTaskArrivedOnDisplay()
            }.onFailure {
                HostLog.w("Task move failed, reopening its component", it)
                if (scene.active) startComponent(scene)
            }
        }
    }

    fun startComponent(scene: WindowScene) {
        val component = scene.componentName
        if (component == null || scene.userId < 0) return scene.realDestroy()
        runCatching { AndroidHost.launch(component, scene.userId, scene.displayId) }
            .onFailure {
                HostLog.w("Could not open activity in a window", it)
                scene.realDestroy()
            }
    }
}
