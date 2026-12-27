package com.jiushuin.miniwindow.host.runtime

import android.hardware.display.DisplayManager
import android.view.Display
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.host.window.WindowScene

/** One display observer including prewarmed windows, removed with the last scene. */
internal object ScreenMonitor : DisplayManager.DisplayListener {
    private val clients = mutableSetOf<WindowScene>()
    private var rotation = -1
    var width = 0
        private set

    fun watch(scene: WindowScene) {
        if (!clients.add(scene) || clients.size != 1) return
        val manager = AndroidHost.displayManager
        manager.registerDisplayListener(this, mainHandler)
        rotation = manager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: -1
        updateWidth()
    }

    fun unwatch(scene: WindowScene) {
        if (clients.remove(scene) && clients.isEmpty()) {
            runCatching { AndroidHost.displayManager.unregisterDisplayListener(this) }
        }
    }

    fun applyOptions(value: WindowOptions, reset: Boolean) {
        clients.toList().forEach { it.applyRuntimeConfig(value, reset) }
    }

    private fun updateWidth() {
        width = runCatching { AndroidHost.windowManager.maximumWindowMetrics.bounds.width() }
            .getOrElse { AndroidHost.systemUiContext.resources.displayMetrics.widthPixels }
    }

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY || clients.isEmpty()) return
        val next = AndroidHost.displayManager.getDisplay(displayId)?.rotation ?: return
        if (next == rotation) return
        rotation = next
        updateWidth()
        clients.toList().forEach { it.screenTurned(next) }
        HiddenDock.onHiddenDockScreenOrientationChanged()
    }

    override fun onDisplayAdded(displayId: Int) = Unit
    override fun onDisplayRemoved(displayId: Int) {
        if (displayId <= 0) return
        clients.firstOrNull { it.displayId == displayId }?.realDestroy()
    }
}
