package com.jiushuin.miniwindow.host.hook

import android.os.SystemClock
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getIntField
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setBooleanField
import com.jiushuin.miniwindow.host.runtime.WindowRuntime
import java.util.concurrent.ConcurrentHashMap

/** Limit configuration exceptions to tasks crossing between displays. */
internal object HookReload {
    private val moves = ConcurrentHashMap<Int, Long>()
    @Volatile private var lastExpiry = 0L

    fun markTaskTracked(taskId: Int) {
        if (taskId <= 0) return
        val now = SystemClock.uptimeMillis()
        moves.entries.removeIf { it.value <= now }
        lastExpiry = now + 3500L
        moves[taskId] = lastExpiry
    }

    private fun moving(task: Any): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now >= lastExpiry) return false
        return (moves[getIntField(task, "mTaskId")] ?: 0L) > now
    }

    private fun managed(record: Any): Boolean {
        if (!WindowRuntime.hasActiveWindows) return false
        val display = callMethod(record, "getDisplayId") as? Int ?: return false
        return WindowRuntime.isManagedDisplay(display)
    }

    fun init() {
        val record = loadClass("com.android.server.wm.ActivityRecord")
        methods(record, "shouldRelaunchLocked").filter { it.returnType == Boolean::class.javaPrimitiveType }
            .observeAll {
                after { call ->
                    if (call.result != true || SystemClock.uptimeMillis() >= lastExpiry) return@after
                    val task = callMethod(call.thisObject, "getTask") ?: return@after
                    if (moving(task)) call.result = false
                }
            }
        for (type in listOf(record, loadClass("com.android.server.wm.Task"))) {
            methods(type, "isResizeable").filter { it.returnType == Boolean::class.javaPrimitiveType }
                .observeAll {
                    after { call ->
                        if (call.result != false || !WindowRuntime.hasActiveWindows) return@after
                        val item = call.thisObject
                        if (managed(item) || (type != record && moving(item))) call.result = true
                    }
                }
        }
        install("managed back animation") {
            methods(loadClass("com.android.server.wm.BackNavigationController"), "startBackNavigation").observeAll {
                after { call ->
                    val target = WindowRuntime.backTarget ?: return@after
                    val response = call.result ?: return@after
                    val wm = getObjectField(call.thisObject, "mWindowManagerService")
                    val focus = getIntField(getObjectField(wm, "mRoot"), "mTopFocusedDisplayId")
                    if (focus == target.displayId) setBooleanField(response, "mPrepareRemoteAnimation", false)
                }
            }
        }
    }
}
