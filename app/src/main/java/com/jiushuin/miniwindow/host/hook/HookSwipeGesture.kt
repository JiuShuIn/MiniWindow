package com.jiushuin.miniwindow.host.hook

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.ipc.WindowCommandService
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.concurrent.Executors
import com.jiushuin.miniwindow.core.SwipeArbiter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object HookSwipeGesture {

    private const val TAG = "HookSwipeGesture"
    private const val WIDTH_HEIGHT_RATIO = 20f / 35f
    private const val LANDSCAPE_WIDTH_HEIGHT_RATIO = 35f / 20f
    private const val PROGRESS_SHOW = 1.48f
    private const val PROGRESS_ENTER = 2.45f
    private const val PROGRESS_EXIT = 2.10f
    private const val RECENTS_FINISH_FALLBACK_MS = 1400L
    private const val TARGET_RECT_CLEAR_FALLBACK_MS = 1200L
    private const val TOUCH_ANCHOR_MAX_AGE_MS = 1500L
    private const val TARGET_CACHE_TTL_MS = 5000L
    private const val PROMPT_WIDTH_DP = 220f
    private const val PROMPT_HEIGHT_DP = 116f
    private const val TARGET_PACKAGE = BuildConfig.APPLICATION_ID
    private const val TYPE_NAVIGATION_BAR_PANEL = 2024
    private const val PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000

    private class Prompt(val view: SwipeFreeformPromptView, val remove: () -> Unit)
    private var promptLayer: Prompt? = null
    private var isPromptVisible = false
    private var isPromptFadingOut = false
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
    private var activeFreeformEndRadiusPx: Float = 22f * Resources.getSystem().displayMetrics.density
    @Volatile
    private var activeSwipeTaskId: Int = -1
    @Volatile
    private var activeSwipeRevealed: Boolean = false
    private val initialCropRects = java.util.WeakHashMap<Any, RectF>()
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
            if (!isFingerDown && isPromptVisible) {
                hintDismissed = true
                thresholdArmed = false
                hintHapticFired = false
                removeHint(immediate = false)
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
                val mgr = ShellLink.connect() ?: return@execute
                val pw = runCatching { mgr.getSwipeTargetWidthPx(false) }.getOrDefault(0)
                val lw = runCatching { mgr.getSwipeTargetWidthPx(true) }.getOrDefault(0)
                if (pw > 0) cachedPortraitTargetW = pw
                if (lw > 0) cachedLandscapeTargetW = lw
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
                activeHandlerRef = WeakReference(handler)
                hintDismissed = false
                lastObservedProgress = -1f
                val context = (getRecentsViewCached(handler) as? View)?.context
                gestureStartedInLandscape = touchDownLandscape || isRecentsOrientedLandscape(handler) ||
                    isDisplay0Landscape(context) || isContextLandscape(context)
                refreshBridgeCacheAsync()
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
                        hintDismissed = true
                        thresholdArmed = false
                        hintHapticFired = false
                        cancelPostLiftCleanup()
                        if (isPromptVisible) {
                            removeHint(immediate = true)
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
                        if (!thresholdArmed && readProgress(it.thisObject) < PROGRESS_ENTER) {
                            hintDismissed = true
                            hintHapticFired = false
                            removeHint(immediate = false)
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
            methods(runnerClass, "onUpdate", 2)
                .first()
                .observe {
                    before { param ->
                        val targetRect = activeFreeformTargetRect ?: return@before
                        val progress = (param.args.getOrNull(1) as? Float)?.coerceIn(0f, 1f) ?: return@before
                        val runner = param.thisObject ?: return@before
                        val cropRectF = runCatching {
                            XposedHelpers.getObjectField(runner, "mCropRectF") as? RectF
                        }.getOrNull() ?: return@before
                        val cropRect = runCatching {
                            XposedHelpers.getObjectField(runner, "mCropRect") as? Rect
                        }.getOrNull()
                        val initial = synchronized(initialCropRects) {
                            initialCropRects[runner] ?: RectF(cropRectF).also {
                                initialCropRects[runner] = it
                            }
                        }
                        if (initial.isEmpty || targetRect.isEmpty) return@before
                        val initW = initial.width()
                        val initH = initial.height()
                        val targetAspect = (targetRect.width() / targetRect.height().coerceAtLeast(1f)).coerceAtLeast(0.2f)
                        val initAspect = initW / initH.coerceAtLeast(1f)
                        val newLeft: Float
                        val newTop: Float
                        val newRight: Float
                        val newBottom: Float
                        if (initAspect > targetAspect * 1.02f) {
                            val endCropW = (initH * targetAspect).coerceIn(1f, initW)
                            val curW = initW + (endCropW - initW) * progress
                            val insetX = (initW - curW) * 0.5f
                            newLeft = initial.left + insetX
                            newRight = initial.right - insetX
                            newTop = initial.top
                            newBottom = initial.bottom
                        } else {
                            val endCropH = (initW / targetAspect).coerceIn(1f, initH)
                            val curH = initH + (endCropH - initH) * progress
                            newLeft = initial.left
                            newRight = initial.right
                            newTop = initial.top
                            newBottom = initial.top + curH
                        }
                        cropRectF.set(newLeft, newTop, newRight, newBottom)
                        cropRect?.set(newLeft.roundToInt(), newTop.roundToInt(), newRight.roundToInt(), newBottom.roundToInt())
                    }
                }
            HostLog.d("$TAG: hooked SpringAnimationRunner.onUpdate")
        }.onFailure {
            HostLog.w("$TAG: SpringAnimationRunner.onUpdate hook failed", it)
        }

        runCatching {
            val logicClass = loadClass("com.android.quickstep.SwipeUpAnimationLogic")
            methods(logicClass, "getWindowAnimationToHomeInternal")
                .first()
                .observe {
                    before { param ->
                        val rect = activeFreeformTargetRect ?: return@before
                        if (param.args.size > 1 && param.args[1] is RectF) {
                            param.args[1] = RectF(rect)
                        }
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
        if (abs(progress - lastObservedProgress) < 0.004f) return
        lastObservedProgress = progress

        val pullFraction = ((progress - PROGRESS_SHOW) / (PROGRESS_ENTER - PROGRESS_SHOW)).coerceIn(0f, 1f)
        if (progress >= PROGRESS_SHOW) {
            val prompt = showPrompt(handler) ?: return
            val parallaxX = computeParallaxX(prompt)
            val armed: Boolean
            if (progress >= PROGRESS_ENTER) {
                armed = true
                if (!thresholdArmed) {
                    thresholdArmed = true
                    if (!hintHapticFired) {
                        hintHapticFired = true
                        runCatching { prompt.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    }
                }
            } else if (progress < PROGRESS_EXIT) {
                thresholdArmed = false
                hintHapticFired = false
                armed = false
            } else {
                armed = thresholdArmed
            }
            prompt.updateState(parallaxX, pullFraction, armed)
        } else {
            thresholdArmed = false
            hintHapticFired = false
            if (progress < PROGRESS_SHOW - 0.15f && isPromptVisible) {
                removeHint(immediate = false)
            } else if (isPromptVisible) {
                promptLayer?.view?.let {
                    it.updateState(computeParallaxX(it), 0f, false)
                }
            }
        }
    }

    private fun computeParallaxX(prompt: SwipeFreeformPromptView): Float {
        val dp = prompt.resources.displayMetrics.density
        val screenW = prompt.resources.displayMetrics.widthPixels
        val now = SystemClock.uptimeMillis()
        return if (now - lastTouchTimeMs <= TOUCH_ANCHOR_MAX_AGE_MS && lastTouchRawX >= 0f) {
            ((lastTouchRawX - screenW / 2f) * 0.16f).coerceIn(-48f * dp, 48f * dp)
        } else 0f
    }

    private fun buildOverlayParams(type: Int, context: Context, statusBarH: Int): WindowManager.LayoutParams {
        val dp = context.resources.displayMetrics.density
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        return WindowManager.LayoutParams(
            (PROMPT_WIDTH_DP * dp).roundToInt(),
            (PROMPT_HEIGHT_DP * dp).roundToInt(),
            type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = statusBarH + (4f * dp).roundToInt()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            runCatching {
                val field = WindowManager.LayoutParams::class.java.getField("privateFlags")
                field.setInt(this, field.getInt(this) or PRIVATE_FLAG_TRUSTED_OVERLAY)
            }
            title = "MiniWindowSwipePrompt"
        }
    }

    /** Keep at most one prompt and no launcher activity after dismissal. */
    private fun attachPrompt(recents: View): Prompt? {
        val context = recents.context
        val bar = resolveSystemDimen(context, "status_bar_height", 32f)
        val view = SwipeFreeformPromptView(context).apply {
            alpha = 0f
            scaleX = 0.90f
            scaleY = 0.90f
        }
        val wm = context.getSystemService(WindowManager::class.java)
        if (wm != null) {
            for (type in intArrayOf(TYPE_NAVIGATION_BAR_PANEL, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)) {
                if (runCatching { wm.addView(view, buildOverlayParams(type, context, bar)) }.isSuccess) {
                    return Prompt(view) { wm.removeViewImmediate(view) }
                }
            }
        }
        val parent = recents.parent as? ViewGroup ?: return null
        val dp = context.resources.displayMetrics.density
        val width = (PROMPT_WIDTH_DP * dp).roundToInt()
        val height = (PROMPT_HEIGHT_DP * dp).roundToInt()
        val lp = if (parent is FrameLayout) {
            FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = bar + (4f * dp).roundToInt()
            }
        } else ViewGroup.LayoutParams(width, height)
        parent.addView(view, lp)
        view.elevation = 24f * dp
        view.bringToFront()
        return Prompt(view) { parent.removeView(view) }
    }

    private fun showPrompt(handler: Any): SwipeFreeformPromptView? {
        val layer = promptLayer ?: run {
            val recents = getRecentsViewCached(handler) as? View ?: return null
            runCatching { attachPrompt(recents) }.getOrNull()?.also { promptLayer = it } ?: return null
        }
        if (!isPromptVisible || isPromptFadingOut) {
            isPromptVisible = true
            isPromptFadingOut = false
            val view = layer.view
            view.animate().cancel()
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(110L)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        return layer.view
    }

    private fun abortSwipe() {
        cancelPostLiftCleanup()
        cancelPendingLaunch()
        hintDismissed = true
        thresholdArmed = false
        hintHapticFired = false
        activeHandlerRef = null
        swipes.cancel()?.let { id ->
            bridgeExecutor.execute { runCatching { ShellLink.connect()?.cancelSwipeWindow(id) } }
        }
        clearTargetRectSoon(immediate = true)
        removeHint(immediate = true)
    }

    private fun revealPreparedBeforeLeashTeardown() {
        val rect = activeFreeformTargetRect ?: return
        val taskId = activeSwipeTaskId
        if (activeSwipeRevealed || taskId <= 0) return
        activeSwipeRevealed = true
        val l = rect.left.roundToInt()
        val t = rect.top.roundToInt()
        val w = rect.width().roundToInt()
        val h = rect.height().roundToInt()
        runCatching {
            ShellLink.peek()?.revealSwipeWindow(taskId, l, t, w, h)
        }.onFailure {
            HostLog.w("$TAG: revealSwipeWindow failed", it)
        }
    }

    private fun onDrop(gesture: SwipeArbiter.Gesture, handler: Any, state: Any, home: Any, finished: Int?, animFinished: Int?) {
        val accepted = thresholdArmed || readProgress(handler) >= PROGRESS_ENTER
        thresholdArmed = false
        hintDismissed = true
        if (!accepted) {
            clearTargetRectSoon(immediate = true)
            removeHint(immediate = false)
            return
        }
        val recents = getRecentsViewCached(handler) as? View ?: return abortSwipe()
        val tile = XposedHelpers.callMethod(recents, "getRunningTaskView") ?: return abortSwipe()
        val task = readRecent(tile) ?: return abortSwipe()
        if (!swipes.prepare(gesture, task.id)) return
        val (x, y) = resolveDropAnchor(handler)
        val context = recents.context
        val dm = context.resources.displayMetrics
        val wide = gestureStartedInLandscape || touchDownLandscape || isRecentsOrientedLandscape(handler) ||
            isDisplay0Landscape(context) || isContextLandscape(context) || x > min(dm.widthPixels, dm.heightPixels)
        val target = Drop(task, x, y, wide)
        val rawRect = computeTargetFreeformRect(context, x, y, wide)
        val rectW = (rawRect.width().roundToInt() / 2) * 2
        val rectH = (rawRect.height().roundToInt() / 2) * 2
        val rectL = rawRect.left.roundToInt()
        val rectT = rawRect.top.roundToInt()
        val snappedRect = RectF(rectL.toFloat(), rectT.toFloat(), (rectL + rectW).toFloat(), (rectT + rectH).toFloat())
        val screenW = runCatching {
            context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds?.width()
        }.getOrNull()?.takeIf { it > 0 } ?: dm.widthPixels.coerceAtLeast(1)
        val finalScale = (rectW.toFloat() / screenW.toFloat()).coerceIn(0.25f, 1f)
        activeFreeformTargetRect = snappedRect
        activeFreeformEndRadiusPx = ((if (wide) 14f else 22f) * dm.density) / finalScale
        activeSwipeTaskId = task.id
        activeSwipeRevealed = false
        clearTargetRectSoon(immediate = false)
        dismissPromptOnHandoff()

        // Never race a delayed bridge lookup against a newer commit on another thread.
        if (task.id > 0) bridgeExecutor.execute {
            if (swipes.current(gesture)) runCatching {
                ShellLink.connect()?.prepareSwipeWindowBounds(
                    task.component, task.profile, task.id, rectL, rectT, rectW, rectH, wide
                )
            }
        }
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
                val endpoint = ShellLink.connect() ?: return@runCatching false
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

    private fun releasePrompt(layer: Prompt) {
        if (promptLayer !== layer) return
        promptLayer = null
        isPromptVisible = false
        isPromptFadingOut = false
        layer.view.animate().cancel()
        layer.view.cancelAnimations()
        runCatching(layer.remove).onFailure { HostLog.w("Prompt detach failed", it) }
    }

    private fun dismissPromptOnHandoff() = removeHint(immediate = false, shrink = true)

    private fun removeHint(immediate: Boolean, shrink: Boolean = false) {
        val layer = promptLayer ?: return
        if (immediate) return releasePrompt(layer)
        if (isPromptFadingOut) return
        isPromptFadingOut = true
        val anim = layer.view.animate()
        anim.cancel()
        if (shrink) anim.scaleX(0.84f).scaleY(0.84f)
        anim.alpha(0f).setDuration(95L).setInterpolator(DecelerateInterpolator())
            .withEndAction { if (isPromptFadingOut) releasePrompt(layer) }
            .start()
    }

    private fun clearTargetRectSoon(immediate: Boolean) {
        clearTargetRectRunnable?.let(mainHandler::removeCallbacks)
        clearTargetRectRunnable = null
        if (immediate) {
            activeFreeformTargetRect = null
            activeSwipeTaskId = -1
            activeSwipeRevealed = false
            return
        }
        clearTargetRectRunnable = Runnable {
            activeFreeformTargetRect = null
            activeSwipeTaskId = -1
            activeSwipeRevealed = false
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

    private fun computeTargetFreeformRect(
        context: Context,
        anchorX: Int,
        anchorY: Int,
        isLandscape: Boolean
    ): RectF {
        val dp = context.resources.displayMetrics.density
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = if (wm != null) {
            runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
        } else null
        val screenW = bounds?.width()?.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val screenH = bounds?.height()?.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels

        val ratio = if (isLandscape) LANDSCAPE_WIDTH_HEIGHT_RATIO else WIDTH_HEIGHT_RATIO
        val remoteW = if (isLandscape) cachedLandscapeTargetW else cachedPortraitTargetW

        val minW = max((160f * dp).roundToInt(), (screenW * 0.36f).roundToInt())
        val maxW = (screenW * 0.94f).roundToInt()
        val maxH = (screenH * 0.84f).roundToInt()

        var w = if (isLandscape && screenW < screenH) {
            (screenW * 0.90f).roundToInt()
        } else if (remoteW > 0) {
            remoteW
        } else {
            val pct = if (isLandscape) 0.648f else 0.75f
            (screenW * pct).roundToInt()
        }.coerceIn(minW, maxW)
        var h = (w / ratio).roundToInt()
        if (h > maxH) {
            h = maxH
            w = (h * ratio).roundToInt().coerceIn(minW, maxW)
        }

        val statusBarH = resolveSystemDimen(context, "status_bar_height", 32f)
        val navBarH = resolveSystemDimen(context, "navigation_bar_height", 24f)
        val sideSafe = 8f * dp
        val topSafe = statusBarH + 8f * dp
        val bottomSafe = screenH - navBarH - 8f * dp

        val rawAx = if (anchorX >= 0) anchorX else (screenW / 2f).roundToInt()
        val rawAy = if (anchorY >= 0) anchorY else (screenH * 0.46f).roundToInt()
        val ax: Int
        val ay: Int
        if (isLandscape && screenW < screenH && (rawAx > screenW || rawAy <= screenW)) {
            val srcW = max(screenW, screenH).coerceAtLeast(1)
            val srcH = min(screenW, screenH).coerceAtLeast(1)
            ax = (rawAx.toFloat() / srcW * screenW).roundToInt()
            ay = (rawAy.toFloat() / srcH * screenH).roundToInt()
        } else {
            ax = rawAx
            ay = rawAy
        }
        val left = (ax - w / 2f).coerceIn(sideSafe, (screenW - w - sideSafe).coerceAtLeast(sideSafe))
        val top = (ay - h / 2f).coerceIn(topSafe, (bottomSafe - h).coerceAtLeast(topSafe))
        return RectF(left, top, left + w, top + h)
    }

    private fun resolveSystemDimen(context: Context, name: String, fallbackDp: Float): Int {
        val id = context.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id)
        else (fallbackDp * context.resources.displayMetrics.density).roundToInt()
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

    /**
     * Compact non-touchable overlay drawing the domestic-ROM-style floating icon pod
     * in a small top-centered window (minimal overdraw, zero per-frame allocations).
     */
    private class SwipeFreeformPromptView(
        context: Context
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val overshoot = OvershootInterpolator(2.2f)
        private val decelerate = DecelerateInterpolator()

        private val podSize = 52f * density
        private val podHalf = podSize / 2f
        private val podCorner = podHalf

        private val podPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6181B22.toInt()
            style = Paint.Style.FILL
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3AFFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 1.0f * density
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x003D8BFF
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * density
        }
        private val phonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }
        private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x24FFFFFF
            style = Paint.Style.FILL
        }
        private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF2FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.7f * density
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF2FFFFFF.toInt()
            style = Paint.Style.FILL
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE0181B22.toInt()
            style = Paint.Style.FILL
        }
        private val badgeAccentDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3D8BFF.toInt()
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
            textAlign = Paint.Align.CENTER
            color = 0xB8FFFFFF.toInt()
        }

        // Origin-centered reusable geometry (GPU-native drawRoundRect/drawArc, zero allocations per frame)
        private val ringHalf = podHalf + 2.6f * density
        private val ringRectLocal = RectF(-ringHalf, -ringHalf, ringHalf, ringHalf)
        private val iconRectLocal = RectF()
        private val badgeRect = RectF()

        private var parallaxX = 0f
        private var pullFraction = 0f
        private var isArmed = false
        private var podScale = 1f
        private var pulseProgress = 0f
        private var pulseAnimator: ValueAnimator? = null
        private var bounceAnimator: ValueAnimator? = null

        private val labelPull = "继续上滑"
        private val labelArmed = "松手小窗"
        private val labelPullWidth = textPaint.measureText(labelPull)
        private val labelArmedWidth = textPaint.measureText(labelArmed)
        private val textBaselineOffset = -(textPaint.fontMetrics.ascent + textPaint.fontMetrics.descent) / 2f

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        private fun currentPodCx(): Float = width / 2f + parallaxX
        private fun currentPodCy(): Float = 38f * density + 10f * density * pullFraction

        fun updateState(offsetX: Float, fraction: Float, armed: Boolean) {
            val clamped = fraction.coerceIn(0f, 1f)
            val armedChanged = armed != isArmed
            if (!armedChanged && abs(offsetX - parallaxX) < 0.25f && abs(clamped - pullFraction) < 0.005f) {
                return
            }
            parallaxX = offsetX
            pullFraction = clamped
            if (armedChanged) {
                isArmed = armed
                if (armed) {
                    startArmPulse()
                } else {
                    bounceAnimator?.cancel()
                    podScale = 1f
                    pulseProgress = 0f
                }
            }
            invalidate()
        }

        fun cancelAnimations() {
            pulseAnimator?.cancel()
            pulseAnimator = null
            bounceAnimator?.cancel()
            bounceAnimator = null
        }

        private fun startArmPulse() {
            pulseAnimator?.cancel()
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 280L
                interpolator = decelerate
                addUpdateListener {
                    pulseProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            bounceAnimator?.cancel()
            bounceAnimator = ValueAnimator.ofFloat(1.0f, 1.14f, 1.03f).apply {
                duration = 240L
                interpolator = overshoot
                addUpdateListener {
                    podScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            cancelAnimations()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = currentPodCx()
            val cy = currentPodCy()

            // Expanding glow pulse ring when armed
            if (pulseProgress > 0f && pulseProgress < 1f) {
                val glowRadius = podHalf + 9f * density * pulseProgress
                val alpha = ((1f - pulseProgress) * 0x70).toInt().coerceIn(0, 255)
                glowPaint.color = (alpha shl 24) or 0x003D8BFF
                canvas.drawCircle(cx, cy, glowRadius, glowPaint)
            }

            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(podScale, podScale)

            // Frosted circular pod + rim
            canvas.drawCircle(0f, 0f, podHalf, podPaint)
            rimPaint.color = if (isArmed) 0xFF3D8BFF.toInt() else 0x3AFFFFFF
            canvas.drawCircle(0f, 0f, podHalf, rimPaint)

            // GPU-native concentric progress arc (zero CPU path tessellation)
            if (pullFraction > 0.01f) {
                ringPaint.color = lerpArgb(
                    0x99FFFFFF.toInt(),
                    0xFF3D8BFF.toInt(),
                    if (isArmed) 1f else pullFraction
                )
                canvas.drawArc(ringRectLocal, -90f, 360f * pullFraction, false, ringPaint)
            }

            drawPodGlyph(canvas)
            canvas.restore()

            // Compact badge cleanly below the pod
            if (isArmed || pullFraction > 0.25f) {
                drawStatusBadge(canvas, cx, cy + 43f * density)
            }
        }

        private fun drawPodGlyph(canvas: Canvas) {
            phonePaint.color = 0x66FFFFFF
            val phoneHalfW = 9.5f * density
            val phoneHalfH = 12f * density
            iconRectLocal.set(-phoneHalfW, -phoneHalfH, phoneHalfW, phoneHalfH)
            canvas.drawRoundRect(iconRectLocal, 4f * density, 4f * density, phonePaint)

            val shift = (1f - pullFraction) * 3.5f * density
            val cardScale = 0.84f + 0.21f * pullFraction
            val cardHalfW = 6f * density
            val cardHalfH = 7.5f * density

            canvas.save()
            canvas.translate(shift, shift)
            canvas.scale(cardScale, cardScale)
            iconRectLocal.set(-cardHalfW, -cardHalfH, cardHalfW, cardHalfH)
            cardFillPaint.color = lerpArgb(0x24FFFFFF, 0x403D8BFF, if (isArmed) 1f else pullFraction * 0.5f)
            cardStrokePaint.color = lerpArgb(0xF2FFFFFF.toInt(), 0xFF6EA8FF.toInt(), if (isArmed) 1f else pullFraction * 0.4f)
            canvas.drawRoundRect(iconRectLocal, 3.2f * density, 3.2f * density, cardFillPaint)
            canvas.drawRoundRect(iconRectLocal, 3.2f * density, 3.2f * density, cardStrokePaint)

            dotPaint.color = cardStrokePaint.color
            val dotY = -cardHalfH + 3.0f * density
            val dotR = 0.85f * density
            canvas.drawCircle(-2.3f * density, dotY, dotR, dotPaint)
            canvas.drawCircle(0f, dotY, dotR, dotPaint)
            canvas.drawCircle(2.3f * density, dotY, dotR, dotPaint)
            canvas.restore()
        }

        private fun drawStatusBadge(canvas: Canvas, cx: Float, badgeCy: Float) {
            val label = if (isArmed) labelArmed else labelPull
            val textW = if (isArmed) labelArmedWidth else labelPullWidth
            val dotExtra = if (isArmed) 8.5f * density else 0f
            val badgeW = textW + dotExtra + 14f * density
            val badgeH = 18f * density
            badgeRect.set(cx - badgeW / 2f, badgeCy - badgeH / 2f, cx + badgeW / 2f, badgeCy + badgeH / 2f)
            badgeBgPaint.color = if (isArmed) 0xE8181B22.toInt() else 0xB8181B22.toInt()
            canvas.drawRoundRect(badgeRect, badgeH / 2f, badgeH / 2f, badgeBgPaint)

            val baseline = badgeCy + textBaselineOffset
            if (isArmed) {
                val dotCx = cx - (textW + dotExtra) / 2f + 2.5f * density
                badgeAccentDotPaint.color = 0xFF3D8BFF.toInt()
                canvas.drawCircle(dotCx, badgeCy, 2.2f * density, badgeAccentDotPaint)
                textPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawText(label, cx + dotExtra / 2f, baseline, textPaint)
            } else {
                textPaint.color = 0xB8FFFFFF.toInt()
                canvas.drawText(label, cx, baseline, textPaint)
            }
        }

        private fun lerpArgb(start: Int, end: Int, t: Float): Int {
            val f = t.coerceIn(0f, 1f)
            val sa = (start ushr 24) and 0xFF
            val sr = (start ushr 16) and 0xFF
            val sg = (start ushr 8) and 0xFF
            val sb = start and 0xFF
            val ea = (end ushr 24) and 0xFF
            val er = (end ushr 16) and 0xFF
            val eg = (end ushr 8) and 0xFF
            val eb = end and 0xFF
            val a = (sa + ((ea - sa) * f).toInt()).coerceIn(0, 255)
            val r = (sr + ((er - sr) * f).toInt()).coerceIn(0, 255)
            val g = (sg + ((eg - sg) * f).toInt()).coerceIn(0, 255)
            val b = (sb + ((eb - sb) * f).toInt()).coerceIn(0, 255)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
