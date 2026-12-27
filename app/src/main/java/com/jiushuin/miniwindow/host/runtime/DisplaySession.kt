package com.jiushuin.miniwindow.host.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Build
import android.os.PowerManager
import android.view.Display
import android.view.Surface
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.host.hook.HostLog

/** Exclusively owns the producer surface and virtual display. TextureView owns the consumer. */
internal class DisplaySession(private val context: Context = AndroidHost.systemContext) {
    private val system = android.os.Process.myUid() == android.os.Process.SYSTEM_UID
    private data class Size(val width: Int, val height: Int, val density: Int)
    private var size: Size? = null
    private var display: VirtualDisplay? = null
    private var producer: Surface? = null
    val attached get() = display != null
    private val copy = FrameCapture()
    val capturing get() = copy.waiting

    fun capture(width: Int, height: Int, ready: (Bitmap?) -> Unit) {
        val current = size ?: return ready(null)
        copy.take(producer, minOf(width, current.width), minOf(height, current.height), ready)
    }
    fun cancelCapture() = copy.cancel()

    @SuppressLint("WrongConstant")
    fun connect(texture: SurfaceTexture, width: Int, height: Int, density: Int): Int {
        check(display == null && producer == null)
        require(width > 0 && height > 0 && density > 0)
        val screens = context.getSystemService(DisplayManager::class.java)
        val name = "MiniWindow-" + android.os.SystemClock.elapsedRealtimeNanos()
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            (if (system) 1 shl 10 else 0) // TRUSTED is reserved for the system host
        val current = if (Build.VERSION.SDK_INT >= 34) runCatching {
            val spec = VirtualDisplayConfig.Builder(name, width, height, density).setFlags(flags)
            val saver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
            // Follow the current primary mode, without forcing a physical mode or a permanent rate vote.
            val hz = screens.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.refreshRate ?: 0f
            if (saver != true && hz > 60.5f) spec.setRequestedRefreshRate(hz)
            screens.createVirtualDisplay(spec.build())
        }.getOrNull() else null
        val owned = current ?: checkNotNull(screens.createVirtualDisplay(name, width, height, density, null, flags))
        display = owned
        try {
            val id = owned.display.displayId
            check(id > Display.DEFAULT_DISPLAY)
            if (system) runCatching {
                XposedHelpers.callMethod(AndroidHost.windowManager, "setDisplayImePolicy", id, 1)
            }.onFailure { HostLog.w("IME fallback unavailable for display $id", it) }
            val output = Surface(texture)
            producer = output
            owned.surface = output
            size = Size(width, height, density)
            return id
        } catch (failed: Throwable) {
            release()
            throw failed
        }
    }

    fun resize(width: Int, height: Int, density: Int) {
        val owned = display ?: return
        if (size == null || width <= 0 || height <= 0 || density <= 0) return
        val next = Size(width, height, density)
        if (next == size) return
        runCatching {
            owned.resize(width, height, density)
            size = next
        }.onFailure { HostLog.w("MiniWindow display resize failed", it) }
    }

    /** Stop sending frames to a held texture only after the task has left its display. */
    fun stopOutputAfterMove() {
        val owned = display ?: return
        cancelCapture()
        size = null
        runCatching { if (owned.surface != null) owned.surface = null }
    }

    fun release() {
        val owned = display ?: return
        stopOutputAfterMove()
        val output = producer
        display = null
        producer = null
        if (system) runCatching { AndroidTasks.requestWmsTraversal() }
        // Wait for the previous WM surface transaction to settle before dropping its output.
        mainHandler.postDelayed({
            runCatching { owned.release() }
            runCatching { output?.release() }
            if (system) {
                mainHandler.removeCallbacks(reconcile)
                mainHandler.postDelayed(reconcile, 160L)
            }
        }, 120L)
    }

    companion object {
        private val reconcile = Runnable { AndroidTasks.verifyDefaultDisplayInputClean() }
    }
}
