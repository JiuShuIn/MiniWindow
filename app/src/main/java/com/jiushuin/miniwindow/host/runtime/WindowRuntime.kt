package com.jiushuin.miniwindow.host.runtime

import android.app.ActivityManager
import android.app.TaskStackListener
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.core.MiniWindowPlacement
import com.jiushuin.miniwindow.core.WindowRegistry
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.host.hook.TaskMigrationHook
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.window.WindowScene
import kotlin.math.roundToInt

internal val WindowScene.active get() = !isClosing && !isDestroyed
internal val WindowScene.normal get() = active && !isHidden && !isMiniWindow && !isExpandingToFullscreen

/** All mutations, including changes from the task stack and Binder, run on the WM UI thread. */
internal object WindowRuntime {
    val windowRegistry = WindowRegistry<WindowScene>()
    val hasActiveWindows get() = windowRegistry.state.size != 0
    val backTarget get() = windowRegistry.state.focusTarget?.takeIf { it.normal }

    @Volatile var ready = false
        private set
    @Volatile var preferredPortraitWidthPx = 0
    @Volatile var options = WindowOptions()
        private set
    private var lastInteraction = 0L
    private val transfers = mutableMapOf<Int, Transfer>()
    @Volatile private var transferPending = false
    private val resumeTransfers = Runnable {
        transfers.values.toList().forEach { it.recheck() }
    }

    /** The hook can run under the WM lock. Recheck on the UI queue after it returns. */
    fun transitionFinished() {
        if (transferPending && !mainHandler.hasCallbacks(resumeTransfers)) mainHandler.post(resumeTransfers)
    }

    fun systemReady(ams: Any) {
        if (ready) return
        AndroidHostServices.bind(ams)
        XposedHelpers.callMethod(AndroidHostServices.activityTaskManager, "registerTaskStackListener", Tasks)
        ready = true
    }

    private object Tasks : TaskStackListener() {
        // Starting an Activity from a different package inside the same task need
        // not generate either a display change or a moved-to-front callback.
        override fun onTaskStackChanged() = FrameRateController.onTaskStackChanged()

        override fun onTaskDisplayChanged(taskId: Int, newDisplayId: Int) {
            if (!hasActiveWindows && !FrameRateController.needsPrimaryCheck) return
            runOnMainThread { route(taskId, newDisplayId) }
        }

        override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
            if (!hasActiveWindows && !FrameRateController.needsPrimaryCheck) return
            val task = taskInfo.taskId
            val display = runCatching { XposedHelpers.getIntField(taskInfo, "displayId") }.getOrNull() ?: return
            val target = getWindow(display)
            if (target == null) {
                if (display >= Display.DEFAULT_DISPLAY && FrameRateController.needsPrimaryCheck) {
                    FrameRateController.onTaskOutsideWindows(task)
                }
                return
            }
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
                windowRegistry.ownerOf(task)?.let { getWindow(it) }?.setVirtualDisplayRotation(request)
            }
        }
    }

    private fun route(task: Int, display: Int, front: Boolean = false) {
        val emptied = windowRegistry.route(task, display, front)
        getWindow(display)?.let { target ->
            transfers[task]?.takeIf { it.scene === target }?.cancel()
            target.markTaskArrivedOnDisplay()
        }
        val former = emptied?.let(::getWindow)
        if (former != null && former.active && !former.isExpandingToFullscreen) {
            former.realDestroy()
            if (display == Display.DEFAULT_DISPLAY) {
                TaskMigrationHook.markTaskTracked(task)
                SystemTaskController.restoreTaskSurfaceLayerAndFocus(task)
            }
        }
        if (display >= Display.DEFAULT_DISPLAY && !isManagedDisplay(display)) {
            FrameRateController.onTaskOutsideWindows(task, displayChanged = true)
        } else {
            FrameRateController.reconcile()
        }
    }

    fun attach(scene: WindowScene): Boolean {
        val oldFocus = windowRegistry.state.focusTarget
        if (!scene.active || !windowRegistry.attach(scene.displayId, scene, scene.normal)) return false
        WindowHostBinder.inputRoutingChanged()
        WindowLaunchController.attached(scene)
        reflectFocusChange(oldFocus)
        FrameRateController.reconcile()
        HiddenDockController.raiseHiddenDockInWms()
        // Wait for successful display creation before evicting a healthy window.
        windowRegistry.overflow(options.limit) { it.active }.forEach(SystemTaskController::closeWindowToBackground)
        return true
    }

    fun detach(scene: WindowScene) {
        WindowLaunchController.released(scene)
        com.jiushuin.miniwindow.host.hook.WindowImeBridge.forget(scene)
        if (!windowRegistry.detach(scene.displayId, scene)) return
        WindowHostBinder.inputRoutingChanged()
        FrameRateController.reconcile(immediate = true)
        transfers.values.filter { it.scene === scene }.forEach { it.cancel() }
    }

    fun getWindow(displayId: Int) = windowRegistry.state[displayId]
    fun isManagedDisplay(displayId: Int) = displayId > 0 && getWindow(displayId) != null
    fun hasTaskOnDisplay(displayId: Int) = windowRegistry.hasTasks(displayId)
    fun hasPendingMove(task: Int) = task in transfers

    fun recoverTask(scene: WindowScene): Boolean {
        val display = scene.displayId
        if (getWindow(display) !== scene || !scene.active) return false
        if (hasTaskOnDisplay(display)) return true
        val task = SystemTaskController.findTopTask(display)
        if (task <= 0) return false
        route(task, display, front = true)
        return true
    }
    fun getTopTaskIdOnDisplay(displayId: Int) = windowRegistry.topTask(displayId) ?: -1

    fun onWindowInteracted(displayId: Int, restoring: Boolean = false) = runOnMainThread {
        val window = getWindow(displayId)?.takeIf { it.active } ?: return@runOnMainThread
        lastInteraction = SystemClock.uptimeMillis()
        HiddenDockController.dismissHiddenPicker()
        val previous = windowRegistry.state.focusTarget
        if (windowRegistry.promote(displayId, window.normal)) {
            window.raiseWindowInWms()
            HiddenDockController.raiseHiddenDockInWms()
        }
        if (previous !== windowRegistry.state.focusTarget || restoring) {
            WindowHostBinder.inputRoutingChanged()
            reflectFocusChange(previous, restoring)
            FrameRateController.reconcile(immediate = restoring)
        }
    }

    fun clearBackFocusIfMatches(displayId: Int, transitioning: Boolean = false) {
        if (windowRegistry.blur(displayId)) {
            WindowHostBinder.inputRoutingChanged()
            getWindow(displayId)?.setFocusedHighlight(false, transitioning)
            if (!transitioning) FrameRateController.reconcile()
        }
    }

    private fun reflectFocusChange(previous: WindowScene?, restoring: Boolean = false) {
        val current = windowRegistry.state.focusTarget
        if (previous !== current) {
            previous?.setFocusedHighlight(false)
            current?.setFocusedHighlight(true, transitioning = restoring)
        }
    }

    fun touchDown(x: Float, y: Float) {
        if (windowRegistry.state.focused < 0 && !HiddenDockController.showing) return
        runOnMainThread {
            HiddenDockController.dismissHiddenPicker()
            val state = windowRegistry.state
            if (state.focused < 0 || SystemClock.uptimeMillis() - lastInteraction < 120L) return@runOnMainThread
            val metrics = AndroidHostServices.systemUiContext.resources.displayMetrics
            val edge = 42f * metrics.density
            if (x <= edge || x >= DisplayChangeObserver.width - edge) return@runOnMainThread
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
            AndroidHostServices.sendToWindow(event, scene.displayId)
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
        val occupied = windowRegistry.state.frontFirst.mapNotNull {
            if (it === requester || !it.active || it.isHidden || !it.isMiniWindow) return@mapNotNull null
            val (left, y, h) = it.getMiniSlotMetrics()
            MiniWindowPlacement.Slot(left, y, h)
        }
        val slot = MiniWindowPlacement.choose(MiniWindowPlacement.Slot(preferLeft, preferredY, reqHeight),
            minY, maxY, (12 * AndroidHostServices.systemUiContext.resources.displayMetrics.density).roundToInt(), occupied)
        return slot.left to slot.center
    }

    fun updateOptions(requested: WindowOptions, reset: Boolean = false) {
        if (!reset && requested == options) return
        val next = requested.normalized()
        if (next == options && !reset) return
        val previous = options
        if (reset || next.portrait != previous.portrait) preferredPortraitWidthPx = 0
        if (reset) WindowLaunchController.resetCascade()
        val fpsChanged = !next.sameFrameRatesAs(previous)
        val relayout = reset || !next.sameLayoutAs(previous)
        options = next
        if (relayout || fpsChanged) DisplayChangeObserver.applyOptions(next, reset)
        if (fpsChanged) FrameRateController.reconcile(immediate = FrameRateController.hasActiveOverrides)
    }

    fun moveTaskToDisplay(task: Int, display: Int, retry: Boolean = false) {
        val target = getWindow(display)?.takeIf { it.active && it.taskId == task } ?: return
        if (task <= 0 || transfers[task]?.scene === target) return
        transfers[task]?.cancel()
        val next = Transfer(task, target, retry)
        transfers[task] = next
        transferPending = true
        next.run()
    }

    private class Transfer(val task: Int, val scene: WindowScene, val retry: Boolean) : Runnable {
        private val deadline = SystemClock.uptimeMillis() + 1920L
        private var delay = if (TaskMigrationHook.observesTransitionEnd) 48L else 16L

        fun recheck() {
            mainHandler.removeCallbacks(this)
            run()
        }

        fun cancel() {
            if (transfers[task] === this) transfers.remove(task)
            transferPending = transfers.isNotEmpty()
            mainHandler.removeCallbacks(this)
        }
        override fun run() {
            if (transfers[task] !== this) return
            val destination = scene.displayId
            if (!scene.active || getWindow(destination) !== scene) return cancel()
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining > 0L && hostTrace("MiniWindow.checkTransition") {
                    SystemTaskController.isTaskInActiveTransition(task)
                }) {
                // A finish callback rechecks immediately. Keep a bounded fallback for missed events.
                mainHandler.postDelayed(this, minOf(delay, remaining))
                delay = minOf(80L, delay + delay / 2)
                return
            }
            cancel()
            runCatching {
                TaskMigrationHook.markTaskTracked(task)
                hostTrace("MiniWindow.moveTask") { AndroidHostServices.moveTask(task, destination) }
                // Some versions return before the task actually changes display.
                if (!hasTaskOnDisplay(destination) && SystemTaskController.isOnDisplay(task, destination)) {
                    route(task, destination, front = true)
                }
                // Start the recovery clock only after the actual move. A Shell transition
                // may hold the first request for longer than the entire retry interval.
                if (!retry && scene.active && getWindow(destination) === scene && !hasTaskOnDisplay(destination)) {
                    scene.verifyTaskMove()
                }
            }.onFailure {
                HostLog.w("Task move failed, reopening its component", it)
                if (scene.active) startComponent(scene)
            }
        }
    }

    fun startComponent(scene: WindowScene) {
        val component = scene.componentName
        if (component == null || scene.userId < 0) return scene.realDestroy()
        runCatching { AndroidHostServices.launch(component, scene.userId, scene.displayId) }
            .onFailure {
                HostLog.w("Could not open activity in a window", it)
                scene.realDestroy()
            }
    }
}
