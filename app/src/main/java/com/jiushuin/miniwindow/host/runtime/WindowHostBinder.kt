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
import com.jiushuin.miniwindow.ipc.ISwipePreviewCallback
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

    // Publish only when SystemUI should start or stop forwarding primary-display input.
    // A docked or mini window handles its own touches directly.
    fun inputRoutingChanged() {
        val revision = presence.publishInputDemand(
            focused = WindowRuntime.backTarget != null,
            pickerShowing = HiddenDockController.showing,
        ) ?: return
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
        dim: Int, reserved: Boolean, limit: Int) = submit {
        val current = WindowRuntime.options
        WindowRuntime.updateOptions(
            WindowOptions(
                density, portrait, landscape, miniature, dim, limit,
                current.focusedFps, current.unfocusedFps, current.miniFps,
                current.alwaysShowRotate,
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

    override fun updateAlwaysShowRotate(alwaysShow: Boolean) = submit {
        WindowRuntime.updateOptions(
            WindowRuntime.options.copy(alwaysShowRotate = alwaysShow)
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
                alwaysShowRotate = current.alwaysShowRotate,
            )
        )
        WindowLaunchController.open(request.currentTask(), swipe = false)
    }

    override fun createWindow(app: ComponentName?, profile: Int, task: Int, density: Int, portrait: Int,
        landscape: Int, miniature: Int, dim: Int, reserved: Boolean, x: Int, y: Int) =
        open(WindowOpenRequest(app, profile, task, x, y), WindowOptions(density, portrait, landscape, miniature, dim))

    override fun createMiniWindow(app: ComponentName?, profile: Int, task: Int, density: Int, portrait: Int,
        landscape: Int, miniature: Int, dim: Int, reserved: Boolean) =
        open(WindowOpenRequest(app, profile, task, mode = WindowMode.MINI), WindowOptions(density, portrait, landscape, miniature, dim))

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

    // Queue behind the oneway preparation on the same endpoint. A synchronous read
    // here can race the creation of the preview on the host UI thread.
    override fun revealSwipePreview(
        task: Int, left: Int, top: Int, width: Int, height: Int, callback: ISwipePreviewCallback?
    ) = submit {
        val bounds = if (width > 0 && height > 0) Rect(left, top, left + width, top + height) else null
        val notify: (() -> Unit)? = callback?.let { remote ->
            {
                runCatching { remote.onPreviewSubmitted() }
                    .onFailure { HostLog.d("Launcher disconnected", it) }
                Unit
            }
        }
        WindowLaunchController.requestReveal(task, bounds, notify)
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
        val widths = IntArray(2)
        getSwipeConfiguration(widths)
        return widths[if (wide) 1 else 0]
    }

    override fun getSwipeConfiguration(widths: IntArray?): String {
        if (!WindowRuntime.ready || widths == null || widths.size < 2) return HostStrings.languageTag
        val dm = AndroidHostServices.systemUiContext.resources.displayMetrics
        val bounds = runCatching { AndroidHostServices.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        val w = bounds?.width()?.takeIf { it > 0 } ?: dm.widthPixels
        val h = bounds?.height()?.takeIf { it > 0 } ?: dm.heightPixels
        // Cache the user's preference against the short side. Quickstep can
        // return to a portrait or landscape home after this asynchronous call.
        val width = minOf(w, h)
        val height = maxOf(w, h)
        val options = WindowRuntime.options
        val preferred = if (DisplayChangeObserver.matchesScreen(width, height, dm.densityDpi)) {
            WindowRuntime.preferredPortraitWidthPx
        } else 0
        widths[0] = WindowGeometry.initialSize(
            width, height, dm.density, false, options, preferred,
        ).width
        widths[1] = (width * options.landscapeScale).roundToInt()
        if (widths.size > 2) widths[2] = width
        return HostStrings.languageTag
    }
}
