package com.jiushuin.miniwindow

import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.core.FullscreenGeometry
import com.jiushuin.miniwindow.host.runtime.VirtualDisplaySession
import com.jiushuin.miniwindow.host.runtime.FullscreenTransition
import com.jiushuin.miniwindow.host.runtime.SwipeWindowTransition
import com.jiushuin.miniwindow.host.runtime.WindowCard
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Uses the test app's own display and an unparented layer. No user tasks or capture permissions. */
class VirtualDisplaySessionTest {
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
        val session = VirtualDisplaySession(context)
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

    @Test fun addingAndRemovingASmallerWindowKeepsBothOrdinaryRefreshModes() {
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".verification"))
        val screens = context.getSystemService(DisplayManager::class.java)
        val sessions = mutableListOf<VirtualDisplaySession>()
        val textures = mutableListOf<SurfaceTexture>()
        val ids = mutableListOf<Int>()
        fun open(w: Int, h: Int) {
            val texture = SurfaceTexture(false).apply { setDefaultBufferSize(w, h) }
            textures.add(texture)
            val session = VirtualDisplaySession(context)
            sessions.add(session)
            ids.add(session.connect(texture, w, h, 160))
        }
        fun rates() = ids.take(2).map { checkNotNull(screens.getDisplay(it)).refreshRate }
        try {
            open(360, 640)
            open(400, 700)
            val before = rates()
            assertTrue(before.all { it > 0f })
            open(144, 256)
            instrumentation.waitForIdleSync()
            val during = rates()
            val mini = checkNotNull(screens.getDisplay(ids.last())).refreshRate
            sessions.last().release()
            eventually("The small display did not close") { screens.getDisplay(ids.last()) == null }
            val after = rates()
            instrumentation.sendStatus(2, Bundle().apply {
                putString("concurrentModes", "ordinary=$before, withSmall=$during, small=$mini, after=$after")
            })
            assertEquals(before, during)
            assertEquals(before, after)
        } finally {
            sessions.forEach { it.release() }
            textures.forEach { it.release() }
        }
        eventually("A concurrent display leaked") { ids.none { screens.getDisplay(it) != null } }
    }

    @Test fun fiftyOpenCloseCyclesReleaseAllDisplays() {
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".verification"))
        val manager = context.getSystemService(DisplayManager::class.java)
        val primary = checkNotNull(manager.getDisplay(Display.DEFAULT_DISPLAY))
        val rates = linkedSetOf<Float>()
        val owned = mutableSetOf<Int>()
        val pss = mutableListOf<Long>()
        val nativeHeap = mutableListOf<Long>()
        val session = VirtualDisplaySession(context)
        repeat(50) { i ->
            val texture = SurfaceTexture(false)
            try {
                texture.setDefaultBufferSize(320, 560)
                val id = session.connect(texture, 320, 560, 160)
                owned.add(id)
                val display = checkNotNull(manager.getDisplay(id))
                assertTrue(display.isValid && display.refreshRate > 0f)
                rates.add(display.refreshRate)
                session.release()
                eventually("Display still present after cycle " + (i + 1)) { manager.getDisplay(id) == null }
            } finally {
                session.release()
                texture.release()
            }
            if (i % 10 == 9) {
                instrumentation.waitForIdleSync()
                Runtime.getRuntime().gc()
                SystemClock.sleep(80)
                pss.add(Debug.getPss())
                nativeHeap.add(Debug.getNativeHeapAllocatedSize() / 1024)
            }
        }
        val remaining = manager.displays.count { it.displayId in owned }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("displayCycles", "count=50, remaining=$remaining, primaryHz=" + primary.mode.refreshRate +
                ", displayHz=$rates, powerSave=" + context.getSystemService(PowerManager::class.java).isPowerSaveMode +
                ", pssKiB=$pss, nativeHeapKiB=$nativeHeap")
        })
        assertEquals(0, remaining)
    }

    private fun path() = FullscreenGeometry(20, 16, 128, 188, 320, 640, 18f, 0f)

    @Test fun coverIsCompleteBeforeTheOnlyTransfer() {
        val done = CountDownLatch(1)
        val moves = AtomicInteger()
        val finished = AtomicInteger()
        var coverage = 0f
        lateinit var transition: FullscreenTransition
        instrumentation.runOnMainSync {
            val card = WindowCard(context).apply { layout(0, 0, 128, 188) }
            transition = FullscreenTransition(
                card = card, path = path(),
                freeze = { ready ->
                    coverage = minOf(card.scaleX * card.width / 320, card.scaleY * card.height / 640)
                    ready(true)
                },
                transfer = { moves.incrementAndGet() == 1 }, targetDrawn = { true },
                finish = { if (it) finished.incrementAndGet()
                    done.countDown()
                }
            )
            transition.play()
            transition.play()
        }
        assertTrue(done.await(3, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { transition.complete() }
        assertTrue("The card did not cover the display", coverage >= .999f)
        assertEquals(1, moves.get())
        assertEquals(1, finished.get())
    }

    @Test fun cancellationDoesNotMoveAnAlreadyDestroyedTask() {
        instrumentation.runOnMainSync {
            var moves = 0
            var finishes = 0
            val wait = FullscreenTransition(WindowCard(context), path(), {}, { moves++; true }, { false }, { finishes++ })
            wait.play()
            wait.cancel()
            wait.complete()
            wait.play()
            assertEquals(0, moves)
            assertEquals(0, finishes)
        }
    }

    @Test fun rotationCommitsOnceEvenWhenTheTaskMoveFails() {
        instrumentation.runOnMainSync {
            var moves = 0
            val results = mutableListOf<Boolean>()
            val wait = FullscreenTransition(WindowCard(context), path(), {}, { moves++; false }, { false }, { results.add(it) })
            wait.play()
            wait.complete()
            wait.complete()
            assertEquals(1, moves)
            assertEquals(listOf(false), results)
        }
    }

    @Test fun cancelledPreviewsIgnoreLateFramesAndCallbacks() {
        val finished = AtomicInteger()
        instrumentation.runOnMainSync {
            repeat(50) { index ->
                val card = View(context).apply { alpha = 0f }
                val transition = SwipeWindowTransition(card, View(context), true, { false },
                    { finished.incrementAndGet() }, { false }, { finished.incrementAndGet() })
                transition.previewReady()
                assertEquals(0f, card.alpha, 0f)
                transition.requestPreview()
                assertEquals(1f, card.alpha, 0f)
                transition.beginMove {}
                transition.frameUpdated()
                transition.frameUpdated()
                assertTrue(transition.acceptsPreview)
                transition.taskArrived()
                transition.frameUpdated()
                if (index % 2 == 0) transition.frameUpdated()
                transition.cancel()
                transition.taskArrived()
                transition.frameUpdated()
                transition.previewReady()
                assertFalse(transition.acceptsPreview)
            }
        }
        SystemClock.sleep(230)
        assertEquals(0, finished.get())
    }

    @Test fun staticAndMovingContentFinishOnceAfterArrival() {
        val done = CountDownLatch(2)
        val callbacks = AtomicInteger()
        val durations = mutableListOf<Long>()
        val cards = mutableListOf<View>()
        val transitions = mutableListOf<SwipeWindowTransition>()
        instrumentation.runOnMainSync {
            repeat(2) { index ->
                val card = View(context).apply { alpha = 0f }
                val texture = View(context).apply { alpha = 0f }
                val transition = SwipeWindowTransition(card, texture, true, { false },
                    { fade -> durations.add(fade); callbacks.incrementAndGet(); done.countDown() },
                    { false }, { callbacks.incrementAndGet() })
                cards.add(card)
                transitions.add(transition)
                transition.beginMove {}
                repeat(3) { transition.frameUpdated() }
                assertEquals(0f, texture.alpha, 0f)
                if (index == 0) transition.previewReady()
                transition.taskArrived()
                assertEquals(1f, texture.alpha, 0f)
                if (index > 0) assertTrue(card.alpha < 1f)
                repeat(index + 1) { transition.frameUpdated() }
                // A live-only handoff blends its first submitted frame. A snapshot stays opaque.
                if (index == 0) assertEquals(1f, card.alpha, 0f)
                else assertTrue(card.alpha > .01f && card.alpha < 1f)
            }
        }
        assertTrue(done.await(2, TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            cards.forEach { assertEquals(1f, it.alpha, 0f) }
            transitions.forEach {
                it.taskArrived()
                it.frameUpdated()
                it.requestPreview()
                assertTrue(it.live)
                assertFalse(it.acceptsPreview)
                it.cancel()
            }
        }
        assertEquals(2, callbacks.get())
        assertEquals(1, durations.count { it in 20L..50L })
        assertEquals(1, durations.count { it == 0L })
    }
}
