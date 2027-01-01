package com.jiushuin.miniwindow

import android.app.Presentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Binder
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
import com.jiushuin.miniwindow.core.FullscreenGeometry
import com.jiushuin.miniwindow.core.WindowGeometry
import com.jiushuin.miniwindow.host.runtime.FullscreenTransition
import com.jiushuin.miniwindow.host.runtime.SwipeWindowTransition
import com.jiushuin.miniwindow.host.runtime.VirtualDisplaySession
import com.jiushuin.miniwindow.host.runtime.WindowCard
import com.jiushuin.miniwindow.host.runtime.WindowRotationTransition
import com.jiushuin.miniwindow.host.runtime.WindowSurfaceTexture
import com.jiushuin.miniwindow.host.window.SnapshotBridgeView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Both ends of this pipeline are private to the test app. No device screen is captured. */
class WindowSurfaceTextureTest {
    private val runner get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext

    @Test fun lateFrameCannotReplaceTheExitingImage() = exercise(nestedDisplay = false)

    @Test fun closingTheProducerKeepsTheVisibleFrame() = exercise(nestedDisplay = true)

    @Test fun landscapePreviewKeepsTheBackButtonAndReleasesTheTopInsetOnTouch() {
        runner.runOnMainSync {
            val preview = SnapshotBridgeView(app, WindowGeometry.LANDSCAPE_ASPECT)
            preview.layout(0, 0, 350, 200)
            val source = Bitmap.createBitmap(460, 200, Bitmap.Config.ARGB_8888)
            val output = Bitmap.createBitmap(350, 200, Bitmap.Config.ARGB_8888)
            try {
                source.eraseColor(Color.WHITE)
                Canvas(source).apply {
                    clipRect(9, 32, 21, 44)
                    drawColor(Color.BLUE)
                }
                val start = WindowGeometry.swipeAnchorX(true, false)
                preview.setSnapshot(source, anchorX = start)
                preview.draw(Canvas(output))
                assertEquals(Color.BLUE, output.getPixel(15, 38))
                preview.settleLandscape(24, 200, releaseOnEnd = false)
                preview.draw(Canvas(output))
                assertEquals(Color.BLUE, output.getPixel(15, 38))
                assertEquals(View.VISIBLE, preview.visibility)
                preview.settleLandscape(24, 200, releaseOnEnd = true)
                preview.finishPan()
                assertEquals(View.GONE, preview.visibility)
                preview.setSnapshot(source, anchorX = start)
                preview.settleLandscape(0, 200, releaseOnEnd = true)
                preview.finishPan()
                assertEquals(View.GONE, preview.visibility)
            } finally {
                preview.clear()
                source.recycle()
                output.recycle()
            }
        }
    }

    /** Exercise both transitions with an attached hardware window. A yellow backdrop
     * and a cyan card make a black gap distinguishable from the expected colors. */
    @Test fun swipeAndFullscreenKeepTheBackgroundUntilCovered() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val images = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 4)
        val display = checkNotNull(app.getSystemService(DisplayManager::class.java)
            .createVirtualDisplay("MiniWindow transition test", 480, 800, 160, images.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION))
        val initialized = CountDownLatch(1)
        val previewReady = CountDownLatch(1)
        val live = CountDownLatch(1)
        val done = CountDownLatch(1)
        val backdrop = AtomicInteger()
        val covered = AtomicInteger()
        val missing = AtomicInteger()
        val moves = AtomicInteger()
        var started = false
        var transferred = false
        var coverage = 0f
        var host: Presentation? = null
        lateinit var card: WindowCard
        lateinit var texture: View
        var swipe: SwipeWindowTransition? = null
        var zoom: FullscreenTransition? = null
        images.setOnImageAvailableListener({ reader ->
            reader.acquireLatestImage()?.use { frame ->
                val plane = frame.planes[0]
                fun channel(x: Int, c: Int) =
                    plane.buffer.get(plane.rowStride * 400 + x * plane.pixelStride + c).toInt() and 255
                val centerCyan = channel(240, 1) > 240 && channel(240, 2) > 240
                val yellow = channel(24, 0) > 240 && channel(24, 1) > 240 && channel(24, 2) < 15
                val cyan = channel(24, 0) < 15 && channel(24, 1) > 240 && channel(24, 2) > 240
                if (!started) {
                    if (yellow) initialized.countDown()
                    return@use
                }
                if (centerCyan && yellow) {
                    previewReady.countDown()
                    backdrop.incrementAndGet()
                }
                if (centerCyan && cyan) covered.incrementAndGet()
                if (channel(24, 1) < 120 || channel(240, 1) < 120) missing.incrementAndGet()
            }
        }, Handler(Looper.getMainLooper()))
        try {
            runner.runOnMainSync {
                val stage = Presentation(app, display.display)
                host = stage
                stage.window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                val base = FrameLayout(stage.context).apply { setBackgroundColor(Color.YELLOW) }
                card = WindowCard(stage.context).apply {
                    setBackgroundColor(Color.CYAN)
                    alpha = 0f
                    translationX = 90f
                    translationY = 150f
                }
                texture = View(stage.context).apply { alpha = 0f }
                card.addView(texture, FrameLayout.LayoutParams(-1, -1))
                val left = if (base.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START
                base.addView(card, FrameLayout.LayoutParams(300, 500, Gravity.TOP or left))
                stage.setContentView(base)
                stage.show()
            }
            assertTrue("No initial backdrop", initialized.await(3, TimeUnit.SECONDS))
            val notifications = AtomicInteger()
            runner.runOnMainSync {
                started = true
                val transition = SwipeWindowTransition(card, texture, true, { false }, { live.countDown() },
                    { true }, {})
                swipe = transition
                transition.previewReady()
                transition.requestPreview { notifications.incrementAndGet() }
                assertEquals(0, notifications.get())
                assertFalse("Request received before submission", transition.previewSubmitted)
                transition.beginMove {
                    moves.incrementAndGet()
                    transition.taskArrived()
                    transition.frameUpdated()
                    transition.frameUpdated()
                }
            }
            assertTrue("No preview above backdrop", previewReady.await(3, TimeUnit.SECONDS))
            assertTrue("No live frame", live.await(3, TimeUnit.SECONDS))
            val handoff = checkNotNull(swipe)
            assertTrue("Missing frame acknowledgement", handoff.previewSubmitted)
            assertEquals(1, notifications.get())
            assertEquals(1, moves.get())
            runner.runOnMainSync {
                zoom = FullscreenTransition(card, FullscreenGeometry(90, 150, 300, 500, 480, 800, 24f, 0f),
                    freeze = { it(true) },
                    transfer = {
                        coverage = minOf(card.width * card.scaleX / 480, card.height * card.scaleY / 800)
                        transferred = true
                        moves.incrementAndGet() == 2
                    },
                    targetDrawn = { covered.get() > 0 },
                    finish = { done.countDown() })
                zoom.play()
            }
            assertTrue("Fullscreen timed out", done.await(3, TimeUnit.SECONDS))
            assertTrue(transferred && coverage >= .999f)
            assertEquals(2, moves.get())
            assertTrue("No covered frame", covered.get() > 0)
            assertTrue("No visible backdrop", backdrop.get() > 0)
            assertEquals("Black gap in compositor output", 0, missing.get())
            runner.runOnMainSync { handoff.cancel() }
            assertFalse(handoff.previewSubmitted)
            runner.sendStatus(2, Bundle().apply {
                putString("compositor", "backdrop=" + backdrop.get() + ", covered=" + covered.get() +
                    ", gaps=" + missing.get())
            })
        } finally {
            runner.runOnMainSync {
                started = false
                images.setOnImageAvailableListener(null, null)
                swipe?.cancel()
                zoom?.cancel()
                host?.dismiss()
                display.release()
                images.close()
            }
        }
    }

    @Test fun earlyPreviewDoesNotRevealBeforeTheCardCanSubmit() {
        runner.runOnMainSync {
            val card = View(app).apply { alpha = 0f }
            val swipe = SwipeWindowTransition(card, View(app), true, { false }, {}, { false }, {})
            try {
                swipe.requestPreview { error("Unattached card cannot acknowledge a frame") }
                swipe.previewReady()
                assertEquals(0f, card.alpha, 0f)
                assertFalse(swipe.previewSubmitted)
            } finally {
                swipe.cancel()
            }
        }
    }

    @Test fun fastSwipeJoinsDisplayRotationBeforeReleaseAndCancelsWithoutDrawing() {
        runner.runOnMainSync {
            val token = Binder()
            val card = object : View(app) {
                override fun getWindowToken() = token
            }.apply { alpha = 0f }
            val swipe = SwipeWindowTransition(card, View(app), true, { false },
                { fail("Cancelled preview became live") }, { false }, {}, wideTargetDrawn = { true })
            try {
                swipe.previewAttached()
                assertSame(token, SwipeWindowTransition.rotatingPreview)
                assertFalse(swipe.previewSubmitted)
                assertEquals(0f, card.alpha, 0f)
                swipe.cancel()
                swipe.previewReady()
                swipe.previewAttached()
                swipe.requestPreview()
                assertNull(SwipeWindowTransition.rotatingPreview)
                assertEquals(0f, card.alpha, 0f)
            } finally {
                swipe.cancel()
            }
        }
    }

    @Test fun onlyTheCurrentWidePreviewJoinsDisplayRotation() {
        val ready = CountDownLatch(1)
        val windows = List(3) { Binder() }
        val swipes = mutableListOf<SwipeWindowTransition>()
        try {
            runner.runOnMainSync {
                for (i in windows.indices) {
                    val card = object : View(app) {
                        override fun getWindowToken() = windows[i]
                    }.apply { alpha = 0f }
                    swipes += SwipeWindowTransition(card, View(app), true, { false },
                        { ready.countDown() }, { true }, {},
                        wideTargetDrawn = if (i == 0) null else ({ true }))
                }
                val (portrait, first, next) = swipes
                portrait.previewAttached()
                portrait.previewReady()
                portrait.requestPreview()
                first.requestPreview()
                assertNull(SwipeWindowTransition.rotatingPreview)
                first.previewReady()
                assertSame(windows[1], SwipeWindowTransition.rotatingPreview)
                next.previewReady()
                next.beginMove {}
                first.cancel()
                assertSame(windows[2], SwipeWindowTransition.rotatingPreview)
                next.taskArrived()
                next.frameUpdated()
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            assertNull(SwipeWindowTransition.rotatingPreview)
        } finally {
            runner.runOnMainSync { swipes.forEach { it.cancel() } }
        }
    }

    @Test fun portraitSwipeIgnoresLayoutOnlyUpdatesAndHandlesAnEarlyStaticPage() {
        val done = CountDownLatch(3)
        val checks = IntArray(4)
        val finishes = IntArray(4)
        val transitions = mutableListOf<SwipeWindowTransition>()
        try {
            runner.runOnMainSync {
                repeat(4) { index ->
                    val card = View(app).apply { alpha = 0f }
                    // A TextureView without our listener simulates a platform-managed surface.
                    val texture = if (index == 2) TextureView(app) else View(app)
                    val swipe = SwipeWindowTransition(card, texture, true, { false },
                        { finishes[index]++; done.countDown() }, { false }, { fail("Empty handoff") },
                        portraitTargetDrawn = { ++checks[index] >= 2 })
                    transitions += swipe
                    swipe.previewReady()
                    swipe.beginMove {}
                    if (index == 1) assertFalse(swipe.frameUpdated())
                    swipe.taskArrived()
                    repeat(5) { assertFalse(swipe.frameUpdated(produced = false)) }
                    assertTrue(swipe.acceptsPreview)
                    if (index == 0) {
                        assertTrue(swipe.frameUpdated())
                        assertFalse(swipe.frameUpdated(produced = false))
                        assertTrue(swipe.acceptsPreview)
                    }
                }
            }
            assertTrue(done.await(1, TimeUnit.SECONDS))
            runner.runOnMainSync {
                assertArrayEquals(intArrayOf(0, 2, 2, 0), checks)
                assertArrayEquals(intArrayOf(1, 1, 1, 0), finishes)
                assertTrue(transitions.last().acceptsPreview)
            }
        } finally {
            runner.runOnMainSync { transitions.forEach { it.cancel() } }
        }
    }

    @Test fun landscapeSwipeKeepsThePreviewAcrossEmptyAndLetterboxedFrames() {
        val done = CountDownLatch(2)
        val checks = IntArray(3)
        val fades = LongArray(3)
        val finishes = IntArray(3)
        val transitions = mutableListOf<SwipeWindowTransition>()
        runner.runOnMainSync {
            repeat(3) { index ->
                val card = View(app).apply { alpha = 0f }
                val swipe = SwipeWindowTransition(card, View(app), true, { false },
                    { ms -> fades[index] = ms; finishes[index]++; done.countDown() }, { false }, {},
                    wideTargetDrawn = { ++checks[index] >= 2 })
                transitions.add(swipe)
                swipe.previewReady()
                swipe.beginMove {}
                swipe.taskArrived()
                repeat(5) { assertFalse(swipe.frameUpdated(produced = false)) }
                if (index != 1) {
                    assertTrue(swipe.frameUpdated(produced = true))
                    repeat(8) { assertFalse(swipe.frameUpdated(produced = true)) }
                }
                assertTrue(swipe.acceptsPreview)
                assertEquals(1f, card.alpha, 0f)
                if (index == 2) swipe.cancel()
            }
        }
        assertTrue(done.await(2, TimeUnit.SECONDS))
        runner.runOnMainSync {
            assertArrayEquals(intArrayOf(2, 2, 0), checks)
            assertArrayEquals(intArrayOf(1, 1, 0), finishes)
            assertEquals(0L, fades[0])
            assertEquals(fades[0], fades[1])
            assertEquals(0L, fades[2])
            transitions.forEach { it.cancel() }
        }
    }

    @Test fun interruptedWindowTurnNeverStartsAgainAfterTheFirstFrameDeadline() {
        val ends = AtomicInteger()
        val draws = AtomicInteger()
        lateinit var turn: WindowRotationTransition
        runner.runOnMainSync {
            val card = WindowCard(app)
            val live = View(app)
            val preview = View(app)
            val original = card.outlineProvider
            turn = WindowRotationTransition(card, live, preview,
                Rect(24, 90, 324, 615), Rect(0, 240, 350, 440), .08f,
                { _, _, _ -> draws.incrementAndGet() }, { ends.incrementAndGet() })
            turn.play()
            turn.finish()
            turn.frameArrived()
            turn.finish()
            assertSame(original, card.outlineProvider)
            for (layer in listOf(live, preview)) {
                assertEquals(1f, layer.scaleX, 0f)
                assertEquals(1f, layer.scaleY, 0f)
                assertEquals(0f, layer.translationX, 0f)
                assertEquals(0f, layer.translationY, 0f)
            }
        }
        SystemClock.sleep(90L)
        runner.waitForIdleSync()
        assertEquals(1, draws.get())
        assertEquals(1, ends.get())
    }

    @Test fun lockedLandscapeReleasesRotationWithTheHostLayout() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val images = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 3)
        val display = checkNotNull(app.getSystemService(DisplayManager::class.java)
            .createVirtualDisplay("MiniWindow turn", 480, 800, 160, images.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION))
        var host: Presentation? = null
        var zoom: FullscreenTransition? = null
        images.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
        try {
            for (angle in listOf(-90, 90)) for (inset in listOf(0, 38)) {
                val ready = CountDownLatch(1)
                val done = CountDownLatch(1)
                var moved = 0
                var covered = false
                var aligned = false
                lateinit var card: WindowCard
                lateinit var base: FrameLayout
                runner.runOnMainSync {
                    val stage = Presentation(app, display.display)
                    host = stage
                    base = FrameLayout(stage.context)
                    card = WindowCard(stage.context).apply { setBackgroundColor(Color.CYAN) }
                    base.addView(card, FrameLayout.LayoutParams(350, 200, Gravity.CENTER))
                    stage.setContentView(base)
                    stage.show()
                    card.post { ready.countDown() }
                }
                assertTrue(ready.await(3, TimeUnit.SECONDS))
                runner.runOnMainSync {
                    val animation = FullscreenTransition(card,
                        FullscreenGeometry(35, 90, 350, 200, 800, 480 - inset, 22f, 0f,
                            contentTop = inset, quarterTurn = angle),
                        freeze = { it(true) },
                        transfer = { rotated ->
                            moved++
                            covered = rotated && card.rotation == angle.toFloat() &&
                                card.translationX == 0f && card.translationY == 0f &&
                                card.width * card.scaleX >= 800f && card.height * card.scaleY >= 480f
                            // The real parent is resized by the system. Simulate the same layout
                            // pass without changing the physical device's rotation setting.
                            base.layout(0, 0, 800, 480)
                            aligned = card.rotation == 0f && card.left == 225 && card.top == 140
                            true
                        },
                        targetDrawn = { aligned },
                        finish = { done.countDown() })
                    zoom = animation
                    animation.play()
                }
                assertTrue(done.await(3, TimeUnit.SECONDS))
                assertTrue("Cover missing for $angle", covered)
                assertTrue("First landscape layout still rotated for $angle", aligned)
                assertEquals(1, moved)
                runner.runOnMainSync { host?.dismiss() }
            }
        } finally {
            runner.runOnMainSync {
                images.setOnImageAvailableListener(null, null)
                zoom?.cancel()
                host?.dismiss()
                display.release()
                images.close()
            }
        }
    }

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
        val input = WindowSurfaceTexture(300, 500)
        val source = if (nestedDisplay) null else Surface(input)
        val session = VirtualDisplaySession(app)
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
            runner.waitForIdleSync()
            runner.runOnMainSync {
                input.setPresentationPaused(true)
                input.setPresentationPaused(true)
                assertFalse(input.holdForExit(view, 300, 500))
                phase = Phase.RED
                publish(Color.RED)
            }
            SystemClock.sleep(160)
            assertEquals("Hidden consumer kept presenting", 0, redFrames.get())
            runner.runOnMainSync {
                input.setPresentationPaused(false)
                input.setPresentationPaused(false)
            }
            awaitFrame("Resume must deliver the static frame without a new draw", redFrames, 1)
            assertTrue("Queued frame must use fallback", declinedPending.get() > 0)
            val previous = cyanFrames.get()
            runner.runOnMainSync {
                phase = Phase.CYAN
                publish(Color.CYAN)
            }
            awaitFrame("Missing last frame", cyanFrames, previous + 1)
            val path = FullscreenGeometry(90, 150, 300, 500, 480, 800, 15f, 30f)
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
                    card.scaleX = path.coverScale(view.width, view.height)
                    card.scaleY = card.scaleX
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

    @Test fun expandingToThePhoneAspectNeverOverzoomsItsCenterMarker() = checkExpansion(336, 588)

    @Test fun wideWindowExpandsIntoPortraitWithoutBlackOrMissingFrames() = checkExpansion(336, 192)

    @Test fun smallWindowKeepsItsCenterMarkerDuringRelayout() = checkExpansion(140, 246)

    @Test fun toolbarKeepsItsOffsetWhenTheScreenHasAStatusBar() = checkExpansion(270, 472, 38)

    @Test fun wideToolbarOpensBelowTheStatusBarWithoutOverlappingText() = checkExpansion(336, 192, 38, 180)

    @Test fun dragFromStatusBarStillAnimatesToThePhysicalTop() = checkExpansion(140, 246, 38, 38)

    private fun checkExpansion(w: Int, h: Int, topInset: Int = 0, cardTop: Int = (800 - h) / 2) {
        val contentHeight = 800 - topInset
        val toolbarErrors = mutableListOf<Int>()
        val toolbarReds = mutableListOf<Int>()
        val cardLeft = (360 - w) / 2
        val edges = mutableListOf<Int>()
        val bands = mutableListOf<Int>()
        var minStatusColor = 255
        var statusFrames = 0
        val centerErrors = mutableListOf<Int>()
        val markerWidth = (if (topInset > 0) w else minOf(w, h)) / 5
        // Scan below the title even when a wide card is shorter than twice its toolbar.
        val markerRow = cardTop + if (topInset > 0 && w > h) h * 2 / 3 else h / 2
        val initialWidth = (markerWidth - 2)..(markerWidth + 3)
        assumeTrue(app.packageName.endsWith(".verification"))
        val displays = app.getSystemService(DisplayManager::class.java)
        val images = ImageReader.newInstance(360, 800, PixelFormat.RGBA_8888, 4)
        val host = checkNotNull(displays.createVirtualDisplay("MiniWindow exit test", 360, 800, 160,
            images.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION))
        val flags = WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val session = VirtualDisplaySession(app)
        val source = WindowSurfaceTexture(w, h)
        val stageReady = CountDownLatch(1)
        val initial = CountDownLatch(1)
        val done = CountDownLatch(1)
        val widths = mutableListOf<Int>()
        var backdrop: Presentation? = null
        var content: Presentation? = null
        var zoom: FullscreenTransition? = null
        lateinit var card: WindowCard
        var transferCount = 0
        var targetDrawn = false
        var framesAtSubmission = 0
        var coverAlpha = 0f
        var measuring = false
        var lost = 0
        var resized = false
        var sourceId = -1
        images.setOnImageAvailableListener({ r ->
            r.acquireLatestImage()?.use { frame ->
                val plane = frame.planes[0]
                val bytes = plane.buffer
                stageReady.countDown()
                fun channel(x: Int, c: Int) =
                    bytes.get(markerRow * plane.rowStride + x * plane.pixelStride + c).toInt() and 255
                if (channel(180, 1) < 120) {
                    if (measuring) lost++
                    return@use
                }
                if (channel(180, 0) > 110 || channel(180, 2) > 120) return@use
                // A narrow card leaves yellow backdrop pixels inside the scan line.
                fun isGreen(x: Int) = channel(x, 0) < 110 && channel(x, 1) > 120 && channel(x, 2) < 120
                val marker = (100..260).count(::isGreen)
                if (!measuring && channel(180, 1) > 248 && marker in initialWidth) initial.countDown()
                if (measuring && !targetDrawn) {
                    widths.add(marker)
                    val start = (100..260).firstOrNull(::isGreen) ?: -1
                    centerErrors.add(kotlin.math.abs(start + marker / 2 - 180))
                    if (topInset > 0) {
                        // Locate the cyan top, first green row and toolbar independently.
                        // A frozen gap at the physical top must fail even if text stays aligned.
                        fun component(y: Int, c: Int) =
                            bytes.get(y * plane.rowStride + 180 * plane.pixelStride + c).toInt() and 255
                        val top = (0..399).firstOrNull {
                            component(it, 0) < 110 && component(it, 1) > 140 && component(it, 2) > 140
                        } ?: -1
                        val ink = (0..399).firstOrNull {
                            component(it, 0) < 110 && component(it, 1) > 140 && component(it, 2) < 110
                        } ?: -1
                        edges.add(top)
                        if (top in 0..topInset / 2) {
                            statusFrames++
                            // A flat toolbar must not pick up a shadow, tint or content below it.
                            for (y in top + 2 until topInset) {
                                minStatusColor = minOf(minStatusColor, component(y, 1), component(y, 2))
                            }
                        }
                        bands.add(ink - top - marker * 2 / 5)
                        val toolbar = (0..399).filter { component(it, 1) < 110 && component(it, 2) > 140 }
                        val row = toolbar.firstOrNull() ?: -1
                        val end = toolbar.lastOrNull() ?: -1
                        if (row >= 0) toolbarReds.add(component((row + end) / 2, 0))
                        val expected = ink + marker * 17 / 20
                        toolbarErrors.add(maxOf(kotlin.math.abs(row - expected),
                            kotlin.math.abs(end - expected - marker / 5)))
                    }
                }
            }
        }, Handler(Looper.getMainLooper()))
        try {
            runner.runOnMainSync {
                val stage = Presentation(app, host.display)
                backdrop = stage
                stage.window?.addFlags(flags)
                val base = FrameLayout(stage.context).apply { setBackgroundColor(Color.YELLOW) }
                card = WindowCard(stage.context).apply {
                    translationX = cardLeft.toFloat()
                    translationY = cardTop.toFloat()
                }
                val view = TextureView(stage.context)
                view.setSurfaceTexture(source)
                card.addView(view, FrameLayout.LayoutParams(-1, -1))
                val left = if (base.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START
                base.addView(card, FrameLayout.LayoutParams(w, h, Gravity.TOP or left))
                stage.setContentView(base)
                stage.show()
            }
            // A static presentation can send its only buffer before TextureView is attached.
            assertTrue("Host surface did not render", stageReady.await(3, TimeUnit.SECONDS))
            runner.runOnMainSync {
                sourceId = session.connect(source, w, h, 160)
                val task = Presentation(app, checkNotNull(displays.getDisplay(sourceId)))
                content = task
                task.window?.addFlags(flags)
                task.setContentView(object : View(task.context) {
                    private val paint = android.graphics.Paint().apply { color = Color.GREEN }
                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val full = width == 360 && height == contentHeight
                        // A resize may initially present the previous layout in a letterbox.
                        // Exercise that extra draw for a drag, and a static page for the menu.
                        val transitional = full && !resized && topInset > 0 && cardTop == topInset
                        if (full) resized = true
                        if (transitional) postInvalidateOnAnimation()
                        canvas.drawColor(Color.CYAN)
                        paint.color = Color.GREEN
                        val start = if (topInset > 0) width * .08f else 0f
                        val half = (if (topInset > 0) width else minOf(width, height)) * .1f
                        canvas.drawRect(width * .5f - half, start, width * .5f + half, height.toFloat(), paint)
                        if (topInset > 0) {
                            // The toolbar changes color between layouts to detect superimposed text.
                            paint.color = when {
                                transitional -> Color.rgb(128, 0, 255)
                                full -> Color.BLUE
                                else -> Color.MAGENTA
                            }
                            canvas.drawRect(width * .2f, width * .25f, width * .8f, width * .29f, paint)
                        }
                    }
                })
                task.show()
            }
            assertTrue("Initial compact surface did not render", initial.await(3, TimeUnit.SECONDS))
            runner.runOnMainSync {
                measuring = true
                val animation = FullscreenTransition(card, FullscreenGeometry(
                    cardLeft, cardTop, w, h, 360, contentHeight, 22f, 0f, topInset),
                    freeze = { it(false) },
                    transfer = {
                        framesAtSubmission = edges.size
                        transferCount++
                        session.stopOutputAfterMove()
                        true
                    },
                    // ImageReader can receive the last submitted buffer after transfer.
                    targetDrawn = {
                        targetDrawn = true
                        true
                    },
                    finish = {
                        coverAlpha = card.alpha
                        done.countDown()
                    })
                zoom = animation
                assertTrue(animation.prepareLayout(session, 160))
                assertFalse(animation.prepareLayout(session, 160))
                animation.play()
            }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            runner.runOnMainSync { measuring = false }
            runner.sendStatus(2, Bundle().apply {
                putString("exitMarker", "resized=$resized, dark=$lost, dx=${centerErrors.maxOrNull()}, widths=$widths")
                if (topInset > 0) {
                    putString("toolbarErrors", toolbarErrors.toString())
                    putString("toolbarReds", toolbarReds.toString())
                    putString("statusCoverage",
                        "behindIcons=$minStatusColor, submitted=$framesAtSubmission, edge=$edges, height=$bands")
                }
            })
            assertTrue("Original task did not receive the new size", resized)
            assertEquals("Prepared cover must not blend with an unsettled app", 1f, coverAlpha, 0f)
            assertEquals(1, transferCount)
            assertEquals(0, lost)
            assertTrue("No live frames", widths.isNotEmpty())
            if (topInset > 0) {
                assertEquals(widths.size, toolbarErrors.size)
                assertTrue("Missing physical top: $edges", edges.last() in 0..1 && edges.min() >= 0)
                assertTrue("Top edge still moving at transfer: $edges",
                    framesAtSubmission > 0 && edges[framesAtSubmission - 1] <= 2)
                assertTrue("Status area was not visible", statusFrames >= 3)
                assertTrue("Shaded status background: $minStatusColor", minStatusColor >= 248)
                assertTrue("Status area popped into view: $bands", bands.count { it in 4..34 } >= 3)
                assertTrue("Background stopped at content: $bands", bands.last() in 35..41)
                // A delayed texture swap must not pull the toolbar away from the moving edge.
                assertTrue("Content and edge diverged: $edges, $bands", edges.indices.all { i ->
                    kotlin.math.abs(bands[i] - topInset * (1f - edges[i].toFloat() / cardTop)) <= 4f
                })
                assertTrue("Reverse motion: $edges", edges.zipWithNext().all { (a, b) -> b - a <= 2 })
                assertTrue("Shifted or double toolbar: $toolbarErrors", toolbarErrors.max() <= 5)
                assertEquals(widths.size, toolbarReds.size)
                assertTrue("Missing toolbar handoff: $toolbarReds",
                    toolbarReds.first() >= 248 && toolbarReds.last() <= 7)
                assertTrue("Overlapping layouts: $toolbarReds",
                    toolbarReds.all { it >= 248 || it <= 7 } && toolbarReds.zipWithNext().all { (a, b) -> b - a <= 7 })
            }
            assertTrue("Horizontal shift: $centerErrors", centerErrors.max() <= 2)
            assertTrue("Snapped back after zoom: $widths", widths.max() <= 77)
            assertTrue("Mid-animation shrink: $widths", widths.zipWithNext().all { (a, b) -> a - b <= 3 })
            assertTrue("Final marker should be 72 pixels: $widths", widths.last() in 70..74)
        } finally {
            runner.runOnMainSync {
                images.setOnImageAvailableListener(null, null)
                zoom?.cancel()
                content?.dismiss()
                session.release()
                backdrop?.dismiss()
                if (!source.isReleased) source.release()
                host.release()
                images.close()
            }
        }
    }
}
