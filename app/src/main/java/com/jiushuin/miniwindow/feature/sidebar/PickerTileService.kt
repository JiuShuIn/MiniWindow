package com.jiushuin.miniwindow.feature.sidebar

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import com.jiushuin.miniwindow.feature.sidebar.PickerEntryActivity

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
