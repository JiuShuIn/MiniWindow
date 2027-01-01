package com.jiushuin.miniwindow.ipc

import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.core.HandoffKey
import com.jiushuin.miniwindow.core.WindowKey

/** Service entry point for launching and closing managed windows. */
class WindowCommandService : Service() {
    companion object {
        const val ACTION_OPEN_WINDOW = BuildConfig.APPLICATION_ID + ".action.OPEN_WINDOW"
        const val ACTION_CLOSE_WINDOW = BuildConfig.APPLICATION_ID + ".action.CLOSE_WINDOW"
        const val EXTRA_DISPLAY_ID = "display_id"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_PREFER_LANDSCAPE = "prefer_landscape"
        const val EXTRA_MINI_MODE = "mini_mode"
        const val EXTRA_ANCHOR_X = "anchor_x"
        const val EXTRA_ANCHOR_Y = "anchor_y"
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val complete: (DispatchResult) -> Unit = { stopSelfResult(startId) }
        runCatching {
            when (intent?.action) {
                ACTION_CLOSE_WINDOW -> WindowClient.closeWindow(intent.getIntExtra(EXTRA_DISPLAY_ID, -1), complete)
                ACTION_OPEN_WINDOW -> {
                    val request = WindowOpenRequest.fromCommand(intent)
                    if (request == null) stopSelfResult(startId) else WindowClient.openWindow(request, complete)
                }
                else -> stopSelfResult(startId)
            }
        }.onFailure { stopSelfResult(startId) }
        return START_NOT_STICKY
    }
}

/** Accept only the component and launch geometry. Never forward an arbitrary intent or grants. */
class WindowLaunchReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_LAUNCH = BuildConfig.APPLICATION_ID + ".action.LAUNCH_WINDOW"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val request = runCatching { WindowOpenRequest.fromBroadcast(intent) }.getOrNull() ?: return
        val pending = goAsync()
        runCatching { WindowClient.openWindow(request) { pending?.finish() } }
            .onFailure { pending?.finish() }
    }
}

internal enum class WindowMode { NORMAL, MINI }

/** The host reconstructs the same request from the original v1 Binder arguments.
 * Only the trusted launcher sends explicit bounds. Never forward an embedded Intent.
 */
internal data class WindowOpenRequest(
    val component: ComponentName?,
    val userId: Int = 0,
    val taskId: Int = -1,
    val x: Int = -1,
    val y: Int = -1,
    val preferLandscape: Boolean? = null,
    val mode: WindowMode = WindowMode.NORMAL,
    val explicitBounds: Rect? = null,
) {
    val key = WindowKey(component?.packageName.orEmpty(), userId)
    val gesture = HandoffKey(taskId, key, wide = preferLandscape == true)
    val mini get() = mode == WindowMode.MINI
    val valid get() = userId >= 0 && (taskId > 0 || component != null)
    val positioned get() = explicitBounds?.isEmpty == false || (x >= 0 && y >= 0)

    companion object {
        fun fromBroadcast(input: Intent): WindowOpenRequest? {
            if (input.action != WindowLaunchReceiver.ACTION_LAUNCH) return null
            val component = input.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.component
                ?: ComponentName(input.getStringExtra("package") ?: return null,
                    input.getStringExtra("activity") ?: return null)
            return parse(input, component, "user", "mini", null)
        }

        fun fromCommand(input: Intent): WindowOpenRequest? {
            if (input.action != WindowCommandService.ACTION_OPEN_WINDOW) return null
            val component = input.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
                ?: input.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.component
            val wide = WindowCommandService.EXTRA_PREFER_LANDSCAPE
            return parse(input, component, Intent.EXTRA_USER, WindowCommandService.EXTRA_MINI_MODE,
                if (input.hasExtra(wide)) input.getBooleanExtra(wide, false) else null)
        }

        private fun parse(
            input: Intent, target: ComponentName?, userKey: String, miniKey: String, wide: Boolean?,
        ): WindowOpenRequest? {
            if (target != null && (target.packageName.isBlank() || target.className.isBlank())) return null
            val ax = input.getIntExtra(WindowCommandService.EXTRA_ANCHOR_X, -1)
            val ay = input.getIntExtra(WindowCommandService.EXTRA_ANCHOR_Y, -1)
            val positioned = ax >= 0 && ay >= 0
            return WindowOpenRequest(
                component = target,
                userId = input.getIntExtra(userKey, 0),
                taskId = input.getIntExtra(WindowCommandService.EXTRA_TASK_ID, -1),
                x = if (positioned) ax else -1,
                y = if (positioned) ay else -1,
                preferLandscape = wide,
                mode = if (input.getBooleanExtra(miniKey, false)) WindowMode.MINI else WindowMode.NORMAL,
            ).takeIf { it.valid }
        }
    }
}
