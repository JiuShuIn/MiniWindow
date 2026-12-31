package com.jiushuin.miniwindow.feature.sidebar

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.LocaleList
import android.service.quicksettings.TileService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.content.edit
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.platform.PermissionUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Accessibility lifecycle service for the sidebar overlay. No window content or events are read. */
@SuppressLint("AccessibilityPolicy")
class SidebarAccessibilityService : AccessibilityService() {
    private var sidebar: SidebarController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        getSharedPreferences(PrefKeys.PREFS_NAME, MODE_PRIVATE).edit {
            putInt(PrefKeys.KEEPALIVE_MODE, MODE_ID)
        }
        stopService(Intent(this, SidebarForegroundService::class.java))
        if (sidebar == null) sidebar = SidebarController(this).also { it.start() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        sidebar?.close()
        sidebar = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        sidebar?.close()
        sidebar = null
        super.onDestroy()
    }

    companion object {
        const val MODE_ID = 0
    }
}

/** Owns the sidebar only while foreground notification mode is selected. */
class SidebarForegroundService : Service() {
    private var sidebar: SidebarController? = null
    private var notificationLocales: LocaleList? = null

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences(PrefKeys.PREFS_NAME, MODE_PRIVATE)
        if (prefs.getInt(PrefKeys.KEEPALIVE_MODE, SidebarAccessibilityService.MODE_ID) != MODE_ID) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (sidebar == null) {
            try {
                updateNotificationChannel()
                val notification = buildNotification()
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else startForeground(NOTIFICATION_ID, notification)
                sidebar = SidebarController(this)
                sidebar?.start()
                runningState.value = true
            } catch (failure: RuntimeException) {
                // Acceptance of startForegroundService does not guarantee foreground promotion.
                Log.w("MiniWindow", "Sidebar foreground startup failed", failure)
                runningState.value = false
                runCatching { sidebar?.close() }
                sidebar = null
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        if (intent?.action == ACTION_OPEN) sidebar?.showPicker()
        return START_STICKY
    }

    private fun updateNotificationChannel() {
        notificationLocales = resources.configuration.locales
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.sidebar_service_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PickerEntryActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentIntent(open)
            .setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.miniwindow_notification_large))
            .setSmallIcon(R.drawable.ic_miniwindow_tile)
            .setContentTitle(getString(R.string.sidebar_service_title))
            .setContentText(getString(R.string.sidebar_service_subtitle))
            .setOngoing(true)
            .build().apply { flags = flags or Notification.FLAG_NO_CLEAR }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The notification uses localized strings and a density-independent static icon.
        if (!isRunning || notificationLocales == newConfig.locales) return
        try {
            updateNotificationChannel()
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        } catch (failure: RuntimeException) {
            notificationLocales = null
            Log.w("MiniWindow", "Sidebar notification refresh failed", failure)
        }
    }

    override fun onDestroy() {
        runningState.value = false
        sidebar?.close()
        sidebar = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "miniwindow_foreground"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_OPEN = BuildConfig.APPLICATION_ID + ".action.OPEN_PICKER"
        const val MODE_ID = 1
        private val runningState = MutableStateFlow(false)
        internal val running = runningState.asStateFlow()
        val isRunning get() = running.value

        internal fun ensureStarted(context: Context): Boolean = isRunning || runCatching {
            context.startForegroundService(Intent(context, SidebarForegroundService::class.java)) != null
        }.getOrDefault(false)
    }
}

class BootStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val mode = MiniWindowApplication.instance.settings.getInt(PrefKeys.KEEPALIVE_MODE, -1)
        if (mode == SidebarForegroundService.MODE_ID) SidebarForegroundService.ensureStarted(context)
    }
}

/** Entry point for opening or toggling the sidebar app picker. */
class PickerEntryActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) togglePicker()
        finish()
    }

    private fun togglePicker() {
        val prefs = MiniWindowApplication.instance.settings
        if (prefs.getInt(PrefKeys.KEEPALIVE_MODE, -1) == SidebarForegroundService.MODE_ID) {
            val event = Intent(this, SidebarForegroundService::class.java)
                .setAction(SidebarForegroundService.ACTION_OPEN)
            runCatching { startForegroundService(event) }.onFailure { message(R.string.require_foreground) }
            return
        }
        if (!PermissionUtils.isAccessibilitySettingsOn(this)) return message(R.string.require_accessibility)
        val key = PrefKeys.SIDEBAR_PICKER_TOGGLE
        prefs.edit { putBoolean(key, !prefs.getBoolean(key, false)) }
    }

    private fun message(id: Int) = Toast.makeText(this, id, Toast.LENGTH_SHORT).show()
}

class PickerTileService : TileService() {
    override fun onClick() {
        val open = Intent(this, PickerEntryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        } else {
            openOnAndroid13(open)
        }
    }

    // Android 13 has only the Intent overload.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openOnAndroid13(open: Intent) = startActivityAndCollapse(open)
}
