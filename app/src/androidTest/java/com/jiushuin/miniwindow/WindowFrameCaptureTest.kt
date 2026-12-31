package com.jiushuin.miniwindow

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.host.runtime.WindowFrameCapture
import com.jiushuin.miniwindow.host.runtime.PreviewAlignment
import com.jiushuin.miniwindow.host.runtime.previewWorker
import com.jiushuin.miniwindow.host.window.SnapshotBridgeView
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WindowFrameCaptureTest {
    private val runner get() = InstrumentationRegistry.getInstrumentation()

    private inline fun surface(run: (Surface) -> Unit) {
        val input = SurfaceTexture(false)
        input.setDefaultBufferSize(320, 480)
        val output = Surface(input)
        try {
            val canvas = output.lockCanvas(null)
            canvas.drawColor(Color.CYAN)
            output.unlockCanvasAndPost(canvas)
            run(output)
        } finally {
            output.release()
            input.release()
        }
    }

    @Test fun previewReadsOnlyTheTestSurfaceAndScalesWithinBudget() = surface { output ->
        val copy = WindowFrameCapture()
        val warm = CountDownLatch(1)
        previewWorker.execute { warm.countDown() }
        assertTrue(warm.await(2, TimeUnit.SECONDS))
        val times = mutableListOf<Long>()
        repeat(6) {
            val complete = CountDownLatch(1)
            var frame: Bitmap? = null
            val start = SystemClock.elapsedRealtimeNanos()
            runner.runOnMainSync {
                copy.take(output, 1080, 1620) { result ->
                    frame = result
                    complete.countDown()
                }
            }
            assertTrue(complete.await(2, TimeUnit.SECONDS))
            val image = frame ?: return@repeat
            times += (SystemClock.elapsedRealtimeNanos() - start) / 1000
            try {
                assertTrue(image.width * image.height <= 1280 * 720)
                assertEquals(2.0 / 3, image.width.toDouble() / image.height, 0.002)
                assertEquals(Color.CYAN, image.getPixel(image.width / 2, image.height / 2))
            } finally { image.recycle() }
        }
        runner.sendStatus(2, Bundle().apply {
            putString("previewTimes", "ready=${times.size}/6, elapsed microseconds=$times")
        })
        assertTrue("Expected at least one real preview before timeout", times.isNotEmpty())
    }

    @Test fun centerMatchingDistinguishesCenteredArtFromToolbarAndFlatColor() {
        val full = Bitmap.createBitmap(720, 1600, Bitmap.Config.ARGB_8888)
        val compact = Bitmap.createBitmap(48, 84, Bitmap.Config.ARGB_8888)
        val samples = mutableListOf<Long>()
        val paint = android.graphics.Paint().apply { color = Color.MAGENTA }
        val anchor = 116 / 510f
        try {
            repeat(6) { n ->
                full.eraseColor(Color.CYAN)
                compact.eraseColor(Color.CYAN)
                val center = n % 3 == 0
                if (n % 3 != 2) {
                    android.graphics.Canvas(full).drawCircle(360f, 800f, 94f, paint)
                    android.graphics.Canvas(compact).drawCircle(24f, if (center) 42f else 48f, 6f, paint)
                }
                val frame = checkNotNull(full.copy(Bitmap.Config.HARDWARE, false))
                val start = SystemClock.elapsedRealtimeNanos()
                val match = checkNotNull(PreviewAlignment.sample(frame))
                samples.add((SystemClock.elapsedRealtimeNanos() - start) / 1000)
                frame.recycle()
                assertEquals(center, match.prefersCenter(compact, anchor))
                assertFalse(match.prefersCenter(compact, .5f))
            }
            runner.sendStatus(2, Bundle().apply { putString("previewSampleUs", samples.toString()) })
        } finally {
            compact.recycle()
            full.recycle()
        }
    }

    @Test fun fullscreenReferenceRecognizesAnOddHeightCenterWithoutTheLiveCopy() {
        // A 720 x 1600 swipe preview becomes a 48 x 107 sample.
        val full = Bitmap.createBitmap(720, 1600, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(full)
        val paint = android.graphics.Paint().apply { color = Color.MAGENTA }
        try {
            fun recognized(): Boolean {
                val frame = checkNotNull(full.copy(Bitmap.Config.HARDWARE, false))
                return try {
                    checkNotNull(PreviewAlignment.sample(frame)).centeredArtwork
                } finally {
                    frame.recycle()
                }
            }
            full.eraseColor(Color.CYAN)
            assertFalse(recognized())
            canvas.drawCircle(360f, 800f, 94f, paint)
            assertTrue(recognized())
            full.eraseColor(Color.CYAN)
            canvas.drawCircle(360f, 684f, 94f, paint)
            assertFalse(recognized())
            full.eraseColor(Color.WHITE)
            for (y in 240..1440 step 197) canvas.drawRect(16f, y.toFloat(), 490f, y + 40f, paint)
            assertFalse(recognized())
        } finally {
            full.recycle()
        }
    }

    @Test fun earlyPanHoldsThePreviewUntilTheLiveSurfaceIsReady() {
        val frame = Bitmap.createBitmap(72, 160, Bitmap.Config.ARGB_8888)
        lateinit var bridge: SnapshotBridgeView
        val wait = (112 * android.animation.ValueAnimator.getDurationScale()).toLong() + 150L
        try {
            runner.runOnMainSync {
                bridge = SnapshotBridgeView(runner.targetContext, 4f / 7)
                bridge.setSnapshot(frame, anchorY = .22f)
                bridge.panToCenter(releaseOnEnd = false)
            }
            // Let the 112 ms preview pan finish before the live task reports a frame.
            SystemClock.sleep(wait)
            runner.runOnMainSync {
                assertEquals(View.VISIBLE, bridge.visibility)
                bridge.panToCenter()
                assertEquals(View.GONE, bridge.visibility)
                bridge.setSnapshot(frame, anchorY = .22f)
                bridge.panToCenter(releaseOnEnd = false)
                bridge.panToCenter()
            }
            SystemClock.sleep(wait)
            runner.runOnMainSync { assertEquals(View.GONE, bridge.visibility) }
        } finally {
            runner.runOnMainSync { bridge.clear() }
            frame.recycle()
        }
    }

    @Test fun stalledWorkerDoesNotBlockOrDeliverASecondFrame() = surface { output ->
        val jobs = ArrayDeque<Runnable>()
        val copy = WindowFrameCapture(Executor { jobs.addLast(it) })
        val deadline = CountDownLatch(1)
        val calls = AtomicInteger()
        runner.runOnMainSync {
            copy.take(output, 320, 480) { image ->
                assertNull(image)
                calls.incrementAndGet()
                deadline.countDown()
            }
            assertTrue(copy.waiting)
        }
        assertTrue(deadline.await(1, TimeUnit.SECONDS))
        jobs.removeFirst().run()
        runner.waitForIdleSync()
        assertFalse(copy.waiting)
        assertEquals(1, calls.get())
    }

    @Test fun stalledPreviewQueueRetainsOnlyTheLatestCaptureUntilTimeout() = surface { output ->
        val gate = CountDownLatch(1)
        val timeout = CountDownLatch(1)
        val pool = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
        val copy = WindowFrameCapture(pool)
        val calls = AtomicInteger()
        try {
            pool.execute { gate.await(3, TimeUnit.SECONDS) }
            runner.runOnMainSync {
                repeat(12) {
                    copy.take(output, 64, 96) { calls.incrementAndGet(); timeout.countDown() }
                    assertEquals(1, pool.queue.size)
                }
            }
            assertTrue(timeout.await(1, TimeUnit.SECONDS))
            assertTrue(pool.queue.isEmpty())
            assertEquals(1, calls.get())
        } finally {
            gate.countDown()
            pool.shutdown()
        }
    }

    @Test fun rejectedCaptureReturnsTheFallbackAndDoesNotWaitForTimeout() = surface { output ->
        val copy = WindowFrameCapture(Executor { throw RejectedExecutionException() })
        runner.runOnMainSync {
            var calls = 0
            copy.take(output, 64, 96) { assertNull(it); calls++ }
            assertEquals(1, calls)
            assertFalse(copy.waiting)
        }
    }

    @Test fun replacedAndCancelledRequestsDoNotReachTheScene() = surface { output ->
        val jobs = ArrayDeque<Runnable>()
        val copy = WindowFrameCapture(Executor { jobs.addLast(it) })
        var calls = 0
        runner.runOnMainSync {
            repeat(12) { copy.take(output, 64, 96) { calls++ } }
            copy.cancel()
            copy.cancel()
            assertFalse(copy.waiting)
        }
        jobs.forEach { it.run() }
        runner.waitForIdleSync()
        assertEquals(0, calls)
        runner.runOnMainSync {
            copy.take(null, 64, 96) { assertNull(it); calls++ }
            copy.take(output, 0, 0) { assertNull(it); calls++ }
            assertFalse(copy.waiting)
            assertEquals(2, calls)
        }
    }
}
