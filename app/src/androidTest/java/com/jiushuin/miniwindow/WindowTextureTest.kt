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
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.core.ExpansionPath
import com.jiushuin.miniwindow.host.runtime.DisplaySession
import com.jiushuin.miniwindow.host.runtime.WindowTexture
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Both ends of this pipeline are private to the test app. No device screen is captured. */
class WindowTextureTest {
    private val runner get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext

    @Test fun lateFrameCannotReplaceTheExitingImage() = exercise(nestedDisplay = false)

    @Test fun closingTheProducerKeepsTheVisibleFrame() = exercise(nestedDisplay = true)

    private enum class Phase { CYAN, RED, EXIT, DONE }

    private fun exercise(nestedDisplay: Boolean) {
        assumeTrue(app.packageName.endsWith(".verification"))
        val manager = app.getSystemService(DisplayManager::class.java)
        val buffers = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 4)
        val cyanFrames = AtomicInteger()
        val redFrames = AtomicInteger()
        val heldFrames = AtomicInteger()
        val unexpected = AtomicInteger()
        val updates = AtomicInteger()
        val declinedPending = AtomicInteger()
        var phase = Phase.CYAN
        buffers.setOnImageAvailableListener({ reader ->
            if (phase == Phase.DONE) return@setOnImageAvailableListener
            reader.acquireLatestImage()?.use { image ->
                val pixels = image.planes[0]
                val offset = pixels.rowStride * (image.height / 2) + pixels.pixelStride * (image.width / 2)
                val r = pixels.buffer.get(offset).toInt() and 255
                val g = pixels.buffer.get(offset + 1).toInt() and 255
                val b = pixels.buffer.get(offset + 2).toInt() and 255
                val cyan = r < 8 && g > 247 && b > 247
                when (phase) {
                    Phase.CYAN -> if (cyan) cyanFrames.incrementAndGet()
                    Phase.RED -> if (r > 247 && g < 8 && b < 8) redFrames.incrementAndGet()
                    Phase.EXIT -> if (cyan) heldFrames.incrementAndGet() else unexpected.incrementAndGet()
                    Phase.DONE -> Unit
                }
            }
        }, Handler(Looper.getMainLooper()))
        val display = checkNotNull(manager.createVirtualDisplay("MiniWindow test host", 480, 800, 160,
            buffers.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION))
        val input = WindowTexture(300, 500)
        val source = if (nestedDisplay) null else Surface(input)
        val session = DisplaySession(app)
        val flags = WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        var host: Presentation? = null
        var content: Presentation? = null
        var producerId = -1
        lateinit var view: TextureView
        lateinit var card: FrameLayout
        lateinit var producer: FrameLayout

        fun publish(color: Int) {
            if (source == null) producer.setBackgroundColor(color)
            else {
                val canvas = source.lockCanvas(null)
                canvas.drawColor(color)
                source.unlockCanvasAndPost(canvas)
            }
        }

        fun awaitFrame(what: String, counter: AtomicInteger, threshold: Int) {
            val deadline = SystemClock.uptimeMillis() + 2500
            while (counter.get() < threshold && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(12)
            assertTrue(what, counter.get() >= threshold)
        }

        try {
            runner.runOnMainSync {
                val stage = Presentation(app, display.display)
                host = stage
                stage.window?.addFlags(flags)
                val base = FrameLayout(stage.context)
                card = FrameLayout(stage.context)
                card.setBackgroundColor(Color.YELLOW)
                view = TextureView(stage.context)
                view.setSurfaceTexture(input)
                assertFalse(input.holdForExit(view, 300, 500))
                view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = Unit
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                        if (phase == Phase.RED && !input.holdForExit(view, 300, 500)) {
                            declinedPending.incrementAndGet()
                        }
                        input.presented()
                        updates.incrementAndGet()
                    }
                }
                card.addView(view, FrameLayout.LayoutParams(-1, -1))
                base.addView(card, FrameLayout.LayoutParams(300, 500, Gravity.CENTER))
                stage.setContentView(base)
                stage.show()
                if (nestedDisplay) {
                    producerId = session.connect(input, 300, 500, 160)
                    val other = Presentation(app, checkNotNull(manager.getDisplay(producerId)))
                    content = other
                    other.window?.addFlags(flags)
                    producer = FrameLayout(other.context)
                    other.setContentView(producer)
                    other.show()
                }
            }
            runner.waitForIdleSync()
            runner.runOnMainSync { publish(Color.CYAN) }
            awaitFrame("Missing source", cyanFrames, 1)
            runner.runOnMainSync {
                phase = Phase.RED
                publish(Color.RED)
            }
            awaitFrame("Producer should still be live", redFrames, 1)
            assertTrue("Queued frame must use fallback", declinedPending.get() > 0)
            val previous = cyanFrames.get()
            runner.runOnMainSync {
                phase = Phase.CYAN
                publish(Color.CYAN)
            }
            awaitFrame("Missing last frame", cyanFrames, previous + 1)
            val path = ExpansionPath(90, 150, 300, 500, 480, 800, 15f, 30f)
            var startedUpdates = 0
            var elapsed = 0L
            runner.runOnMainSync {
                assertFalse(input.holdForExit(view, 330, 500))
                startedUpdates = updates.get()
                val start = SystemClock.elapsedRealtimeNanos()
                assertTrue("Should hold a presented frame", input.holdForExit(view, 300, 500))
                elapsed = SystemClock.elapsedRealtimeNanos() - start
                assertFalse(input.holdForExit(view, 300, 500))
                val left = if (card.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START
                card.layoutParams = FrameLayout.LayoutParams(view.width, view.height, Gravity.TOP or left)
                card.pivotX = 0f
                card.pivotY = 0f
                card.translationX = path.x
                card.translationY = path.y
                phase = Phase.EXIT
                if (nestedDisplay) {
                    session.stopOutputAfterMove()
                    session.stopOutputAfterMove()
                    content?.dismiss()
                } else publish(Color.RED)
            }
            repeat(12) { i ->
                runner.runOnMainSync {
                    path.update((i + 1) / 12f)
                    card.translationX = path.x
                    card.translationY = path.y
                    card.scaleX = path.heldScale
                    card.scaleY = path.heldScale
                }
                SystemClock.sleep(24)
            }
            awaitFrame("No frames during exit", heldFrames, 3)
            runner.runOnMainSync { phase = Phase.DONE }
            runner.sendStatus(2, Bundle().apply {
                putString("heldFrame", "nested=$nestedDisplay, visible=${heldFrames.get()}, " +
                    "wrong=${unexpected.get()}, updates=${updates.get() - startedUpdates}, holdUs=${elapsed / 1000}")
            })
            assertEquals("Producer replaced the held frame", 0, unexpected.get())
            assertEquals(startedUpdates, updates.get())
        } finally {
            runner.runOnMainSync {
                phase = Phase.DONE
                buffers.setOnImageAvailableListener(null, null)
                content?.dismiss()
                session.release()
                host?.dismiss()
                source?.release()
                if (!input.isReleased) input.release()
                display.release()
                buffers.close()
            }
        }
        if (producerId >= 0) {
            val deadline = SystemClock.uptimeMillis() + 3000
            while (manager.getDisplay(producerId) != null && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(16)
            }
            assertNull(manager.getDisplay(producerId))
        }
    }
}
