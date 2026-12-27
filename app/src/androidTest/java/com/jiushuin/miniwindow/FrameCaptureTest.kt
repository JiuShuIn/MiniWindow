package com.jiushuin.miniwindow

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.host.runtime.FrameCapture
import com.jiushuin.miniwindow.host.runtime.previewWorker
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FrameCaptureTest {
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
        val copy = FrameCapture()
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

    @Test fun stalledWorkerDoesNotBlockOrDeliverASecondFrame() = surface { output ->
        val jobs = ArrayDeque<Runnable>()
        val copy = FrameCapture(Executor { jobs.addLast(it) })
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

    @Test fun replacedAndCancelledRequestsDoNotReachTheScene() = surface { output ->
        val jobs = ArrayDeque<Runnable>()
        val copy = FrameCapture(Executor { jobs.addLast(it) })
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
