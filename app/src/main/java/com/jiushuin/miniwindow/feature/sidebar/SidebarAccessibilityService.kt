package com.jiushuin.miniwindow.feature.sidebar

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.edit
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.feature.sidebar.SidebarController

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
