package com.jiushuin.miniwindow.host.runtime

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.WindowInsets
import com.jiushuin.miniwindow.core.FrameRateAggregator
import com.jiushuin.miniwindow.host.hook.loadClass
import de.robv.android.xposed.XposedHelpers
import java.util.function.Consumer

internal fun isFixedOrientationRequest(orientation: Int): Boolean = when (orientation) {
    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
    ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
    ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
    ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
    ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
    ActivityInfo.SCREEN_ORIENTATION_LOCKED -> true
    else -> false
}

/** Read-only task, display and insets queries shared by the system host. */
internal abstract class SystemTaskQuery {
    /** Resolve a currently attached task only, without restoring it from recents. */
    protected fun findTaskInRoot(root: Any, taskId: Int): Any? {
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
            val atm = AndroidHostServices.activityTaskManager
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
                // Most handoffs run after Recents has finished. Skip walking the task tree
                // under the WM lock if the controller explicitly reports no transitions.
                val anyInTrans = runCatching { XposedHelpers.callMethod(tc, "inTransition") as? Boolean }.getOrNull()
                if (anyInTrans == false) return@synchronized false
                val root = XposedHelpers.getObjectField(atm, "mRootWindowContainer")
                val task = if (root != null) findTaskInRoot(root, taskId) else null
                if (task != null) {
                    val taskInTrans = runCatching {
                        XposedHelpers.callMethod(tc, "inTransition", task) as Boolean
                    }.getOrDefault(false)
                    if (taskInTrans) return@synchronized true

                    // Also guard while a Display 0 Shell Transition (e.g. Recents->Home) is still playing/collecting
                    val taskDisplayId = runCatching { XposedHelpers.callMethod(task, "getDisplayId") as Int }.getOrDefault(-1)
                    if (taskDisplayId == Display.DEFAULT_DISPLAY && anyInTrans == true) return@synchronized true
                }
                false
            }
        }.getOrDefault(false)
    }

    protected fun queryRunningTasks(maxNum: Int): List<Any> {
        val atm = AndroidHostServices.activityTaskManager
        fun tasks(vararg args: Any) = runCatching {
            XposedHelpers.callMethod(atm, "getTasks", *args) as? List<*>
        }.getOrNull()
        val result = tasks(maxNum, false, false, -1) ?: tasks(maxNum, false, false)
            ?: tasks(maxNum, false) ?: tasks(maxNum)
        return result?.filterNotNull().orEmpty()
    }

    protected fun readTaskId(taskInfo: Any): Int {
        return runCatching { XposedHelpers.getIntField(taskInfo, "taskId") }.getOrDefault(-1)
    }

    protected fun readTaskDisplayId(taskInfo: Any): Int {
        val direct = runCatching { XposedHelpers.getIntField(taskInfo, "displayId") }.getOrNull()
        if (direct != null) return direct
        return runCatching { XposedHelpers.callMethod(taskInfo, "getDisplayId") as Int }.getOrDefault(-1)
    }

    protected fun readTaskToken(taskInfo: Any): Any? {
        return runCatching { XposedHelpers.getObjectField(taskInfo, "token") }.getOrNull()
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

    fun isTaskFixedOrientation(taskId: Int): Boolean {
        if (taskId <= 0 || !AndroidHostServices.initialized) return false
        return runCatching {
            val atm = AndroidHostServices.activityTaskManager
            val lock = XposedHelpers.getObjectField(atm, "mGlobalLock") ?: return@runCatching false
            synchronized(lock) {
                val root = XposedHelpers.getObjectField(atm, "mRootWindowContainer") ?: return@synchronized false
                val task = findTaskInRoot(root, taskId) ?: return@synchronized false
                val topAr = runCatching { XposedHelpers.callMethod(task, "getTopMostActivity") }.getOrNull()
                    ?: return@synchronized false
                var reqOrient = runCatching { XposedHelpers.callMethod(topAr, "getRequestedOrientation") as? Int }.getOrNull()
                    ?: return@synchronized false
                if (reqOrient == ActivityInfo.SCREEN_ORIENTATION_BEHIND) {
                    reqOrient = runCatching { XposedHelpers.callMethod(task, "getOrientation") as? Int }.getOrNull()
                        ?: reqOrient
                }
                isFixedOrientationRequest(reqOrient)
            }
        }.getOrDefault(false)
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
            val atm = AndroidHostServices.activityTaskManager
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

    // Accessed only under the WM lock. Reuse the resolved field for every
    // ActivityRecord in a traversal, including ROM-specific subclasses.
    private var activityInfoField: java.lang.reflect.Field? = null
    private fun activityUid(activity: Any): Int {
        val field = activityInfoField?.takeIf { it.declaringClass.isInstance(activity) }
            ?: XposedHelpers.findField(activity.javaClass, "info").also { activityInfoField = it }
        val info = field.get(activity) as ActivityInfo
        return info.applicationInfo.uid.also { check(it > 0) }
    }

    private fun collectUids(owner: Any, target: MutableSet<Int>) {
        val collect = Consumer<Any> { target.add(activityUid(it)) }
        XposedHelpers.callMethod(owner, "forAllActivities", collect)
    }

    /** Foreground notifications often concern an unrelated task. Inspect just that
     * task, including Activities from other packages, before changing any caps. */
    fun taskUids(taskId: Int): Set<Int>? = runCatching {
        val wm = AndroidHostServices.iWindowManager
        val uids = hashSetOf<Int>()
        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val task = findTaskInRoot(XposedHelpers.getObjectField(wm, "mRoot"), taskId)
                ?: return@synchronized null
            collectUids(task, uids)
            uids.takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    /** Take a consistent display snapshot. Returning UIDs may only exempt an
     * app before its visibility change, never qualify it for a new limit. */
    fun frameRateUids(
        displays: Set<Int>, returningUids: Set<Int>, unlimited: (Int) -> Boolean = { false },
    ): Map<Int, Set<Int>>? = runCatching {
        val wm = AndroidHostServices.iWindowManager
        val result = displays.associateWithTo(HashMap<Int, MutableSet<Int>>(displays.size + 1)) { HashSet() }
        val unrestricted = displays.filter(unlimited)
        val primary = hashSetOf<Int>()
        result[Display.DEFAULT_DISPLAY] = primary

        synchronized(XposedHelpers.getObjectField(wm, "mGlobalLock")) {
            val root = XposedHelpers.getObjectField(wm, "mRoot")
            for (id in displays) {
                val dc = XposedHelpers.callMethod(root, "getDisplayContent", id) ?: return@synchronized null
                collectUids(dc, result.getValue(id))
            }
            val candidates = FrameRateAggregator.primaryCandidates(result, unrestricted)
            for (uid in returningUids) if (candidates.remove(uid)) primary.add(uid)
            if (candidates.isEmpty()) return@synchronized result
            XposedHelpers.callMethod(root, "getDisplayContent", Display.DEFAULT_DISPLAY)
                ?: return@synchronized null
            // UID limits also affect visible activities on external displays.
            val visible = Consumer<Any> { activity ->
                if (candidates.isEmpty()) return@Consumer
                val uid = activityUid(activity)
                if (uid !in candidates) return@Consumer
                val display = XposedHelpers.callMethod(activity, "getDisplayId") as Int
                if (display in displays) return@Consumer
                if (XposedHelpers.callMethod(activity, "isVisible") as Boolean ||
                    XposedHelpers.callMethod(activity, "isVisibleRequested") as Boolean
                ) {
                    candidates.remove(uid)
                    primary.add(uid)
                }
            }
            XposedHelpers.callMethod(root, "forAllActivities", visible)
            result
        }
    }.getOrNull()
}
