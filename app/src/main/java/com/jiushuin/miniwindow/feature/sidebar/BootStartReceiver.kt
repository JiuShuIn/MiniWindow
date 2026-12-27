package com.jiushuin.miniwindow.feature.sidebar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService

class BootStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val mode = MiniWindowApplication.instance.settings.getInt(PrefKeys.KEEPALIVE_MODE, -1)
        if (mode != SidebarForegroundService.MODE_ID || SidebarForegroundService.isRunning) return
        runCatching { context.startForegroundService(Intent(context, SidebarForegroundService::class.java)) }
    }
}
