package com.jiushuin.miniwindow.host.runtime

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.view.InputEvent
import android.view.WindowManager
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import com.jiushuin.miniwindow.host.hook.HostLog

internal val mainHandler by lazy { Handler(Looper.getMainLooper()) }

internal inline fun runOnMainThread(crossinline block: () -> Unit) {
    if (Looper.getMainLooper().isCurrentThread) block() else mainHandler.post { block() }
}

/** Process-local Android adapters. None of the hidden framework types are in our APK. */
@SuppressLint("StaticFieldLeak", "PrivateApi", "DiscouragedPrivateApi")
internal object AndroidHost {
    lateinit var ams: Any
        private set
    val initialized get() = ::ams.isInitialized

    fun bind(service: Any) {
        check(!initialized || ams === service)
        ams = service
    }

    val systemContext by lazy { getObjectField(ams, "mContext") as Context }
    val systemUiContext by lazy {
        runCatching { getObjectField(ams, "mUiContext") as Context }.getOrDefault(systemContext)
    }
    val windowManager by lazy { requireNotNull(systemContext.getSystemService(WindowManager::class.java)) }
    val displayManager by lazy { requireNotNull(systemContext.getSystemService(DisplayManager::class.java)) }
    private val activityManager by lazy { requireNotNull(systemContext.getSystemService(ActivityManager::class.java)) }
    val activityTaskManager: Any by lazy { requireNotNull(getObjectField(ams, "mActivityTaskManager")) }
    val iWindowManager: Any by lazy { requireNotNull(getObjectField(ams, "mWindowManager")) }
    private val input by lazy { requireNotNull(systemContext.getSystemService(InputManager::class.java)) }
    private val dispatch by lazy {
        InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }
    private val destination by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    fun sendToWindow(event: InputEvent, displayId: Int): Boolean {
        if (displayId <= 0 || !WindowRuntime.isManagedDisplay(displayId)) return false
        destination.invoke(event, displayId)
        return dispatch.invoke(input, event, 0) == true
    }

    fun moveTask(task: Int, display: Int) {
        callMethod(activityTaskManager, "moveRootTaskToDisplay", task, display)
    }

    /** This fallback runs as the system host, never with credentials from the APK. */
    @SuppressLint("MissingPermission")
    fun restoreForeground(task: Int) {
        if (android.os.Process.myUid() != android.os.Process.SYSTEM_UID || task <= 0) return
        val permission = systemContext.checkSelfPermission(android.Manifest.permission.REORDER_TASKS)
        if (permission != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        runCatching { activityManager.moveTaskToFront(task, 0) }
            .onFailure { HostLog.w("Could not restore the foreground task", it) }
    }

    fun collapsePanel() {
        runCatching {
            systemUiContext.getSystemService("statusbar")?.let { callMethod(it, "collapsePanels") }
        }.onFailure { HostLog.w("Cannot dismiss notification shade", it) }
    }

    fun launch(component: ComponentName, user: Int, display: Int) {
        require(user >= 0 && display >= 0)
        val request = Intent(Intent.ACTION_VIEW)
            .setComponent(component)
            .setPackage(component.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(display)
        runCatching { callMethod(options, "setCallerDisplayId", display) }
        val profile = UserHandle.getUserHandleForUid(Math.multiplyExact(user, 100000))
        callMethod(systemContext, "startActivityAsUser", request, options.toBundle(), profile)
    }
}
