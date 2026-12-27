package com.jiushuin.miniwindow.feature.sidebar

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.edit
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService
import com.jiushuin.miniwindow.platform.PermissionUtils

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
