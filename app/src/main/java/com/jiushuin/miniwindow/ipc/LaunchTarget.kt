package com.jiushuin.miniwindow.ipc

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserManager
import com.jiushuin.miniwindow.platform.profileId

/**
 * External shortcuts go through ordinary app visibility. A recent task can name
 * a private detail activity, but a fresh start must use its public front door.
 * Called on the client queue, never on the touch thread.
 */
internal fun Context.launchableComponent(
    requested: ComponentName, user: Int, recent: Boolean
): ComponentName? {
    if (requested.packageName.isBlank() || requested.className.isBlank() || user < 0) return null
    val profile = getSystemService(UserManager::class.java).userProfiles
        .firstOrNull { it.profileId() == user } ?: return null
    if (profile == Process.myUserHandle()) {
        val info = runCatching {
            packageManager.getActivityInfo(requested, PackageManager.ComponentInfoFlags.of(0L))
        }.getOrNull()
        if (info != null && info.enabled && info.applicationInfo.enabled && info.exported &&
            info.permission.isNullOrEmpty()) return requested
    }
    val candidates = runCatching {
        getSystemService(LauncherApps::class.java).getActivityList(requested.packageName, profile)
    }.getOrNull() ?: return null
    if (candidates.any { it.componentName == requested }) return requested
    return if (recent) candidates.firstOrNull()?.componentName else null
}
