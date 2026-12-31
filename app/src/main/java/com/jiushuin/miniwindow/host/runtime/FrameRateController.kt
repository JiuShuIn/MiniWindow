package com.jiushuin.miniwindow.host.runtime

import android.os.Process
import android.view.Display
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.core.FrameRateAggregator
import com.jiushuin.miniwindow.core.FrameRateOverrides
import com.jiushuin.miniwindow.core.targetFps
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.hook.SystemServerHook
import com.jiushuin.miniwindow.host.hook.supportedLaunchers
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Optional producer limit for apps exclusively running in rate-limited windows. */
internal object FrameRateController {
    private const val TAG = "FrameRateController"
    private val protectedPackages = supportedLaunchers + setOf("com.android.systemui", BuildConfig.APPLICATION_ID)
    private val overrides = FrameRateOverrides(::applySingle)
    private val returningTasks = mutableSetOf<Int>()
    private val recheckPrimary = Runnable {
        if (primaryBypass && returningTasks.isEmpty()) reconcile()
    }
    private val clearReturningTasks = Runnable {
        returningTasks.clear()
        // Consecutive foreground events can briefly exempt a task that is no longer visible.
        // Check actual visibility once after the transition, without polling the foreground.
        if (primaryBypass) {
            mainHandler.removeCallbacks(recheckPrimary)
            mainHandler.postDelayed(recheckPrimary, 350L)
        }
    }
    @Volatile private var queued = false
    @Volatile private var primaryBypass = false
    @Volatile private var refreshing = false
    private val refresh = Runnable {
        refreshing = true
        queued = false
        try {
            reconcileNow()
        } finally {
            refreshing = false
        }
    }
    private val retryClears = Runnable {
        overrides.retryClears()
        scheduleRetry()
    }
    private var backendResolved = false
    private var backend: OverrideBackend? = null
    private var invokeFailed = false

    val hasActiveOverrides: Boolean
        get() = overrides.active
    // Keep listening if the last limit was lifted solely for a foreground application.
    // Task stack callbacks can also arrive while a new UID snapshot is being collected.
    val needsPrimaryCheck: Boolean
        get() = overrides.active || queued || primaryBypass || refreshing

    private class OverrideBackend(val label: String, val method: Method) {
        fun apply(uid: Int, fps: Float) {
            // Some builds return an explicit success flag. Others return void.
            check(method.invoke(null, uid, fps) != false)
        }
    }

    private fun resolveBackend(): OverrideBackend? {
        if (backendResolved) return backend
        backendResolved = true
        val loader = if (AndroidHostServices.initialized) {
            AndroidHostServices.ams.javaClass.classLoader ?: ClassLoader.getSystemClassLoader()
        } else {
            ClassLoader.getSystemClassLoader()
        }
        val candidates = listOf(
            "com.android.server.app.GameManagerService" to listOf(
                "nativeSetOverrideFrameRate",
                "nativeSetGameModeFrameRateOverride",
                "setOverrideFrameRate",
            ),
            "android.view.SurfaceControl" to listOf(
                "setGameModeFrameRateOverride",
                "setOverrideFrameRate",
                "nativeSetOverrideFrameRate",
            ),
        )
        for ((className, methods) in candidates) {
            val clazz = runCatching { Class.forName(className, false, loader) }.getOrNull() ?: continue
            for (name in methods) {
                val method = runCatching {
                    clazz.getDeclaredMethod(name, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
                }.getOrNull() ?: continue
                if (!Modifier.isStatic(method.modifiers)) continue
                runCatching { method.isAccessible = true }.onFailure { continue }
                val found = OverrideBackend("$className.$name", method)
                backend = found
                HostLog.i("$TAG: Using UID frame rate override backend ${found.label}")
                return found
            }
        }
        HostLog.w("$TAG: No UID frame rate override backend available; falling back to texture pacing")
        return null
    }

    // PackageManager calls run outside the WM lock, only for new or changed limits.
    // A shared UID is protected if any package belongs to the host, SystemUI or launcher.
    private fun mayLimit(uid: Int): Boolean {
        if (!Process.isApplicationUid(uid) || SystemServerHook.trusted(uid)) return false
        val packages = runCatching { AndroidHostServices.systemContext.packageManager.getPackagesForUid(uid) }
            .getOrNull() ?: return false
        return packages.isNotEmpty() && packages.none { it in protectedPackages }
    }

    private fun applySingle(uid: Int, fps: Int): Boolean {
        if (fps > 0 && !mayLimit(uid)) return false
        val target = resolveBackend() ?: return false
        return runCatching {
            target.apply(uid, fps.toFloat())
        }.onFailure { error ->
            if (!invokeFailed) {
                invokeFailed = true
                HostLog.w("$TAG: Failed applying override via ${target.label}(uid=$uid, fps=$fps)", error)
            }
        }.isSuccess
    }

    private fun scheduleRetry() {
        if (overrides.needsRetry && !mainHandler.hasCallbacks(retryClears)) {
            mainHandler.postDelayed(retryClears, 120L)
        }
    }

    fun onTaskReturnedToPrimary(taskId: Int) {
        if (!WindowRuntime.ready || taskId <= 0) return
        runOnMainThread {
            if (!needsPrimaryCheck) return@runOnMainThread
            // Keep the bypass through a second, deferred update from the same task event.
            if (returningTasks.isEmpty()) mainHandler.post {
                if (queued) mainHandler.post(clearReturningTasks) else clearReturningTasks.run()
            }
            returningTasks.add(taskId)
            // Removing an existing cap is urgent. Resuming a background cap can wait
            // for the visibility change and coalesce duplicate task stack callbacks.
            reconcile(immediate = overrides.active)
        }
    }

    /** Focus, task and mode changes often describe the same transition. Fold them together. */
    fun reconcile(immediate: Boolean = false) {
        if (!WindowRuntime.ready) return
        runOnMainThread {
            if (!overrides.active && !primaryBypass) {
                if (backendResolved && backend == null) return@runOnMainThread
                val options = WindowRuntime.options
                if (options.focusedFps == 0 && options.unfocusedFps == 0 && options.miniFps == 0) return@runOnMainThread
                if (WindowRuntime.windowRegistry.state.frontFirst.none { options.targetFps(it.frameRole()) > 0 }) {
                    return@runOnMainThread
                }
            }
            if (immediate) {
                if (queued) mainHandler.removeCallbacks(refresh)
                refresh.run()
            } else if (!queued) {
                queued = mainHandler.post(refresh)
            }
        }
    }

    private fun reconcileNow() {
        val options = WindowRuntime.options
        val windows = WindowRuntime.windowRegistry.state.frontFirst
        val targets = HashMap<Int, Int>(windows.size)
        for (window in windows) targets[window.displayId] = options.targetFps(window.frameRole())
        val plan = if (targets.values.none { it > 0 } || resolveBackend() == null) {
            FrameRateAggregator.EMPTY
        } else {
            val snapshot = hostTrace("MiniWindow.frameRateUids") {
                SystemTaskController.frameRateUids(targets.keys, returningTasks)
            }
            FrameRateAggregator.planForDisplays(targets, snapshot, Display.DEFAULT_DISPLAY)
        }
        primaryBypass = plan.primaryBypass
        overrides.update(plan.limits)
        scheduleRetry()
    }
}
