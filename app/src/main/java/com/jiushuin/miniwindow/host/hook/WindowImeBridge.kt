package com.jiushuin.miniwindow.host.hook

import android.graphics.Rect
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager.LayoutParams
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getIntField
import de.robv.android.xposed.XposedHelpers.getObjectField
import com.jiushuin.miniwindow.core.ImeProjection
import com.jiushuin.miniwindow.host.runtime.ClientWindowLookup
import com.jiushuin.miniwindow.host.runtime.WindowRuntime
import com.jiushuin.miniwindow.host.window.WindowScene
import java.util.concurrent.ConcurrentHashMap

/** Publish keyboard geometry to the focused application, clearing the previous recipient on focus change. */
internal object WindowImeBridge {
    private val sourceId by lazy {
        XposedHelpers.getStaticIntField(loadClass("android.view.InsetsSource"), "ID_IME")
    }
    private val insetType = WindowInsets.Type.ime()
    private val frameByScene = ConcurrentHashMap<WindowScene, Rect>()
    private val writing = ThreadLocal<Boolean>()
    private val LayoutParams.application get() = type in
        LayoutParams.FIRST_APPLICATION_WINDOW..LayoutParams.LAST_APPLICATION_WINDOW

    fun forget(scene: WindowScene) { frameByScene.remove(scene) }

    fun install() {
        install("input mode") input@{
            val session = loadClass("com.android.server.wm.Session")
            val client = loadClass("android.view.IWindow")
            val service = loadClass("com.android.server.wm.WindowManagerService")
            val lookup = ClientWindowLookup(service, session, client)
            if (!lookup.available) return@input
            for (method in methods(session, "relayout") + methods(session, "relayoutAsync")) {
                val index = method.parameterTypes.indexOf(client)
                val layout = method.parameterTypes.indexOf(LayoutParams::class.java)
                if (index < 0) continue
                method.observe {
                    before { call ->
                        if (!WindowRuntime.hasActiveWindows) return@before
                        val attrs = call.args.getOrNull(layout) as? LayoutParams
                        if (attrs != null && !attrs.application) return@before
                        adjust(lookup, call.thisObject, call.args[index] ?: return@before, attrs)
                    }
                }
            }
        }
        install("input state") {
            val api = loadClass("com.android.server.wm.InsetsPolicy")
            methods(api, "adjustVisibilityForIme").observeAll {
                after { call -> if (frameByScene.isNotEmpty()) dispatch(call) }
            }
        }
        val provider = loadClass("com.android.server.wm.ImeInsetsSourceProvider")
        val signals = setOf("onSourceChanged", "updateSourceFrame", "setServerVisible", "setClientVisible",
            "updateVisibility", "scheduleShowImePostLayout")
        provider.declaredMethods.filter { it.name in signals }.observeAll {
            after { call ->
                if (!WindowRuntime.hasActiveWindows || writing.get() == true) return@after
                writing.set(true)
                try { project(call.thisObject) } finally { writing.remove() }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun adjust(lookup: ClientWindowLookup, session: Any, client: Any, attrs: LayoutParams?) {
        val wm = getObjectField(session, "mService")
        synchronized(getObjectField(wm, "mGlobalLock")) {
            val window = lookup.find(wm, session, client) ?: return
            val display = callMethod(window, "getDisplayId") as? Int ?: return
            if (!WindowRuntime.isManagedDisplay(display)) return
            val current = getObjectField(window, "mAttrs") as? LayoutParams ?: return
            if (!current.application) return
            @android.annotation.SuppressLint("WrongConstant") // Preserve visibility bits, replace only ADJUST.
            fun pan(attributes: LayoutParams) {
                attributes.softInputMode = (attributes.softInputMode and LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
                    LayoutParams.SOFT_INPUT_ADJUST_PAN
            }
            pan(current)
            attrs?.let(::pan)
        }
    }

    private fun project(provider: Any) {
        val screen = getObjectField(provider, "mDisplayContent") ?: return
        if (callMethod(screen, "getDisplayId") != Display.DEFAULT_DISPLAY) return
        val input = callMethod(provider, "getSource") ?: return
        val visible = callMethod(input, "isVisible") == true
        if (!visible && frameByScene.isEmpty()) return
        val keyboard = callMethod(input, "getFrame") as? Rect ?: return
        val wm = getObjectField(screen, "mWmService")
        val root = getObjectField(wm, "mRoot")
        val windows = WindowRuntime.windowRegistry.state
        val focused = windows[getIntField(root, "mTopFocusedDisplayId")] ?: windows.focusTarget
        var changed = false
        for (scene in windows.frontFirst) {
            val target = if (visible && scene === focused) scene.imeTarget() else null
            val earlier = frameByScene[scene]
            if (target == null && earlier == null) continue
            val content = callMethod(root, "getDisplayContent", scene.displayId) ?: continue
            val area = callMethod(content, "getBounds") as? Rect ?: continue
            val height = if (target == null || !Rect.intersects(target.first, keyboard)) 0
                else ImeProjection.height(target.first.top, target.first.bottom, keyboard.top,
                    keyboard.bottom, target.second, area.height())
            if (earlier == null && height == 0) continue
            val top = area.bottom - height
            if (earlier != null && earlier.left == area.left && earlier.top == top &&
                earlier.right == area.right && earlier.bottom == area.bottom) continue
            val controller = callMethod(content, "getInsetsStateController") ?: continue
            val state = callMethod(controller, "getRawInsetsState") ?: continue
            val frame = Rect(area.left, top, area.right, area.bottom)
            if (!writeFrame(state, frame)) continue
            if (height > 0) {
                frameByScene[scene] = frame
                // The UI thread can detach the scene after this callback read the registry.
                if (scene.isDestroyed) forget(scene)
            } else forget(scene)
            runCatching { callMethod(controller, "notifyInsetsChanged") }
            runCatching { callMethod(content, "setLayoutNeeded") }
            changed = true
        }
        if (changed) callMethod(getObjectField(wm, "mWindowPlacerLocked"), "requestTraversal")
    }

    private fun writeFrame(state: Any, frame: Rect): Boolean {
        val source = callMethod(state, "getOrCreateSource", sourceId, insetType) ?: return false
        callMethod(source, "setFrame", frame)
        callMethod(source, "setVisible", !frame.isEmpty)
        runCatching { callMethod(source, "setVisibleFrame", frame) }
        return true
    }

    private fun dispatch(call: Call) {
        val initial = call.result ?: return
        val window = call.args.firstOrNull() ?: return
        val id = callMethod(window, "getDisplayId") as? Int ?: return
        val scene = WindowRuntime.getWindow(id) ?: return
        val frame = frameByScene[scene] ?: return
        if ((getObjectField(window, "mAttrs") as? LayoutParams)?.application != true) return
        // Never patch an InsetsState shared with another application.
        val copy = runCatching { XposedHelpers.newInstance(initial.javaClass, initial, true) }
            .getOrNull() ?: return
        if (writeFrame(copy, frame)) call.result = copy
    }
}
