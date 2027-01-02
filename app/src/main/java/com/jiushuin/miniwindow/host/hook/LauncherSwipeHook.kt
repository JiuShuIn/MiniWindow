package com.jiushuin.miniwindow.host.hook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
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
import com.jiushuin.miniwindow.core.SwipePrewarm
import com.jiushuin.miniwindow.core.SwipeProgress
import com.jiushuin.miniwindow.core.WindowGeometry
import kotlin.math.min
import kotlin.math.roundToInt

object LauncherSwipeHook {

    private const val TAG = "LauncherSwipeHook"
    private const val RECENTS_FINISH_FALLBACK_MS = 1400L
    private const val TOUCH_ANCHOR_MAX_AGE_MS = 1500L
    private const val TARGET_CACHE_TTL_MS = 5000L
    private const val CONFIGURATION_KERNEL = 90
    private const val TARGET_PACKAGE = BuildConfig.APPLICATION_ID

    private val swipePrompt = LauncherSwipePrompt { getRecentsViewCached(it) as? View }
    private val bridgeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MiniWindow-Launcher").apply { isDaemon = true }
    }
    @Volatile
    private var cachedWidths: IntArray? = null
    private var dropMetrics: DropMetrics? = null
    @Volatile
    private var lastTargetCacheMs = 0L
    private var hintDismissed = false
    private var hintHapticFired = false
    private var lastObservedProgress = -1f
    @Volatile
    private var thresholdArmed = false
    @Volatile
    private var cachedHomeTarget: Any? = null
    private var gestureInProgress: SwipeArbiter.Gesture? = null
    @Volatile private var preview: Preview? = null
    private val swipes = SwipeArbiter()
    @Volatile
    private var gestureStartedInLandscape = false
    @Volatile
    private var touchDownLandscape = false
    private var touchShortSide = Int.MAX_VALUE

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
    private var activeHandlerRef: WeakReference<Any>? = null
    private val animation = LauncherSwipeAnimation(mainHandler, bridgeExecutor, swipes) { activeHandlerRef?.get() }
    private var pendingFreeformLaunch: Runnable? = null
    private var postLiftPromptCleanup: Runnable? = null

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
            if (!isFingerDown) {
                cancelPrewarm()
                if (!swipePrompt.visible) return@Runnable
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
            animation.install()
        }.onFailure {
            HostLog.w("$TAG: hookQuickstepHandoffAnimations failed", it)
        }
    }

    private fun refreshBridgeCacheAsync() {
        val now = SystemClock.uptimeMillis()
        val hasCache = cachedWidths?.let { it[2] == 0 || it[2] == touchShortSide } == true
        if (now - lastTargetCacheMs < (if (hasCache) TARGET_CACHE_TTL_MS else 500L)) return
        lastTargetCacheMs = now
        bridgeExecutor.execute {
            runCatching {
                val mgr = ShellWindowConnection.connect() ?: return@execute
                // Resolve capabilities on the bridge worker before the release animation.
                val version = runCatching { animation.hostVersion(mgr) }.getOrDefault(0)
                val widths = IntArray(3)
                val language = if (version >= CONFIGURATION_KERNEL) {
                    mgr.getSwipeConfiguration(widths)
                } else {
                    widths[0] = mgr.getSwipeTargetWidthPx(false)
                    widths[1] = mgr.getSwipeTargetWidthPx(true)
                    runCatching { mgr.appLanguage }.getOrNull()
                }
                if (widths[0] > 0 && widths[1] > 0) cachedWidths = widths
                language?.let(HostStrings::setLanguageTag)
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

    private fun gestureWide(handler: Any, gesture: SwipeArbiter.Gesture, startedWide: Boolean): Boolean {
        val orientedState = runCatching {
            val f = findFieldCached(handler, "mRecentsOrientedState", mRecentsOrientedStateField)?.also {
                mRecentsOrientedStateField = it
            }
            f?.get(handler)
        }.getOrNull() ?: runCatching {
            val rv = getRecentsViewCached(handler) ?: return@runCatching null
            XposedHelpers.callMethod(rv, "getPagedViewOrientedState")
        }.getOrNull() ?: return gesture.sourceWide(null, startedWide)
        val displayRot = runCatching { XposedHelpers.callMethod(orientedState, "getDisplayRotation") as Int }.getOrDefault(0)
        val touchWide = when (runCatching { XposedHelpers.callMethod(orientedState, "getTouchRotation") }.getOrNull()) {
            Surface.ROTATION_90, Surface.ROTATION_270 -> true
            Surface.ROTATION_0, Surface.ROTATION_180 -> false
            else -> null
        }
        return gesture.sourceWide(touchWide, startedWide) ||
            displayRot == Surface.ROTATION_90 || displayRot == Surface.ROTATION_270
    }

    private fun hookSwipeTouchAnchor() {
        val consumerClass = loadClass("com.android.quickstep.inputconsumers.OtherActivityInputConsumer")
        methods(consumerClass, "onMotionEvent", 1)
            .first()
            .observe {
                before {
                    val ev = it.args.getOrNull(0) as? MotionEvent ?: return@before
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            val sysDm = Resources.getSystem().displayMetrics
                            isFingerDown = true
                            cancelPostLiftCleanup()
                            lastTouchRawX = ev.rawX
                            lastTouchRawY = ev.rawY
                            lastTouchTimeMs = SystemClock.uptimeMillis()
                            touchShortSide = min(sysDm.widthPixels, sysDm.heightPixels)
                            touchDownLandscape = sysDm.widthPixels > sysDm.heightPixels || ev.rawX > touchShortSide
                        }
                        MotionEvent.ACTION_MOVE -> {
                            isFingerDown = true
                            cancelPostLiftCleanup()
                            lastTouchRawX = ev.rawX
                            lastTouchRawY = ev.rawY
                            lastTouchTimeMs = SystemClock.uptimeMillis()
                            if (!touchDownLandscape && ev.rawX > touchShortSide) {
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
        val id = (field(task, "taskId") as? Int)?.takeIf { it > 0 }
            ?: (field(key, "id") as? Int)?.takeIf { it > 0 }
            ?: (field(key, "taskId") as? Int)?.takeIf { it > 0 } ?: -1
        val app = invoke(task, "getTopComponent") as? ComponentName
            ?: field(task, "topActivity") as? ComponentName ?: return null
        return RecentTask(app, profile, id)
    }

    private class DropMetrics(
        val screen: Rect, val displayRotation: Int?, val density: Float,
        val reportedW: Int, val reportedH: Int, val statusBar: Int, val navigationBar: Int,
    )

    private data class Drop(
        val source: RecentTask,
        val x: Int,
        val y: Int,
        val wide: Boolean,
        val metrics: DropMetrics,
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
                gestureStartedInLandscape = gestureWide(handler, gesture, touchDownLandscape) ||
                    isDisplay0Landscape(context) || context?.resources?.displayMetrics?.run { widthPixels > heightPixels } == true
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
                            cancelPrewarm()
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

    private fun onSwipeProgressUpdated(handler: Any) {
        if (activeHandlerRef?.get() !== handler) return
        if (hintDismissed) return
        val progress = readProgress(handler)
        if (!SwipeProgress.shouldUpdate(lastObservedProgress, progress)) return
        lastObservedProgress = progress

        val pullFraction = ((progress - SwipeProgress.SHOW) / (SwipeProgress.ENTER - SwipeProgress.SHOW)).coerceIn(0f, 1f)
        if (progress >= SwipeProgress.SHOW) {
            var haptic = false
            if (progress >= SwipeProgress.ENTER) {
                if (!thresholdArmed) {
                    thresholdArmed = true
                    // A fast fling can cross SHOW and ENTER in the same update.
                    // Enqueue the host request before the synchronous prompt attachment.
                    runCatching { prewarm(handler) }.onFailure { HostLog.d("Skipping early swipe preparation", it) }
                    if (!hintHapticFired) {
                        hintHapticFired = true
                        haptic = true
                    }
                }
            } else if (progress < SwipeProgress.EXIT) {
                if (thresholdArmed) preview?.retreat()
                thresholdArmed = false
                hintHapticFired = false
            }
            // If the first update already armed the gesture, send its preparation
            // ahead of any synchronous configuration query on the bridge executor.
            if (!swipePrompt.visible) refreshBridgeCacheAsync()
            val prompt = swipePrompt.show(handler) ?: return
            if (haptic) runCatching { prompt.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            prompt.updateState(computeParallaxX(prompt), pullFraction, thresholdArmed)
        } else {
            if (thresholdArmed) preview?.retreat()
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

    private fun resolveDrop(gesture: SwipeArbiter.Gesture, handler: Any, recents: View): Drop? {
        val tile = XposedHelpers.callMethod(recents, "getRunningTaskView") ?: return null
        val task = readRecent(tile) ?: return null
        val (x, y) = resolveDropAnchor(handler)
        // Snapshot once per gesture. Recheck the axes on release because home
        // and the running task can rotate independently during a swipe.
        val context = recents.context
        val dm = context.resources.displayMetrics
        val rotation = recents.display?.rotation
        val metrics = dropMetrics?.takeIf {
            it.displayRotation == rotation && it.reportedW == dm.widthPixels &&
                it.reportedH == dm.heightPixels && it.density == dm.density
        } ?: DropMetrics(
            screenBounds(context), rotation, dm.density, dm.widthPixels, dm.heightPixels,
            context.systemDimenPx("status_bar_height", 32f), context.systemDimenPx("navigation_bar_height", 24f),
        ).also { dropMetrics = it }
        val screen = metrics.screen
        val wide = gestureWide(handler, gesture, gestureStartedInLandscape || touchDownLandscape) ||
            screen.width() > screen.height() || x > min(screen.width(), screen.height()) ||
            rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270 ||
            (rotation == null && isDisplay0Landscape(context))
        return Drop(task, x, y, wide, metrics)
    }

    private fun sendPreparation(gesture: SwipeArbiter.Gesture, target: Drop, rect: RectF, owner: Preview? = null) {
        val task = target.source
        if (task.id <= 0) return
        val left = rect.left.roundToInt()
        val top = rect.top.roundToInt()
        val width = rect.width().roundToInt() and -2
        val height = rect.height().roundToInt() and -2
        bridgeExecutor.execute {
            if (!swipes.current(gesture) || (owner != null && preview !== owner)) return@execute
            runCatching {
                val host = ShellWindowConnection.connect() ?: return@execute
                // Connection setup can outlast a fling. The final drop sends the
                // latest bounds, so a queued prewarm must not allocate an older scene.
                if (!swipes.current(gesture) || (owner != null && preview !== owner)) return@execute
                host.prepareSwipeWindowBounds(
                    task.component, task.profile, task.id, left, top, width, height, target.wide
                )
            }
        }
    }

    // A single callback per gesture handles both long holds and a brief reversal at
    // the threshold. Never renew from motion events or retain a launcher View here.
    private class Preview(
        val gesture: SwipeArbiter.Gesture,
        val target: Drop,
        private val bounds: RectF,
    ) : Runnable {
        private val lease = SwipePrewarm(SystemClock.uptimeMillis())

        fun start() {
            sendPreparation(gesture, target, bounds, this)
            schedule()
        }

        fun retreat() {
            if (!isFingerDown) return cancelPrewarm()
            lease.retreat(SystemClock.uptimeMillis())
            schedule()
        }

        fun rearm(): Boolean {
            if (!lease.rearm(SystemClock.uptimeMillis())) return false
            schedule()
            return true
        }

        private fun schedule() {
            mainHandler.removeCallbacks(this)
            mainHandler.postAtTime(this, lease.nextCheckMs)
        }

        override fun run() {
            if (preview !== this || !swipes.current(gesture)) return
            val now = SystemClock.uptimeMillis()
            if (lease.expired(now)) return cancelPrewarm()
            // A valid drop can arrive just after ACTION_UP. Leave the existing
            // preview in place until onDrop or post-lift cleanup consumes it.
            if (!isFingerDown || activeHandlerRef?.get() == null || hintDismissed) return
            if (lease.renew(now)) sendPreparation(gesture, target, bounds, this)
            schedule()
        }
    }

    private fun prewarm(handler: Any) {
        val gesture = gestureInProgress ?: return
        val recents = getRecentsViewCached(handler) as? View ?: return
        val target = resolveDrop(gesture, handler, recents) ?: return
        preview?.let {
            if (it.gesture === gesture && it.target.source == target.source &&
                it.target.wide == target.wide && it.rearm()) return
            cancelPrewarm()
        }
        if (target.source.id <= 0) return
        val rect = dropGeometry(recents.context, target).bounds
        val next = Preview(gesture, target, rect)
        preview = next
        next.start()
    }

    private fun cancelPrewarm(keep: Drop? = null) {
        val old = preview ?: return
        preview = null
        mainHandler.removeCallbacks(old)
        val task = old.target.source
        if (keep?.source == task && keep.wide == old.target.wide) return
        bridgeExecutor.execute { runCatching { ShellWindowConnection.peek()?.cancelSwipeWindow(task.id) } }
    }

    private fun abortSwipe() {
        cancelPostLiftCleanup()
        cancelPendingLaunch()
        hintDismissed = true
        thresholdArmed = false
        hintHapticFired = false
        activeHandlerRef = null
        gestureInProgress = null
        dropMetrics = null
        cancelPrewarm()
        swipes.cancel()?.let { id ->
            bridgeExecutor.execute { runCatching { ShellWindowConnection.connect()?.cancelSwipeWindow(id) } }
        }
        animation.clear()
        swipePrompt.hide(immediate = true)
    }

    private fun onDrop(gesture: SwipeArbiter.Gesture, handler: Any, state: Any, home: Any, finished: Int?, animFinished: Int?) {
        val accepted = thresholdArmed || readProgress(handler) >= SwipeProgress.ENTER
        thresholdArmed = false
        hintDismissed = true
        if (!accepted) {
            cancelPrewarm()
            animation.clear()
            swipePrompt.hide(immediate = false)
            return
        }
        val recents = getRecentsViewCached(handler) as? View ?: return abortSwipe()
        val target = resolveDrop(gesture, handler, recents) ?: return abortSwipe()
        val task = target.source
        if (!swipes.prepare(gesture, task.id)) return
        cancelPrewarm(keep = target)
        val context = recents.context
        val geometry = dropGeometry(context, target)
        animation.begin(gesture, task.id, geometry)
        swipePrompt.hide(immediate = false, shrink = true)

        // The same serial executor sends final bounds, reveal and commit in order.
        sendPreparation(gesture, target, geometry.bounds)
        if (runCatching { XposedHelpers.callMethod(state, "getEndTarget") }.getOrNull() != home) {
            XposedHelpers.callMethod(state, "setEndTarget", home)
        }
        if (animFinished != null) {
            runCatching {
                XposedHelpers.callMethod(state, "runOnceAtState", animFinished, Runnable {
                    if (swipes.current(gesture)) animation.reveal()
                })
            }
        }
        val complete = Runnable {
            if (!swipes.commit(gesture)) return@Runnable
            cancelPendingLaunch()
            animation.reveal()
            animation.clear()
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

    private fun cancelPendingLaunch() {
        pendingFreeformLaunch?.let(mainHandler::removeCallbacks)
        pendingFreeformLaunch = null
    }

    private fun screenBounds(context: Context?): Rect {
        val wm = context?.getSystemService(WindowManager::class.java)
        val bounds = runCatching { wm?.maximumWindowMetrics?.bounds }.getOrNull()
        if (bounds != null && !bounds.isEmpty) return bounds
        val dm = context?.resources?.displayMetrics?.takeIf { it.widthPixels > 0 && it.heightPixels > 0 }
            ?: Resources.getSystem().displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private fun dropGeometry(context: Context, target: Drop): LauncherSwipeAnimation.Geometry {
        val (_, anchorX, anchorY, isLandscape, metrics) = target
        val dp = metrics.density
        val bounds = metrics.screen
        val screenW = bounds.width()
        val screenH = bounds.height()

        val cached = cachedWidths?.takeIf { it[2] == 0 || it[2] == min(screenW, screenH) }
            ?.get(if (isLandscape) 1 else 0) ?: 0
        val size = WindowGeometry.swipeSize(screenW, screenH, dp, isLandscape, cached)
        val w = size.width and -2
        val h = size.height and -2

        val statusBarH = metrics.statusBar
        val navBarH = metrics.navigationBar
        val sideSafe = 8f * dp
        val topSafe = statusBarH + 8f * dp
        val bottomSafe = screenH - navBarH - 8f * dp

        val rawAx = if (anchorX >= 0) anchorX else (screenW / 2f).roundToInt()
        val rawAy = if (anchorY >= 0) anchorY else (screenH * 0.46f).roundToInt()
        val turns = isLandscape && screenW < screenH
        var ay = rawAy
        if (turns && anchorX >= 0 && anchorY >= 0 && rawAy <= screenW) {
            val rotation = metrics.displayRotation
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
        return LauncherSwipeAnimation.Geometry(rect, WindowGeometry.radius(rect.width(), rect.height(), fraction) / scale,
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
