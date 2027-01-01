package com.jiushuin.miniwindow.host.runtime

import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.host.window.WindowScene

/** One display observer including prewarmed windows, removed with the last scene. */
internal object DisplayChangeObserver : DisplayManager.DisplayListener {
    private val clients = mutableSetOf<WindowScene>()
    private var rotation = -1
    private val metrics = DisplayMetrics()
    private var shortSide = 0
    private var longSide = 0
    private var densityDpi = 0
    private var checkQueued = false
    private val checkMetrics = Runnable {
        checkQueued = false
        val screen = AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        if (screen != null && clients.isNotEmpty() && readMetrics(screen)) {
            width = if (portraitRotation(rotation)) shortSide else longSide
            WindowRuntime.preferredPortraitWidthPx = 0
            clients.toList().forEach { it.screenMetricsChanged() }
            HiddenDockController.onHiddenDockScreenOrientationChanged()
        }
    }

    // Compare orientation-independent dimensions. A refresh-rate event or a
    // normal quarter turn must not reset the user's size or interrupt a swipe.
    @Suppress("DEPRECATION")
    private fun readMetrics(display: Display): Boolean {
        display.getRealMetrics(metrics)
        val small = minOf(metrics.widthPixels, metrics.heightPixels)
        val large = maxOf(metrics.widthPixels, metrics.heightPixels)
        if (small <= 0 || metrics.densityDpi <= 0 ||
            (small == shortSide && large == longSide && densityDpi == metrics.densityDpi)
        ) return false
        shortSide = small
        longSide = large
        densityDpi = metrics.densityDpi
        return true
    }

    private fun scheduleMetricsCheck() {
        if (!checkQueued) checkQueued = mainHandler.post(checkMetrics)
    }
    var screenOff = false
        private set

    private fun isScreenOff(display: Display?) = when (display?.state) {
        Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND, Display.STATE_ON_SUSPEND -> true
        else -> false
    }

    var width = 0
        private set

    fun watch(scene: WindowScene) {
        if (!clients.add(scene) || clients.size != 1) return
        val manager = AndroidHostServices.displayManager
        manager.registerDisplayListener(this, mainHandler)
        val screen = manager.getDisplay(Display.DEFAULT_DISPLAY)
        rotation = screen?.rotation ?: -1
        screenOff = isScreenOff(screen)
        if (screen != null) readMetrics(screen)
        updateWidth()
    }

    fun unwatch(scene: WindowScene) {
        if (clients.remove(scene) && clients.isEmpty()) {
            mainHandler.removeCallbacks(checkMetrics)
            checkQueued = false
            runCatching { AndroidHostServices.displayManager.unregisterDisplayListener(this) }
        }
    }

    fun applyOptions(value: WindowOptions, reset: Boolean) {
        clients.toList().forEach { it.applyRuntimeConfig(value, reset) }
    }

    private fun updateWidth() {
        width = runCatching { AndroidHostServices.windowManager.maximumWindowMetrics.bounds.width() }
            .getOrElse { AndroidHostServices.systemUiContext.resources.displayMetrics.widthPixels }
    }

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY || clients.isEmpty()) return
        val display = AndroidHostServices.displayManager.getDisplay(displayId) ?: return
        val off = isScreenOff(display)
        if (screenOff != off) {
            screenOff = off
            // Clear producer caps before replaying a held frame. Batch all windows together.
            FrameRateController.reconcile(immediate = !off)
            clients.toList().forEach { it.updatePresentation() }
        }
        updateRotation(display.rotation)
        scheduleMetricsCheck()
    }

    // A display listener may still see the previous rotation during an app's
    // fixed-orientation transition. The overlay receives its actual layout
    // configuration independently. Coalesce both events for all open scenes.
    fun windowConfigured(orientation: Int, reported: Int?) {
        if (clients.isEmpty()) return
        scheduleMetricsCheck()
        val portrait = when (orientation) {
            Configuration.ORIENTATION_PORTRAIT -> true
            Configuration.ORIENTATION_LANDSCAPE -> false
            else -> return
        }
        if (portrait == portraitRotation(rotation)) return
        val next = reported?.takeIf { portraitRotation(it) == portrait }
            ?: if (portrait) Surface.ROTATION_0 else Surface.ROTATION_90
        updateRotation(next)
    }

    private fun portraitRotation(value: Int) = value == Surface.ROTATION_0 || value == Surface.ROTATION_180

    private fun updateRotation(next: Int) {
        if (next == rotation) return
        rotation = next
        updateWidth()
        clients.toList().forEach { it.screenTurned(next) }
        HiddenDockController.onHiddenDockScreenOrientationChanged()
    }

    override fun onDisplayAdded(displayId: Int) = Unit
    override fun onDisplayRemoved(displayId: Int) {
        if (displayId <= 0) return
        clients.firstOrNull { it.displayId == displayId }?.realDestroy()
    }
}
