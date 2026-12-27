package com.jiushuin.miniwindow.host.hook

import android.util.Log
import com.jiushuin.miniwindow.BuildConfig

internal object HostLog {
    private const val TAG = "MiniWindow"

    fun d(message: String, cause: Throwable? = null) {
        if (BuildConfig.DEBUG) Log.d(TAG, message, cause)
    }
    fun i(message: String, cause: Throwable? = null) { Log.i(TAG, message, cause) }
    fun w(message: String, cause: Throwable? = null) { Log.w(TAG, message, cause) }
    fun e(message: String, cause: Throwable? = null) { Log.e(TAG, message, cause) }
}
