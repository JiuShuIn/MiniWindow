package com.jiushuin.miniwindow.host.hook

import android.util.Log
import com.jiushuin.miniwindow.BuildConfig
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object HostLog {
    private const val TAG = "MiniWindow"

    fun d(message: String, cause: Throwable? = null) {
        if (BuildConfig.DEBUG) Log.d(TAG, message, cause)
    }
    fun i(message: String, cause: Throwable? = null) { Log.i(TAG, message, cause) }
    fun w(message: String, cause: Throwable? = null) { Log.w(TAG, message, cause) }
    fun e(message: String, cause: Throwable? = null) { Log.e(TAG, message, cause) }
}

internal lateinit var processLoader: ClassLoader

internal fun loadClass(name: String): Class<*> = XposedHelpers.findClass(name, processLoader)

internal fun methods(type: Class<*>, name: String, count: Int? = null) =
    type.declaredMethods.filter {
        it.name == name && !Modifier.isAbstract(it.modifiers) && !it.isBridge &&
            (count == null || it.parameterCount == count)
    }

internal typealias Call = XC_MethodHook.MethodHookParam

internal class Observer : XC_MethodHook() {
    private var enter: ((Call) -> Unit)? = null
    private var exit: ((Call) -> Unit)? = null
    private var alwaysRunExit = false
    private var reported = false

    fun before(callback: (Call) -> Unit) { enter = callback }
    fun after(callback: (Call) -> Unit) { exit = callback }
    fun onExit(callback: (Call) -> Unit) {
        alwaysRunExit = true
        exit = callback
    }

    override fun beforeHookedMethod(param: Call) = invoke(enter, param)
    override fun afterHookedMethod(param: Call) {
        if (alwaysRunExit || !param.hasThrowable()) invoke(exit, param)
    }

    private fun invoke(callback: ((Call) -> Unit)?, param: Call) {
        if (callback == null) return
        try {
            callback(param)
        } catch (failure: Throwable) {
            if (!reported) {
                reported = true
                HostLog.w("Unsupported platform callback ${param.method.name}", failure)
            }
        }
    }
}

internal fun Member.observe(setup: Observer.() -> Unit): XC_MethodHook.Unhook =
    XposedBridge.hookMethod(this, Observer().apply(setup))

internal fun List<Method>.observeAll(setup: Observer.() -> Unit) =
    map { it.observe(setup) }

internal inline fun install(part: String, action: () -> Unit) {
    runCatching { action() }.onFailure { HostLog.e("MiniWindow could not install $part", it) }
}
