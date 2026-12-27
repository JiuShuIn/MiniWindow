package com.jiushuin.miniwindow.host.runtime

import android.content.ComponentName
import android.graphics.Rect
import android.os.Binder
import android.os.Parcel
import android.os.Process
import android.os.RemoteCallbackList
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.core.WindowPresence
import com.jiushuin.miniwindow.host.hook.HookSystem
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.ipc.IWindowHost
import com.jiushuin.miniwindow.ipc.IWindowPresence
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Binder endpoint exposing window runtime operations separately from the UI model. */
internal object WindowEndpoint : IWindowHost.Stub() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (!HookSystem.trusted(Binder.getCallingUid())) return false
        return super.onTransact(code, data, reply, flags)
    }

    private val presence = WindowPresence()
    private val listeners = RemoteCallbackList<IWindowPresence>()

    override fun observeWindows(listener: IWindowPresence?): Long {
        if (listener == null || !listeners.register(listener)) return -1L
        return presence.revision
    }

    fun presenceChanged() {
        val revision = presence.publish(WindowRuntime.hasActiveWindows) ?: return
        val size = listeners.beginBroadcast()
        try {
            repeat(size) { i -> runCatching { listeners.getBroadcastItem(i).changed(revision) } }
        } finally {
            listeners.finishBroadcast()
        }
    }

    private inline fun submit(crossinline command: () -> Unit) {
        if (!WindowRuntime.ready) return
        runOnMainThread {
            runCatching { command() }.onFailure { HostLog.e("Window command failed", it) }
        }
    }

    override fun isServiceReady() = WindowRuntime.ready
    override fun getUid() = Process.myUid()
    override fun getVersionCode() = BuildConfig.VERSION_CODE
    override fun getVersionName(): String = BuildConfig.VERSION_NAME
    override fun getOpenWindowCount() = WindowRuntime.book.state.frontFirst.count { it.active }

    override fun updateConfig(density: Int, portrait: Int, landscape: Int, miniature: Int,
        dim: Int, manual: Boolean, limit: Int) = submit {
        WindowRuntime.updateOptions(WindowOptions(density, portrait, landscape, miniature, dim, manual, limit))
    }

    override fun resetWindowPreferences() = submit {
        WindowRuntime.updateOptions(WindowRuntime.options, reset = true)
    }

    private fun Launch.currentTask(): Launch {
        val pkg = component?.packageName
        return if (task <= 0 || AndroidTasks.matchesTask(task, pkg, user)) this else copy(task = -1)
    }

    private fun open(request: Launch, settings: WindowOptions) = submit {
        if (!request.valid) return@submit
        WindowRuntime.updateOptions(settings.copy(limit = WindowRuntime.options.limit))
        LaunchCoordinator.open(request.currentTask(), swipe = false)
    }

    override fun createWindow(app: ComponentName?, profile: Int, task: Int, density: Int, portrait: Int,
        landscape: Int, miniature: Int, dim: Int, manual: Boolean, x: Int, y: Int) =
        open(Launch(app, profile, task, x, y), WindowOptions(density, portrait, landscape, miniature, dim, manual))

    override fun createMiniWindow(app: ComponentName?, profile: Int, task: Int, density: Int, portrait: Int,
        landscape: Int, miniature: Int, dim: Int, manual: Boolean) =
        open(Launch(app, profile, task, mini = true), WindowOptions(density, portrait, landscape, miniature, dim, manual))

    override fun launchFromSwipeGesture(app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean) =
        submit { LaunchCoordinator.open(Launch(app, profile, task, x, y, wide).currentTask(), swipe = true) }

    override fun prepareSwipeWindow(app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean) =
        submit { LaunchCoordinator.prepare(Launch(app, profile, task, x, y, wide)) }

    override fun commitSwipeWindow(app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean) =
        submit { LaunchCoordinator.open(Launch(app, profile, task, x, y, wide), swipe = true) }

    override fun cancelSwipeWindow(task: Int) = submit { LaunchCoordinator.cancel(task) }

    override fun prepareSwipeWindowBounds(
        app: ComponentName?, profile: Int, task: Int,
        left: Int, top: Int, width: Int, height: Int, wide: Boolean
    ) = submit {
        val bounds = if (width > 0 && height > 0) Rect(left, top, left + width, top + height) else null
        val cx = bounds?.centerX() ?: -1
        val cy = bounds?.centerY() ?: -1
        LaunchCoordinator.prepare(Launch(app, profile, task, cx, cy, wide, explicitBounds = bounds))
    }

    override fun revealSwipeWindow(task: Int, left: Int, top: Int, width: Int, height: Int): Boolean {
        if (!WindowRuntime.ready) return false
        val bounds = if (width > 0 && height > 0) Rect(left, top, left + width, top + height) else null
        val latch = CountDownLatch(1)
        var revealed = false
        runOnMainThread {
            runCatching {
                val scene = LaunchCoordinator.reveal(task, bounds)
                if (scene != null) {
                    revealed = true
                    scene.awaitRevealedFrame { latch.countDown() }
                } else {
                    latch.countDown()
                }
            }.onFailure {
                HostLog.w("revealSwipeWindow failed", it)
                latch.countDown()
            }
        }
        runCatching { latch.await(38L, TimeUnit.MILLISECONDS) }
        return revealed
    }

    override fun destroyAllWindows() = submit { LaunchCoordinator.closeAll() }
    override fun destroyWindow(display: Int) = submit {
        WindowRuntime.getWindow(display)?.let(AndroidTasks::closeWindowToBackground)
    }
    override fun moveWindowToTop(display: Int) = submit { WindowRuntime.onWindowInteracted(display) }
    override fun collapseStatusBarPanel() = submit { AndroidHost.collapsePanel() }
    override fun shouldInterceptSystemBack() = WindowRuntime.backTarget != null
    override fun interceptSystemBack(): Boolean {
        val target = WindowRuntime.backTarget ?: return false
        WindowRuntime.back(target)
        return true
    }
    override fun onDisplay0TouchDown(x: Float, y: Float) = WindowRuntime.touchDown(x, y)

    override fun getSwipeTargetWidthPx(wide: Boolean): Int {
        if (!WindowRuntime.ready) return 0
        val dm = AndroidHost.systemUiContext.resources.displayMetrics
        val bounds = runCatching { AndroidHost.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        val w = bounds?.width()?.takeIf { it > 0 } ?: dm.widthPixels
        val h = bounds?.height()?.takeIf { it > 0 } ?: dm.heightPixels
        val width = if (wide) maxOf(w,h) else minOf(w,h)
        val height = if (wide) minOf(w,h) else maxOf(w,h)
        val value = WindowRuntime.options
        val preferred = WindowRuntime.preferredPortraitWidthPx
        val requested = when {
            wide -> width * (value.landscapeScale * 0.72f).coerceIn(0.40f, 0.85f)
            preferred > 0 -> preferred.toFloat()
            else -> width * value.portraitScale
        }
        val maximum = width * 0.94f
        val minimum = maxOf(160f * dm.density, width * 0.36f).coerceAtMost(maximum)
        val fitHeight = height * 0.84f * if (wide) 1.75f else (1f / 1.75f)
        return minOf(requested, fitHeight).coerceIn(minimum, maximum).roundToInt()
    }
}
