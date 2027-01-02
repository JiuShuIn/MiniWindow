package com.jiushuin.miniwindow.host.hook

import android.animation.ValueAnimator
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.SystemClock
import android.view.Choreographer
import com.jiushuin.miniwindow.core.SwipeArbiter
import com.jiushuin.miniwindow.core.WindowGeometry
import com.jiushuin.miniwindow.ipc.IWindowHost
import com.jiushuin.miniwindow.ipc.ISwipePreviewCallback
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Owns Quickstep's animation hooks only while a released gesture is handing off its task. */
internal class LauncherSwipeAnimation(
    private val mainHandler: Handler,
    private val bridgeExecutor: Executor,
    private val swipes: SwipeArbiter,
    private val activeHandler: () -> Any?,
) {
    private companion object {
        const val TAG = "LauncherSwipeAnimation"
        const val TARGET_TIMEOUT_MS = 1200L
        const val MAX_RETRIES = 3
        const val CALLBACK_KERNEL = 89
    }

    class Geometry(
        val bounds: RectF, val sourceRadius: Float, val cropAnchor: Float, val cropStart: Float,
    )

    private class Target(val gesture: SwipeArbiter.Gesture, val task: Int, val geometry: Geometry)

    @Volatile private var handoff: Target? = null
    private val targetBounds get() = handoff?.geometry?.bounds
    private var revealRequested = false
    private var finishSpring: (() -> Unit)? = null
    private val expire = Runnable { clear() }

    fun begin(gesture: SwipeArbiter.Gesture, task: Int, geometry: Geometry) {
        clear()
        handoff = Target(gesture, task, geometry)
        mainHandler.postDelayed(expire, TARGET_TIMEOUT_MS)
    }

    fun clear() {
        if (handoff == null) return
        handoff = null
        mainHandler.removeCallbacks(expire)
        finishSpring = null
        revealRequested = false
    }

    // Accessed only on the serial bridge executor. A reconnect must check the new endpoint.
    private var checkedHost: WeakReference<IWindowHost>? = null
    private var checkedVersion = 0
    fun hostVersion(host: IWindowHost): Int {
        if (checkedHost?.get() !== host) {
            checkedVersion = host.versionCode
            checkedHost = WeakReference(host)
        }
        return checkedVersion
    }

    private fun finishSubmitted(target: Target, finish: () -> Unit) {
        if (handoff !== target || finishSpring !== finish || !swipes.current(target.gesture)) return
        finishSpring = null
        runCatching(finish).onFailure { HostLog.d("Quickstep spring already finished", it) }
    }

    fun reveal(shortenTail: Boolean = false) {
        val target = handoff ?: return
        if (revealRequested || target.task <= 0) return
        revealRequested = true
        val rect = target.geometry.bounds
        val finish = finishSpring.takeIf { shortenTail }
        val left = rect.left.roundToInt()
        val top = rect.top.roundToInt()
        val width = rect.width().roundToInt()
        val height = rect.height().roundToInt()
        fun request(attempt: Int) {
            bridgeExecutor.execute {
                // Recents can clear the target immediately after queuing the initial reveal.
                if (!swipes.current(target.gesture) || (attempt > 0 && handoff !== target)) return@execute
                val host = ShellWindowConnection.peek() ?: return@execute
                val version = runCatching { hostVersion(host) }.getOrDefault(0)
                if (version >= CALLBACK_KERNEL) {
                    val callback = if (finish == null) null else object : ISwipePreviewCallback.Stub() {
                        override fun onPreviewSubmitted() {
                            mainHandler.post { finishSubmitted(target, finish) }
                        }
                    }
                    // No polling. If the host disappears, Quickstep's spring ends naturally.
                    runCatching { host.revealSwipePreview(target.task, left, top, width, height, callback) }
                        .onFailure { HostLog.d("Swipe preview endpoint unavailable", it) }
                    return@execute
                }
                // Legacy hosts before 41 acknowledge receipt, never frame submission.
                val submitted = runCatching {
                    host.revealSwipeWindow(target.task, left, top, width, height)
                }.getOrDefault(false)
                if (finish == null || version < 41) return@execute
                mainHandler.post {
                    if (handoff !== target || finishSpring !== finish) return@post
                    if (submitted) {
                        finishSubmitted(target, finish)
                    } else if (attempt < MAX_RETRIES) {
                        // Let the launcher and host draw once before asking again. A missing
                        // acknowledgment leaves the original spring to finish naturally.
                        Choreographer.getInstance().postFrameCallback {
                            if (handoff === target && finishSpring === finish) request(attempt + 1)
                        }
                    }
                }
            }
        }
        request(0)
    }

    // Each Quickstep runner owns its crop and start bounds. Never mutate the spring's own rectangle.
    private class SpringFrame(val owner: Target, val crop: RectF, start: RectF?, homeToWindow: Matrix?) {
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

    fun install() {
        runCatching {
            val lshClass = loadClass("com.android.quickstep.LauncherSwipeHandlerV2")
            runCatching {
                methods(lshClass, "findWorkspaceView")
                    .takeIf { it.isNotEmpty() }
                    ?.observeAll {
                        before { param ->
                            if (targetBounds != null && param.thisObject === activeHandler()) {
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
                        if (targetBounds == null || param.thisObject !== activeHandler()) return@before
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
                        before { param ->
                            if (param.thisObject === activeHandler()) reveal()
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
                        val owner = handoff ?: return@before
                        val runner = param.thisObject
                        val frame = synchronized(springFrames) { springFrames[runner] } ?: return@before
                        if (frame.owner === owner && frame.swapped) {
                            frame.turnTask(matrix.get(runner) as Matrix, bounds.get(runner) as RectF, owner.geometry.bounds)
                        }
                    }
                }
                map
            }.getOrNull()
            methods(runnerClass, "onUpdate", 2)
                .first()
                .observe {
                    before { param ->
                        val owner = handoff ?: return@before
                        val geometry = owner.geometry
                        val targetRect = geometry.bounds
                        val progress = (param.args.getOrNull(1) as? Float)?.coerceIn(0f, 1f) ?: return@before
                        val runner = param.thisObject ?: return@before
                        val cropRectF = floatCrop.get(runner) as? RectF ?: return@before
                        val cropRect = pixelCrop?.get(runner) as? Rect
                        val current = (param.args.firstOrNull() as? RectF)?.takeUnless { it.isEmpty }
                        val frame = synchronized(springFrames) {
                            springFrames.getOrPut(runner) {
                                SpringFrame(owner, RectF(cropRectF), current, homeMap?.get(runner) as? Matrix)
                            }
                        }
                        // A previous runner can still deliver its last frame after a new swipe.
                        if (frame.owner !== owner) return@before
                        val initial = frame.crop
                        if (initial.isEmpty || targetRect.isEmpty) return@before
                        // The release fling is tuned for a shrinking app icon. Reduce its
                        // initial displacement while keeping the launcher's timing and endpoint.
                        val rect = current?.let { frame.bounds(it, progress, targetRect) }
                        if (rect != null) param.args[0] = rect
                        if (!revealRequested && rect != null && frame.aligned(targetRect, progress)) {
                            reveal(shortenTail = true)
                        }
                        val width = rect?.width() ?: (initial.width() + (targetRect.width() - initial.width()) * progress)
                        val height = rect?.height() ?: (initial.height() + (targetRect.height() - initial.height()) * progress)
                        // Quickstep maps the home rectangle back to the app display
                        // after this callback. The crop is already in task axes.
                        WindowGeometry.frameCrop(initial.width(), initial.height(),
                            if (frame.swapped) height else width, if (frame.swapped) width else height,
                            geometry.cropAnchor, geometry.cropStart) { l, t, r, b ->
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
                    val rect = targetBounds ?: return@before
                    if (param.thisObject !== activeHandler()) return@before
                    if (param.args.getOrNull(1) is RectF) param.args[1] = RectF(rect)
                }
                after { param ->
                    val target = targetBounds ?: return@after
                    val animation = param.result ?: return@after
                    if (end == null || param.thisObject !== activeHandler() || param.args.getOrNull(1) != target) return@after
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
                        if (targetBounds != null) {
                            param.result = 1.0f
                        }
                    }
                }
            methods(factoryClass, "getEndRadius")
                .first()
                .observe {
                    before { param ->
                        handoff?.geometry?.let { param.result = it.sourceRadius }
                    }
                }
            runCatching {
                methods(factoryClass, "getWindowTargetRect")
                    .takeIf { it.isNotEmpty() }
                    ?.observeAll {
                        before { param ->
                            val rect = targetBounds ?: return@before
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
}
