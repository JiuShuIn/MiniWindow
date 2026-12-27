package com.jiushuin.miniwindow.ipc

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.ipc.launchableComponent
import com.jiushuin.miniwindow.platform.profileId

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
        val complete: () -> Unit = { stopSelfResult(startId) }
        when (intent?.action) {
            ACTION_CLOSE_WINDOW -> {
                val display = intent.getIntExtra(EXTRA_DISPLAY_ID, -1)
                WindowClient.enqueue(complete) { service, _ ->
                    if (display < 0) service.destroyAllWindows() else service.destroyWindow(display)
                }
            }
            ACTION_OPEN_WINDOW -> runCatching { launch(intent, complete) }.onFailure { complete() }
            else -> complete()
        }
        return START_NOT_STICKY
    }

    private fun launch(input: Intent, done: () -> Unit) {
        val requested = input.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
            ?: input.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.component
        val task = input.getIntExtra(EXTRA_TASK_ID, -1)
        val profile = input.getIntExtra(Intent.EXTRA_USER, 0)
        if (profile < 0 || (requested == null && task <= 0)) return done()
        val mini = input.getBooleanExtra(EXTRA_MINI_MODE, false)
        val x = input.getIntExtra(EXTRA_ANCHOR_X, -1)
        val y = input.getIntExtra(EXTRA_ANCHOR_Y, -1)
        val wide = if (input.hasExtra(EXTRA_PREFER_LANDSCAPE))
            input.getBooleanExtra(EXTRA_PREFER_LANDSCAPE, false) else null
        WindowClient.enqueue(done) { remote, settings ->
            val app = if (requested != null) {
                launchableComponent(requested, profile, task > 0) ?: return@enqueue
            } else {
                // Task-only requests are restricted to the current user.
                if (profile != android.os.Process.myUserHandle().profileId()) return@enqueue
                null
            }
            with(settings) {
                when {
                    mini -> remote.createMiniWindow(app, profile, task, dpi, portrait, landscape,
                        miniature, dim, manualRotation)
                    wide != null -> remote.launchFromSwipeGesture(app, profile, task, x, y, wide)
                    else -> remote.createWindow(app, profile, task, dpi, portrait, landscape,
                        miniature, dim, manualRotation, x, y)
                }
            }
        }
    }
}
