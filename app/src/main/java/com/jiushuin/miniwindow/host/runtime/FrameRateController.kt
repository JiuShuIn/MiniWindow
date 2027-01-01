package com.jiushuin.miniwindow.host.runtime

import android.os.Process
import android.view.Display
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.core.FrameRateAggregator
import com.jiushuin.miniwindow.core.FrameRateOverrides
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.hook.SystemServerHook
import com.jiushuin.miniwindow.host.hook.supportedLaunchers
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** Optional producer limit for apps exclusively running in rate-limited windows. */
internal object FrameRateController {
    private const val TAG = "FrameRateController"
    private val protectedPackages = supportedLaunchers + setOf("com.android.systemui", BuildConfig.APPLICATION_ID)
    private val overrides = FrameRateOverrides(::applySingle)
    private val returningTasks = mutableSetOf<Int>()
    private val returningUids = mutableSetOf<Int>()
    private var unknownTask = false
    private val recheckPrimary = Runnable {
        if (primaryBypass && returningTasks.isEmpty()) reconcile()
    }
    private val clearReturningTasks = Runnable {
        returningTasks.clear()
        returningUids.clear()
        unknownTask = false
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
    private val stackPending = AtomicBoolean()
    private val stackChanged = Runnable {
        stackPending.set(false)
        if (!queued && needsPrimaryCheck) reconcile(immediate = true)
        // An outgoing Activity may still report visible at the start of a stack
        // change inside one task. Release its temporary exemption after the turn.
        if (primaryBypass && returningTasks.isEmpty() && !mainHandler.hasCallbacks(recheckPrimary)) {
            mainHandler.postDelayed(recheckPrimary, 350L)
        }
    }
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

    fun onTaskStackChanged() {
        // This callback can be invoked from a Binder thread under the WM lock.
        // Fold bursts into one main-thread check, only while UID protection matters.
        if (!queued && needsPrimaryCheck && stackPending.compareAndSet(false, true)) {
            mainHandler.post(stackChanged)
        }
    }

    fun onTaskOutsideWindows(taskId: Int, displayChanged: Boolean = false) {
        if (!WindowRuntime.ready || taskId <= 0) return
        runOnMainThread {
            if (!needsPrimaryCheck) return@runOnMainThread
            // Keep the bypass through a second, deferred update from the same task event.
            if (returningTasks.isEmpty()) mainHandler.post {
                if (queued || stackPending.get()) mainHandler.post(clearReturningTasks)
                else clearReturningTasks.run()
            }
            // A foreground change alone can only lift caps. Avoid a synchronous
            // traversal of all displays and all activities for each front task.
            if (returningTasks.add(taskId) && !unknownTask) {
                val uids = SystemTaskController.taskUids(taskId)
                if (uids == null) unknownTask = true else returningUids.addAll(uids)
                val lifted = overrides.releaseForForeground(uids)
                if (lifted || unknownTask) primaryBypass = true
                scheduleRetry()
            }
            // A display change can also alter other windows' demands. A bypass
            // alone is checked once after visibility settles by clearReturningTasks.
            if (displayChanged) reconcile()
        }
    }

    /** Focus, task and mode changes often describe the same transition. Fold them together. */
    fun reconcile(immediate: Boolean = false) {
        if (!WindowRuntime.ready) return
        runOnMainThread {
            if (!immediate && queued) return@runOnMainThread
            if (!overrides.active && !primaryBypass) {
                if (backendResolved && backend == null) return@runOnMainThread
                val options = WindowRuntime.options
                if (WindowRuntime.windowRegistry.state.frontFirst.none { it.producerRate(options) > 0 }) {
                    return@runOnMainThread
                }
            }
            if (immediate) {
                if (queued) mainHandler.removeCallbacks(refresh)
                refresh.run()
            } else {
                queued = mainHandler.post(refresh)
            }
        }
    }

    private fun reconcileNow() {
        val options = WindowRuntime.options
        val windows = WindowRuntime.windowRegistry.state.frontFirst
        val targets = HashMap<Int, Int>(windows.size)
        var limited = false
        for (window in windows) {
            val rate = window.producerRate(options)
            if (rate > 0) limited = true
            targets[window.displayId] = rate
        }
        val plan = if (!limited || unknownTask || resolveBackend() == null) {
            FrameRateAggregator.EMPTY
        } else {
            val snapshot = hostTrace("MiniWindow.frameRateUids") {
                SystemTaskController.frameRateUids(targets.keys, returningUids) { targets[it] == 0 }
            }
            FrameRateAggregator.planForDisplays(targets, snapshot, Display.DEFAULT_DISPLAY)
        }
        // A task may disappear before its foreground callback is handled. Clear
        // limits for this dispatch and retry once without the transient task.
        primaryBypass = plan.primaryBypass || (limited && unknownTask)
        overrides.update(plan.limits)
        scheduleRetry()
    }
}
