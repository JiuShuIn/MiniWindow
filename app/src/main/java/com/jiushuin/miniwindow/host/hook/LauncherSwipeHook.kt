package com.jiushuin.miniwindow.host.hook

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.host.runtime.HostStrings
import com.jiushuin.miniwindow.ipc.WindowCommandService
import com.jiushuin.miniwindow.platform.systemDimenPx
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.concurrent.Executors
import com.jiushuin.miniwindow.core.SwipeArbiter
import com.jiushuin.miniwindow.core.SwipeProgress
import com.jiushuin.miniwindow.core.WindowGeometry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object LauncherSwipeHook {

    private const val TAG = "LauncherSwipeHook"
    private const val RECENTS_FINISH_FALLBACK_MS = 1400L
    private const val TARGET_RECT_CLEAR_FALLBACK_MS = 1200L
    private const val TOUCH_ANCHOR_MAX_AGE_MS = 1500L
    private const val TARGET_CACHE_TTL_MS = 5000L
    private const val TARGET_PACKAGE = BuildConfig.APPLICATION_ID

    private val swipePrompt = LauncherSwipePrompt { getRecentsViewCached(it) as? View }
    private val bridgeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MiniWindow-Launcher").apply { isDaemon = true }
    }
    @Volatile
    private var cachedPortraitTargetW = 0
    @Volatile
    private var cachedLandscapeTargetW = 0
    @Volatile
    private var lastTargetCacheMs = 0L
    private var hintDismissed = false
    private var hintHapticFired = false
    private var lastObservedProgress = -1f
    @Volatile
    private var thresholdArmed = false
    @Volatile
    private var cachedHomeTarget: Any? = null
    @Volatile
    private var activeFreeformTargetRect: RectF? = null
    @Volatile
    private var activeFreeformEndRadiusPx = 0f
    @Volatile private var activeCropAnchor = .5f
    @Volatile private var activeCropStart = .5f
    @Volatile
    private var activeSwipeTaskId: Int = -1
    private var revealRequested = false
    private var finishSpring: (() -> Unit)? = null
    private var gestureInProgress: SwipeArbiter.Gesture? = null
    private var prewarmedTask = -1
    // Each Quickstep runner owns its crop and start bounds. Never mutate the spring's own rectangle.
    private class SpringFrame(val crop: RectF, start: RectF?, homeToWindow: Matrix?) {
        val swapped = start != null && WindowGeometry.swappedSwipeAxes(
            crop.width(), crop.height(), start.width(), start.height())
        private val origin = start?.let { RectF(it) }
        private val displayed = RectF(start ?: crop)
        private val durationScale = ValueAnimator.getDurationScale()
        private val releaseMs = SystemClock.uptimeMillis()
        private var previousMs = releaseMs
        // Quickstep maps the home rectangle to the app, then uses the axis-
        // aligned bounds. Restore the lost direction on the real task layer.
        private val turn = if (swapped && homeToWindow != null) {
            val axis = floatArrayOf(1f, 0f)
            homeToWindow.mapVectors(axis)
            when {
                axis[1] < -.5f -> -90f
                axis[1] > .5f -> 90f
                else -> 0f
            }
        } else 0f
        private var applied = false
        private var turnFraction = 0f
        private var turnDistance = Float.POSITIVE_INFINITY

        private fun landscapeMotion(target: RectF): Boolean {
            if (origin == null || crop.width() <= crop.height()) return false
            return if (swapped) turn != 0f && target.width() < target.height()
            else target.width() > target.height()
        }

        fun bounds(current: RectF, progress: Float, target: RectF): RectF {
            val from = origin ?: return current
            val now = SystemClock.uptimeMillis()
            applied = false
            if (landscapeMotion(target)) {
                // A landscape launcher needs the same timing, but no early
                // shift towards the middle to clear a rotating corner.
                val t = WindowGeometry.swipeTurnFraction(now - releaseMs, durationScale)
                turnFraction = t
                val across = if (swapped) WindowGeometry.swipeAcrossShortSide(t) else t
                val x = from.centerX() + (target.centerX() - from.centerX()) * across
                val y = from.centerY() + (target.centerY() - from.centerY()) * t
                val hw = (from.width() + (target.width() - from.width()) * t) * .5f
                val hh = (from.height() + (target.height() - from.height()) * t) * .5f
                displayed.set(x - hw, y - hh, x + hw, y + hh)
                return displayed
            }
            val follow = WindowGeometry.swipeFollowFraction(now - previousMs, durationScale)
            previousMs = now
            val w = WindowGeometry.swipeDisplacementWeight(progress)
            fun edge(last: Float, start: Float, end: Float) =
                last + (start + (end - start) * w - last) * follow
            displayed.set(
                edge(displayed.left, from.left, current.left),
                edge(displayed.top, from.top, current.top),
                edge(displayed.right, from.right, current.right),
                edge(displayed.bottom, from.bottom, current.bottom),
            )
            return displayed
        }

        fun turnTask(matrix: Matrix, rect: RectF, target: RectF) {
            if (applied || turn == 0f || turnFraction <= 0f || rect.isEmpty || target.width() >= target.height()) return
            applied = true
            val x = rect.centerX()
            val y = rect.centerY()
            val middle = target.centerX()
            WindowGeometry.swipeTurn(rect.width(), rect.height(), y, middle * 2f, turnFraction, turnDistance) { scale, dy ->
                turnDistance = abs(y + dy - middle)
                matrix.postScale(scale, scale, x, y)
                matrix.postRotate(turn * turnFraction, x, y)
                matrix.postTranslate(0f, dy)
            }
        }

        fun aligned(target: RectF, progress: Float): Boolean {
            if (landscapeMotion(target) && turnFraction < 1f) return false
            val dx = max(abs(displayed.left - target.left), abs(displayed.right - target.right))
            val dy = max(abs(displayed.top - target.top), abs(displayed.bottom - target.bottom))
            return WindowGeometry.swipeAligned(progress, max(dx, dy), min(target.width(), target.height()))
        }
    }

    private val springFrames = java.util.WeakHashMap<Any, SpringFrame>()
    private val swipes = SwipeArbiter()
    @Volatile
    private var gestureStartedInLandscape = false
    @Volatile
    private var touchDownLandscape = false

    // Cached reflection fields to eliminate per-frame superclass traversal
    @Volatile private var mCurrentShiftField: Field? = null
    @Volatile private var animatedFloatValueField: Field? = null
    @Volatile private var mRecentsViewField: Field? = null
    @Volatile private var mRecentsOrientedStateField: Field? = null
    @Volatile private var mGestureStateField: Field? = null

    private fun findFieldCached(owner: Any, name: String, cached: Field?): Field? {
        if (cached != null && cached.declaringClass.isAssignableFrom(owner.javaClass)) {
            return cached
        }
        var c: Class<*>? = owner.javaClass
        while (c != null && c != Any::class.java) {
            val f = runCatching { c.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (f != null) return f
            c = c.superclass
        }
        return null
    }

    private fun getRecentsViewCached(handler: Any): Any? {
        val f = findFieldCached(handler, "mRecentsView", mRecentsViewField)?.also { mRecentsViewField = it }
        return runCatching { f?.get(handler) }.getOrNull()
    }

    private fun getGestureStateCached(handler: Any): Any? {
        val f = findFieldCached(handler, "mGestureState", mGestureStateField)?.also { mGestureStateField = it }
        return runCatching { f?.get(handler) }.getOrNull()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingFreeformLaunch: Runnable? = null
    private var clearTargetRectRunnable: Runnable? = null
    private var postLiftPromptCleanup: Runnable? = null
    private var activeHandlerRef: WeakReference<Any>? = null

    @Volatile
    private var isFingerDown = false
    @Volatile
    private var lastTouchRawX = -1f
    @Volatile
    private var lastTouchRawY = -1f
    @Volatile
    private var lastTouchTimeMs = 0L

    private fun cancelPostLiftCleanup() {
        postLiftPromptCleanup?.let(mainHandler::removeCallbacks)
        postLiftPromptCleanup = null
    }

    private fun schedulePostLiftCleanup() {
        cancelPostLiftCleanup()
        postLiftPromptCleanup = Runnable {
            postLiftPromptCleanup = null
            if (!isFingerDown && swipePrompt.visible) {
                cancelPrewarm()
                hintDismissed = true
                thresholdArmed = false
                hintHapticFired = false
                swipePrompt.hide(immediate = false)
            }
        }.also {
            mainHandler.postDelayed(it, 350L)
        }
    }

    fun init() {
        runCatching {
            hookSwipeTouchAnchor()
        }.onFailure {
            HostLog.w("$TAG: hookSwipeTouchAnchor failed", it)
        }
        runCatching {
            hookSwipeGesture()
        }.onFailure {
            HostLog.e("$TAG init failed", it)
        }
        runCatching {
            hookQuickstepHandoffAnimations()
        }.onFailure {
            HostLog.w("$TAG: hookQuickstepHandoffAnimations failed", it)
        }
    }

    private fun refreshBridgeCacheAsync() {
        val now = SystemClock.uptimeMillis()
        val hasCache = cachedPortraitTargetW > 0 && cachedLandscapeTargetW > 0
        if (now - lastTargetCacheMs < (if (hasCache) TARGET_CACHE_TTL_MS else 500L)) return
        lastTargetCacheMs = now
        bridgeExecutor.execute {
            runCatching {
                val mgr = ShellWindowConnection.connect() ?: return@execute
                val pw = runCatching { mgr.getSwipeTargetWidthPx(false) }.getOrDefault(0)
                val lw = runCatching { mgr.getSwipeTargetWidthPx(true) }.getOrDefault(0)
                if (pw > 0) cachedPortraitTargetW = pw
                if (lw > 0) cachedLandscapeTargetW = lw
                runCatching { mgr.appLanguage }.getOrNull()?.let(HostStrings::setLanguageTag)
            }
        }
    }

    private fun isDisplay0Landscape(context: Context?): Boolean {
        if (context != null) {
            val dm = context.getSystemService(DisplayManager::class.java)
            val rot = runCatching { dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation }.getOrNull()
            if (rot != null) {
                return rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
            }
        }
        return runCatching {
            val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
            val dmg = XposedHelpers.callStaticMethod(dmgClass, "getInstance") ?: return@runCatching false
            val info = XposedHelpers.callMethod(dmg, "getDisplayInfo", Display.DEFAULT_DISPLAY) ?: return@runCatching false
            val rot = XposedHelpers.getIntField(info, "rotation")
            rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
        }.getOrDefault(false)
    }

    private fun isRecentsOrientedLandscape(handler: Any): Boolean {
        val orientedState = runCatching {
            val f = findFieldCached(handler, "mRecentsOrientedState", mRecentsOrientedStateField)?.also {
                mRecentsOrientedStateField = it
            }
            f?.get(handler)
        }.getOrNull() ?: runCatching {
            val rv = getRecentsViewCached(handler) ?: return@runCatching null
            XposedHelpers.callMethod(rv, "getPagedViewOrientedState")
        }.getOrNull() ?: return false
        val displayRot = runCatching { XposedHelpers.callMethod(orientedState, "getDisplayRotation") as Int }.getOrDefault(0)
        val touchRot = runCatching { XposedHelpers.callMethod(orientedState, "getTouchRotation") as Int }.getOrDefault(0)
        return displayRot == Surface.ROTATION_90 || displayRot == Surface.ROTATION_270 ||
            touchRot == Surface.ROTATION_90 || touchRot == Surface.ROTATION_270
    }

    private fun hookSwipeTouchAnchor() {
        val consumerClass = loadClass("com.android.quickstep.inputconsumers.OtherActivityInputConsumer")
        methods(consumerClass, "onMotionEvent", 1)
            .first()
            .observe {
                before {
                    val ev = it.args.getOrNull(0) as? MotionEvent ?: return@before
                    val sysDm = Resources.getSystem().displayMetrics
                    val shortSide = min(sysDm.widthPixels, sysDm.heightPixels)
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            isFingerDown = true
                            cancelPostLiftCleanup()
                            lastTouchRawX = ev.rawX
                            lastTouchRawY = ev.rawY
                            lastTouchTimeMs = SystemClock.uptimeMillis()
                            touchDownLandscape = sysDm.widthPixels > sysDm.heightPixels || ev.rawX > shortSide
                        }
                        MotionEvent.ACTION_MOVE -> {
                            isFingerDown = true
                            cancelPostLiftCleanup()
                            lastTouchRawX = ev.rawX
                            lastTouchRawY = ev.rawY
                            lastTouchTimeMs = SystemClock.uptimeMillis()
                            if (!touchDownLandscape && ev.rawX > shortSide) {
                                touchDownLandscape = true
                            }
                        }
                        MotionEvent.ACTION_UP -> {
                            lastTouchRawX = ev.rawX
                            lastTouchRawY = ev.rawY
                            lastTouchTimeMs = SystemClock.uptimeMillis()
                            isFingerDown = false
                            schedulePostLiftCleanup()
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            isFingerDown = false
                            schedulePostLiftCleanup()
                        }
                    }
                }
            }
        HostLog.d("$TAG: hooked OtherActivityInputConsumer.onMotionEvent")
    }

    private data class RecentTask(val component: ComponentName, val profile: Int, val id: Int)

    /** Quickstep has used both a single task and a list of task containers. */
    private fun readRecent(view: Any): RecentTask? {
        fun invoke(target: Any?, name: String): Any? = target?.let {
            runCatching { XposedHelpers.callMethod(it, name) }.getOrNull()
        }
        fun field(target: Any, name: String) = runCatching { XposedHelpers.getObjectField(target, name) }.getOrNull()
        val holder = (invoke(view, "getTaskContainers") as? List<*>)?.firstOrNull()
        val task = invoke(holder, "getTask") ?: invoke(view, "getTask") ?: return null
        val key = field(task, "key") ?: return null
        val profile = field(key, "userId") as? Int ?: return null
        val id = sequenceOf(task to "taskId", key to "id", key to "taskId")
            .mapNotNull { (obj, name) -> field(obj, name) as? Int }.firstOrNull { it > 0 } ?: -1
        val app = invoke(task, "getTopComponent") as? ComponentName
            ?: field(task, "topActivity") as? ComponentName ?: return null
        return RecentTask(app, profile, id)
    }

    private data class Drop(
        val source: RecentTask,
        val x: Int,
        val y: Int,
        val wide: Boolean,
    )

    /** Resolve Quickstep constants once at installation, outside gesture processing. */
    private fun hookSwipeGesture() {
        val stateApi = loadClass("com.android.quickstep.GestureState")
        val home = loadClass(stateApi.name + "\$GestureEndTarget").enumConstants
            ?.filterIsInstance<Enum<*>>()?.firstOrNull { it.name == "HOME" } ?: return
        val chosen = XposedHelpers.getStaticIntField(stateApi, "STATE_END_TARGET_SET")
        val finished = listOf("STATE_RECENTS_ANIMATION_ENDED", "STATE_RECENTS_ANIMATION_FINISHED")
            .firstNotNullOfOrNull { flag ->
                runCatching { XposedHelpers.getStaticIntField(stateApi, flag) }.getOrNull()?.takeIf { it > 0 }
            }
        val animFinished = runCatching {
            XposedHelpers.getStaticIntField(stateApi, "STATE_END_TARGET_ANIMATION_FINISHED")
        }.getOrNull()?.takeIf { it > 0 }
        cachedHomeTarget = home
        val absSwipeClass = loadClass("com.android.quickstep.AbsSwipeUpHandler")
        methods(absSwipeClass, "initStateCallbacks", 0).first().observe {
            after { call ->
                val handler = call.thisObject
                abortSwipe()
                val gesture = swipes.begin()
                gestureInProgress = gesture
                activeHandlerRef = WeakReference(handler)
                hintDismissed = false
                lastObservedProgress = -1f
                val context = (getRecentsViewCached(handler) as? View)?.context
                gestureStartedInLandscape = touchDownLandscape || isRecentsOrientedLandscape(handler) ||
                    isDisplay0Landscape(context) || isContextLandscape(context)
                val state = getGestureStateCached(handler) ?: return@after
                val onChosen = Runnable {
                    if (!swipes.current(gesture)) return@Runnable
                    runCatching { onDrop(gesture, handler, state, home, finished, animFinished) }
                        .onFailure {
                            abortSwipe()
                            HostLog.w("Unable to hand off the recent task", it)
                        }
                }
                XposedHelpers.callMethod(state, "runOnceAtState", chosen, onChosen)
            }
        }

        runCatching {
            methods(absSwipeClass, "calculateEndTarget", 5)
                .first()
                .observe {
                    before {
                        if (thresholdArmed && activeHandlerRef?.get() === it.thisObject) {
                            cachedHomeTarget?.let { target ->
                                it.result = target
                            }
                        }
                    }
                }
            HostLog.d("$TAG: hooked AbsSwipeUpHandler.calculateEndTarget")
        }.onFailure {
            HostLog.w("$TAG: calculateEndTarget hook failed", it)
        }

        runCatching {
            methods(absSwipeClass, "onCurrentShiftUpdated")
                .first()
                .observe {
                    after {
                        onSwipeProgressUpdated(it.thisObject)
                    }
                }
            HostLog.d("$TAG: hooked AbsSwipeUpHandler.onCurrentShiftUpdated")
        }.onFailure {
            HostLog.d("$TAG: onCurrentShiftUpdated hook failed", it)
        }

        runCatching {
            methods(absSwipeClass, "onGestureCancelled")
                .first()
                .observe {
                    after {
                        if (activeHandlerRef?.get() !== it.thisObject) return@after
                        abortSwipe()
                    }
                }
            HostLog.d("$TAG: hooked AbsSwipeUpHandler.onGestureCancelled")
        }.onFailure {
            HostLog.d("$TAG: onGestureCancelled hook failed", it)
        }

        runCatching {
            methods(absSwipeClass, "invalidateHandler")
                .first()
                .observe {
                    after {
                        if (activeHandlerRef?.get() !== it.thisObject) return@after
                        cancelPrewarm()
                        hintDismissed = true
                        thresholdArmed = false
                        hintHapticFired = false
                        cancelPostLiftCleanup()
                        if (swipePrompt.visible) {
                            swipePrompt.hide(immediate = true)
                        }
                    }
                }
            HostLog.d("$TAG: hooked AbsSwipeUpHandler.invalidateHandler")
        }.onFailure {
            HostLog.d("$TAG: invalidateHandler hook failed", it)
        }

        runCatching {
            methods(absSwipeClass, "onGestureEnded")
                .first()
                .observe {
                    after {
                        if (activeHandlerRef?.get() !== it.thisObject) return@after
                        if (!thresholdArmed && readProgress(it.thisObject) < SwipeProgress.ENTER) {
                            hintDismissed = true
                            hintHapticFired = false
                            swipePrompt.hide(immediate = false)
                        }
                    }
                }
            HostLog.d("$TAG: hooked AbsSwipeUpHandler.onGestureEnded")
        }.onFailure {
            HostLog.d("$TAG: onGestureEnded hook failed", it)
        }
    }

    private fun hookQuickstepHandoffAnimations() {
        runCatching {
            val lshClass = loadClass("com.android.quickstep.LauncherSwipeHandlerV2")
            runCatching {
                methods(lshClass, "findWorkspaceView")
                    .takeIf { it.isNotEmpty() }
                    ?.observeAll {
                        before { param ->
                            if (activeFreeformTargetRect != null) {
                                param.result = null
                            }
                        }
                    }
                HostLog.d("$TAG: hooked LauncherSwipeHandlerV2.findWorkspaceView")
            }.onFailure {
                HostLog.w("$TAG: findWorkspaceView hook failed", it)
            }
            val fallbackFactoryClass = loadClass("com.android.quickstep.LauncherSwipeHandlerV2\$2")
            val taskViewClass = loadClass("com.android.quickstep.views.TaskView")
            val fallbackCtor = fallbackFactoryClass.getDeclaredConstructor(lshClass, taskViewClass).apply {
                isAccessible = true
            }
            methods(lshClass, "createHomeAnimationFactory")
                .first()
                .observe {
                    before { param ->
                        if (activeFreeformTargetRect == null) return@before
                        val container = XposedHelpers.getObjectField(param.thisObject, "mContainer")
                        if (container == null) return@before
                        // Pass null taskView so SpringAnimationRunner always animates the live leash directly.
                        runCatching {
                            param.result = fallbackCtor.newInstance(param.thisObject, null)
                        }
                    }
                }
            HostLog.d("$TAG: hooked LauncherSwipeHandlerV2.createHomeAnimationFactory")
            runCatching {
                methods(lshClass, "finishRecentsControllerToHome")
                    .takeIf { it.isNotEmpty() }
                    ?.observeAll {
                        before {
                            revealPreparedBeforeLeashTeardown()
                        }
                    }
                HostLog.d("$TAG: hooked LauncherSwipeHandlerV2.finishRecentsControllerToHome")
            }.onFailure {
                HostLog.w("$TAG: finishRecentsControllerToHome hook failed", it)
            }
        }.onFailure {
            HostLog.w("$TAG: createHomeAnimationFactory hook failed", it)
        }

        runCatching {
            val runnerClass = loadClass("com.android.quickstep.SwipeUpAnimationLogic\$SpringAnimationRunner")
            val floatCrop = XposedHelpers.findField(runnerClass, "mCropRectF")
            val pixelCrop = runCatching { XposedHelpers.findField(runnerClass, "mCropRect") }.getOrNull()
            val homeMap = runCatching {
                val map = XposedHelpers.findField(runnerClass, "mHomeToWindowPositionMap")
                val matrix = XposedHelpers.findField(runnerClass, "mMatrix")
                val bounds = XposedHelpers.findField(runnerClass, "mWindowCurrentRect")
                // onUpdate has built the crop and scale at this point. Compose
                // the turn before the launcher submits that same transaction.
                methods(runnerClass, "onBuildTargetParams", 3).first().observe {
                    before { param ->
                        val target = activeFreeformTargetRect ?: return@before
                        val runner = param.thisObject
                        val frame = synchronized(springFrames) { springFrames[runner] } ?: return@before
                        if (frame.swapped) frame.turnTask(matrix.get(runner) as Matrix, bounds.get(runner) as RectF, target)
                    }
                }
                map
            }.getOrNull()
            methods(runnerClass, "onUpdate", 2)
                .first()
                .observe {
                    before { param ->
                        val targetRect = activeFreeformTargetRect ?: return@before
                        val progress = (param.args.getOrNull(1) as? Float)?.coerceIn(0f, 1f) ?: return@before
                        val runner = param.thisObject ?: return@before
                        val cropRectF = floatCrop.get(runner) as? RectF ?: return@before
                        val cropRect = pixelCrop?.get(runner) as? Rect
                        val current = (param.args.firstOrNull() as? RectF)?.takeUnless { it.isEmpty }
                        val frame = synchronized(springFrames) {
                            springFrames.getOrPut(runner) {
                                SpringFrame(RectF(cropRectF), current, homeMap?.get(runner) as? Matrix)
                            }
                        }
                        val initial = frame.crop
                        if (initial.isEmpty || targetRect.isEmpty) return@before
                        // The release fling is tuned for a shrinking app icon. Reduce its
                        // initial displacement while keeping the launcher's timing and endpoint.
                        val rect = current?.let { frame.bounds(it, progress, targetRect) }
                        if (rect != null) param.args[0] = rect
                        if (!revealRequested && rect != null && frame.aligned(targetRect, progress)) {
                            revealPreparedBeforeLeashTeardown(shortenTail = true)
                        }
                        val width = rect?.width() ?: (initial.width() + (targetRect.width() - initial.width()) * progress)
                        val height = rect?.height() ?: (initial.height() + (targetRect.height() - initial.height()) * progress)
                        // Quickstep maps the home rectangle back to the app display
                        // after this callback. The crop is already in task axes.
                        WindowGeometry.frameCrop(initial.width(), initial.height(),
                            if (frame.swapped) height else width, if (frame.swapped) width else height,
                            activeCropAnchor, activeCropStart) { l, t, r, b ->
                            cropRectF.set(initial.left + l, initial.top + t, initial.left + r, initial.top + b)
                            if (cropRect != null) cropRectF.round(cropRect)
                        }
                    }
                }
            HostLog.d("$TAG: hooked SpringAnimationRunner.onUpdate")
        }.onFailure {
            HostLog.w("$TAG: SpringAnimationRunner.onUpdate hook failed", it)
        }

        runCatching {
            val logicClass = loadClass("com.android.quickstep.SwipeUpAnimationLogic")
            val factory = methods(logicClass, "getWindowAnimationToHomeInternal").first()
            val end = factory.returnType.takeIf { it.name == "com.android.quickstep.util.RectFSpringAnim" }
                ?.let { runCatching { it.getMethod("end") }.getOrNull() }
            factory.observe {
                before { param ->
                    val rect = activeFreeformTargetRect ?: return@before
                    if (param.args.getOrNull(1) is RectF) param.args[1] = RectF(rect)
                }
                after { param ->
                    val target = activeFreeformTargetRect ?: return@after
                    val animation = param.result ?: return@after
                    if (end == null || param.thisObject !== activeHandlerRef?.get() || param.args.getOrNull(1) != target) return@after
                    // Use the spring's own completion path. Recents still owns its task and
                    // provides the same completion callback for both fast and normal exits.
                    finishSpring = { end.invoke(animation) }
                }
            }
            HostLog.d("$TAG: hooked SwipeUpAnimationLogic.getWindowAnimationToHomeInternal")
        }.onFailure {
            HostLog.w("$TAG: getWindowAnimationToHomeInternal hook failed", it)
        }

        runCatching {
            val factoryClass = loadClass("com.android.quickstep.SwipeUpAnimationLogic\$HomeAnimationFactory")
            methods(factoryClass, "getWindowAlpha")
                .first()
                .observe {
                    before { param ->
                        if (activeFreeformTargetRect != null) {
                            param.result = 1.0f
                        }
                    }
                }
            methods(factoryClass, "getEndRadius")
                .first()
                .observe {
                    before { param ->
                        if (activeFreeformTargetRect != null) {
                            param.result = activeFreeformEndRadiusPx
                        }
                    }
                }
            runCatching {
                methods(factoryClass, "getWindowTargetRect")
                    .takeIf { it.isNotEmpty() }
                    ?.observeAll {
                        before { param ->
                            val rect = activeFreeformTargetRect ?: return@before
                            param.result = RectF(rect)
                        }
                    }
                HostLog.d("$TAG: hooked HomeAnimationFactory.getWindowTargetRect")
            }.onFailure {
                HostLog.w("$TAG: getWindowTargetRect hook failed", it)
            }
            HostLog.d("$TAG: hooked HomeAnimationFactory alpha/radius")
        }.onFailure {
            HostLog.w("$TAG: HomeAnimationFactory hook failed", it)
        }
    }

    private fun onSwipeProgressUpdated(handler: Any) {
        if (activeHandlerRef?.get() !== handler) return
        if (hintDismissed) return
        val progress = readProgress(handler)
        if (!SwipeProgress.shouldUpdate(lastObservedProgress, progress)) return
        lastObservedProgress = progress

        val pullFraction = ((progress - SwipeProgress.SHOW) / (SwipeProgress.ENTER - SwipeProgress.SHOW)).coerceIn(0f, 1f)
        if (progress >= SwipeProgress.SHOW) {
            if (!swipePrompt.visible) refreshBridgeCacheAsync()
            val prompt = swipePrompt.show(handler) ?: return
            val parallaxX = computeParallaxX(prompt)
            val armed: Boolean
            if (progress >= SwipeProgress.ENTER) {
                armed = true
                if (!thresholdArmed) {
                    thresholdArmed = true
                    runCatching { prewarm(handler) }.onFailure { HostLog.d("Skipping early swipe preparation", it) }
                    if (!hintHapticFired) {
                        hintHapticFired = true
                        runCatching { prompt.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    }
                }
            } else if (progress < SwipeProgress.EXIT) {
                cancelPrewarm()
                thresholdArmed = false
                hintHapticFired = false
                armed = false
            } else {
                armed = thresholdArmed
            }
            prompt.updateState(parallaxX, pullFraction, armed)
        } else {
            cancelPrewarm()
            thresholdArmed = false
            hintHapticFired = false
            if (progress < SwipeProgress.HIDE && swipePrompt.visible) {
                swipePrompt.hide(immediate = false)
            } else if (swipePrompt.visible) {
                swipePrompt.current?.let {
                    it.updateState(computeParallaxX(it), 0f, false)
                }
            }
        }
    }

    private fun computeParallaxX(prompt: View): Float {
        val dp = prompt.resources.displayMetrics.density
        val screenW = prompt.resources.displayMetrics.widthPixels
        val now = SystemClock.uptimeMillis()
        return if (now - lastTouchTimeMs <= TOUCH_ANCHOR_MAX_AGE_MS && lastTouchRawX >= 0f) {
            ((lastTouchRawX - screenW / 2f) * 0.16f).coerceIn(-48f * dp, 48f * dp)
        } else 0f
    }

    private fun resolveDrop(handler: Any, recents: View): Drop? {
        val tile = XposedHelpers.callMethod(recents, "getRunningTaskView") ?: return null
        val task = readRecent(tile) ?: return null
        val (x, y) = resolveDropAnchor(handler)
        val dm = recents.resources.displayMetrics
        val wide = gestureStartedInLandscape || touchDownLandscape || isRecentsOrientedLandscape(handler) ||
            isDisplay0Landscape(recents.context) || isContextLandscape(recents.context) ||
            x > min(dm.widthPixels, dm.heightPixels)
        return Drop(task, x, y, wide)
    }

    private fun sendPreparation(gesture: SwipeArbiter.Gesture, target: Drop, rect: RectF) {
        val task = target.source
        if (task.id <= 0) return
        val left = rect.left.roundToInt()
        val top = rect.top.roundToInt()
        val width = rect.width().roundToInt() and -2
        val height = rect.height().roundToInt() and -2
        bridgeExecutor.execute {
            if (swipes.current(gesture)) runCatching {
                ShellWindowConnection.connect()?.prepareSwipeWindowBounds(
                    task.component, task.profile, task.id, left, top, width, height, target.wide
                )
            }
        }
    }

    private fun prewarm(handler: Any) {
        val gesture = gestureInProgress ?: return
        val recents = getRecentsViewCached(handler) as? View ?: return
        val target = resolveDrop(handler, recents) ?: return
        if (target.source.id <= 0 || prewarmedTask > 0) return
        val rect = dropGeometry(recents.context, target.x, target.y, target.wide).bounds
        prewarmedTask = target.source.id
        sendPreparation(gesture, target, rect)
    }

    private fun cancelPrewarm() {
        val task = prewarmedTask
        if (task <= 0) return
        prewarmedTask = -1
        bridgeExecutor.execute { runCatching { ShellWindowConnection.peek()?.cancelSwipeWindow(task) } }
    }

    private fun abortSwipe() {
        cancelPostLiftCleanup()
        cancelPendingLaunch()
        hintDismissed = true
        thresholdArmed = false
        hintHapticFired = false
        activeHandlerRef = null
        gestureInProgress = null
        cancelPrewarm()
        swipes.cancel()?.let { id ->
            bridgeExecutor.execute { runCatching { ShellWindowConnection.connect()?.cancelSwipeWindow(id) } }
        }
        clearTargetRectSoon(immediate = true)
        swipePrompt.hide(immediate = true)
    }

    private fun revealPreparedBeforeLeashTeardown(shortenTail: Boolean = false) {
        val rect = activeFreeformTargetRect ?: return
        val taskId = activeSwipeTaskId
        val gesture = gestureInProgress ?: return
        if (revealRequested || taskId <= 0) return
        revealRequested = true
        val finish = finishSpring.takeIf { shortenTail }
        fun request(attempt: Int) {
            bridgeExecutor.execute {
                if (!swipes.current(gesture) || (attempt > 0 && activeFreeformTargetRect !== rect)) return@execute
                val submitted = runCatching {
                    val host = ShellWindowConnection.peek() ?: return@runCatching false
                    val ready = host.revealSwipeWindow(taskId, rect.left.roundToInt(),
                        rect.top.roundToInt(), rect.width().roundToInt(), rect.height().roundToInt())
                    // Through build 40 this call only acknowledged receipt of a request.
                    ready && finish != null && host.versionCode >= 41
                }.getOrDefault(false)
                if (finish == null) return@execute
                mainHandler.postDelayed({
                    if (gestureInProgress !== gesture || activeFreeformTargetRect !== rect || finishSpring !== finish) {
                        return@postDelayed
                    }
                    if (submitted) {
                        finishSpring = null
                        runCatching(finish).onFailure { HostLog.d("Quickstep spring already finished", it) }
                    } else if (attempt < 3) request(attempt + 1)
                }, if (submitted) 0L else 16L)
            }
        }
        request(0)
    }

    private fun onDrop(gesture: SwipeArbiter.Gesture, handler: Any, state: Any, home: Any, finished: Int?, animFinished: Int?) {
        val accepted = thresholdArmed || readProgress(handler) >= SwipeProgress.ENTER
        thresholdArmed = false
        hintDismissed = true
        if (!accepted) {
            cancelPrewarm()
            clearTargetRectSoon(immediate = true)
            swipePrompt.hide(immediate = false)
            return
        }
        val recents = getRecentsViewCached(handler) as? View ?: return abortSwipe()
        val target = resolveDrop(handler, recents) ?: return abortSwipe()
        val (task, x, y, wide) = target
        if (!swipes.prepare(gesture, task.id)) return
        if (prewarmedTask != task.id) cancelPrewarm()
        prewarmedTask = -1
        val context = recents.context
        val (snappedRect, endRadius, cropAnchor, start) = dropGeometry(context, x, y, wide)
        activeCropAnchor = cropAnchor
        activeCropStart = start
        activeFreeformEndRadiusPx = endRadius
        activeFreeformTargetRect = snappedRect
        activeSwipeTaskId = task.id
        revealRequested = false
        finishSpring = null
        clearTargetRectSoon(immediate = false)
        swipePrompt.hide(immediate = false, shrink = true)

        // The same serial executor sends final bounds, reveal and commit in order.
        sendPreparation(gesture, target, snappedRect)
        if (runCatching { XposedHelpers.callMethod(state, "getEndTarget") }.getOrNull() != home) {
            XposedHelpers.callMethod(state, "setEndTarget", home)
        }
        if (animFinished != null) {
            runCatching {
                XposedHelpers.callMethod(state, "runOnceAtState", animFinished, Runnable {
                    if (swipes.current(gesture)) revealPreparedBeforeLeashTeardown()
                })
            }
        }
        val complete = Runnable {
            if (!swipes.commit(gesture)) return@Runnable
            cancelPendingLaunch()
            revealPreparedBeforeLeashTeardown()
            clearTargetRectSoon(immediate = true)
            commitDrop(context, target, gesture)
        }
        if (finished == null) return complete.run()
        // Register the timeout first. Some Quickstep versions invoke the callback synchronously.
        pendingFreeformLaunch = complete
        mainHandler.postDelayed(complete, RECENTS_FINISH_FALLBACK_MS)
        runCatching { XposedHelpers.callMethod(state, "runOnceAtState", finished, complete) }
            .onFailure { complete.run() }
    }

    private fun commitDrop(context: Context, target: Drop, gesture: SwipeArbiter.Gesture) {
        bridgeExecutor.execute {
            val (app, profile, task) = target.source
            val result = runCatching {
                val endpoint = ShellWindowConnection.connect() ?: return@runCatching false
                endpoint.commitSwipeWindow(app, profile, task, target.x, target.y, target.wide)
                true
            }
            if (result.getOrDefault(false)) return@execute
            mainHandler.post {
                if (!swipes.current(gesture)) return@post
                val request = Intent(WindowCommandService.ACTION_OPEN_WINDOW)
                    .setClassName(TARGET_PACKAGE, WindowCommandService::class.java.name)
                    .putExtra(Intent.EXTRA_COMPONENT_NAME, app)
                    .putExtra(Intent.EXTRA_USER, profile)
                    .putExtra(WindowCommandService.EXTRA_TASK_ID, task)
                    .putExtra(WindowCommandService.EXTRA_PREFER_LANDSCAPE, target.wide)
                    .putExtra(WindowCommandService.EXTRA_ANCHOR_X, target.x)
                    .putExtra(WindowCommandService.EXTRA_ANCHOR_Y, target.y)
                runCatching { context.startService(request) }
                    .onFailure { HostLog.w("Launcher fallback failed", it) }
            }
        }
    }

    private fun clearTargetRectSoon(immediate: Boolean) {
        clearTargetRectRunnable?.let(mainHandler::removeCallbacks)
        clearTargetRectRunnable = null
        if (immediate) {
            activeFreeformTargetRect = null
            activeSwipeTaskId = -1
            finishSpring = null
            revealRequested = false
            return
        }
        clearTargetRectRunnable = Runnable {
            activeFreeformTargetRect = null
            activeSwipeTaskId = -1
            finishSpring = null
            revealRequested = false
            clearTargetRectRunnable = null
        }.also {
            mainHandler.postDelayed(it, TARGET_RECT_CLEAR_FALLBACK_MS)
        }
    }

    private fun cancelPendingLaunch() {
        pendingFreeformLaunch?.let(mainHandler::removeCallbacks)
        pendingFreeformLaunch = null
    }

    private fun isContextLandscape(context: Context?): Boolean {
        if (context != null) {
            val wm = context.getSystemService(WindowManager::class.java)
            if (wm != null) {
                val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() > bounds.height()
                }
            }
            val dm = context.resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                return dm.widthPixels > dm.heightPixels
            }
        }
        val sysDm = Resources.getSystem().displayMetrics
        return sysDm.widthPixels > sysDm.heightPixels
    }

    private data class DropGeometry(
        val bounds: RectF, val sourceRadius: Float, val cropAnchor: Float, val cropStart: Float,
    )

    private fun dropGeometry(
        context: Context,
        anchorX: Int,
        anchorY: Int,
        isLandscape: Boolean
    ): DropGeometry {
        val dp = context.resources.displayMetrics.density
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = if (wm != null) {
            runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
        } else null
        val screenW = bounds?.width()?.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val screenH = bounds?.height()?.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels

        val cached = if (isLandscape) cachedLandscapeTargetW else cachedPortraitTargetW
        val size = WindowGeometry.swipeSize(screenW, screenH, dp, isLandscape, cached)
        val w = size.width and -2
        val h = size.height and -2

        val statusBarH = context.systemDimenPx("status_bar_height", 32f)
        val navBarH = context.systemDimenPx("navigation_bar_height", 24f)
        val sideSafe = 8f * dp
        val topSafe = statusBarH + 8f * dp
        val bottomSafe = screenH - navBarH - 8f * dp

        val rawAx = if (anchorX >= 0) anchorX else (screenW / 2f).roundToInt()
        val rawAy = if (anchorY >= 0) anchorY else (screenH * 0.46f).roundToInt()
        val turns = isLandscape && screenW < screenH
        var ay = rawAy
        if (turns && anchorX >= 0 && anchorY >= 0 && rawAy <= screenW) {
            val rotation = context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
            WindowGeometry.homeAnchor(rawAx, rawAy, screenW, screenH, rotation == Surface.ROTATION_270) { _, y ->
                ay = y
            }
        }
        // The edge where the finger lifts on the short side is the navigation
        // edge, not a request to pin a wide card against the side of home.
        val left = if (turns) (screenW - w) * .5f else
            (rawAx - w / 2f).coerceIn(sideSafe, (screenW - w - sideSafe).coerceAtLeast(sideSafe))
        // The spring uses the launcher's axes. For a portrait home, the
        // landscape task must end in a tall rectangle in those coordinates.
        // The host receives these same bounds and maps them to the display.
        val height = if (turns) w else h
        val top = (ay - height / 2f).coerceIn(topSafe, (bottomSafe - height).coerceAtLeast(topSafe))
        val l = (left + if (turns) (w - h) * .5f else 0f).roundToInt().toFloat()
        val t = top.roundToInt().toFloat()
        val rect = RectF(l, t, l + if (turns) h else w, t + height)
        val fraction = WindowGeometry.cornerFraction(screenW, screenH, dp)
        val scale = WindowGeometry.coverScale(rect.width(), rect.height(), screenW, screenH)
        val start = WindowGeometry.swipeAnchorX(isLandscape,
            context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        return DropGeometry(rect, WindowGeometry.radius(rect.width(), rect.height(), fraction) / scale,
            WindowGeometry.swipeAnchor(screenW, screenH, w, h, statusBarH), start)
    }

    private fun resolveDropAnchor(handler: Any): Pair<Int, Int> {
        val now = SystemClock.uptimeMillis()
        if (now - lastTouchTimeMs <= TOUCH_ANCHOR_MAX_AGE_MS && lastTouchRawX >= 0f && lastTouchRawY >= 0f) {
            return Pair(lastTouchRawX.roundToInt(), lastTouchRawY.roundToInt())
        }
        return runCatching {
            val handles = XposedHelpers.getObjectField(handler, "mRemoteTargetHandles") as? Array<*>
            val first = handles?.firstOrNull() ?: return@runCatching Pair(-1, -1)
            val simulator = runCatching {
                XposedHelpers.callMethod(first, "getTaskViewSimulator")
            }.getOrElse {
                XposedHelpers.getObjectField(first, "taskViewSimulator")
            } ?: return@runCatching Pair(-1, -1)
            val rect = XposedHelpers.callMethod(simulator, "getCurrentRect") as? RectF
                ?: return@runCatching Pair(-1, -1)
            if (!rect.isEmpty) {
                Pair(rect.centerX().roundToInt(), rect.centerY().roundToInt())
            } else {
                Pair(-1, -1)
            }
        }.getOrDefault(Pair(-1, -1))
    }

    private fun readProgress(handler: Any): Float {
        val sf = findFieldCached(handler, "mCurrentShift", mCurrentShiftField)?.also {
            mCurrentShiftField = it
        } ?: return 0f
        val shift = runCatching { sf.get(handler) }.getOrNull() ?: return 0f
        val vf = findFieldCached(shift, "value", animatedFloatValueField)?.also {
            animatedFloatValueField = it
        } ?: return 0f
        return runCatching { vf.getFloat(shift) }.getOrDefault(0f)
    }
}
