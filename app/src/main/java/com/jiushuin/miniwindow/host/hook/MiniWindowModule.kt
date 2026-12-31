package com.jiushuin.miniwindow.host.hook

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.jiushuin.miniwindow.BuildConfig

internal val supportedLaunchers = setOf("com.android.launcher3", "com.google.android.apps.nexuslauncher")

class MiniWindowModule : IXposedHookLoadPackage {
    private var installed = false

    @Synchronized
    override fun handleLoadPackage(info: XC_LoadPackage.LoadPackageParam) {
        if (installed) return
        val pkg = info.packageName ?: return
        if (pkg != BuildConfig.APPLICATION_ID && pkg != "android" &&
            pkg != "com.android.systemui" && pkg !in supportedLaunchers) return
        if (pkg == "android" && info.processName != "android" && info.processName != "system_server") return
        installed = true
        processLoader = info.classLoader ?: ClassLoader.getSystemClassLoader()
        when (pkg) {
            BuildConfig.APPLICATION_ID -> install("app status") {
                XposedHelpers.findAndHookMethod("com.jiushuin.miniwindow.ipc.ModuleStatus",
                    processLoader, "active", XC_MethodReplacement.returnConstant(true))
            }
            "android" -> {
                install("service") { SystemServerHook.init() }
                install("task transitions") { TaskMigrationHook.init() }
                install("keyboard geometry") { WindowImeBridge.install() }
            }
            "com.android.systemui" -> install("navigation") { SystemUiHook.init() }
            in supportedLaunchers -> {
                install("swipe gestures") { LauncherSwipeHook.init() }
            }
        }
    }
}
