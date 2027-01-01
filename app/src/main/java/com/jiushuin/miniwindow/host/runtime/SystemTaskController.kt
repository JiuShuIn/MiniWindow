package com.jiushuin.miniwindow.host.runtime

import android.graphics.Point
import android.view.Display
import android.view.SurfaceControl
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.host.hook.TaskMigrationHook
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.window.WindowScene
import java.util.function.Consumer

/** Android 16 task transitions, layer ordering and input repair. */
internal object SystemTaskController : SystemTaskQuery() {
    private const val TAG = "SystemTaskController"
    private val windowRegistry get() = WindowRuntime.windowRegistry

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
                val wms = AndroidHostServices.iWindowManager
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
            val wms = AndroidHostServices.iWindowManager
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
}
