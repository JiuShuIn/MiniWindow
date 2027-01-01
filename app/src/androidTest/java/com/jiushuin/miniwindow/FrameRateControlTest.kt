package com.jiushuin.miniwindow

import android.app.Presentation
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.host.runtime.VirtualDisplaySession
import com.jiushuin.miniwindow.host.runtime.WindowSurfaceTexture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Exercises WindowSurfaceTexture pacing and VirtualDisplaySession refresh-rate ceiling on device. */
class FrameRateControlTest {
    private val runner get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext

    @Test
    fun pauseBeforePresentationReplaysOnlyTheQueuedBufferAndHonorsListenerRemoval() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val texture = WindowSurfaceTexture(32, 32)
        val source = Surface(texture)
        val first = CountDownLatch(1)
        val deliveries = AtomicInteger()
        try {
            runner.runOnMainSync {
                texture.setOnFrameAvailableListener({
                    deliveries.incrementAndGet()
                    first.countDown()
                }, Handler(Looper.getMainLooper()))
                val canvas = source.lockCanvas(null)
                canvas.drawColor(Color.GREEN)
                source.unlockCanvasAndPost(canvas)
            }
            assertTrue(first.await(2, TimeUnit.SECONDS))
            runner.runOnMainSync {
                // No TextureView draw has consumed this notification yet.
                texture.setPresentationPaused(true)
                texture.setPresentationPaused(false)
                texture.setPresentationPaused(false)
                assertEquals(2, deliveries.get())
                texture.setPresentationPaused(true)
                texture.setOnFrameAvailableListener(null, null)
                texture.setPresentationPaused(false)
                assertEquals(2, deliveries.get())
            }
        } finally {
            runner.runOnMainSync {
                source.release()
                texture.release()
            }
        }
    }

    @Test
    fun windowTextureThrottlesBurstsDeliversTrailingFrameAndUnthrottlesImmediately() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val manager = app.getSystemService(DisplayManager::class.java)
        val buffers = ImageReader.newInstance(240, 400, PixelFormat.RGBA_8888, 4)
        val redSeen = CountDownLatch(1)
        val miniSeen = CountDownLatch(1)
        val resumed = CountDownLatch(1)
        val greenSeen = CountDownLatch(1)
        val blueSeen = CountDownLatch(1)
        var targetColor = Color.RED
        buffers.setOnImageAvailableListener({ reader ->
            reader.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                val offset = plane.rowStride * (image.height / 2) + plane.pixelStride * (image.width / 2)
                val r = plane.buffer.get(offset).toInt() and 255
                val g = plane.buffer.get(offset + 1).toInt() and 255
                val b = plane.buffer.get(offset + 2).toInt() and 255
                when (targetColor) {
                    Color.MAGENTA -> if (r > 240 && g < 15 && b > 240) miniSeen.countDown()
                    Color.WHITE -> if (r > 240 && g > 240 && b > 240) resumed.countDown()
                    Color.RED -> if (r > 240 && g < 15 && b < 15) redSeen.countDown()
                    Color.GREEN -> if (g > 240 && r < 15 && b < 15) greenSeen.countDown()
                    Color.BLUE -> if (b > 240 && r < 15 && g < 15) blueSeen.countDown()
                }
            }
        }, Handler(Looper.getMainLooper()))

        val display = checkNotNull(
            manager.createVirtualDisplay(
                "MiniWindow fps test",
                240,
                400,
                160,
                buffers.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
            )
        )
        val texture = WindowSurfaceTexture(160, 260)
        val source = Surface(texture)
        val updates = AtomicInteger()
        var host: Presentation? = null

        fun publish(color: Int) {
            val canvas = source.lockCanvas(null)
            canvas.drawColor(color)
            source.unlockCanvasAndPost(canvas)
        }

        try {
            runner.runOnMainSync {
                val stage = Presentation(app, display.display)
                host = stage
                stage.window?.addFlags(
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                )
                val root = FrameLayout(stage.context)
                val view = TextureView(stage.context).apply {
                    setSurfaceTexture(texture)
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = Unit
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                            texture.presented()
                            updates.incrementAndGet()
                        }
                    }
                }
                root.addView(view, FrameLayout.LayoutParams(-1, -1))
                stage.setContentView(root)
                stage.show()
            }
            runner.waitForIdleSync()

            // Warm up with one initial frame at unlimited rate
            runner.runOnMainSync { publish(Color.RED) }
            assertTrue("Initial frame missing", redSeen.await(2, TimeUnit.SECONDS))

            // One producer buffer must suffice. A static app never supplies a wake-up frame.
            runner.runOnMainSync {
                targetColor = Color.MAGENTA
                texture.setTargetFrameRate(0, mini = true)
                publish(Color.MAGENTA)
            }
            assertTrue("Static mini frame missing", miniSeen.await(1, TimeUnit.SECONDS))
            runner.runOnMainSync {
                targetColor = Color.WHITE
                texture.setPresentationPaused(true)
                publish(Color.WHITE)
            }
            runner.waitForIdleSync()
            runner.runOnMainSync { texture.setPresentationPaused(false) }
            assertTrue("Last hidden frame was lost", resumed.await(1, TimeUnit.SECONDS))

            // Throttle to 20 fps (50 ms interval) and push rapid frames (~100 Hz) for ~450 ms
            runner.runOnMainSync {
                updates.set(0)
                texture.setTargetFrameRate(20, mini = true)
            }
            val burstStart = SystemClock.uptimeMillis()
            var tick = 0
            while (SystemClock.uptimeMillis() - burstStart < 450L) {
                val color = if (tick++ % 2 == 0) Color.YELLOW else Color.CYAN
                runner.runOnMainSync { publish(color) }
                SystemClock.sleep(10L)
            }
            // Publish final distinct frame (GREEN) and stop; trailing flush must deliver it.
            runner.runOnMainSync {
                targetColor = Color.GREEN
                publish(Color.GREEN)
            }
            assertTrue("Trailing throttled frame was dropped", greenSeen.await(1, TimeUnit.SECONDS))
            val throttledCount = updates.get()
            // Expect roughly 9-12 updates over ~500 ms at 20 fps (strictly far below ~45 producer pushes).
            assertTrue("Expected throttled updates in 4..18, got $throttledCount", throttledCount in 4..18)

            // Switching back to 0 must immediately deliver without throttling delay.
            runner.runOnMainSync {
                targetColor = Color.BLUE
                texture.setTargetFrameRate(0)
                publish(Color.BLUE)
            }
            assertTrue("Unthrottled frame missing", blueSeen.await(1, TimeUnit.SECONDS))

            runner.sendStatus(2, Bundle().apply {
                putString("fpsPacing", "target=20, pushes=${tick + 1}, presented=$throttledCount")
            })
        } finally {
            runner.runOnMainSync {
                buffers.setOnImageAvailableListener(null, null)
                host?.dismiss()
                source.release()
                if (!texture.isReleased) texture.release()
                display.release()
                buffers.close()
            }
        }
    }

    @Test
    fun virtualDisplaySessionAcceptsRequestedRefreshRateCeiling() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val manager = app.getSystemService(DisplayManager::class.java)
        val session = VirtualDisplaySession(app)
        val texture = SurfaceTexture(false).apply { setDefaultBufferSize(320, 480) }
        var id = -1
        try {
            id = session.connect(texture, 320, 480, 160, minRefreshRateHz = 120f)
            assertTrue(id > 0 && session.attached)
            val rate = checkNotNull(manager.getDisplay(id)).refreshRate
            assertTrue("Expected positive refresh rate, got $rate", rate > 0f)
            runner.sendStatus(2, Bundle().apply {
                putString("vdCeiling", "displayId=$id, refreshRate=$rate")
            })
            session.release()
            val deadline = SystemClock.uptimeMillis() + 3000L
            while (manager.getDisplay(id) != null && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(20L)
            }
            assertEquals(null, manager.getDisplay(id))
        } finally {
            session.release()
            texture.release()
        }
    }
}
