package com.jiushuin.miniwindow.platform

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.notification.NotificationBridgeService

object PermissionUtils {
    fun isAccessibilitySettingsOn(context: Context): Boolean {
        val accessibility = context.getSystemService(AccessibilityManager::class.java) ?: return false
        val target = ComponentName(context, SidebarAccessibilityService::class.java)
        return accessibility.isEnabled && accessibility.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        ).any { ComponentName.unflattenFromString(it.id) == target }
    }

    fun checkOverlayPermission(context: Context) = Settings.canDrawOverlays(context)

    fun checkNotificationListenerPermission(context: Context) =
        context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(ComponentName(context, NotificationBridgeService::class.java)) == true

    fun checkPostNotificationPermission(activity: Activity) {
        val name = Manifest.permission.POST_NOTIFICATIONS
        if (activity.checkSelfPermission(name) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(name), 100)
        }
    }
}
