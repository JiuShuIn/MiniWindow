package com.jiushuin.miniwindow.host.hook

import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getIntField
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setBooleanField
import de.robv.android.xposed.XposedHelpers.setIntField
import com.jiushuin.miniwindow.host.runtime.FullscreenTransition
import com.jiushuin.miniwindow.host.runtime.SwipeWindowTransition
import com.jiushuin.miniwindow.host.runtime.WindowRuntime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** Limit configuration exceptions to tasks crossing between displays. */
internal object TaskMigrationHook {
    // BLASTSyncEngine constants are inlined in Android 16 system images.
    private const val METHOD_UNDEFINED = -1
    private const val METHOD_BLAST = 1

    private val moves = ConcurrentHashMap<Int, Long>()
    @Volatile private var lastExpiry = 0L
    @Volatile var observesTransitionEnd = false
        private set

    // One visible task can take over the primary display at a time. No
    // persistent change to the app's Window attributes or rotation settings.
    private data class CoveredTurn(val task: Int, val until: Long)
    private val covered = AtomicReference<CoveredTurn?>()

    fun markCoveredTurn(taskId: Int) {
        covered.set(CoveredTurn(taskId, SystemClock.uptimeMillis() + 500L))
    }

    fun clearCoveredTurn(taskId: Int) {
        val turn = covered.get() ?: return
        if (turn.task == taskId) covered.compareAndSet(turn, null)
    }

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
        install("landscape handoff rotation") {
            val controller = loadClass("com.android.server.wm.AsyncRotationController")
            val tokenClass = loadClass("com.android.server.wm.WindowToken")
            val canBeAsync = methods(controller, "canBeAsync", 1).firstOrNull {
                it.parameterTypes[0] == tokenClass && it.returnType == Boolean::class.javaPrimitiveType
            } ?: return@install
            val prepare = methods(loadClass("com.android.server.wm.WindowState"), "prepareSync", 0)
                .firstOrNull { it.returnType == Boolean::class.javaPrimitiveType } ?: return@install
            // Include just this preview in the display transition, instead of
            // independently fading it or waiting for a later transaction.
            canBeAsync.observe {
                before { call ->
                    val preview = FullscreenTransition.rotatingCover ?: SwipeWindowTransition.rotatingPreview ?: return@before
                    val token = call.args[0] ?: return@before
                    if (getObjectField(token, "token") === preview) call.result = false
                }
            }
            // As for the seamless fullscreen window, submit the new buffer in
            // the same transaction as the display. WMS resets the override
            // when this sync finishes or is cancelled.
            prepare.observe {
                before { call ->
                    val preview = FullscreenTransition.rotatingCover ?: SwipeWindowTransition.rotatingPreview ?: return@before
                    val state = call.thisObject
                    val token = getObjectField(state, "mToken") ?: return@before
                    if (getObjectField(token, "token") === preview &&
                        getIntField(state, "mSyncMethodOverride") == METHOD_UNDEFINED &&
                        callMethod(state, "getSyncGroup") != null
                    ) {
                        setIntField(state, "mSyncMethodOverride", METHOD_BLAST)
                    }
                }
            }
        }
        install("fullscreen rotation handoff") {
            val task = loadClass("com.android.server.wm.Task")
            methods(loadClass("com.android.server.wm.Transition"), "getTaskRotationAnimation", 1)
                .firstOrNull { it.parameterTypes[0] == task && it.returnType == Int::class.javaPrimitiveType }
                ?.observe {
                    before { call ->
                        val turn = covered.get() ?: return@before
                        if (SystemClock.uptimeMillis() >= turn.until) {
                            covered.compareAndSet(turn, null)
                            return@before
                        }
                        val item = call.args[0] ?: return@before
                        if (getIntField(item, "mTaskId") == turn.task &&
                            callMethod(item, "getDisplayId") == Display.DEFAULT_DISPLAY &&
                            covered.compareAndSet(turn, null)
                        ) {
                            call.result = WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT
                        }
                    }
                }
        }
        install("task transfer following Shell transition") {
            val hooks = methods(loadClass("com.android.server.wm.TransitionController"), "finishTransition").observeAll {
                after { WindowRuntime.transitionFinished() }
            }
            observesTransitionEnd = hooks.isNotEmpty()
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
