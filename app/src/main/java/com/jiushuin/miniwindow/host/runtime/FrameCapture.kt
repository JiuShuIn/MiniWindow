package com.jiushuin.miniwindow.host.runtime

import android.graphics.Bitmap
import android.view.PixelCopy
import android.view.Surface
import androidx.core.graphics.createBitmap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Both task snapshots and transient rotation/expansion previews use this short-lived worker. */
internal val previewWorker: Executor = ThreadPoolExecutor(
    0, 1, 10L, TimeUnit.SECONDS, LinkedBlockingQueue()
) { work -> Thread(work, "MiniWindow-Preview").apply { isDaemon = true } }

/** Only the latest request can change the scene. A late callback releases its own buffer. */
internal class FrameCapture(private val worker: Executor = previewWorker) {
    private var pending: Request? = null
    val waiting get() = pending != null

    fun cancel() {
        pending?.stop()
    }

    fun take(surface: Surface?, width: Int, height: Int, ready: (Bitmap?) -> Unit) {
        cancel()
        if (surface == null || !surface.isValid || width < 1 || height < 1) return ready(null)
        val request = Request(ready)
        pending = request
        mainHandler.postDelayed(request, MAX_WAIT_MS)
        worker.execute {
            if (!request.live) return@execute
            val scale = sqrt(MAX_PIXELS / (width.toDouble() * height)).coerceAtMost(1.0)
            val bitmap = runCatching {
                createBitmap((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
            }.getOrNull()
            if (bitmap == null || !request.live) {
                bitmap?.recycle()
                mainHandler.post { request.deliver(null) }
                return@execute
            }
            try {
                PixelCopy.request(surface, bitmap, { result ->
                    if (result == PixelCopy.SUCCESS) request.deliver(bitmap)
                    else {
                        bitmap.recycle()
                        request.deliver(null)
                    }
                }, mainHandler)
            } catch (_: RuntimeException) {
                bitmap.recycle()
                mainHandler.post { request.deliver(null) }
            }
        }
    }

    private inner class Request(var ready: ((Bitmap?) -> Unit)?) : Runnable {
        @Volatile var live = true

        fun stop() {
            live = false
            ready = null
            if (pending === this) pending = null
            mainHandler.removeCallbacks(this)
        }

        fun deliver(image: Bitmap?) {
            val action = ready
            stop()
            if (action == null) image?.recycle() else action(image)
        }

        override fun run() = deliver(null)
    }

    private companion object {
        const val MAX_WAIT_MS = 24L
        const val MAX_PIXELS = 1280 * 720
    }
}
