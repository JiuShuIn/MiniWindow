package com.jiushuin.miniwindow.platform

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.LocaleManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.LocaleList
import android.os.Parcel
import android.os.UserHandle
import android.provider.Settings
import android.view.Gravity
import android.view.accessibility.AccessibilityManager
import com.jiushuin.miniwindow.feature.notification.NotificationBridgeService
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import kotlin.math.roundToInt

/** Resolve against the caller's display, including when running in the launcher. */
internal fun Context.systemDimenPx(name: String, fallbackDp: Float): Int {
    val res = resources
    val id = res.getIdentifier(name, "dimen", "android")
    return if (id > 0) res.getDimensionPixelSize(id) else (fallbackDp * res.displayMetrics.density).roundToInt()
}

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

/** Read a profile id through the public Parcelable contract, without private members. */
internal fun UserHandle.profileId(): Int {
    val parcel = Parcel.obtain()
    return try {
        writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        val id = parcel.readInt()
        if (id in 0..21474 && UserHandle.getUserHandleForUid(id * 100000) == this) id else -1
    } finally {
        parcel.recycle()
    }
}

/** The user's setting is a physical screen side. It must not flip with the text direction. */
internal fun physicalEdge(right: Boolean) = if (right) Gravity.RIGHT else Gravity.LEFT

enum class AppThemeMode(val prefValue: Int) {
    SYSTEM(0),
    DARK(1),
    LIGHT(2);

    companion object {
        fun fromPref(value: Int): AppThemeMode =
            entries.firstOrNull { it.prefValue == value } ?: SYSTEM
    }
}

enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    ZH_CN("zh-CN"),
    EN("en"),
}

object AppLocale {
    fun current(context: Context): AppLanguage {
        val locales = runCatching {
            context.getSystemService(LocaleManager::class.java)?.applicationLocales
        }.getOrNull() ?: return AppLanguage.SYSTEM
        if (locales.isEmpty) return AppLanguage.SYSTEM
        return if (locales[0]?.language.equals("zh", ignoreCase = true)) {
            AppLanguage.ZH_CN
        } else {
            AppLanguage.EN
        }
    }

    fun apply(context: Context, language: AppLanguage) {
        val manager = context.getSystemService(LocaleManager::class.java) ?: return
        manager.applicationLocales = if (language == AppLanguage.SYSTEM) {
            LocaleList.getEmptyLocaleList()
        } else {
            LocaleList.forLanguageTags(language.tag)
        }
    }
}
