package com.jiushuin.miniwindow.ipc

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.ipc.WindowCommandService

/** Accept only the component and launch geometry. Never forward an arbitrary intent or grants. */
class WindowLaunchReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_LAUNCH = BuildConfig.APPLICATION_ID + ".action.LAUNCH_WINDOW"
    }

    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            val app = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.component
                ?: ComponentName(
                    intent.getStringExtra("package") ?: return,
                    intent.getStringExtra("activity") ?: return,
                )
            val command = Intent(context, WindowCommandService::class.java).apply {
                action = WindowCommandService.ACTION_OPEN_WINDOW
                putExtra(Intent.EXTRA_COMPONENT_NAME, app)
                putExtra(Intent.EXTRA_USER, intent.getIntExtra("user", 0))
                putExtra(WindowCommandService.EXTRA_MINI_MODE, intent.getBooleanExtra("mini", false))
                for (key in listOf(
                    WindowCommandService.EXTRA_ANCHOR_X,
                    WindowCommandService.EXTRA_ANCHOR_Y,
                    WindowCommandService.EXTRA_TASK_ID,
                )) {
                    putExtra(key, intent.getIntExtra(key, -1))
                }
            }
            context.startService(command)
        }
    }
}
