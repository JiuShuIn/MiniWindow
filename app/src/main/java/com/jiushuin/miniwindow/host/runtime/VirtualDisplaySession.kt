package com.jiushuin.miniwindow.host.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Insets
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.view.Display
import android.view.Surface
import android.view.WindowInsets
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.hook.loadClass
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Exclusively owns the producer surface and virtual display. TextureView owns the consumer. */
internal class VirtualDisplaySession(private val context: Context = AndroidHostServices.systemContext) {
    private val system = android.os.Process.myUid() == android.os.Process.SYSTEM_UID
    private data class Size(val width: Int, val height: Int, val density: Int)
    private var size: Size? = null
    private var display: VirtualDisplay? = null
    private var producer: Surface? = null
    @Volatile private var pending: Opening? = null
    val connecting get() = pending != null
    private var previousOutput: Surface? = null
    private var removeInsets: (() -> Unit)? = null
    var providesStatusInset = false
        private set
    val attached get() = display != null
    private val copy = WindowFrameCapture()
    val capturing get() = copy.waiting

    fun capture(width: Int, height: Int, ready: (Bitmap?) -> Unit) {
        val current = size ?: return ready(null)
        copy.take(producer, minOf(width, current.width), minOf(height, current.height), ready)
    }
    fun cancelCapture() = copy.cancel()

    // Build the producer wrapper while the view still owns a live texture. The worker
    // only touches its own Surface and display, never the view or the live session.
    fun connectAsync(
        texture: SurfaceTexture, width: Int, height: Int, density: Int,
        ready: (Result<Int>) -> Unit,
    ) {
        check(!connecting && !attached)
        require(width > 0 && height > 0 && density > 0)
        val job = Opening(Surface(texture), Size(width, height, density), ready)
        pending = job
        try {
            displayWorker.execute(job)
        } catch (error: RuntimeException) {
            pending = null
            job.output.release()
            throw error
        }
    }

    private inner class Opening(
        val output: Surface, val requested: Size, val ready: (Result<Int>) -> Unit,
    ) : Runnable {
        override fun run() {
            if (pending !== this) return output.release()
            val result = runCatching { createDisplay(output, requested, 0f) }
            if (pending !== this || !mainHandler.post { publish(result) }) discard(result.getOrNull(), output)
        }

        private fun publish(result: Result<VirtualDisplay>) {
            if (pending !== this) {
                displayWorker.execute { discard(result.getOrNull(), output) }
                return
            }
            pending = null
            val accepted = result.mapCatching { owned ->
                check(owned.display.isValid && output.isValid)
                adopt(owned, output, requested)
            }
            if (accepted.isFailure) discard(result.getOrNull(), output)
            ready(accepted)
        }
    }

    private fun adopt(owned: VirtualDisplay, output: Surface, requested: Size): Int {
        val id = owned.display.displayId
        display = owned
        producer = output
        size = requested
        return id
    }

    fun connect(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
        density: Int,
        minRefreshRateHz: Float = 0f,
    ): Int {
        check(!connecting && !attached)
        require(width > 0 && height > 0 && density > 0)
        val requested = Size(width, height, density)
        val output = Surface(texture)
        return try {
            adopt(createDisplay(output, requested, minRefreshRateHz), output, requested)
        } catch (failed: Throwable) {
            output.release()
            throw failed
        }
    }

    @SuppressLint("WrongConstant")
    private fun createDisplay(output: Surface, requested: Size, minRefreshRateHz: Float): VirtualDisplay {
        val (width, height, density) = requested
        val screens = context.getSystemService(DisplayManager::class.java)
        val name = "MiniWindow-" + android.os.SystemClock.elapsedRealtimeNanos()
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            (if (system) 1 shl 10 else 0) // TRUSTED is reserved for the system host
        var created: VirtualDisplay? = null
        try {
            // Bind at creation to avoid a second display change before the first task.
            // The normal unbound path remains available for incompatible ROMs.
            val bound = hostTrace("MiniWindow.createDisplay") {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 34) {
                        val spec = VirtualDisplayConfig.Builder(name, width, height, density)
                            .setFlags(flags).setSurface(output)
                        val hz = requestedRate(screens, minRefreshRateHz)
                        if (hz > 60.5f) spec.setRequestedRefreshRate(hz)
                        screens.createVirtualDisplay(spec.build())
                    } else screens.createVirtualDisplay(name, width, height, density, output, flags)
                }.getOrNull()
            }
            val owned = bound ?: checkNotNull(screens.createVirtualDisplay(name, width, height, density, null, flags))
            created = owned
            val id = owned.display.displayId
            check(id > Display.DEFAULT_DISPLAY)
            if (system) runCatching {
                XposedHelpers.callMethod(AndroidHostServices.windowManager, "setDisplayImePolicy", id, 1)
            }.onFailure { HostLog.w("IME fallback unavailable for display $id", it) }
            if (bound == null) owned.surface = output
            return owned
        } catch (failed: Throwable) {
            runCatching { created?.release() }
            throw failed
        }
    }

    // VirtualDisplay has no live mode setter. Reserve the same-resolution ceiling
    // once, so a 60 Hz idle mode at creation does not pin a later 120 Hz gesture.
    // The compositor chooses the actual cadence. Never rebuild a live display.
    private fun requestedRate(screens: DisplayManager, minimum: Float): Float {
        val primary = screens.getDisplay(Display.DEFAULT_DISPLAY) ?: return 0f
        val mode = primary.mode
        if (context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return 0f
        var ceiling = mode.refreshRate
        for (candidate in primary.supportedModes) {
            if (candidate.physicalWidth == mode.physicalWidth && candidate.physicalHeight == mode.physicalHeight) {
                ceiling = maxOf(ceiling, candidate.refreshRate)
            }
        }
        return if (minimum > 0f) minimum.coerceIn(mode.refreshRate, ceiling) else ceiling
    }

    fun resize(width: Int, height: Int, density: Int) {
        val owned = display ?: return
        if (size == null || width <= 0 || height <= 0 || density <= 0) return
        val next = Size(width, height, density)
        if (next == size) return
        runCatching {
            owned.resize(width, height, density)
            if (width != size?.width || height != size?.height) clearInsets()
            size = next
        }.onFailure { HostLog.w("MiniWindow display resize failed", it) }
    }

    // The cutout moves to a side before the task returns to a landscape display.
    // Keep its type separate from the status bar so edge-to-edge apps can ignore it.
    private fun landscapeCutout(turn: Int): Insets = runCatching {
        val safe = AndroidHostServices.windowManager.maximumWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout())
        when (turn) {
            90 -> Insets.of(safe.top, 0, safe.bottom, 0)
            -90 -> Insets.of(safe.bottom, 0, safe.top, 0)
            else -> Insets.of(safe.left, 0, safe.right, 0)
        }
    }.getOrDefault(Insets.NONE)

    // Let the app decide whether it needs the same safe edge as its preview.
    // An edge-to-edge layout can draw right through it. No status bar or
    // change of display density is required for the compact task.
    fun alignLandscapeCutout() {
        val current = size ?: return
        val id = display?.display?.displayId ?: return
        if (!system || current.width <= current.height) return
        provideInsets(id, current.width, current.height, 0, landscapeCutout(0))
    }

    // These sources belong only to the temporary display area. Never attach
    // them to the task, which would carry them back to the primary display.
    private fun provideInsets(id: Int, width: Int, height: Int, top: Int, sides: Insets) {
        if (!system || id <= Display.DEFAULT_DISPLAY || Build.VERSION.SDK_INT < 34) return
        if (top == 0 && sides == Insets.NONE) return
        runCatching {
            val methods = localInsets ?: return
            val wm = AndroidHostServices.iWindowManager
            val lock = XposedHelpers.getObjectField(wm, "mGlobalLock")
            val removals = ArrayList<() -> Unit>(3)
            synchronized(lock) {
                val root = XposedHelpers.getObjectField(wm, "mRoot")
                val dc = XposedHelpers.callMethod(root, "getDisplayContent", id) ?: return
                val area = XposedHelpers.callMethod(dc, "getDefaultTaskDisplayArea") ?: return
                fun add(type: Int, frame: Rect) {
                    val owner = Binder()
                    val provider = providerConstructor.newInstance(owner, 0, type)
                    XposedHelpers.callMethod(provider, "setSource", arbitraryRectangle)
                    XposedHelpers.callMethod(provider, "setArbitraryRectangle", frame)
                    removals.add(methods.attach(area, provider, owner))
                }
                removeInsets = {
                    synchronized(lock) {
                        for (remove in removals) runCatching(remove)
                    }
                }
                if (top > 0) {
                    add(WindowInsets.Type.statusBars(), Rect(0, 0, width, top))
                    providesStatusInset = true
                }
                if (sides.left in 1 until width) add(WindowInsets.Type.displayCutout(), Rect(0, 0, sides.left, height))
                if (sides.right in 1 until width) add(WindowInsets.Type.displayCutout(), Rect(width - sides.right, 0, width, height))
            }
        }.onFailure {
            // A ROM can support local status bars but reject a cutout. Keep
            // already registered sources until stopOutputAfterMove or release.
            if (!reportedFallback) {
                reportedFallback = true
                HostLog.w("Fullscreen inset unavailable", it)
            }
        }
    }

    private fun clearInsets() {
        providesStatusInset = false
        val remove = removeInsets ?: return
        removeInsets = null
        remove()
    }

    /**
     * Redirect the same virtual display once, on a committed fullscreen exit.
     * The old TextureView keeps its last GPU buffer while the task relayouts.
     * No extra display, task launch, or synchronous screenshot is needed.
     */
    fun prepareFullscreen(
        texture: WindowSurfaceTexture, width: Int, height: Int, density: Int, top: Int, wideTurn: Int?,
    ): Boolean {
        val owned = display ?: return false
        val previous = producer ?: return false
        val current = size ?: return false
        if (previousOutput != null || width <= 0 || height <= 0 || density <= 0) return false
        val sides = if (system && wideTurn != null) landscapeCutout(wideTurn) else Insets.NONE
        if (top == 0 && sides == Insets.NONE && removeInsets == null && current == Size(width, height, density)) return false
        cancelCapture()
        val output = runCatching { Surface(texture) }.getOrNull() ?: return false
        return try {
            owned.surface = output
            clearInsets()
            provideInsets(owned.display.displayId, width, height + top, top, sides)
            val outputHeight = if (providesStatusInset) height + top else height
            texture.applyFixedSize(width, outputHeight)
            owned.resize(width, outputHeight, density)
            previousOutput = previous
            producer = output
            size = Size(width, outputHeight, density)
            true
        } catch (failure: RuntimeException) {
            clearInsets()
            runCatching { owned.surface = previous }
            output.release()
            false
        }
    }

    /** Stop sending frames to a held texture only after the task has left its display. */
    fun stopOutputAfterMove() {
        val owned = display ?: return
        cancelCapture()
        size = null
        runCatching { if (owned.surface != null) owned.surface = null }
        clearInsets()
    }

    fun release(prewarmOnly: Boolean = false) {
        pending?.let { job ->
            pending = null
            // A running job checks its identity before publishing, even after a reopen.
            if (displayWorker.remove(job)) job.output.release()
        }
        val owned = display ?: return
        stopOutputAfterMove()
        val output = producer
        val oldOutput = previousOutput
        previousOutput = null
        display = null
        producer = null
        // A cancelled prewarm never moved a task off the primary display.
        val repairPrimary = system && !prewarmOnly
        if (repairPrimary) runCatching { SystemTaskController.requestWmsTraversal() }
        // Wait for the previous WM surface transaction to settle before dropping its output.
        mainHandler.postDelayed({
            displayWorker.execute {
                runCatching { owned.release() }
                runCatching { output?.release() }
                runCatching { oldOutput?.release() }
                if (repairPrimary) {
                    mainHandler.removeCallbacks(reconcile)
                    mainHandler.postDelayed(reconcile, 160L)
                }
            }
        }, 120L)
    }

    private companion object {
        // Serialize display creation without competing with a slow task screenshot.
        // The worker exits when idle. No permanently running thread or polling.
        private val displayWorker = ThreadPoolExecutor(
            0, 1, 10L, TimeUnit.SECONDS, LinkedBlockingQueue()
        ) { work -> Thread(work, "MiniWindow-Display").apply { isDaemon = true } }

        private fun discard(owned: VirtualDisplay?, output: Surface) {
            runCatching { owned?.release() }
            output.release()
        }

        private val reconcile = Runnable { SystemTaskController.verifyDefaultDisplayInputClean() }
        private var reportedFallback = false
        private val providerType by lazy { loadClass("android.view.InsetsFrameProvider") }
        private val providerConstructor by lazy {
            providerType.getDeclaredConstructor(Any::class.java, Integer.TYPE, Integer.TYPE)
                .apply { isAccessible = true }
        }
        private val localInsets by lazy {
            runCatching {
                LocalInsetsMethods(loadClass("com.android.server.wm.WindowContainer"), providerType,
                    IBinder::class.java)
            }.onFailure { HostLog.w("Local status insets unavailable", it) }.getOrNull()
        }
        private val arbitraryRectangle by lazy {
            // SOURCE_ARBITRARY_RECTANGLE may have been inlined by the OS build.
            runCatching { XposedHelpers.getStaticIntField(providerType, "SOURCE_ARBITRARY_RECTANGLE") }
                .getOrDefault(3)
        }
    }
}
