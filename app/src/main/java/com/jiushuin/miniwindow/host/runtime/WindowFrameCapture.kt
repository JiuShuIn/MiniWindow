package com.jiushuin.miniwindow.host.runtime

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceControl
import androidx.core.graphics.createBitmap
import de.robv.android.xposed.XposedHelpers
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Both task snapshots and transient rotation/expansion previews use this short-lived worker. */
internal val previewWorker = ThreadPoolExecutor(
    0, 1, 10L, TimeUnit.SECONDS, LinkedBlockingQueue()
) { work -> Thread(work, "MiniWindow-Preview").apply { isDaemon = true } }

/** A single launch owns this request through both staging and commit. Cancellation
 * drops queued captures and releases the scene even if a platform call is in flight. */
internal class TaskPreview(
    private val task: Int,
    private val user: Int,
    private val live: Boolean,
    @Volatile private var ready: ((Bitmap?) -> Unit)?,
) : Runnable {
    fun cancel() {
        ready = null
        previewWorker.remove(this)
    }

    override fun run() {
        if (ready == null) return
        val image = hostTrace("MiniWindow.capturePreview") {
            val captured = if (live) TaskImages.captureLayer(task) else null
            captured ?: if (ready != null) TaskImages.preview(task, user) else null
        }
        mainHandler.post {
            val deliver = ready
            ready = null
            // An undelivered bitmap is our own wrapper, even for a shared snapshot.
            if (deliver != null) deliver(image) else image?.recycle()
        }
    }
}

private object TaskImages {
    private val snapshots by lazy {
        val wm = AndroidHostServices.iWindowManager
        runCatching { XposedHelpers.getObjectField(wm, "mTaskSnapshotController") }.getOrNull()
            ?: runCatching {
                val root = XposedHelpers.getObjectField(wm, "mSnapshotController")
                XposedHelpers.getObjectField(root, "mTaskSnapshotController")
            }.getOrNull()
    }

    private fun cachedSnapshot(task: Int) = runCatching {
        val source = snapshots ?: return@runCatching null
        val cache = XposedHelpers.getObjectField(source, "mCache")
        XposedHelpers.callMethod(cache, "getSnapshotInner", task)
    }.getOrNull()

    /** A cached task snapshot is immutable. The wrapper retains a reference to the shared
     * hardware buffer without a full-screen copy. The snapshot controller owns its handle. */
    fun preview(task: Int, user: Int): Bitmap? {
        if (task <= 0 || user < 0) return null
        val snapshot = cachedSnapshot(task) ?: snapshots?.let {
            runCatching { XposedHelpers.callMethod(it, "getSnapshot", task, user) }.getOrNull()
        } ?: runCatching {
            XposedHelpers.callMethod(AndroidHostServices.activityTaskManager, "getTaskSnapshot", task, false)
        }.getOrNull() ?: return null
        return runCatching {
            val buffer = (runCatching { XposedHelpers.callMethod(snapshot, "getHardwareBuffer") }.getOrNull()
                ?: XposedHelpers.getObjectField(snapshot, "mSnapshot")) as? HardwareBuffer ?: return null
            if (buffer.isClosed || buffer.usage and HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE == 0L) return null
            val space = runCatching { XposedHelpers.callMethod(snapshot, "getColorSpace") as? ColorSpace }
                .getOrNull()
            Bitmap.wrapHardwareBuffer(buffer, space)
        }.getOrNull()
    }

    private val captureLayers by lazy {
        runCatching {
            Class.forName("android.window.ScreenCaptureInternal").getMethod(
                "captureLayers", SurfaceControl::class.java, Rect::class.java, Float::class.javaPrimitiveType
            )
        }.getOrNull()
    }

    // Resolve the public framework fallback once. Some builds expose only
    // the unscaled capture path, so crop and scale setters remain optional.
    private class LayerCapture {
        private val type = Class.forName("android.window.ScreenCapture\$LayerCaptureArgs")
        private val builder = Class.forName("android.window.ScreenCapture\$LayerCaptureArgs\$Builder")
        private val create = builder.getConstructor(SurfaceControl::class.java)
        private val cropMethod = runCatching { builder.getMethod("setSourceCrop", Rect::class.java) }.getOrNull()
        private val scaleMethod = runCatching {
            builder.getMethod("setFrameScale", Float::class.javaPrimitiveType)
        }.getOrNull()
        private val build = builder.getMethod("build")
        private val capture = Class.forName("android.window.ScreenCapture").getMethod("captureLayers", type)

        fun take(layer: SurfaceControl, crop: Rect, scale: Float): Any? {
            val args = create.newInstance(layer)
            runCatching { cropMethod?.invoke(args, crop) }
            runCatching { scaleMethod?.invoke(args, scale) }
            return capture.invoke(null, build.invoke(args))
        }
    }

    private val fallback by lazy { runCatching { LayerCapture() }.getOrNull() }

    fun captureLayer(task: Int): Bitmap? {
        val layer = SystemTaskController.taskSurface(task)?.takeIf { it.isValid } ?: return null
        val bounds = runCatching { AndroidHostServices.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        val width = bounds?.width()?.takeIf { it > 0 }
            ?: AndroidHostServices.systemUiContext.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val height = bounds?.height()?.takeIf { it > 0 }
            ?: AndroidHostServices.systemUiContext.resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val scale = (720f / width).coerceIn(0.45f, 0.85f)
        val crop = Rect(0, 0, width, height)
        val direct = runCatching { captureLayers?.invoke(null, layer, crop, scale) }.getOrNull()
        return wrapScreenshotBuffer(direct)
            ?: wrapScreenshotBuffer(runCatching { fallback?.take(layer, crop, scale) }.getOrNull())
    }

    private fun wrapScreenshotBuffer(screenshot: Any?): Bitmap? {
        if (screenshot == null) return null
        // This capture owns the buffer. The wrapped Bitmap retains its own native reference.
        val buffer = runCatching { XposedHelpers.callMethod(screenshot, "getHardwareBuffer") as? HardwareBuffer }
            .getOrNull()
        return runCatching {
            buffer.use {
                val direct = runCatching { XposedHelpers.callMethod(screenshot, "asBitmap") as? Bitmap }
                    .getOrNull()
                if (direct != null && !direct.isRecycled) return direct
                if (it == null || it.isClosed || it.usage and HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE == 0L) return null
                val space = runCatching { XposedHelpers.callMethod(screenshot, "getColorSpace") as? ColorSpace }
                    .getOrNull()
                Bitmap.wrapHardwareBuffer(it, space)
            }
        }.getOrNull()
    }
}

/** Only the latest request can change the scene. A late callback releases its own buffer. */
internal class WindowFrameCapture(private val worker: Executor = previewWorker) {
    private var pending: Request? = null
    val waiting get() = pending != null

    fun cancel() {
        pending?.stop()
    }

    fun take(surface: Surface?, width: Int, height: Int, ready: (Bitmap?) -> Unit) {
        cancel()
        if (surface == null || !surface.isValid || width < 1 || height < 1) return ready(null)
        val request = Request(surface, width, height, ready)
        pending = request
        mainHandler.postDelayed(request.deadline, MAX_WAIT_MS)
        try {
            worker.execute(request)
        } catch (_: RejectedExecutionException) {
            request.deliver(null)
        }
    }

    private inner class Request(
        private val surface: Surface,
        private val width: Int,
        private val height: Int,
        private var ready: ((Bitmap?) -> Unit)?,
    ) : Runnable {
        val deadline = Runnable { deliver(null) }
        @Volatile private var live = true
        @Volatile private var started = false

        override fun run() {
            started = true
            if (!live) return
            val scale = sqrt(MAX_PIXELS / (width.toDouble() * height)).coerceAtMost(1.0)
            val bitmap = runCatching {
                createBitmap((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
            }.getOrNull()
            if (bitmap == null || !live) {
                bitmap?.recycle()
                if (live) mainHandler.post { deliver(null) }
                return
            }
            try {
                PixelCopy.request(surface, bitmap, { result ->
                    if (result == PixelCopy.SUCCESS) deliver(bitmap)
                    else {
                        bitmap.recycle()
                        deliver(null)
                    }
                }, mainHandler)
            } catch (_: RuntimeException) {
                bitmap.recycle()
                if (live) mainHandler.post { deliver(null) }
            }
        }

        fun stop() {
            if (!live) return
            live = false
            ready = null
            if (pending === this) pending = null
            mainHandler.removeCallbacks(deadline)
            // A stalled preview must not keep cancelled requests and their surfaces queued.
            if (!started) (worker as? ThreadPoolExecutor)?.remove(this)
        }

        fun deliver(image: Bitmap?) {
            val action = ready
            stop()
            if (action == null) image?.recycle() else action(image)
        }
    }

    private companion object {
        const val MAX_WAIT_MS = 24L
        const val MAX_PIXELS = 1280 * 720
    }
}


/**
 * Compare just the middle of the two layouts at thumbnail size. A toolbar normally stays
 * at the content origin. Only a clear match can override that default for centered artwork.
 * This short-lived sample belongs to the staged task and never survives the handoff.
 */
internal class PreviewAlignment private constructor(private val full: IntArray, private val height: Int) {
    // Compute this on the preview worker. A fast handoff can beat the compact PixelCopy.
    val centeredArtwork = isCentered(full, height)

    fun prefersCenter(compact: Bitmap, anchor: Float): Boolean {
        val h = compact.height
        val spare = height - h
        if (compact.width != WIDTH || h < 4 || spare < 4) return false
        val top = (spare * anchor.coerceIn(0f, 1f)).roundToInt()
        val middle = spare / 2
        if (kotlin.math.abs(middle - top) < 2) return false
        val start = h / 4
        val rows = h / 2
        val pixels = IntArray(rows * WIDTH)
        compact.getPixels(pixels, 0, WIDTH, 0, start, WIDTH, rows)
        var fromTop = 0
        var fromCenter = 0
        for (y in 0 until rows) for (x in WIDTH / 8 until WIDTH * 7 / 8) {
            val i = y * WIDTH + x
            fromTop += distance(pixels[i], full[(start + top) * WIDTH + i])
            fromCenter += distance(pixels[i], full[(start + middle) * WIDTH + i])
        }
        // Ignore uniform frames, small color changes and ambiguous motion.
        return fromCenter * 3 < fromTop * 2 && fromTop - fromCenter > rows * (WIDTH * 3 / 4) * 9
    }

    companion object {
        const val WIDTH = 48
        private const val SPAN = WIDTH / 3

        private fun distance(a: Int, b: Int) =
            kotlin.math.abs((a and 255) - (b and 255)) +
                kotlin.math.abs((a shr 8 and 255) - (b shr 8 and 255)) +
                kotlin.math.abs((a shr 16 and 255) - (b shr 16 and 255))

        private fun isCentered(pixels: IntArray, rows: Int): Boolean {
            if (rows < 4 * SPAN) return false
            var mirror = 0
            var contrast = 0
            for (y in rows / 2 - SPAN until rows / 2) for (x in WIDTH / 8 until WIDTH * 7 / 8) {
                // Odd-height thumbnails have a middle row with no opposite partner.
                val a = y * WIDTH + x
                val b = (rows - 1 - y) * WIDTH + x
                mirror += distance(pixels[a], pixels[b])
                contrast += distance(pixels[a], pixels[a - SPAN * WIDTH]) +
                    distance(pixels[b], pixels[b + SPAN * WIDTH])
            }
            return contrast > SPAN * (WIDTH * 3 / 4) * 6 * 12 && mirror * 8 < contrast
        }

        // Called only by the preview worker, never on the rendering thread.
        fun sample(image: Bitmap): PreviewAlignment? {
            if (image.width <= WIDTH || image.height <= image.width) return null
            val h = (image.height.toFloat() * WIDTH / image.width).roundToInt()
            if (h !in WIDTH..WIDTH * 4) return null
            return runCatching {
                val scaled = Bitmap.createScaledBitmap(image, WIDTH, h, true)
                val small = if (scaled.config == Bitmap.Config.HARDWARE) {
                    try {
                        scaled.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                    } finally {
                        scaled.recycle()
                    }
                } else scaled
                try {
                    val pixels = IntArray(WIDTH * h)
                    small.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, h)
                    PreviewAlignment(pixels, h)
                } finally {
                    small.recycle()
                }
            }.getOrNull()
        }
    }
}
