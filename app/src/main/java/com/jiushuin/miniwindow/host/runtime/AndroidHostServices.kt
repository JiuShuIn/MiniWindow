package com.jiushuin.miniwindow.host.runtime

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.view.Gravity
import android.view.InputEvent
import android.view.SurfaceControl
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import com.jiushuin.miniwindow.host.hook.HostLog

internal val mainHandler by lazy { Handler(Looper.getMainLooper()) }

/** Mark launch work only during a system trace. No persistent logging or sampling. */
internal inline fun <T> hostTrace(name: String, action: () -> T): T {
    if (!android.os.Trace.isEnabled()) return action()
    android.os.Trace.beginSection(name)
    return try {
        action()
    } finally {
        android.os.Trace.endSection()
    }
}

internal inline fun runOnMainThread(crossinline block: () -> Unit) {
    if (Looper.getMainLooper().isCurrentThread) block() else mainHandler.post { block() }
}

/** Process-local Android adapters. None of the hidden framework types are in our APK. */
@SuppressLint("StaticFieldLeak", "PrivateApi", "DiscouragedPrivateApi")
internal object AndroidHostServices {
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

/** Shared parameters and layer ordering for the scene and its edge capsule. */
internal object OverlayLayout {
    private val extras by lazy { runCatching { LayoutParams::class.java.getField("privateFlags") }.getOrNull() }
    private const val NO_MOVE_ANIMATION = 0x40
    private const val TRUSTED_OVERLAY = 0x20000000

    fun configure(lp: LayoutParams) {
        lp.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        lp.fitInsetsTypes = 0
        val field = extras ?: return
        runCatching { field.setInt(lp, field.getInt(lp) or TRUSTED_OVERLAY or NO_MOVE_ANIMATION) }
    }

    fun create(width: Int, height: Int, x: Int, y: Int, window: Boolean): LayoutParams {
        val lp = LayoutParams()
        lp.type = LayoutParams.TYPE_APPLICATION_OVERLAY
        lp.format = PixelFormat.TRANSLUCENT
        lp.width = width
        lp.height = height
        lp.x = x
        lp.y = y
        lp.gravity = Gravity.CENTER
        val geometry = LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val input = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_NOT_FOCUSABLE
        val content = if (window) LayoutParams.FLAG_ALT_FOCUSABLE_IM or LayoutParams.FLAG_SPLIT_TOUCH else 0
        lp.flags = geometry or input or content or LayoutParams.FLAG_HARDWARE_ACCELERATED
        configure(lp)
        return lp
    }

    // Let the expanding card occlude the old portrait icons only where it
    // actually draws. Keep the token under WMS control during rotation and
    // order just our outgoing window. Its layer is removed with the scene.
    fun orderRotationCover(view: View): Boolean = runCatching {
        val handle = view.windowToken ?: return false
        val attrs = view.rootView.layoutParams as? LayoutParams ?: return false
        if (attrs.type != LayoutParams.TYPE_APPLICATION_OVERLAY ||
            attrs.flags and LayoutParams.FLAG_NOT_TOUCHABLE == 0) return false
        val wm = AndroidHostServices.iWindowManager
        SurfaceControl.Transaction().use { tx ->
            synchronized(getObjectField(wm, "mGlobalLock")) {
                val windows = getObjectField(wm, "mWindowMap") as Map<*, *>
                val node = windows[handle] ?: return false
                val display = callMethod(node, "getDisplayContent") ?: return false
                val policy = getObjectField(display, "mDisplayPolicy")
                val bar = getObjectField(policy, "mStatusBar") ?: return false
                val cover = getObjectField(node, "mSurfaceControl") as? SurfaceControl ?: return false
                val status = getObjectField(getObjectField(bar, "mToken"), "mSurfaceControl") as? SurfaceControl
                    ?: return false
                if (!cover.isValid || !status.isValid) return false
                callMethod(tx, "setRelativeLayer", cover, status, 1)
            }
            tx.apply()
        }
        true
    }.onFailure { HostLog.w("Rotation cover order unavailable", it) }.getOrDefault(false)

    fun raise(view: View) {
        val root = callMethod(view, "getViewRootImpl") ?: return
        val handle = getObjectField(root, "mWindow") ?: return
        val wm = AndroidHostServices.iWindowManager
        synchronized(getObjectField(wm, "mGlobalLock")) {
            val children = getObjectField(wm, "mWindowMap") as? Map<*, *> ?: return
            val node = children[handle] ?: return
            val token = callMethod(node, "getParent") ?: return
            val area = callMethod(token, "getParent") ?: return
            callMethod(area, "positionChildAt", Int.MAX_VALUE, token, false)
            callMethod(getObjectField(wm, "mWindowPlacerLocked"), "requestTraversal")
        }
    }
}

/** Lightweight bilingual strings usable inside system_server and Launcher without module resources. */
internal object HostStrings {
    @Volatile var languageTag: String = ""
        private set

    fun setLanguageTag(tag: String?) {
        languageTag = tag?.trim().orEmpty()
    }

    internal fun resolveChinese(overrideTag: String, systemLanguage: String?): Boolean = when {
        overrideTag.isEmpty() -> systemLanguage.equals("zh", ignoreCase = true)
        overrideTag.startsWith("zh", ignoreCase = true) -> true
        else -> false
    }

    private fun isZh(context: Context): Boolean =
        resolveChinese(languageTag, context.resources.configuration.locales[0]?.language)

    fun swipePull(context: Context) = if (isZh(context)) "继续上滑" else "Keep swiping"
    fun swipeArmed(context: Context) = if (isZh(context)) "松手小窗" else "Release to window"
    fun showDockedWindows(context: Context) = if (isZh(context)) "展开贴边小窗" else "Show docked windows"
    fun actionMaximize(context: Context) = if (isZh(context)) "放大" else "Fullscreen"
    fun actionMinimize(context: Context) = if (isZh(context)) "缩小" else "Mini"
    fun actionClose(context: Context) = if (isZh(context)) "关闭" else "Close"
    fun actionRotate(context: Context) = if (isZh(context)) "旋转" else "Rotate"
    fun expandAll(context: Context) = if (isZh(context)) "全部展开" else "Expand all"
    fun closeAll(context: Context) = if (isZh(context)) "全部删除" else "Close all"
    fun hintReleaseFullscreen(context: Context) = if (isZh(context)) "松手全屏" else "Release for fullscreen"
    fun hintReleaseBackground(context: Context) = if (isZh(context)) "松手放入后台" else "Release to background"
    fun hintReleaseMini(context: Context) = if (isZh(context)) "松手切换迷你窗" else "Release for mini window"
}
