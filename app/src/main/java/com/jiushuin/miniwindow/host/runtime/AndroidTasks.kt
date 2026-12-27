package com.jiushuin.miniwindow.host.runtime

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Point
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.host.hook.HookReload
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.window.WindowScene
import java.util.function.Consumer

/** Android 16 transition, layer and input repair, plus the snapshot bridge. */
internal object AndroidTasks {
    private const val TAG = "AndroidTasks"
    private val activityManagerService get() = AndroidHost.ams
    private val book get() = WindowRuntime.book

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
        val wm = AndroidHost.iWindowManager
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

    fun getTaskSurfaceForAnimation(taskId: Int): SurfaceControl? = runCatching {
        val wm = AndroidHost.iWindowManager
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
        if (taskId <= 0 || !AndroidHost.initialized) return false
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
            val wms = AndroidHost.iWindowManager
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
            if (!AndroidHost.initialized) return@runOnMainThread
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

    private val layout by lazy { LayoutDeferral(AndroidHost.activityTaskManager, AndroidHost.iWindowManager) }

    /** Top and background transfers share the same lock and the same balanced layout scope. */
    private fun moveToPrimary(task: Int, onTop: Boolean): Boolean {
        var moved = false
        runCatching {
            val atm = AndroidHost.activityTaskManager
            val wm = AndroidHost.iWindowManager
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
                    tid > 0 && tid != window.taskId && book.ownerOf(tid) == null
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
                movedTaskIds.addAll(book.tasks(vdId))
            }
            if (movedTaskIds.isEmpty() && window.taskId > 0) {
                movedTaskIds.add(window.taskId)
            }

            var movedAny = false
            var usedFallbackOnTop = false
            for (tid in movedTaskIds) {
                HookReload.markTaskTracked(tid)
                val movedBottom = moveToPrimary(tid, onTop = false)
                if (movedBottom) {
                    movedAny = true
                } else {
                    try {
                        AndroidHost.moveTask(tid, Display.DEFAULT_DISPLAY)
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
                        XposedHelpers.callMethod(AndroidHost.activityTaskManager, "startActivityFromRecents", prevTopTaskId, null)
                        true
                    }.getOrDefault(false)
                    if (!restored) AndroidHost.restoreForeground(prevTopTaskId)
                }

                if (book.state.focused <= 0 && prevTopTaskId > 0) {
                    focusTaskOnMainDisplay(prevTopTaskId)
                }
            }

            window.realDestroy()
        }
    }

    private fun queryRunningTasks(maxNum: Int): List<Any> {
        val atm = AndroidHost.activityTaskManager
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
        val atm = AndroidHost.activityTaskManager
        runCatching { XposedHelpers.callMethod(atm, "setFocusedTask", taskId) }
    }

    fun moveTaskFromDisplayToDefault(displayId: Int, fallbackTaskId: Int): Boolean {
        val taskIdToMove = book.topTask(displayId) ?: fallbackTaskId
        if (taskIdToMove <= 0) return false
        return try {
            WindowRuntime.clearBackFocusIfMatches(displayId)
            HookReload.markTaskTracked(taskIdToMove)
            if (!moveToPrimary(taskIdToMove, onTop = true)) {
                AndroidHost.moveTask(taskIdToMove, Display.DEFAULT_DISPLAY)
                focusTaskOnMainDisplay(taskIdToMove)
                restoreTaskSurfaceLayerAndFocus(taskIdToMove)
            }
            true
        } catch (failure: Throwable) {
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

    private val snapshots by lazy {
        val wm = AndroidHost.iWindowManager
        runCatching { XposedHelpers.getObjectField(wm, "mTaskSnapshotController") }.getOrNull()
            ?: runCatching {
                val root = XposedHelpers.getObjectField(wm, "mSnapshotController")
                XposedHelpers.getObjectField(root, "mTaskSnapshotController")
            }.getOrNull()
    }

    private fun cachedSnapshot(task: Int) = runCatching {
        val source = snapshots ?: return@runCatching null
        val cache = XposedHelpers.getObjectField(source, "mCache")
        XposedHelpers.callMethod(cache, "getSnapshotInner", task)
    }.getOrNull()

    data class Preview(val bitmap: Bitmap, val identity: Int)

    /** A cached task snapshot is immutable. The wrapper retains a reference to the shared
     * hardware buffer without a full-screen copy. The snapshot controller owns its handle. */
    fun preview(task: Int, user: Int, previous: Int? = null): Preview? {
        if (task <= 0 || user < 0) return null
        val cached = cachedSnapshot(task)
        if (previous != null && previous != 0 &&
            (cached == null || System.identityHashCode(cached) == previous)) return null
        val snapshot = cached ?: snapshots?.let {
            runCatching { XposedHelpers.callMethod(it, "getSnapshot", task, user) }.getOrNull()
        } ?: runCatching {
            XposedHelpers.callMethod(AndroidHost.activityTaskManager, "getTaskSnapshot", task, false)
        }.getOrNull() ?: return null
        return runCatching {
            val buffer = (runCatching { XposedHelpers.callMethod(snapshot, "getHardwareBuffer") }.getOrNull()
                ?: XposedHelpers.getObjectField(snapshot, "mSnapshot")) as? HardwareBuffer ?: return null
            if (buffer.isClosed || buffer.usage and HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE == 0L) return null
            val space = runCatching { XposedHelpers.callMethod(snapshot, "getColorSpace") as? ColorSpace }
                .getOrNull()
            val image = Bitmap.wrapHardwareBuffer(buffer, space) ?: return null
            Preview(image, System.identityHashCode(snapshot))
        }.getOrNull()
    }

    fun captureSnapshotAsync(task: Int, user: Int, ready: (Bitmap) -> Unit) {
        if (task <= 0) return
        previewWorker.execute {
            val picture = preview(task, user) ?: return@execute
            mainHandler.post { ready(picture.bitmap) }
        }
    }

    /**
     * Captures the live task SurfaceControl directly via ScreenCaptureInternal / ScreenCapture
     * before falling back to TaskSnapshotController, eliminating stale/null frame-0 flashes
     * during swipe-up handoff.
     */
    fun captureLiveTaskPreview(taskId: Int, userId: Int, targetWidthPx: Int = 720): Preview? {
        if (taskId <= 0 || userId < 0) return null
        val liveLayer = getTaskSurfaceForAnimation(taskId)
        if (liveLayer != null && liveLayer.isValid) {
            val bounds = runCatching { AndroidHost.windowManager.maximumWindowMetrics.bounds }.getOrNull()
            val screenW = bounds?.width()?.takeIf { it > 0 }
                ?: AndroidHost.systemUiContext.resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val screenH = bounds?.height()?.takeIf { it > 0 }
                ?: AndroidHost.systemUiContext.resources.displayMetrics.heightPixels.coerceAtLeast(1)
            val scale = (targetWidthPx.toFloat() / screenW.toFloat()).coerceIn(0.45f, 0.85f)
            val crop = Rect(0, 0, screenW, screenH)

            val internalBuf = runCatching {
                val cls = Class.forName("android.window.ScreenCaptureInternal")
                val method = cls.getMethod(
                    "captureLayers",
                    SurfaceControl::class.java,
                    Rect::class.java,
                    Float::class.javaPrimitiveType
                )
                method.invoke(null, liveLayer, crop, scale)
            }.getOrNull()
            val internalPreview = wrapScreenshotBuffer(internalBuf)
            if (internalPreview != null) return internalPreview

            val publicBuf = runCatching {
                val builderCls = Class.forName("android.window.ScreenCapture\$LayerCaptureArgs\$Builder")
                val argsCls = Class.forName("android.window.ScreenCapture\$LayerCaptureArgs")
                val scCls = Class.forName("android.window.ScreenCapture")
                val builder = builderCls.getConstructor(SurfaceControl::class.java).newInstance(liveLayer)
                runCatching {
                    builderCls.getMethod("setSourceCrop", Rect::class.java).invoke(builder, crop)
                }
                runCatching {
                    builderCls.getMethod("setFrameScale", Float::class.javaPrimitiveType).invoke(builder, scale)
                }
                val args = builderCls.getMethod("build").invoke(builder)
                scCls.getMethod("captureLayers", argsCls).invoke(null, args)
            }.getOrNull()
            val publicPreview = wrapScreenshotBuffer(publicBuf)
            if (publicPreview != null) return publicPreview
        }
        return preview(taskId, userId)
    }

    private fun wrapScreenshotBuffer(screenshotBuf: Any?): Preview? {
        if (screenshotBuf == null) return null
        return runCatching {
            val direct = runCatching {
                XposedHelpers.callMethod(screenshotBuf, "asBitmap") as? Bitmap
            }.getOrNull()
            if (direct != null && !direct.isRecycled) {
                return Preview(direct, System.identityHashCode(screenshotBuf))
            }
            val hb = XposedHelpers.callMethod(screenshotBuf, "getHardwareBuffer") as? HardwareBuffer
                ?: return null
            if (hb.isClosed || hb.usage and HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE == 0L) return null
            val cs = runCatching {
                XposedHelpers.callMethod(screenshotBuf, "getColorSpace") as? ColorSpace
            }.getOrNull()
            val bmp = Bitmap.wrapHardwareBuffer(hb, cs) ?: return null
            Preview(bmp, System.identityHashCode(screenshotBuf))
        }.getOrNull()
    }

    fun isDefaultDisplayLandscape(): Boolean {
        val rot = runCatching {
            AndroidHost.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        }.getOrNull() ?: return false
        return rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
    }

    private fun isLandscapeOrientationValue(orientation: Int): Boolean {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
    }

    fun isTaskCurrentlyLandscape(taskId: Int): Boolean {
        if (taskId <= 0 || !AndroidHost.initialized) return false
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

}
