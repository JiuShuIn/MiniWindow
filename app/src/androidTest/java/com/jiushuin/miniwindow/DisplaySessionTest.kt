package com.jiushuin.miniwindow

import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.SurfaceControl
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.core.ExpansionPath
import com.jiushuin.miniwindow.host.runtime.DisplaySession
import com.jiushuin.miniwindow.host.runtime.FullscreenTransition
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Uses the test app's own display and an unparented layer. No user tasks or capture permissions. */
class DisplaySessionTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun eventually(description: String, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 3000
        while (!check()) {
            if (SystemClock.uptimeMillis() >= end) fail(description)
            SystemClock.sleep(20)
        }
    }

    @Test fun resizeReopenAndReleaseDoNotLeakDisplays() {
        val manager = context.getSystemService(DisplayManager::class.java)
        val session = DisplaySession(context)
        val textures = mutableListOf<SurfaceTexture>()
        val displays = mutableListOf<Int>()
        try {
            repeat(3) {
                val texture = SurfaceTexture(false)
                textures.add(texture)
                texture.setDefaultBufferSize(320, 480)
                val id = session.connect(texture, 320, 480, 160)
                displays += id
                assertTrue(id > 0 && session.attached)
                assertTrue(manager.getDisplay(id)?.name?.startsWith("MiniWindow-") == true)
                assertTrue(runCatching { session.connect(texture, 320, 480, 160) }.isFailure)
                texture.setDefaultBufferSize(480, 320)
                session.resize(480, 320, 180)
                repeat(20) { session.resize(480, 320, 180) }
                session.resize(0, 0, 0)
                eventually("Display did not adopt the landscape size") {
                    val mode = manager.getDisplay(id)?.mode
                    mode?.physicalWidth == 480 && mode.physicalHeight == 320
                }
                session.release()
                session.release()
                assertFalse(session.attached)
            }
            eventually("Display remained after release") { displays.none { manager.getDisplay(it) != null } }
            // TextureView owns this side of the queue, even after a failed second connect.
            assertTrue(textures.none { it.isReleased })
        } finally {
            session.release()
            textures.forEach { it.release() }
        }
    }

    private fun path() = ExpansionPath(20, 16, 128, 188, 320, 640, 18f, 0f)

    @Test fun animationRestoresSurfaceExactlyOnce() {
        val layer = SurfaceControl.Builder().setName("MiniWindow test").setBufferSize(320, 640).build()
        val done = CountDownLatch(1)
        val preview = AtomicInteger()
        val restored = AtomicInteger()
        val finished = AtomicInteger()
        lateinit var transition: FullscreenTransition
        try {
            instrumentation.runOnMainSync {
                transition = FullscreenTransition(
                    acquire = { layer }, restore = { restored.incrementAndGet() }, path = path(),
                    preview = { preview.incrementAndGet() },
                    finish = { finished.incrementAndGet(); done.countDown() }
                )
                transition.play()
                transition.play()
            }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { transition.complete() }
            assertTrue("No SurfaceControl transaction rendered", preview.get() > 0)
            assertEquals(1, restored.get())
            assertEquals(1, finished.get())
            assertTrue("The application owns the task layer", layer.isValid)
        } finally {
            layer.release()
        }
    }

    @Test fun cancellationWhileWaitingForALayerDoesNotFinishTwice() {
        instrumentation.runOnMainSync {
            var releases = 0
            var finishes = 0
            val wait = FullscreenTransition({ null }, { releases++ }, path(), {}, { finishes++ })
            wait.play()
            wait.complete(notify = false)
            wait.doFrame(1)
            wait.complete()
            wait.play()
            assertEquals(1, releases)
            assertEquals(0, finishes)
        }
    }
}
