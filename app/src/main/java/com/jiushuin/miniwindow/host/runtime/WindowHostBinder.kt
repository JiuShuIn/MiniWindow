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
import com.jiushuin.miniwindow.host.hook.SystemServerHook
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.ipc.IWindowHost
import com.jiushuin.miniwindow.ipc.WindowMode
import com.jiushuin.miniwindow.ipc.WindowOpenRequest
import com.jiushuin.miniwindow.ipc.IWindowPresence
import com.jiushuin.miniwindow.core.WindowGeometry
import kotlin.math.roundToInt

/** Binder endpoint exposing window runtime operations separately from the UI model. */
internal object WindowHostBinder : IWindowHost.Stub() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (!SystemServerHook.trusted(Binder.getCallingUid())) return false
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
    override fun getVersionCode() = BuildConfig.KERNEL_VERSION_CODE
    override fun getVersionName(): String = BuildConfig.VERSION_NAME
    override fun getOpenWindowCount() = WindowRuntime.windowRegistry.state.frontFirst.count { it.active }

    override fun updateConfig(density: Int, portrait: Int, landscape: Int, miniature: Int,
        dim: Int, manual: Boolean, limit: Int) = submit {
        val current = WindowRuntime.options
        WindowRuntime.updateOptions(
            WindowOptions(
                density, portrait, landscape, miniature, dim, manual, limit,
                current.focusedFps, current.unfocusedFps, current.miniFps,
            )
        )
    }

    override fun updateFrameRateConfig(focusedFps: Int, unfocusedFps: Int, miniFps: Int) = submit {
        WindowRuntime.updateOptions(
            WindowRuntime.options.copy(
                focusedFps = focusedFps,
                unfocusedFps = unfocusedFps,
                miniFps = miniFps,
            )
        )
    }

    override fun updateAppLanguage(languageTag: String?) {
        HostStrings.setLanguageTag(languageTag)
        if (WindowRuntime.ready) HiddenDockController.refreshLanguage()
    }

    override fun getAppLanguage(): String = HostStrings.languageTag

    override fun resetWindowPreferences() = submit {
        WindowRuntime.updateOptions(WindowRuntime.options, reset = true)
    }

    private fun WindowOpenRequest.currentTask(): WindowOpenRequest {
        val pkg = component?.packageName
        return if (taskId <= 0 || SystemTaskController.matchesTask(taskId, pkg, userId)) this else copy(taskId = -1)
    }

    private fun open(request: WindowOpenRequest, settings: WindowOptions) = submit {
        if (!request.valid) return@submit
        val current = WindowRuntime.options
        WindowRuntime.updateOptions(
            settings.copy(
                limit = current.limit,
                focusedFps = current.focusedFps,
                unfocusedFps = current.unfocusedFps,
                miniFps = current.miniFps,
            )
        )
        WindowLaunchController.open(request.currentTask(), swipe = false)
    }

    override fun createWindow(app: ComponentName?, profile: Int, task: Int, density: Int, portrait: Int,
        landscape: Int, miniature: Int, dim: Int, manual: Boolean, x: Int, y: Int) =
        open(WindowOpenRequest(app, profile, task, x, y), WindowOptions(density, portrait, landscape, miniature, dim, manual))

    override fun createMiniWindow(app: ComponentName?, profile: Int, task: Int, density: Int, portrait: Int,
        landscape: Int, miniature: Int, dim: Int, manual: Boolean) =
        open(WindowOpenRequest(app, profile, task, mode = WindowMode.MINI), WindowOptions(density, portrait, landscape, miniature, dim, manual))

    override fun launchFromSwipeGesture(app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean) =
        submit { WindowLaunchController.open(WindowOpenRequest(app, profile, task, x, y, wide).currentTask(), swipe = true) }

    override fun prepareSwipeWindow(app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean) =
        submit { WindowLaunchController.prepare(WindowOpenRequest(app, profile, task, x, y, wide)) }

    override fun commitSwipeWindow(app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean) =
        submit { WindowLaunchController.open(WindowOpenRequest(app, profile, task, x, y, wide), swipe = true) }

    override fun cancelSwipeWindow(task: Int) = submit { WindowLaunchController.cancel(task) }

    override fun prepareSwipeWindowBounds(
        app: ComponentName?, profile: Int, task: Int,
        left: Int, top: Int, width: Int, height: Int, wide: Boolean
    ) = submit {
        val bounds = if (width > 0 && height > 0) Rect(left, top, left + width, top + height) else null
        val cx = bounds?.centerX() ?: -1
        val cy = bounds?.centerY() ?: -1
        WindowLaunchController.prepare(WindowOpenRequest(app, profile, task, cx, cy, wide, explicitBounds = bounds))
    }

    override fun revealSwipeWindow(task: Int, left: Int, top: Int, width: Int, height: Int): Boolean {
        if (!WindowRuntime.ready) return false
        val bounds = if (width > 0 && height > 0) Rect(left, top, left + width, top + height) else null
        return WindowLaunchController.requestReveal(task, bounds)
    }

    override fun destroyAllWindows() = submit { WindowLaunchController.closeAll() }
    override fun destroyWindow(display: Int) = submit {
        WindowRuntime.getWindow(display)?.let(SystemTaskController::closeWindowToBackground)
    }
    override fun moveWindowToTop(display: Int) = submit { WindowRuntime.onWindowInteracted(display) }
    override fun collapseStatusBarPanel() = submit { AndroidHostServices.collapsePanel() }
    override fun shouldInterceptSystemBack() = WindowRuntime.backTarget != null
    override fun interceptSystemBack(): Boolean {
        val target = WindowRuntime.backTarget ?: return false
        WindowRuntime.back(target)
        return true
    }
    override fun onDisplay0TouchDown(x: Float, y: Float) = WindowRuntime.touchDown(x, y)

    override fun getSwipeTargetWidthPx(wide: Boolean): Int {
        if (!WindowRuntime.ready) return 0
        val dm = AndroidHostServices.systemUiContext.resources.displayMetrics
        val bounds = runCatching { AndroidHostServices.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        val w = bounds?.width()?.takeIf { it > 0 } ?: dm.widthPixels
        val h = bounds?.height()?.takeIf { it > 0 } ?: dm.heightPixels
        // Cache the user's preference against the short side. Quickstep can
        // return to a portrait or landscape home after this asynchronous call.
        val width = minOf(w, h)
        if (wide) return (width * WindowRuntime.options.landscapeScale).roundToInt()
        return WindowGeometry.initialSize(
            width, maxOf(w, h), dm.density, false, WindowRuntime.options, WindowRuntime.preferredPortraitWidthPx,
        ).width
    }
}
