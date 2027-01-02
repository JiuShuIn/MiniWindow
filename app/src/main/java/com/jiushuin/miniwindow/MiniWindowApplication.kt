package com.jiushuin.miniwindow

import android.app.Application
import android.content.SharedPreferences
import android.os.Handler
import androidx.lifecycle.MutableLiveData
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.update.AppUpdateManager
import com.jiushuin.miniwindow.update.RemoteNoticeManager

class MiniWindowApplication : Application() {
    companion object {
        lateinit var instance: MiniWindowApplication
            private set
    }

    val isRunning = MutableLiveData(false)
    val settings by lazy { getSharedPreferences(PrefKeys.PREFS_NAME, MODE_PRIVATE) }
    private val main by lazy { Handler(mainLooper) }
    private val sync = Runnable { WindowClient.synchronize() }
    private val observeSettings = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in PrefKeys.WINDOW_CONFIG_KEYS) syncConfigToService()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings.registerOnSharedPreferenceChangeListener(observeSettings)
        WindowClient.initialize(this)
        AppUpdateManager.initialize(this)
        RemoteNoticeManager.initialize(this)
    }

    fun syncConfigToService() {
        WindowClient.invalidateSettings()
        if (!main.hasCallbacks(sync)) main.post(sync)
    }

    fun recheckConnection(): Boolean {
        WindowClient.refresh()
        return isRunning.value == true
    }
}
