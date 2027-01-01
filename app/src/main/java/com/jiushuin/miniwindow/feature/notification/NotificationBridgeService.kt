package com.jiushuin.miniwindow.feature.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.IBinder
import android.os.LocaleList
import android.os.SystemClock
import android.util.LruCache
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.graphics.createBitmap
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.data.AppSelectionDatabase
import com.jiushuin.miniwindow.ipc.DispatchResult
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.platform.profileId
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/** Bridges selected app notifications to add a MiniWindow launch action. */
class NotificationBridgeService : NotificationListenerService(),
    SharedPreferences.OnSharedPreferenceChangeListener {
    private val scope = MainScope()
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val preferences by lazy { getSharedPreferences(PrefKeys.PREFS_NAME, MODE_PRIVATE) }
    private var observation: Job? = null
    private var channelLocales: LocaleList? = null
    private var packages = emptyMap<String, Int>()
    private var lastKey: String? = null
    private var lastTime = -1L

    // At most 12 × 96 × 96 × 4 bytes. Never retain user images, URI icons or notification text.
    private data class IconKey(val pkg: String, val profile: Int, val size: Int, val resource: String)
    private data class CachedIcon(val icon: Icon, val expiresAt: Long)
    private val smallIcons = LruCache<IconKey, CachedIcon>(12)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        smallIcons.evictAll()
        if (observation != null && channelLocales != newConfig.locales) {
            runCatching { updateNotificationChannel() }
                .onFailure { channelLocales = null }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        preferences.registerOnSharedPreferenceChangeListener(this)
        refresh()
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        if (key == PrefKeys.NOTIFICATION_BRIDGE_ENABLED || key == null) refresh()
    }

    private fun updateNotificationChannel() {
        channelLocales = resources.configuration.locales
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_bridge_channel),
                NotificationManager.IMPORTANCE_HIGH
            )
        )
    }

    private fun refresh() {
        disconnect()
        if (!preferences.getBoolean(PrefKeys.NOTIFICATION_BRIDGE_ENABLED, false)) return
        updateNotificationChannel()
        observation = scope.launch {
            AppSelectionDatabase.open(this@NotificationBridgeService).selections().observeNotifications()
                .collect { rows -> packages = rows.associate { it.packageName to it.userId } }
        }
    }

    private fun disconnect() {
        observation?.cancel()
        observation = null
        channelLocales = null
        packages = emptyMap()
        smallIcons.evictAll()
        lastKey = null
    }

    override fun onListenerDisconnected() {
        preferences.unregisterOnSharedPreferenceChangeListener(this)
        disconnect()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        preferences.unregisterOnSharedPreferenceChangeListener(this)
        disconnect()
        scope.cancel()
        super.onDestroy()
    }

    private fun smallIcon(pkg: String, profile: Int, source: Icon, size: Int): Icon {
        if (source.type != Icon.TYPE_RESOURCE) return resolveBridgedIcon(pkg, source, size)
        // Resource icon descriptions include the package, resource ID and any tint.
        val key = IconKey(pkg, profile, size, source.toString())
        val now = SystemClock.uptimeMillis()
        smallIcons.get(key)?.takeIf { it.expiresAt > now }?.let { return it.icon }
        val result = resolveBridgedIcon(pkg, source, size)
        if (result !== source) smallIcons.put(key, CachedIcon(result, now + 30_000L))
        return result
    }

    private fun resolveBridgedIcon(sourcePackage: String, icon: Icon, targetSizePx: Int): Icon {
        if (icon.type == Icon.TYPE_BITMAP ||
            icon.type == Icon.TYPE_ADAPTIVE_BITMAP ||
            icon.type == Icon.TYPE_DATA
        ) {
            return icon
        }
        return runCatching {
            val drawable = runCatching {
                val pkgContext = createPackageContext(sourcePackage, 0)
                icon.loadDrawable(pkgContext)
            }.getOrNull() ?: run {
                if (icon.type != Icon.TYPE_RESOURCE || icon.resId == 0) return icon
                val res = packageManager.getResourcesForApplication(sourcePackage)
                res.getDrawable(icon.resId, null)
            } ?: return icon

            val size = targetSizePx.coerceAtLeast(1)
            val intrinsicW = drawable.intrinsicWidth
            val intrinsicH = drawable.intrinsicHeight
            val drawW: Int
            val drawH: Int
            if (intrinsicW > 0 && intrinsicH > 0) {
                val scale = size.toFloat() / max(intrinsicW, intrinsicH).toFloat()
                drawW = (intrinsicW * scale).roundToInt().coerceIn(1, size)
                drawH = (intrinsicH * scale).roundToInt().coerceIn(1, size)
            } else {
                drawW = size
                drawH = size
            }
            val left = (size - drawW) / 2
            val top = (size - drawH) / 2
            val bitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(left, top, left + drawW, top + drawH)
            drawable.draw(canvas)
            Icon.createWithBitmap(bitmap)
        }.getOrDefault(icon)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val profile = packages[sbn.packageName] ?: return
        if (profile != sbn.user.profileId()) return
        if (!sbn.isClearable || (lastKey == sbn.key && lastTime == sbn.postTime)) return
        val original = sbn.notification
        val open = original.contentIntent ?: return
        if (!open.isActivity || original.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val icon = original.smallIcon ?: return
        // Leave the original intact if the replacement cannot be posted.
        runCatching {
            val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return
            if (channel.importance == NotificationManager.IMPORTANCE_NONE || !manager.areNotificationsEnabled()) return
            val density = resources.displayMetrics.density
            val smallIconPx = (24f * density).roundToInt().coerceIn(48, 96)
            val largeIconPx = (48f * density).roundToInt().coerceIn(96, 192)
            val bridgedSmallIcon = smallIcon(sbn.packageName, profile, icon, smallIconPx)
            val bridgedLargeIcon = original.getLargeIcon()?.let { resolveBridgedIcon(sbn.packageName, it, largeIconPx) }
            val sourcePreferSmall = original.extras.getBoolean(EXTRA_ANDROID_PREFER_SMALL_ICON, false)

            val replacement = Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(original.extras.getCharSequence(Notification.EXTRA_TITLE))
                .setContentText(original.extras.getCharSequence(Notification.EXTRA_TEXT))
                .setSmallIcon(bridgedSmallIcon)
                .setColor(original.color)
                .setWhen(original.`when`)
                .setShowWhen(original.extras.getBoolean(Notification.EXTRA_SHOW_WHEN, true))
                .setVisibility(original.visibility)
                .setOnlyAlertOnce(original.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
                .setAutoCancel(true)
                .setContentIntent(open)
            original.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.let { replacement.setSubText(it) }
            original.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.let {
                replacement.setStyle(Notification.BigTextStyle().bigText(it))
            }
            bridgedLargeIcon?.let { replacement.setLargeIcon(it) }
            replacement.addExtras(
                Bundle().apply {
                    // Fallback for Android 16 when SystemUI hook is unavailable: render bridged smallIcon
                    // instead of MiniWindow's app icon.
                    putBoolean(EXTRA_ANDROID_PREFER_SMALL_ICON, true)
                    putString(EXTRA_SOURCE_PACKAGE, sbn.packageName)
                    putInt(EXTRA_SOURCE_USER, profile)
                    putBoolean(EXTRA_SOURCE_PREFER_SMALL_ICON, sourcePreferSmall)
                }
            )
            // PendingIntent identity excludes Extras. The tag also scopes updates and
            // action dismissal to this conversation and Android user.
            val intent = Intent(this, NotificationLaunchService::class.java)
                .setIdentifier(sbn.key)
                .putExtra("package", sbn.packageName)
                .putExtra("user", profile)
            val action = PendingIntent.getService(
                this,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            replacement.addAction(
                Notification.Action.Builder(bridgedSmallIcon, getString(R.string.notification_open_window), action).build()
            )
            // Reusing each action preserves the source PendingIntent, inline replies,
            // semantic action and lock-screen authentication requirements.
            original.actions?.forEach { replacement.addAction(it) }
            if (original.timeoutAfter > 0L) {
                // Delayed listener delivery must not extend or revive a timed notification.
                val elapsed = (System.currentTimeMillis() - sbn.postTime).coerceAtLeast(0L)
                if (elapsed >= original.timeoutAfter) return
                replacement.setTimeoutAfter(original.timeoutAfter - elapsed)
            }
            manager.notify(sbn.key, NOTIFICATION_ID, replacement.build())
            lastKey = sbn.key
            lastTime = sbn.postTime
            cancelNotification(sbn.key)
        }.onFailure { android.util.Log.w("MiniWindow", "Notification update failed", it) }
    }

    companion object {
        const val CHANNEL_ID = "miniwindow_notification"
        const val NOTIFICATION_ID = 1002
        const val EXTRA_SOURCE_PACKAGE = "miniwindow.bridge.source_package"
        const val EXTRA_SOURCE_USER = "miniwindow.bridge.source_user"
        const val EXTRA_SOURCE_PREFER_SMALL_ICON = "miniwindow.bridge.source_prefer_small_icon"
        private const val EXTRA_ANDROID_PREFER_SMALL_ICON = "android.app.preferSmallIcon"
    }
}

/** WindowClient resolves the package in the source profile and serializes notification taps. */
class NotificationLaunchService : Service() {
    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pkg = intent?.getStringExtra("package")
        val tag = intent?.identifier
        val user = intent?.getIntExtra("user", 0) ?: 0
        WindowClient.openWindow(pkg.orEmpty(), user) { result ->
            try {
                if (result == DispatchResult.SENT) {
                    getSystemService(NotificationManager::class.java)
                        .cancel(tag, NotificationBridgeService.NOTIFICATION_ID)
                }
            } finally {
                stopSelfResult(startId)
            }
        }
        return START_NOT_STICKY
    }
}
