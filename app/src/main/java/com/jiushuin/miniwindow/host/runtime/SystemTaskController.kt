package com.jiushuin.miniwindow.host.runtime

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.WindowInsets
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.host.hook.TaskMigrationHook
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.hook.loadClass
import com.jiushuin.miniwindow.host.window.WindowScene
import java.util.function.Consumer

/** Android 16 task transitions, layer ordering and input repair. */
internal object SystemTaskController {
    private const val TAG = "SystemTaskController"
    private val activityManagerService get() = AndroidHostServices.ams
    private val windowRegistry get() = WindowRuntime.windowRegistry

    /** Resolve a currently attached task only, without restoring it from recents. */
    private fun findTaskInRoot(root: Any, taskId: Int): Any? {
        if (taskId < 1) return null
        return runCatching { XposedHelpers.callMethod(root, "anyTaskForId", taskId, 0) }
            .recoverCatching { XposedHelpers.callMethod(root, "anyTaskForId", taskId, 0, null, false) }
            .recoverCatching { XposedHelpers.callMethod(root, "getTask", taskId) }
            .recoverCatching { XposedHelpers.callMethod(root, "anyTaskForId", taskId) }.getOrNull()
    }

    /** An app-supplied recent-task id is a hint. Never transfer a different app or user. */
    fun matchesTask(taskId: Int, app: String?, profile: Int): Boolean = runCatching {
        val wm = AndroidHostServices.iWindowManager
        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val task = findTaskInRoot(XposedHelpers.getObjectField(wm, "mRoot"), taskId)
                ?: return@synchronized false
            if (XposedHelpers.getIntField(task, "mUserId") != profile) return@synchronized false
            val info = XposedHelpers.callMethod(task, "getTaskInfo") as android.app.ActivityManager.RunningTaskInfo
            if (app == null) info.topActivity != null && !info.baseIntent.hasCategory(android.content.Intent.CATEGORY_HOME)
            else app == info.baseActivity?.packageName || app == info.topActivity?.packageName ||
                app == info.baseIntent.component?.packageName
        }
    }.getOrDefault(false)

    fun isOnDisplay(taskId: Int, displayId: Int): Boolean = runCatching {
        val wm = AndroidHostServices.iWindowManager
        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val task = findTaskInRoot(XposedHelpers.getObjectField(wm, "mRoot"), taskId)
                ?: return@synchronized false
            XposedHelpers.callMethod(task, "getDisplayId") == displayId
        }
    }.getOrDefault(false)

    /** Used only on timeout if this platform missed both task listener callbacks. */
    fun findTopTask(displayId: Int): Int = queryRunningTasks(64)
        .firstOrNull { readTaskDisplayId(it) == displayId }?.let(::readTaskId) ?: -1

    /** Null denotes a platform with no compatible draw-state query. */
    fun taskDrawnOnDisplay(
        taskId: Int, displayId: Int, expectWide: Boolean = false, expectedStatus: Boolean? = null,
    ): Boolean? = runCatching {
        val wm = AndroidHostServices.iWindowManager
        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val task = findTaskInRoot(XposedHelpers.getObjectField(wm, "mRoot"), taskId)
                ?: return@synchronized false
            if (XposedHelpers.callMethod(task, "getDisplayId") != displayId) return@synchronized false
            // A moved task can be drawn on the right display while still
            // carrying the portrait configuration from the previous frame.
            if (expectWide) {
                val bounds = XposedHelpers.callMethod(task, "getBounds") as? Rect
                if (bounds != null && bounds.width() <= bounds.height()) return@synchronized false
            }
            val activity = XposedHelpers.callMethod(task, "getTopVisibleActivity") ?: return@synchronized false
            val window = XposedHelpers.callMethod(activity, "findMainWindow") ?: return@synchronized false
            val drawn = XposedHelpers.callMethod(window, "isDrawn") as? Boolean
            if (drawn == true && expectWide && expectedStatus != null) {
                // The task can already be landscape while its main window
                // still has the launcher's frame or its visible status bar.
                val top = landscapeStatusInset(window)
                if (top != null && (top > 0) != expectedStatus) return@synchronized false
            }
            drawn
        }
    }.getOrNull()

    fun taskSurface(taskId: Int): SurfaceControl? = runCatching {
        val wm = AndroidHostServices.iWindowManager
        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val found = findTaskInRoot(XposedHelpers.getObjectField(wm, "mRoot"), taskId)
                ?: return@synchronized null
            val handle = runCatching { XposedHelpers.callMethod(found, "getSurfaceControl") as? SurfaceControl }
                .getOrNull()?.takeIf { it.isValid }
            handle ?: (XposedHelpers.getObjectField(found, "mSurfaceControl") as? SurfaceControl)
                ?.takeIf { it.isValid }
        }
    }.getOrNull()

    fun isTaskInActiveTransition(taskId: Int): Boolean {
        if (taskId <= 0 || !AndroidHostServices.initialized) return false
        return runCatching {
            val atm = XposedHelpers.getObjectField(activityManagerService, "mActivityTaskManager") ?: return@runCatching false
            val lock = XposedHelpers.getObjectField(atm, "mGlobalLock") ?: return@runCatching false
            synchronized(lock) {
                val tc = runCatching { XposedHelpers.callMethod(atm, "getTransitionController") }.getOrNull()
                    ?: runCatching {
                        val woc = XposedHelpers.getObjectField(atm, "mWindowOrganizerController")
                        XposedHelpers.getObjectField(woc, "mTransitionController")
                    }.getOrNull()
                    ?: return@synchronized false

                // Guard if any transition is mid-finish
                if (runCatching { XposedHelpers.getObjectField(tc, "mFinishingTransition") }.getOrNull() != null) {
                    return@synchronized true
                }
                val root = XposedHelpers.getObjectField(atm, "mRootWindowContainer")
                val task = if (root != null) findTaskInRoot(root, taskId) else null
                if (task != null) {
                    val taskInTrans = runCatching {
                        XposedHelpers.callMethod(tc, "inTransition", task) as Boolean
                    }.getOrDefault(false)
                    if (taskInTrans) return@synchronized true

                    // Also guard while a Display 0 Shell Transition (e.g. Recents->Home) is still playing/collecting
                    val taskDisplayId = runCatching { XposedHelpers.callMethod(task, "getDisplayId") as Int }.getOrDefault(-1)
                    if (taskDisplayId == Display.DEFAULT_DISPLAY) {
                        val anyInTrans = runCatching {
                            XposedHelpers.callMethod(tc, "inTransition") as Boolean
                        }.getOrDefault(false)
                        if (anyInTrans) return@synchronized true
                    }
                }
                false
            }
        }.getOrDefault(false)
    }

    fun requestWmsTraversal() {
        runCatching {
            val wms = AndroidHostServices.iWindowManager
            val lock = XposedHelpers.getObjectField(wms, "mGlobalLock")
            synchronized(lock) {
                val placer = XposedHelpers.getObjectField(wms, "mWindowPlacerLocked")
                XposedHelpers.callMethod(placer, "requestTraversal")
            }
        }
    }

    private fun reassignLayersForDisplayLocked(dc0: Any, tx: SurfaceControl.Transaction) {
        val ok = runCatching {
            val transitionClass = dc0.javaClass.classLoader!!.loadClass("com.android.server.wm.Transition")
            XposedHelpers.callStaticMethod(transitionClass, "assignLayersForFinishTransaction", dc0, tx)
            true
        }.onFailure { e ->
            HostLog.w("$TAG: Transition.assignLayersForFinishTransaction failed, using fallback", e)
        }.getOrDefault(false)
        if (!ok) {
            runCatching {
                val tc = XposedHelpers.getObjectField(dc0, "mTransitionController")
                if (tc != null) {
                    val prevTrans = XposedHelpers.getBooleanField(tc, "mBuildingTransitionLayers")
                    val prevFinish = XposedHelpers.getBooleanField(tc, "mBuildingFinishLayers")
                    try {
                        XposedHelpers.setBooleanField(tc, "mBuildingTransitionLayers", true)
                        XposedHelpers.setBooleanField(tc, "mBuildingFinishLayers", true)
                        XposedHelpers.callMethod(dc0, "assignChildLayers", tx)
                    } finally {
                        XposedHelpers.setBooleanField(tc, "mBuildingFinishLayers", prevFinish)
                        XposedHelpers.setBooleanField(tc, "mBuildingTransitionLayers", prevTrans)
                    }
                } else {
                    XposedHelpers.callMethod(dc0, "assignChildLayers", tx)
                }
            }
        }
    }

    private fun refreshActivityRecordInputSinkLocked(ar: Any, tx: SurfaceControl.Transaction) {
        val sink = runCatching { XposedHelpers.getObjectField(ar, "mActivityRecordInputSink") }.getOrNull() ?: return
        val sinkSc = runCatching { XposedHelpers.getObjectField(sink, "mSurfaceControl") }.getOrNull()
        val arVisible = runCatching { XposedHelpers.getBooleanField(ar, "mVisible") }.getOrDefault(false)
        if (sinkSc == null && !arVisible) return
        val wrapper = runCatching { XposedHelpers.getObjectField(sink, "mInputWindowHandleWrapper") }.getOrNull()
        if (wrapper != null) {
            runCatching { XposedHelpers.callMethod(wrapper, "setDisplayId", Display.DEFAULT_DISPLAY) }
                .onFailure {
                    runCatching {
                        val innerHandle = XposedHelpers.getObjectField(wrapper, "mHandle")
                        if (innerHandle != null) {
                            XposedHelpers.setIntField(innerHandle, "displayId", Display.DEFAULT_DISPLAY)
                        }
                    }
                }
            runCatching { XposedHelpers.setBooleanField(wrapper, "mChanged", true) }
        }
        runCatching { XposedHelpers.callMethod(sink, "applyChangesToSurfaceIfChanged", tx) }
    }

    private inline fun withDisplayTransaction(display: Any?, change: (SurfaceControl.Transaction) -> Unit) {
        val batched = display?.let {
            runCatching { XposedHelpers.callMethod(it, "getPendingTransaction") as? SurfaceControl.Transaction }.getOrNull()
        }
        if (batched != null) {
            change(batched)
            return
        }
        // A borrowed transaction belongs to WMS. Only the fallback is ours to submit and close.
        SurfaceControl.Transaction().use { tx ->
            change(tx)
            runCatching { tx.apply() }.onFailure { HostLog.w("Display transaction failed", it) }
        }
    }

    private fun syncDefaultDisplayInputAndLayersLocked(
        wms: Any,
        root: Any,
        taskId: Int,
        requestFocus: Boolean,
        forceReassignLayers: Boolean,
        commitPlacement: Boolean = true
    ) {
        val dc0 = runCatching {
            XposedHelpers.callMethod(root, "getDisplayContent", Display.DEFAULT_DISPLAY)
        }.getOrNull() ?: return
        withDisplayTransaction(dc0) { tx ->
            if (taskId > 0) {
                val task = findTaskInRoot(root, taskId)
                if (task != null) {
                    val arConsumer = Consumer<Any> { ar ->
                        refreshActivityRecordInputSinkLocked(ar, tx)
                    }
                    runCatching { XposedHelpers.callMethod(task, "forAllActivities", arConsumer) }

                    val wsConsumer = Consumer<Any> { ws ->
                        runCatching {
                            val handle = XposedHelpers.getObjectField(ws, "mInputWindowHandle") ?: return@runCatching
                            XposedHelpers.callMethod(handle, "setDisplayId", Display.DEFAULT_DISPLAY)
                            XposedHelpers.setBooleanField(handle, "mChanged", true)
                        }
                    }
                    runCatching { XposedHelpers.callMethod(task, "forAllWindows", wsConsumer, true) }

                    if (requestFocus) {
                        val topAr = runCatching { XposedHelpers.callMethod(task, "getTopMostActivity") }.getOrNull()
                        if (topAr != null) {
                            runCatching { XposedHelpers.callMethod(dc0, "setFocusedApp", topAr) }
                        }
                    }
                }
            }

            if (forceReassignLayers) {
                reassignLayersForDisplayLocked(dc0, tx)
            }
            if (requestFocus) {
                runCatching { XposedHelpers.callMethod(root, "updateFocusedWindowLocked", 0, true) }
            }

            val im = runCatching { XposedHelpers.callMethod(dc0, "getInputMonitor") }.getOrNull()
            if (im != null) {
                runCatching { XposedHelpers.callMethod(im, "setUpdateInputWindowsNeededLw") }
                runCatching { XposedHelpers.callMethod(im, "updateInputWindowsImmediately", tx) }
            }
        }
        runCatching { XposedHelpers.callMethod(dc0, "setLayoutNeeded") }
        if (commitPlacement) {
            val placer = runCatching { XposedHelpers.getObjectField(wms, "mWindowPlacerLocked") }.getOrNull()
            if (placer != null) {
                runCatching { XposedHelpers.callMethod(placer, "performSurfacePlacement") }
                    .onFailure { runCatching { XposedHelpers.callMethod(placer, "requestTraversal") } }
            }
        }
    }

    fun verifyDefaultDisplayInputClean() {
        runOnMainThread {
            if (!AndroidHostServices.initialized) return@runOnMainThread
            runCatching {
                val wms = XposedHelpers.getObjectField(activityManagerService, "mWindowManager") ?: return@runOnMainThread
                val globalLock = XposedHelpers.getObjectField(wms, "mGlobalLock") ?: return@runOnMainThread
                synchronized(globalLock) {
                    val root = XposedHelpers.getObjectField(wms, "mRoot") ?: return@synchronized
                    val dc0 = runCatching {
                        XposedHelpers.callMethod(root, "getDisplayContent", Display.DEFAULT_DISPLAY)
                    }.getOrNull() ?: return@synchronized

                    var hasMismatch = false
                    val consumer = Consumer<Any> { ws ->
                        runCatching {
                            val handle = XposedHelpers.getObjectField(ws, "mInputWindowHandle") ?: return@runCatching
                            val hDisplayId = XposedHelpers.callMethod(handle, "getDisplayId") as? Int ?: return@runCatching
                            if (hDisplayId != Display.DEFAULT_DISPLAY) {
                                hasMismatch = true
                                XposedHelpers.callMethod(handle, "setDisplayId", Display.DEFAULT_DISPLAY)
                                XposedHelpers.setBooleanField(handle, "mChanged", true)
                            }
                        }
                    }
                    runCatching { XposedHelpers.callMethod(dc0, "forAllWindows", consumer, true) }

                    val currentFocus = runCatching { XposedHelpers.getObjectField(dc0, "mCurrentFocus") }.getOrNull()
                    val focusedApp = runCatching { XposedHelpers.getObjectField(dc0, "mFocusedApp") }.getOrNull()
                    val needsFocusFix = currentFocus == null && focusedApp != null

                    if (hasMismatch || needsFocusFix) {
                        HostLog.w("$TAG: verifyDefaultDisplayInputClean repairing mismatch=$hasMismatch needsFocusFix=$needsFocusFix")
                        withDisplayTransaction(dc0) { tx ->
                            if (focusedApp != null) {
                                refreshActivityRecordInputSinkLocked(focusedApp, tx)
                                val focusedTask = runCatching { XposedHelpers.callMethod(focusedApp, "getTask") }.getOrNull()
                                if (focusedTask != null) {
                                    val arConsumer = Consumer<Any> { ar ->
                                        refreshActivityRecordInputSinkLocked(ar, tx)
                                    }
                                    runCatching { XposedHelpers.callMethod(focusedTask, "forAllActivities", arConsumer) }
                                }
                            } else {
                                val dcArConsumer = Consumer<Any> { ar ->
                                    refreshActivityRecordInputSinkLocked(ar, tx)
                                }
                                runCatching { XposedHelpers.callMethod(dc0, "forAllActivities", dcArConsumer) }
                            }
                            reassignLayersForDisplayLocked(dc0, tx)
                            if (needsFocusFix) {
                                runCatching { XposedHelpers.callMethod(root, "updateFocusedWindowLocked", 0, true) }
                            }
                            val im = runCatching { XposedHelpers.callMethod(dc0, "getInputMonitor") }.getOrNull()
                            if (im != null) {
                                runCatching { XposedHelpers.callMethod(im, "setUpdateInputWindowsNeededLw") }
                                runCatching { XposedHelpers.callMethod(im, "updateInputWindowsImmediately", tx) }
                            }
                        }
                        runCatching { XposedHelpers.callMethod(dc0, "setLayoutNeeded") }
                        val placer = runCatching { XposedHelpers.getObjectField(wms, "mWindowPlacerLocked") }.getOrNull()
                        if (placer != null) {
                            runCatching { XposedHelpers.callMethod(placer, "performSurfacePlacement") }
                                .onFailure { runCatching { XposedHelpers.callMethod(placer, "requestTraversal") } }
                        }
                    }
                }
            }.onFailure { e ->
                HostLog.w("$TAG: verifyDefaultDisplayInputClean failed", e)
            }
        }
    }

    private val layout by lazy { LayoutDeferral(AndroidHostServices.activityTaskManager, AndroidHostServices.iWindowManager) }

    /** Top and background transfers share the same lock and the same balanced layout scope. */
    private fun moveToPrimary(task: Int, onTop: Boolean): Boolean {
        var moved = false
        runCatching {
            val atm = AndroidHostServices.activityTaskManager
            val wm = AndroidHostServices.iWindowManager
            synchronized(XposedHelpers.getObjectField(atm, "mGlobalLock")) {
                val root = XposedHelpers.getObjectField(atm, "mRootWindowContainer") ?: return@synchronized
                layout.during { deferred ->
                    XposedHelpers.callMethod(root, "moveRootTaskToDisplay", task, Display.DEFAULT_DISPLAY, onTop)
                    moved = true
                    if (onTop) focusTaskOnMainDisplay(task)
                    runCatching { XposedHelpers.callMethod(root, "resumeFocusedTasksTopActivities") }
                    syncDefaultDisplayInputAndLayersLocked(
                        wms = wm, root = root, taskId = task, requestFocus = onTop,
                        forceReassignLayers = true, commitPlacement = !deferred
                    )
                }
            }
        }.onFailure { error ->
            // A failed input repair after the move must not move the task a second time.
            if (moved) requestWmsTraversal()
            HostLog.w("$TAG: primary display transfer completed=$moved", error)
        }
        return moved
    }

    /** Return this display's tasks behind the foreground app without terminating playback. */
    fun closeWindowToBackground(window: WindowScene) {
        runOnMainThread {
            if (!window.active || window.isExpandingToFullscreen) return@runOnMainThread
            window.isClosing = true
            val vdId = window.displayId
            WindowRuntime.clearBackFocusIfMatches(vdId)

            val allTasks = queryRunningTasks(64)

            var prevTopTaskId = -1
            var prevTopToken: Any? = null
            val movedTokens = mutableListOf<Any>()
            val movedTaskIds = linkedSetOf<Int>()

            for (taskInfo in allTasks) {
                val tid = readTaskId(taskInfo)
                val did = readTaskDisplayId(taskInfo)
                if (did == Display.DEFAULT_DISPLAY && prevTopTaskId <= 0 &&
                    tid > 0 && tid != window.taskId && windowRegistry.ownerOf(tid) == null
                ) {
                    prevTopTaskId = tid
                    prevTopToken = readTaskToken(taskInfo)
                }
                if (vdId > 0 && did == vdId && tid > 0) {
                    movedTaskIds.add(tid)
                    readTaskToken(taskInfo)?.let(movedTokens::add)
                }
            }

            // Include fallback task IDs tracked in the window registry
            if (vdId > 0) {
                movedTaskIds.addAll(windowRegistry.tasks(vdId))
            }
            if (movedTaskIds.isEmpty() && window.taskId > 0 && isOnDisplay(window.taskId, vdId)) {
                movedTaskIds.add(window.taskId)
            }

            var movedAny = false
            var usedFallbackOnTop = false
            for (tid in movedTaskIds) {
                TaskMigrationHook.markTaskTracked(tid)
                val movedBottom = moveToPrimary(tid, onTop = false)
                if (movedBottom) {
                    movedAny = true
                } else {
                    try {
                        AndroidHostServices.moveTask(tid, Display.DEFAULT_DISPLAY)
                        movedAny = true
                        usedFallbackOnTop = true
                    } catch (e: Throwable) {
                        HostLog.w("$TAG: moveRootTaskToDisplay($tid -> 0) failed", e)
                    }
                }
            }

            // Only reorder and restore foreground task if fallback onTop=true path was used
            if (usedFallbackOnTop && movedAny) {
                var reordered = false
                if (movedTokens.isNotEmpty()) {
                    reordered = runCatching {
                        val woClass = Class.forName("android.window.WindowOrganizer")
                        val wctClass = Class.forName("android.window.WindowContainerTransaction")
                        val tokenClass = Class.forName("android.window.WindowContainerToken")
                        val organizer = woClass.getDeclaredConstructor().newInstance()
                        val wct = wctClass.getDeclaredConstructor().newInstance()
                        val reorderMethod = wctClass.getMethod("reorder", tokenClass, Boolean::class.javaPrimitiveType)
                        for (t in movedTokens) {
                            reorderMethod.invoke(wct, t, false)
                        }
                        if (prevTopToken != null) {
                            reorderMethod.invoke(wct, prevTopToken, true)
                        }
                        woClass.getMethod("applyTransaction", wctClass).invoke(organizer, wct)
                        true
                    }.onFailure { e ->
                        HostLog.w("$TAG: WCT reorder failed, using fallback", e)
                    }.getOrDefault(false)
                }

                if (!reordered && prevTopTaskId > 0) {
                    val restored = runCatching {
                        XposedHelpers.callMethod(AndroidHostServices.activityTaskManager, "startActivityFromRecents", prevTopTaskId, null)
                        true
                    }.getOrDefault(false)
                    if (!restored) AndroidHostServices.restoreForeground(prevTopTaskId)
                }

                if (windowRegistry.state.focused <= 0 && prevTopTaskId > 0) {
                    focusTaskOnMainDisplay(prevTopTaskId)
                }
            }

            window.realDestroy()
        }
    }

    private fun queryRunningTasks(maxNum: Int): List<Any> {
        val atm = AndroidHostServices.activityTaskManager
        val attempts: List<() -> Any?> = listOf(
            { XposedHelpers.callMethod(atm, "getTasks", maxNum, false, false, -1) },
            { XposedHelpers.callMethod(atm, "getTasks", maxNum, false, false) },
            { XposedHelpers.callMethod(atm, "getTasks", maxNum, false) },
            { XposedHelpers.callMethod(atm, "getTasks", maxNum) },
        )
        for (attempt in attempts) {
            val res = runCatching { attempt() }.getOrNull()
            if (res is List<*>) {
                return res.filterNotNull()
            }
        }
        return emptyList()
    }

    private fun readTaskId(taskInfo: Any): Int {
        return runCatching { XposedHelpers.getIntField(taskInfo, "taskId") }.getOrDefault(-1)
    }

    private fun readTaskDisplayId(taskInfo: Any): Int {
        val direct = runCatching { XposedHelpers.getIntField(taskInfo, "displayId") }.getOrNull()
        if (direct != null) return direct
        return runCatching { XposedHelpers.callMethod(taskInfo, "getDisplayId") as Int }.getOrDefault(-1)
    }

    private fun readTaskToken(taskInfo: Any): Any? {
        return runCatching { XposedHelpers.getObjectField(taskInfo, "token") }.getOrNull()
    }

    private fun focusTaskOnMainDisplay(taskId: Int) {
        val atm = AndroidHostServices.activityTaskManager
        runCatching { XposedHelpers.callMethod(atm, "setFocusedTask", taskId) }
    }

    fun moveTaskFromDisplayToDefault(displayId: Int, taskIdToMove: Int, coveredTurn: Boolean): Boolean {
        if (taskIdToMove <= 0) return false
        return try {
            WindowRuntime.clearBackFocusIfMatches(displayId)
            TaskMigrationHook.markTaskTracked(taskIdToMove)
            if (coveredTurn) TaskMigrationHook.markCoveredTurn(taskIdToMove)
            if (!moveToPrimary(taskIdToMove, onTop = true)) {
                AndroidHostServices.moveTask(taskIdToMove, Display.DEFAULT_DISPLAY)
                focusTaskOnMainDisplay(taskIdToMove)
                restoreTaskSurfaceLayerAndFocus(taskIdToMove)
            }
            true
        } catch (failure: Throwable) {
            if (coveredTurn) TaskMigrationHook.clearCoveredTurn(taskIdToMove)
            HostLog.w("Fullscreen restore failed for task $taskIdToMove", failure)
            false
        }
    }

    fun restoreTaskSurfaceLayerAndFocus(taskId: Int) {
        if (taskId <= 0) return
        runCatching {
            val wms = XposedHelpers.getObjectField(activityManagerService, "mWindowManager") ?: return@runCatching
            val globalLock = XposedHelpers.getObjectField(wms, "mGlobalLock") ?: return@runCatching
            synchronized(globalLock) {
                val root = XposedHelpers.getObjectField(wms, "mRoot") ?: return@synchronized
                val dc0 = runCatching {
                    XposedHelpers.callMethod(root, "getDisplayContent", Display.DEFAULT_DISPLAY)
                }.getOrNull()
                withDisplayTransaction(dc0) { tx ->
                    val task = findTaskInRoot(root, taskId)
                    if (task != null) {
                        runCatching { XposedHelpers.setIntField(task, "mLastLayer", Int.MIN_VALUE) }
                        runCatching {
                            val lastSize = XposedHelpers.getObjectField(task, "mLastSurfaceSize") as? Point
                            lastSize?.set(0, 0)
                        }
                        val leash = runCatching {
                            XposedHelpers.callMethod(task, "getSurfaceControl") as? SurfaceControl
                        }.getOrNull() ?: runCatching {
                            XposedHelpers.getObjectField(task, "mSurfaceControl") as? SurfaceControl
                        }.getOrNull()
                        if (leash != null && leash.isValid) {
                            val relPos = Point()
                            runCatching { XposedHelpers.callMethod(task, "getRelativePosition", relPos) }
                            tx.setPosition(leash, relPos.x.toFloat(), relPos.y.toFloat())
                            runCatching { XposedHelpers.callMethod(tx, "setMatrix", leash, 1f, 0f, 0f, 1f) }
                            tx.setAlpha(leash, 1f)
                            runCatching { XposedHelpers.callMethod(tx, "setCornerRadius", leash, 0f) }
                            val organized = runCatching { XposedHelpers.callMethod(task, "isOrganized") as Boolean }.getOrDefault(false)
                            val matchParent = runCatching { XposedHelpers.callMethod(task, "matchParentBounds") as Boolean }.getOrDefault(false)
                            if (organized && matchParent) {
                                runCatching { XposedHelpers.callMethod(tx, "setWindowCrop", leash, -1, -1) }
                            } else {
                                val bounds = runCatching { XposedHelpers.callMethod(task, "getBounds") as? android.graphics.Rect }.getOrNull()
                                if (bounds != null && !bounds.isEmpty) {
                                    runCatching { XposedHelpers.callMethod(tx, "setWindowCrop", leash, bounds.width(), bounds.height()) }
                                } else {
                                    runCatching { XposedHelpers.callMethod(tx, "setWindowCrop", leash, -1, -1) }
                                }
                            }
                            runCatching { XposedHelpers.callMethod(tx, "show", leash) }
                        }
                    }

                    syncDefaultDisplayInputAndLayersLocked(
                        wms = wms,
                        root = root,
                        taskId = taskId,
                        requestFocus = true,
                        forceReassignLayers = true
                    )
                }
            }
        }
        focusTaskOnMainDisplay(taskId)
    }

    fun isDefaultDisplayLandscape(): Boolean {
        val rot = runCatching {
            AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        }.getOrNull() ?: return false
        return rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
    }

    private fun isLandscapeOrientationValue(orientation: Int): Boolean {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
    }

    /** Snapshot the task's request once. The launcher behind a small window
     * can have a different orientation and different system bar visibility.
     */
    class FullscreenTarget(
        val quarterTurn: Int = 0, val showStatus: Boolean? = null, private val currentTop: Int? = null,
    ) {
        fun statusInset(rotation: Int, fallback: Int): Int {
            currentTop?.let { return it }
            if (showStatus == false) return 0
            val type = WindowInsets.Type.statusBars()
            val insets = runCatching { AndroidHostServices.windowManager.maximumWindowMetrics.windowInsets }.getOrNull()
            if (showStatus == null && insets?.isVisible(type) == false) return 0
            if (quarterTurn != 0) {
                val next = (rotation + quarterTurn / 90) and 3
                runCatching {
                    XposedHelpers.callStaticMethod(loadClass("com.android.internal.policy.SystemBarUtils"),
                        "getStatusBarHeightForRotation", AndroidHostServices.systemUiContext, next) as Int
                }.getOrNull()?.let { return it }
            }
            return insets?.getInsetsIgnoringVisibility(type)?.top ?: fallback
        }
    }

    // During Recents an immersive app can be laid out with a transient top
    // inset even though it requested hidden bars. Match the actual task frame
    // at entry, and the app's request at exit. No view pixels are inspected.
    private fun landscapeStatusInset(window: Any): Int? = runCatching {
        val frame = XposedHelpers.callMethod(window, "getFrame") as Rect
        if (frame.isEmpty || frame.width() <= frame.height()) return null
        val state = XposedHelpers.callMethod(window, "getInsetsState") ?: return null
        val bars = XposedHelpers.callMethod(state, "calculateInsets", frame,
            WindowInsets.Type.statusBars(), false) as android.graphics.Insets
        bars.top
    }.getOrNull()

    fun fullscreenTarget(taskId: Int, mayTurn: Boolean, reverse: Boolean, entering: Boolean = false): FullscreenTarget = runCatching {
        val wm = AndroidHostServices.iWindowManager
        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val root = XposedHelpers.getObjectField(wm, "mRoot")
            val task = findTaskInRoot(root, taskId) ?: return@synchronized FullscreenTarget()
            val top = XposedHelpers.callMethod(task, "getTopMostActivity") ?: return@synchronized FullscreenTarget()
            val window = runCatching { XposedHelpers.callMethod(top, "findMainWindow") }.getOrNull()
            val visible = if (window == null) null else runCatching {
                if (Build.VERSION.SDK_INT >= 34) {
                    XposedHelpers.callMethod(window, "isRequestedVisible", WindowInsets.Type.statusBars()) as Boolean
                } else {
                    // Android 13 takes ITYPE_STATUS_BAR (0), not the public type mask.
                    XposedHelpers.callMethod(window, "getRequestedVisibility", 0) as Boolean
                }
            }.getOrNull()
            val turn = if (mayTurn) landscapeTurn(root, top, reverse) else 0
            FullscreenTarget(turn, visible, if (entering && window != null) landscapeStatusInset(window) else null)
        }
    }.getOrElse { FullscreenTarget() }

    // Resolve rotation lock and the sensor on the primary display, independently
    // of the virtual display's bounds. Keep a fallback for older window managers.
    private fun landscapeTurn(root: Any, top: Any, reverse: Boolean): Int {
        val requested = runCatching { XposedHelpers.callMethod(top, "getRequestedOrientation") as Int }
            .getOrNull() ?: return 0
        return runCatching {
            val display = XposedHelpers.callMethod(root, "getDisplayContent", Display.DEFAULT_DISPLAY)
            val policy = XposedHelpers.callMethod(display, "getDisplayRotation")
            val current = XposedHelpers.callMethod(policy, "getRotation") as Int
            val next = XposedHelpers.callMethod(policy, "rotationForOrientation", requested, current) as Int
            when ((next - current) and 3) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_270 -> -90
                else -> 0
            }
        }.getOrNull() ?: when (requested) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> 90
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> -90
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> if (reverse) -90 else 90
            else -> 0
        }
    }

    fun isTaskCurrentlyLandscape(taskId: Int): Boolean {
        if (taskId <= 0 || !AndroidHostServices.initialized) return false
        return runCatching {
            val atm = XposedHelpers.getObjectField(activityManagerService, "mActivityTaskManager") ?: return@runCatching false
            val lock = XposedHelpers.getObjectField(atm, "mGlobalLock") ?: return@runCatching false
            synchronized(lock) {
                val root = XposedHelpers.getObjectField(atm, "mRootWindowContainer") ?: return@synchronized false
                val task = findTaskInRoot(root, taskId) ?: return@synchronized false
                val taskBounds = runCatching { XposedHelpers.callMethod(task, "getBounds") as? Rect }.getOrNull()
                if (taskBounds != null && !taskBounds.isEmpty && taskBounds.width() > taskBounds.height()) {
                    return@synchronized true
                }
                val taskCfg = runCatching { XposedHelpers.callMethod(task, "getConfiguration") as? Configuration }.getOrNull()
                if (taskCfg?.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                    return@synchronized true
                }
                val topAr = runCatching { XposedHelpers.callMethod(task, "getTopMostActivity") }.getOrNull()
                if (topAr != null) {
                    val arBounds = runCatching { XposedHelpers.callMethod(topAr, "getBounds") as? Rect }.getOrNull()
                    if (arBounds != null && !arBounds.isEmpty && arBounds.width() > arBounds.height()) {
                        return@synchronized true
                    }
                    val arCfg = runCatching { XposedHelpers.callMethod(topAr, "getConfiguration") as? Configuration }.getOrNull()
                    if (arCfg?.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                        return@synchronized true
                    }
                    val reqOrient = runCatching { XposedHelpers.callMethod(topAr, "getRequestedOrientation") as? Int }.getOrNull()
                    if (reqOrient != null && isLandscapeOrientationValue(reqOrient)) {
                        return@synchronized true
                    }
                }
                false
            }
        }.getOrDefault(false)
    }

    /**
     * One consistent snapshot. A task can host activities from several packages, so its
     * effective UID alone cannot rule out a shared foreground app. Never consume partial
     * results if a platform lacks one of the visibility or traversal methods.
     */
    fun frameRateUids(displays: Set<Int>, returningTasks: Set<Int>): Map<Int, Set<Int>>? = runCatching {
        val wm = AndroidHostServices.iWindowManager
        val result = mutableMapOf<Int, Set<Int>>()
        val primary = mutableSetOf<Int>()
        result[Display.DEFAULT_DISPLAY] = primary

        fun collect(owner: Any, target: MutableSet<Int>, candidates: Set<Int>? = null) {
            val consumer = Consumer<Any> { activity ->
                val info = XposedHelpers.getObjectField(activity, "info") as ActivityInfo
                val uid = info.applicationInfo.uid
                check(uid > 0)
                if (uid in target) return@Consumer
                if (candidates != null) {
                    // Only query visibility for apps also present on a managed display.
                    if (uid !in candidates) return@Consumer
                    if (!(XposedHelpers.callMethod(activity, "isVisible") as Boolean) &&
                        !(XposedHelpers.callMethod(activity, "isVisibleRequested") as Boolean)
                    ) return@Consumer
                }
                target.add(uid)
            }
            XposedHelpers.callMethod(owner, "forAllActivities", consumer)
        }

        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val root = XposedHelpers.getObjectField(wm, "mRoot")
            for (id in displays) {
                val dc = XposedHelpers.callMethod(root, "getDisplayContent", id) ?: return@synchronized null
                val uids = mutableSetOf<Int>()
                collect(dc, uids)
                result[id] = uids
            }
            val candidates = result.values.flatMapTo(mutableSetOf()) { it }
            if (candidates.isEmpty()) return@synchronized result
            val dc = XposedHelpers.callMethod(root, "getDisplayContent", Display.DEFAULT_DISPLAY)
                ?: return@synchronized null
            collect(dc, primary, candidates)
            // A task-stack notification may precede the change in requested visibility.
            for (taskId in returningTasks) {
                val task = findTaskInRoot(root, taskId) ?: return@synchronized null
                collect(task, primary)
            }
            result
        }
    }.getOrNull()
}
