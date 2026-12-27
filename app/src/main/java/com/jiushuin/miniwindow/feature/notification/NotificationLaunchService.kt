package com.jiushuin.miniwindow.feature.notification

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.IBinder
import android.os.UserManager
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.ipc.WindowCommandService
import com.jiushuin.miniwindow.platform.profileId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Resolve the requested package in the notification's profile, without scanning every app. */
class NotificationLaunchService : Service() {
    private val scope = MainScope()
    private var pending: Job? = null
    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pkg = intent?.getStringExtra("package")
        val tag = intent?.identifier
        val id = intent?.getIntExtra("user", 0) ?: 0
        // Separate notification actions must not cancel each other's launches.
        val earlier = pending
        pending = scope.launch {
            try {
                earlier?.join()
                if (pkg.isNullOrBlank()) return@launch
                val target = withContext(Dispatchers.IO) {
                    val profile = getSystemService(UserManager::class.java).userProfiles
                        .firstOrNull { it.profileId() == id } ?: return@withContext null
                    getSystemService(LauncherApps::class.java).getActivityList(pkg, profile)
                        .firstOrNull()?.componentName
                } ?: return@launch
                WindowClient.collapseStatusBarPanel()
                startService(Intent(this@NotificationLaunchService, WindowCommandService::class.java)
                    .setAction(WindowCommandService.ACTION_OPEN_WINDOW)
                    .putExtra(Intent.EXTRA_USER, id)
                    .putExtra(Intent.EXTRA_COMPONENT_NAME, target))
                getSystemService(NotificationManager::class.java).cancel(tag, NotificationBridgeService.NOTIFICATION_ID)
            } catch (e: RuntimeException) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("MiniWindow", "Unable to launch notification target", e)
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
