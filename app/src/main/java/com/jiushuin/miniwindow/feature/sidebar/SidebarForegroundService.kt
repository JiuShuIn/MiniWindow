package com.jiushuin.miniwindow.feature.sidebar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import android.os.IBinder
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.feature.sidebar.SidebarController
import com.jiushuin.miniwindow.feature.sidebar.PickerEntryActivity

/** Owns the sidebar only while foreground notification mode is selected. */
class SidebarForegroundService : Service() {
    private var sidebar: SidebarController? = null

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences(PrefKeys.PREFS_NAME, MODE_PRIVATE)
        if (prefs.getInt(PrefKeys.KEEPALIVE_MODE, SidebarAccessibilityService.MODE_ID) != MODE_ID) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (sidebar == null) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,
                getString(R.string.sidebar_service_channel), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 0, Intent(this, PickerEntryActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setContentIntent(open)
                .setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.miniwindow_notification_large))
                .setSmallIcon(R.drawable.ic_miniwindow_tile)
                .setContentTitle(getString(R.string.sidebar_service_title))
                .setContentText(getString(R.string.sidebar_service_subtitle))
                .setOngoing(true)
                .build().apply { this.flags = this.flags or Notification.FLAG_NO_CLEAR }
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else startForeground(NOTIFICATION_ID, notification)
            sidebar = SidebarController(this).also { it.start() }
            isRunning = true
        }
        if (intent?.action == ACTION_OPEN) sidebar?.showPicker()
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        sidebar?.close()
        sidebar = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "miniwindow_foreground"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_OPEN = BuildConfig.APPLICATION_ID + ".action.OPEN_PICKER"
        const val MODE_ID = 1
        var isRunning = false
            private set
    }
}
