package com.jiushuin.miniwindow.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowGeometryTest {
    @Test fun launchAnchorsStayInsideTheCurrentDisplayAndSystemBars() {
        for ((width, height) in listOf(1080 to 2400, 2400 to 1080, 1440 to 1440, 1280 to 720)) {
            val viewport = WindowGeometry.Viewport(width, height, 2f, 48, 32, 56)
            val halfW = width / 2
            val halfH = height / 2
            assertArrayEquals(intArrayOf(0, 0), viewport.clampLaunchAnchor(halfW, halfH, 400, 300))
            assertArrayEquals(intArrayOf(216 - halfW, 214 - halfH), viewport.clampLaunchAnchor(0, 0, 400, 300))
            assertArrayEquals(intArrayOf(halfW - 216, halfH - 198),
                viewport.clampLaunchAnchor(width, height, 400, 300))
        }
    }

    @Test fun draggingAllowsPartialOffscreenPlacementButKeepsTheGripReachable() {
        val viewport = WindowGeometry.Viewport(2000, 1000, 2f, 48, 32, 56)
        assertArrayEquals(intArrayOf(125, -26), viewport.clampDragOffset(125, -26, 500, 400))
        assertArrayEquals(intArrayOf(-1050, -252), viewport.clampDragOffset(-2000, -1000, 500, 400))
        assertArrayEquals(intArrayOf(1050, 540), viewport.clampDragOffset(2000, 1000, 500, 400))
    }

    @Test fun dragGlideProjectsVelocityAndRespectsDeadzoneCapAndWalls() {
        for (density in listOf(2f, 3f, 3.5f)) {
            val viewport = WindowGeometry.Viewport(1080, 2400, density, 96, 64, (28f * density).toInt())
            val dead = viewport.projectDragGlide(0f, 0f, 700, 1200, 10f * density, -10f * density)
            assertFalse(dead.hasVelocity)
            assertEquals(0, dead.targetX)
            assertEquals(0, dead.targetY)

            val freeVx = 280f * density
            val freeVy = -140f * density
            val free = viewport.projectDragGlide(0f, 0f, 700, 1200, freeVx, freeVy)
            assertTrue(free.hasVelocity)
            assertEquals(freeVx, free.vx, 0.001f)
            assertEquals(freeVy, free.vy, 0.001f)
            assertEquals((freeVx / WindowGeometry.DRAG_INERTIA_DECAY).toInt(), free.targetX)
            assertEquals((freeVy / WindowGeometry.DRAG_INERTIA_DECAY).toInt(), free.targetY)

            val capped = viewport.projectDragGlide(0f, 0f, 700, 1200, 1500f * density, 2000f * density)
            val expectedSpeed = WindowGeometry.DRAG_INERTIA_MAX_SPEED_DP * density
            assertEquals(expectedSpeed, kotlin.math.hypot(capped.vx, capped.vy), 0.1f)
            assertEquals(1500f / 2000f, capped.vx / capped.vy, 0.001f)

            val blockedTop = viewport.projectDragGlide(0f, -500f, 700, 1200, 100f * density, -500f * density, blockedTop = true)
            assertEquals(0f, blockedTop.vy, 0f)
            assertEquals(100f * density, blockedTop.vx, 0.001f)
            val blockedBottom = viewport.projectDragGlide(0f, 500f, 700, 1200, 0f, 500f * density, blockedBottom = true)
            assertEquals(0f, blockedBottom.vy, 0f)

            val wallHit = viewport.projectDragGlide(-380f, -480f, 700, 1200, -4000f * density, -4000f * density)
            val expectedMinX = (1080f * WindowGeometry.NORMAL_DRAG_EDGE_FRACTION - 540f).toInt()
            val expectedClamp = viewport.clampDragOffset(wallHit.targetX, wallHit.targetY, 700, 1200)
            assertArrayEquals(expectedClamp, intArrayOf(wallHit.targetX, wallHit.targetY))
            assertTrue(wallHit.targetX in (expectedMinX - 1)..(expectedMinX + 1))

            val outsideStart = -480f
            val outside = viewport.projectDragGlide(outsideStart, 0f, 700, 1200, 0f, 0f)
            assertEquals(-480, outside.targetX)

            val nan = viewport.projectDragGlide(12f, -34f, 700, 1200, Float.NaN, Float.POSITIVE_INFINITY)
            assertFalse(nan.hasVelocity)
            assertEquals(12, nan.targetX)
            assertEquals(-34, nan.targetY)
        }
    }

    @Test fun rubberBandAndCushionKeepInteriorExactAndBoundExcursions() {
        val density = 3f
        val limit = WindowGeometry.DRAG_INERTIA_OVERSHOOT_DP * density
        assertEquals(0f, WindowGeometry.rubberBand(0f, limit), 0f)
        assertEquals(0f, WindowGeometry.rubberBand(-5f, limit), 0f)
        assertEquals(0f, WindowGeometry.rubberBand(10f, 0f), 0f)
        val eps = 0.001f
        val slope = WindowGeometry.rubberBand(eps, limit) / eps
        assertEquals(1f, slope, 0.001f)
        assertTrue(WindowGeometry.rubberBand(10_000f, limit) < limit)

        val viewport = WindowGeometry.Viewport(1080, 2400, density, 96, 64, 84)
        val edgeMaxX = (1080f * (1f - WindowGeometry.NORMAL_DRAG_EDGE_FRACTION) - 540f)
        val targetX = edgeMaxX.toInt()
        viewport.cushionDragOffset(0f, 0f, 0f, 0f, targetX, 0, 700, 1200) { x, y ->
            assertEquals(0f, x, 0f)
            assertEquals(0f, y, 0f)
        }
        viewport.cushionDragOffset(targetX.toFloat(), 0f, 0f, 0f, targetX, 0, 700, 1200) { x, y ->
            assertEquals(targetX.toFloat(), x, 0f)
            assertEquals(0f, y, 0f)
        }
        viewport.cushionDragOffset(edgeMaxX + 500f, -2000f, 0f, 0f, targetX, -504, 700, 1200) { x, y ->
            assertTrue(x > edgeMaxX && x < edgeMaxX + limit)
            assertTrue(y < -504f && y > -504f - limit)
        }
    }

    @Test fun oversizeCardsKeepTopAndLeftPaddingOnSmallDisplays() {
        val viewport = WindowGeometry.Viewport(320, 240, 2f, 48, 32, 56)
        assertArrayEquals(intArrayOf(56, 94), viewport.clampLaunchAnchor(300, 220, 400, 300))
    }

    @Test fun cornersScaleWithTheVisibleShortSideInBothOrientations() {
        val fraction = WindowGeometry.cornerFraction(1200, 2640, 3f)
        assertEquals(fraction, WindowGeometry.cornerFraction(2640, 1200, 3f), 0f)
        assertEquals(66f, WindowGeometry.radius(900f, 1575f, fraction), .001f)
        for (w in 120..1150 step 7) {
            val h = w * 1.75f
            val radius = WindowGeometry.radius(w.toFloat(), h, fraction)
            assertEquals(fraction, radius / w, .0001f)
            assertEquals(radius, WindowGeometry.radius(h, w.toFloat(), fraction), .0001f)
            // Scaling an existing card and committing a new layout must give the same outline.
            assertEquals(radius, (66f * w / 900f), .001f)
        }
    }

    @Test fun launcherAndRuntimeAgreeWithClampingAndUserSizes() {
        for ((width, height) in listOf(1080 to 2400, 2400 to 1080, 800 to 800, 600 to 300, 240 to 180)) {
            for (wide in listOf(false, true)) {
                val options = WindowOptions(portrait = 87, landscape = 85)
                val host = WindowGeometry.initialSize(width, height, 3f, wide, options)
                val launcher = WindowGeometry.initialSize(width, height, 3f, wide, preferredWidth = host.width)
                assertEquals(host, launcher)
                assertTrue(host.width in 2..WindowGeometry.maxWidth(width))
                assertTrue(host.height in 2..WindowGeometry.maxHeight(height))
            }
        }
    }

    @Test fun quickstepEndsAtTheSameRadiusAfterCroppingEitherAxis() {
        for ((w, h) in listOf(1080 to 2400, 2400 to 1080)) {
            val fraction = WindowGeometry.cornerFraction(w, h, 2.625f)
            for (wide in listOf(false, true)) {
                val target = WindowGeometry.initialSize(w, h, 2.625f, wide)
                val width = (target.width and -2).toFloat()
                val height = (target.height and -2).toFloat()
                val scale = WindowGeometry.coverScale(width, height, w, h)
                val radius = WindowGeometry.radius(width, height, fraction)
                val sourceRadius = radius / scale
                assertEquals(fraction * minOf(width / scale, height / scale), sourceRadius, .001f)
                assertTrue(width / scale <= w + .001f && height / scale <= h + .001f)
            }
        }
    }

    @Test fun springReleaseSoftensTheFirstJumpAndArrivesWithoutASecondSnap() {
        // First observed change after release was 128 -> 169, with a final width of 337.
        val start = 128f
        val delta = 337f - start
        fun visible(raw: Float): Float {
            val t = (raw - start) / delta
            return start + (raw - start) * WindowGeometry.swipeDisplacementWeight(t)
        }
        assertEquals(start, visible(start), .001f)
        assertTrue(visible(169f) - start < 16f)
        assertTrue((128..337).zipWithNext().all { (a, b) -> visible(a.toFloat()) < visible(b.toFloat()) })
        assertEquals(334f, visible(334f), .1f)
        assertEquals(337f, visible(337f), .001f)
        assertEquals(1f, WindowGeometry.swipeDisplacementWeight(1.1f), 0f)
    }

    @Test fun springSmoothingAbsorbsAnUnevenFrameWithoutASecondAnimation() {
        // Times and observed widths from one large-window release, measured at 360 x 800.
        val time = listOf(0, 12, 26, 39, 49, 58, 68, 81, 95, 107, 121, 135, 147, 161, 178, 191, 267, 280)
        val width = listOf(128, 135, 141, 151, 174, 184, 200, 224, 272, 272, 276, 290, 295, 304, 312, 318, 337, 337)
        var displayed = width.first().toFloat()
        for (i in 1 until time.size) {
            val dt = (time[i] - time[i - 1]).toLong()
            val change = (width[i] - displayed) * WindowGeometry.swipeFollowFraction(dt, 1f)
            assertTrue(change in 0f..35f)
            displayed += change
            assertTrue(displayed <= width[i])
        }
        assertTrue(WindowGeometry.swipeAligned(1f, 337f - displayed, 337f))
        assertFalse(WindowGeometry.swipeAligned(1f, 8f, 337f))
        assertFalse(WindowGeometry.swipeAligned(.7f, 0f, 337f))
        assertEquals(0f, WindowGeometry.swipeFollowFraction(0, 1f), 0f)
        assertEquals(1f, WindowGeometry.swipeFollowFraction(7, 0f), 0f)
        assertEquals(WindowGeometry.swipeFollowFraction(16, 1f),
            WindowGeometry.swipeFollowFraction(8, .5f), .0001f)
    }

    @Test fun portraitPreviewAndLiveToolbarMeetAtTheSameRow() {
        val y = 390f // Fullscreen icon center including 116 px of status bar.
        for ((width, height) in listOf(596 to 1042, 810 to 1416, 1014 to 1774)) {
            val anchor = WindowGeometry.swipeAnchor(1080, 2400, width, height, 116)
            for (ratio in listOf(1f, 2f / 3, .5f)) {
                WindowGeometry.frameCrop(1080 * ratio, 2400 * ratio, width.toFloat(), height.toFloat(), anchor) {
                    l, top, r, bottom ->
                    assertEquals(116 * ratio, top, .001f)
                    assertEquals((y - 116) * width / 1080, (y * ratio - top) * width / (r - l), .001f)
                    assertEquals(width.toFloat() / height, (r - l) / (bottom - top), .001f)
                }
            }
        }
        assertEquals(.5f, WindowGeometry.swipeAnchor(1080, 2400, 810, 1416, 0), 0f)
        assertEquals(.5f, WindowGeometry.swipeAnchor(2400, 1080, 1416, 810, 116), 0f)
    }

    @Test fun centeredCropKeepsItsFocusInBothOrientations() {
        // Actual 1080 x 2400 to 1080 x 1890 handoff. A top crop displaced the
        // center by 255 buffer pixels at the moment the live task took over.
        for ((w, h) in listOf(1080f to 2400f, 2400f to 1080f)) {
            val tw = if (w < h) 1080f else 1890f
            val th = if (w < h) 1890f else 1080f
            for (i in 0..144) {
                val t = i / 144f
                val width = w + (tw - w) * t
                val height = h + (th - h) * t
                WindowGeometry.frameCrop(w, h, width, height) { l, top, r, bottom ->
                    assertEquals(w / 2, (l + r) / 2, .001f)
                    assertEquals(h / 2, (top + bottom) / 2, .001f)
                    assertEquals(width / height, (r - l) / (bottom - top), .001f)
                    assertTrue(l >= 0f && top >= 0f && r <= w && bottom <= h)
                    if (i == 144) assertEquals(255f, maxOf(l, top), .001f)
                }
            }
        }
    }

    @Test fun aSavedWidthNeverChangesTheCornerReference() {
        val opt = WindowOptions(portrait = 40)
        val size = WindowGeometry.initialSize(1200, 2640, 3f, false, opt, 720)
        assertEquals(720, size.width)
        val fraction = WindowGeometry.cornerFraction(1200, 2640, 3f)
        assertEquals(52.8f, WindowGeometry.radius(720f, 1260f, fraction), .001f)
        assertEquals(0f, WindowGeometry.radius(0f, 1200f, fraction), 0f)
    }

    @Test fun turningBetweenWideAndTallKeepsBoundsMonotoneAndPixelsSquare() {
        for (toWide in listOf(true, false)) {
            val sw = if (toWide) 684 else 1015
            val sh = if (toWide) 1197 else 580
            val dw = if (toWide) 1015 else 684
            val dh = if (toWide) 580 else 1197
            var lastW = sw.toFloat()
            var lastH = sh.toFloat()
            var lastBlend = 0f
            for (i in 0..144) {
                val t = i / 144f
                val w = WindowGeometry.turningSide(sw, dw, t)
                val h = WindowGeometry.turningSide(sh, dh, t)
                assertTrue((w - lastW) * (dw - sw) >= 0)
                assertTrue((h - lastH) * (dh - sh) >= 0)
                val blend = WindowGeometry.rotationBlend(w, h, toWide)
                assertTrue(blend >= lastBlend)
                if (i == 0) assertEquals(0f, blend, 0f)
                val old = WindowGeometry.coverScale(w, h, sw, sh)
                val new = WindowGeometry.coverScale(w, h, dw, dh)
                assertTrue(old * sw >= w - .001f && old * sh >= h - .001f)
                assertTrue(new * dw >= w - .001f && new * dh >= h - .001f)
                if (blend > 0f && blend < 1f) {
                    assertEquals(old * minOf(sw, sh), new * minOf(dw, dh), .111f * minOf(w, h))
                }
                lastW = w
                lastH = h
                lastBlend = blend
            }
            assertEquals(dw.toFloat(), lastW, 0f)
            assertEquals(dh.toFloat(), lastH, 0f)
            assertEquals(1f, lastBlend, 0f)
        }
    }

    @Test fun aLandscapeGestureLandsAtTheConfiguredSizeInEitherHomeOrientation() {
        for (short in listOf(720, 1080, 1220, 1440, 1800)) {
            for (percent in WindowOptions.LANDSCAPE_RANGE) {
                val config = WindowOptions(landscape = percent)
                val cached = (short * config.landscapeScale + .5f).toInt()
                for ((w, h) in listOf(short to short * 2, short * 2 to short)) {
                    val expected = WindowGeometry.initialSize(w, h, 2.625f, true, config)
                    assertEquals(expected, WindowGeometry.swipeSize(w, h, 2.625f, true, cached))
                }
            }
        }
        assertEquals(810, WindowGeometry.swipeSize(1080, 2400, 2.625f, false, 810).width)
        assertEquals(972, WindowGeometry.swipeSize(1080, 2400, 2.625f, true, 0).width)
        assertEquals(WindowGeometry.Size(1015, 580), WindowGeometry.swipeSize(1080, 2400, 2.625f, true, 1015))
        assertEquals(WindowGeometry.Size(1015, 580), WindowGeometry.initialSize(1080, 2400, 2.625f, true, preferredWidth = 1015))
    }

    @Test fun landscapeCardKeepsItsReadingAspectOnDifferentDisplays() {
        val screens = listOf(720 to 1280, 1080 to 2340, 1080 to 2400, 1220 to 2712,
            1440 to 3200, 1644 to 3840, 1600 to 2560, 1812 to 2176, 1536 to 2048)
        for ((short, long) in screens) for (density in listOf(1.5f, 2.625f, 3.5f)) {
            for (percent in WindowOptions.LANDSCAPE_RANGE) for (portraitHome in listOf(true, false)) {
                val w = if (portraitHome) short else long
                val h = if (portraitHome) long else short
                val cachedWidth = (short * percent + 50) / 100
                val preview = WindowGeometry.swipeSize(w, h, density, true, cachedWidth)
                val card = WindowGeometry.initialSize(w, h, density, true, WindowOptions(landscape = percent))
                assertEquals(preview, card)
                assertTrue(card.width in 2..WindowGeometry.maxWidth(w))
                assertTrue(card.height in 2..WindowGeometry.maxHeight(h))
                assertEquals(card.width / WindowGeometry.LANDSCAPE_ASPECT, card.height.toFloat(), .501f)
            }
        }
    }

    @Test fun landscapeSwipeKeepsTheLeadingToolbarAtTheTaskOriginAcrossBufferScales() {
        for ((w, h) in listOf(2400 to 1080, 2712 to 1220, 3200 to 1440, 1280 to 720, 2048 to 1536)) {
            for (rtl in listOf(false, true)) {
                val aspect = WindowGeometry.LANDSCAPE_ASPECT
                val anchor = WindowGeometry.swipeAnchorX(true, rtl)
                assertEquals(.5f, WindowGeometry.swipeAnchorX(false, rtl), 0f)
                for (scale in listOf(1f, .45f, .75f)) {
                    WindowGeometry.frameCrop(w * scale, h * scale, aspect, 1f, anchorX = anchor) { l, t, r, b ->
                        assertTrue(l >= 0f && r <= w * scale && t >= 0f && b <= h * scale)
                        assertEquals(aspect, (r - l) / (b - t), .001f)
                        val start = if (rtl) w * scale - r else l
                        assertEquals(0f, start / scale, .001f)
                    }
                }
            }
        }
    }

    @Test fun landscapePreviewMovesBothEdgesAndTheCenterWithoutFoldingOrGaps() {
        val vertices = FloatArray(WindowGeometry.PREVIEW_COORDINATES)
        for (width in listOf(720f, 1014f, 1600f)) for (ratio in listOf(1.78f, 2f, 2.22f, 2.4f, 3f)) {
            val height = width / WindowGeometry.LANDSCAPE_ASPECT
            val full = height * ratio
            val top = height * .11f
            for (start in listOf(0f, 1f)) for (step in 0..100) {
                WindowGeometry.landscapePreview(vertices, width, height, full, top, start, step / 100f)
                val stride = (WindowGeometry.PREVIEW_DIVISIONS + 1) * 2
                for (index in vertices.indices step 2) {
                    if (index % stride > 0) assertTrue(vertices[index] > vertices[index - 2])
                    if (index >= stride) assertTrue(vertices[index + 1] > vertices[index + 1 - stride])
                }
                assertTrue(vertices.first() <= .001f && vertices[stride - 2] >= width - .001f)
                assertEquals(height, vertices.last(), .001f)
                if (step == 0) assertEquals(-start * (full - width), vertices.first(), .001f)
                if (step == 100) {
                    assertEquals(0f, vertices.first(), .001f)
                    assertEquals(-top, vertices[1], .001f)
                    assertEquals(height * .4f - top, vertices[2 * stride + 1], .001f)
                    assertEquals(height * .8f, vertices[4 * stride + 1], .001f)
                    assertEquals(width, vertices[stride - 2], .001f)
                    assertEquals(width * .5f, (vertices[4] + vertices[6]) * .5f, .001f)
                }
            }
        }
    }

    @Test fun landscapePreviewClosesOnlyTheSourceStripBeforeHandoff() {
        val vertices = FloatArray(WindowGeometry.PREVIEW_COORDINATES)
        val stride = (WindowGeometry.PREVIEW_DIVISIONS + 1) * 2
        for (height in listOf(480f, 720f, 1080f, 1440f)) {
            val width = height * WindowGeometry.LANDSCAPE_ASPECT
            for (top in listOf(0f, height * .07f, height * .12f, height * .30f)) {
                var previous = 0f
                for (step in 0..60) {
                    WindowGeometry.landscapePreview(vertices, width, height, height * 2.2f, top, 0f, step / 60f)
                    assertTrue(vertices[1] <= previous + .001f)
                    if (step == 0 || top == 0f) assertEquals(0f, vertices[1], .001f)
                    if (step >= 40) assertEquals(-top, vertices[1], .001f)
                    for (row in 1..WindowGeometry.PREVIEW_DIVISIONS) {
                        val index = row * stride + 1
                        assertTrue(vertices[index] > vertices[index - stride])
                    }
                    assertEquals(height, vertices.last(), .001f)
                    previous = vertices[1]
                }
            }
        }
    }

    @Test fun turningNeverSkipsTheFirstPartOfTheShrinkingEdge() {
        val height = WindowGeometry.turningSide(1417, 580, .1f)
        assertEquals(1333.3f, height, .01f)
        val width = WindowGeometry.turningSide(810, 1015, .1f)
        assertTrue(width in 810f..815f)
    }

    @Test fun swipeReleaseTurnsGraduallyAndKeepsTheDiagonalInsideTheDisplay() {
        assertEquals(1f, WindowGeometry.swipeTurnFraction(0, 0f), 0f)
        assertEquals(.25f, WindowGeometry.swipeTurnFraction(70, 1f), .001f)
        assertEquals(.75f, WindowGeometry.swipeTurnFraction(280, 2f), .001f)
        assertEquals(27f / 28f, WindowGeometry.swipeTurnFraction(210, 1f), .001f)
        assertEquals(WindowGeometry.swipeTurnFraction(95, 1f), WindowGeometry.swipeTurnFraction(190, 2f), 0f)
        for (short in listOf(720, 1080, 1440)) {
            for (width in listOf(.55f, .9f, .94f)) {
                var previous = 0f
                for (ms in 0L..300L) {
                    val t = WindowGeometry.swipeTurnFraction(ms, 1f)
                    // Peak slope is about 2.21 over the 280 ms turn.
                    assertTrue(t >= previous && t - previous <= .008f)
                    previous = t
                    val w = width * short
                    val h = w / WindowGeometry.LANDSCAPE_ASPECT
                    val radians = t * Math.PI / 2
                    val extent = w * kotlin.math.sin(radians) + h * kotlin.math.cos(radians)
                    for (y in listOf(.28f, .5f, .72f)) {
                        val center = (y + (.5f - y) * t) * short
                        WindowGeometry.swipeTurn(w, h, center, short.toFloat(), t) { scale, shift ->
                            assertTrue(scale in .87f..1f)
                            assertTrue(center + shift - extent * scale / 2 >= -.001)
                            assertTrue(center + shift + extent * scale / 2 <= short + .001)
                            if (ms == 0L || ms >= 280L) {
                                assertEquals(1f, scale, 0f)
                                assertEquals(0f, shift, 0f)
                            }
                        }
                    }
                }
                assertEquals(1f, previous, 0f)
            }
        }
    }

    @Test fun landscapeReleaseMovesOffTheEdgeAndEasesIntoTheExactPreview() {
        // The two directions mirror the same 1080px short axis. These are the
        // release and destination sizes of a wide task on a portrait launcher.
        for (start in listOf(245f, 835f)) {
            var gap = kotlin.math.abs(start - 540f)
            var lastScale = 1f
            for (ms in 0L..280L) {
                val t = WindowGeometry.swipeTurnFraction(ms, 1f)
                val y = start + (540f - start) * WindowGeometry.swipeAcrossShortSide(t)
                WindowGeometry.swipeTurn(1041f - 27f * t, 468f + 112f * t, y, 1080f, t, gap) { scale, shift ->
                    val next = kotlin.math.abs(y + shift - 540f)
                    assertTrue("center reversed at $ms", next <= gap + .001f)
                    assertTrue("center jumped at $ms", gap - next < 4f)
                    assertTrue("abrupt resize at $ms", kotlin.math.abs(scale - lastScale) < .002f)
                    if (ms == 280L) {
                        assertEquals(0f, next, 0f)
                        assertEquals(1f, scale, 0f)
                    }
                    lastScale = scale
                    gap = next
                }
            }
        }
    }

    @Test fun earlyLandscapeReleaseCannotDriftBackAfterItsDiagonalFits() {
        for (start in listOf(297f, 783f)) for (interval in listOf(7L, 11L, 17L)) {
            var gap = Float.POSITIVE_INFINITY
            for (ms in 0L..300L step interval) {
                val t = WindowGeometry.swipeTurnFraction(ms, 1f)
                val y = start + (540f - start) * WindowGeometry.swipeAcrossShortSide(t)
                val width = 1318f - 304f * t
                val height = 594f - 14f * t
                WindowGeometry.swipeTurn(width, height, y, 1080f, t, gap) { scale, dy ->
                    val next = kotlin.math.abs(y + dy - 540f)
                    val radians = t * Math.PI / 2
                    val extent = width * kotlin.math.sin(radians) + height * kotlin.math.cos(radians)
                    assertTrue("corner outside display", next + extent * scale / 2 <= 540.001)
                    assertTrue("reversed after $ms ms", next <= gap + .001f)
                    gap = next
                }
            }
            assertEquals(0f, gap, 0f)
        }
    }

    @Test fun landscapeGestureUsesTheLaunchersAxesInBothDirections() {
        assertTrue(WindowGeometry.swappedSwipeAxes(2400f, 1080f, 480f, 1066f))
        assertFalse(WindowGeometry.swappedSwipeAxes(2400f, 1080f, 1066f, 480f))
        assertFalse(WindowGeometry.swappedSwipeAxes(1080f, 2400f, 480f, 1066f))
        for (reverse in listOf(false, true)) {
            for (x in listOf(240, 1200, 2010)) for (y in listOf(32, 256, 800)) {
                WindowGeometry.homeAnchor(x, y, 1080, 2400, reverse) { cx, cy ->
                    assertEquals(x, if (reverse) 2400 - cy else cy)
                    assertEquals(y, if (reverse) cx else 1080 - cx)
                    assertTrue(cx in 0..1080 && cy in 0..2400)
                    WindowGeometry.swipePreviewPose(cx, cy, 2400, 1080, reverse) { px, py, angle ->
                        assertEquals(x, px)
                        assertEquals(y, py)
                        assertEquals(if (reverse) 90f else -90f, angle, 0f)
                    }
                }
            }
        }
    }

    @Test fun previewCornersStayFixedWhenTheFirstPortraitBufferArrives() {
        for (reverse in listOf(false, true)) for (cy in listOf(790, 1200, 1610)) {
            for (dx in listOf(-507, 507)) for (dy in listOf(-290, 290)) {
                WindowGeometry.swipePreviewPose(540, cy, 2400, 1080, reverse) { x, y, angle ->
                    val cornerX = x + if (angle < 0) dy else -dy
                    val cornerY = y + if (angle < 0) -dx else dx
                    WindowGeometry.homeAnchor(cornerX, cornerY, 1080, 2400, reverse) { hx, hy ->
                        WindowGeometry.swipePreviewPose(540, cy, 1080, 2400, reverse) { px, py, next ->
                            assertEquals(0f, next, 0f)
                            assertEquals(hx, px + dx)
                            assertEquals(hy, py + dy)
                        }
                    }
                }
            }
        }
    }

    @Test fun projectionRespectsBufferScaleAndDisplayEdges() {
        assertEquals(300, ImeProjection.height(500, 1100, 950, 1400, 1200, 1200))
        assertEquals(0, ImeProjection.height(100, 500, 500, 1200, 600, 600))
        assertEquals(800, ImeProjection.height(-100, 500, -110, 600, 1000, 800))
        assertEquals(167, ImeProjection.height(100, 700, 300, 400, 1000, 1000))
    }

    @Test fun emptyRectanglesAndMissingBuffersHideTheIme() {
        assertEquals(0, ImeProjection.height(40, 30, 0, 70, 12, 600))
        assertEquals(0, ImeProjection.height(0, 50, 8, 40, 0, 1000))
        assertEquals(0, ImeProjection.height(0, 60, 30, 20, 100, 100))
    }
}
