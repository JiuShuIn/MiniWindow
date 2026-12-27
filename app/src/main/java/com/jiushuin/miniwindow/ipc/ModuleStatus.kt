package com.jiushuin.miniwindow.ipc

/** Hooked to return true when the Xposed module is active in the app process. */
object ModuleStatus {
    @JvmStatic fun active(): Boolean = false
}
