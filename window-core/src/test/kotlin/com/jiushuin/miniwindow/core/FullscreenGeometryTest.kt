package com.jiushuin.miniwindow.core

import org.junit.Assert.*
import org.junit.Test

class FullscreenGeometryTest {
    @Test fun endsInExactFullscreenState() {
        val motion = FullscreenGeometry(207, 176, 648, 1140, 1080, 2400, 52f, 96f)
        motion.update(-0.2f)
        assertEquals(648f, motion.visibleWidth, .01f)
        assertEquals(1140f, motion.visibleHeight, .01f)
        assertEquals(207f, motion.x, 0f)
        assertEquals(176f, motion.y, 0f)
        var width = motion.visibleWidth
        var height = motion.visibleHeight
        for (i in 1..144) {
            motion.update(i / 144f)
            assertTrue(motion.visibleWidth >= width)
            assertTrue(motion.visibleHeight >= height)
            width = motion.visibleWidth
            height = motion.visibleHeight
        }
        motion.update(1.2f)
        assertEquals(0f, motion.x, 0f)
        assertEquals(0f, motion.y, 0f)
        assertEquals(1080f, motion.visibleWidth, 0f)
        assertEquals(2400f, motion.visibleHeight, 0f)
        assertEquals(96f, motion.radius, 0f)
    }

    @Test fun physicalFrameReachesTheTopWithoutPushingTheToolbarUp() {
        for (top in listOf(116, 137, 513)) for (at in listOf(0f, .22f, Float.POSITIVE_INFINITY)) {
            val path = FullscreenGeometry(125, top, 810, 1416, 1080, 2284, 54f, 0f, contentTop = 116)
            var edge = top.toFloat()
            var status = 0f
            for (i in 0..144) {
                val t = i / 144f
                path.update(t, path.revealProgress(t, at))
                val parent = path.frameScale(810, 1416)
                val fit = path.coverScale(1080, 2284) / parent
                val surfaceTop = path.frameTop + path.statusHeight
                assertEquals(top * (1f - t), path.frameTop, .001f)
                assertEquals(t * 116f, path.statusHeight, .001f)
                assertEquals(path.y, surfaceTop, .001f)
                assertEquals(path.y + 274 * path.visibleWidth / 1080, surfaceTop + 274 * fit * parent, .001f)
                assertTrue(path.frameTop in -.001f..(edge + .001f))
                assertTrue(path.statusHeight in (status - .001f)..(status + 3f))
                assertTrue(1416 * parent + .001f >= path.frameHeight)
                edge = path.frameTop
                status = path.statusHeight
            }
            assertEquals(0f, path.frameTop, 0f)
            assertEquals(116f, path.y, 0f)
            assertEquals(2400f, path.frameHeight, 0f)
        }
    }

    @Test fun toolbarChangesOnceWithoutCrossfadingOrEnlargingTheOldFrame() {
        val path = FullscreenGeometry(125, 137, 810, 1416, 1080, 2284, 54f, 0f, contentTop = 116)
        for (at in listOf(0f, .09f, .24f, .46f, Float.POSITIVE_INFINITY)) {
            var last = 0f
            for (i in 0..144) {
                val t = i / 144f
                val opacity = path.layoutOpacity(t, at)
                assertTrue(opacity == 0f || opacity == 1f)
                assertTrue(opacity >= last)
                if (t < at || !at.isFinite()) assertEquals(0f, opacity, 0f)
                val reveal = path.revealProgress(t, at)
                if (t <= .33f && opacity == 0f) {
                    path.update(t, reveal)
                    assertEquals(path.visibleWidth / 810f, path.frameHeight / 1416f, .0001f)
                }
                last = opacity
            }
            assertEquals(if (at.isFinite()) 1f else 0f, last, 0f)
        }
        val centered = FullscreenGeometry(125, 137, 810, 1416, 1080, 2400, 54f, 0f)
        assertEquals(.5f, centered.layoutOpacity(.09f, 0f), .001f)
    }

    @Test fun heldTextureUsesUniformScaleEvenWhenTheScreenIsTaller() {
        val motion = FullscreenGeometry(43, 68, 540, 945, 1080, 2400, 28f, 0f)
        assertEquals(1f, motion.coverScale(540, 945), 0f)
        for (i in 0..120) {
            motion.update(i / 120f)
            val scale = motion.coverScale(540, 945)
            assertEquals(motion.visibleHeight, 945 * scale, .001f)
            assertTrue(540 * scale >= motion.visibleWidth - .001f)
        }
        assertEquals(2400f / 945, motion.coverScale(540, 945), .001f)
    }

    @Test fun landscapeNeverLeavesVerticalGapsOrAnOffset() {
        val motion = FullscreenGeometry(-10, 0, 1650, 1020, 2400, 1080, 44f, 0f)
        for (i in 0..144) {
            motion.update(i / 144f)
            val scale = motion.coverScale(1650, 1020)
            assertEquals(motion.visibleWidth, 1650 * scale, .001f)
            assertTrue(1020 * scale >= motion.visibleHeight - .001f)
        }
        assertEquals(0f, motion.x, 0f)
        assertEquals(0f, motion.y, 0f)
    }

    @Test fun compactFrameStaysAtItsOwnAspectUntilTheReplacementCanCoverIt() {
        for (arrival in listOf(0f, .12f, .24f, .4f, Float.POSITIVE_INFINITY)) {
            val motion = FullscreenGeometry(320, 153, 420, 735, 1080, 2400, 28f, 0f)
            var lastBottom = motion.y + motion.visibleHeight
            var lastTop = motion.y
            for (i in 0..144) {
                val t = i / 144f
                val reveal = motion.revealProgress(t, if (t < arrival) Float.POSITIVE_INFINITY else arrival)
                motion.update(t, reveal)
                if (t <= minOf(arrival + .08f, .33f)) {
                    assertEquals(motion.visibleWidth / 420f, motion.visibleHeight / 735f, .0001f)
                }
                assertTrue(motion.y <= lastTop + .001f)
                assertTrue(motion.y + motion.visibleHeight >= lastBottom - .001f)
                lastBottom = motion.y + motion.visibleHeight
                lastTop = motion.y
            }
            assertEquals(0f, lastTop, .001f)
            assertEquals(2400f, lastBottom, .001f)
        }
    }

    @Test fun destinationScaleEndsAtOneWithoutOvershootingOnTallScreens() {
        for (wide in listOf(false, true)) {
            val w = if (wide) 1774 else 1014
            val h = if (wide) 1014 else 1774
            val sw = if (wide) 2400 else 1080
            val sh = if (wide) 1080 else 2400
            val motion = FullscreenGeometry(24, 138, w, h, sw, sh, 72f, 0f)
            var last = motion.coverScale(sw, sh)
            var left = motion.x
            var top = motion.y
            for (frame in 1..144) {
                motion.update(frame / 144f)
                val scale = motion.coverScale(sw, sh)
                assertTrue(scale >= last && scale <= 1.00001f)
                assertTrue(motion.x <= left && motion.y <= top)
                left = motion.x
                top = motion.y
                last = scale
            }
            assertEquals(1f, last, .0001f)
        }
    }

    @Test fun everyAspectFillsTheWholeAnimatedRectangleBeforeTheMove() {
        for ((w, h) in listOf(540 to 945, 945 to 540, 800 to 800)) {
            val motion = FullscreenGeometry(42, 231, w, h, 1080, 2400, 32f, 0f)
            for (i in 0..120) {
                motion.update(i / 120f)
                val scale = motion.coverScale(w, h)
                assertTrue(w * scale + .001f >= motion.visibleWidth)
                assertTrue(h * scale + .001f >= motion.visibleHeight)
            }
            assertEquals(0f, motion.radius, 0f)
            assertEquals(1080f, motion.visibleWidth, 0f)
            assertEquals(2400f, motion.visibleHeight, 0f)
        }
    }

    @Test fun wideWindowCoversPortraitScreenBeforeGivingUpTheOldBuffer() {
        val path = FullscreenGeometry(32, 814, 1015, 580, 1080, 2400, 40f, 0f)
        assertTrue(path.turns)
        var lastOpacity = 0f
        var lastTop = 814f
        var lastBottom = 1394f
        for (i in 0..144) {
            val t = i / 144f
            path.update(t)
            val opacity = path.layoutOpacity(t, .08f)
            assertTrue(opacity >= lastOpacity)
            assertEquals(0f, path.layoutOpacity(t, Float.POSITIVE_INFINITY), 0f)
            assertTrue(path.frameTop <= lastTop + .001f)
            assertTrue(path.frameTop + path.frameHeight >= lastBottom - .001f)
            assertTrue(path.coverScale(1080, 2400) <= 1.00001f)
            if (opacity > 0f && opacity < 1f) {
                assertEquals(path.frameHeight, path.visibleWidth, path.visibleWidth * .12f)
            }
            lastOpacity = opacity
            lastTop = path.frameTop
            lastBottom = path.frameTop + path.frameHeight
        }
        assertEquals(1f, lastOpacity, 0f)
        assertEquals(0f, lastTop, 0f)
        assertEquals(2400f, lastBottom, 0f)
    }

    @Test fun wideToolbarOpensFromBothGapsAndHandsOffOnceBelowTheStatusBar() {
        for (top in listOf(0, 137, 910, 1705, 1820)) {
            for (at in listOf(0f, .10f, .42f, Float.POSITIVE_INFINITY)) {
                val path = FullscreenGeometry(33, top, 1014, 580, 1080, 2284, 52f, 0f, contentTop = 116)
                var edge = top.toFloat()
                var bottom = edge + 580f
                var status = 0f
                var opacity = 0f
                for (i in 0..144) {
                    val t = i / 144f
                    path.update(t, path.revealProgress(t, at))
                    val alpha = path.layoutOpacity(t, at)
                    assertTrue(alpha == 0f || alpha == 1f)
                    assertTrue(alpha >= opacity)
                    if (t <= at) assertEquals(0f, alpha, 0f)
                    if (alpha == 0f && t < .33f) {
                        assertEquals(path.visibleWidth / 1014, path.frameHeight / 580, .0001f)
                    }
                    assertTrue(path.frameTop <= edge + .001f)
                    assertTrue(path.frameTop + path.frameHeight >= bottom - .001f)
                    assertEquals((2400 - path.frameHeight) * top / 1820f, path.frameTop, .001f)
                    assertTrue(path.statusHeight >= status)
                    assertTrue(path.coverScale(1080, 2284) <= 1.00001f)
                    edge = path.frameTop
                    bottom = edge + path.frameHeight
                    status = path.statusHeight
                    opacity = alpha
                }
                assertEquals(if (at.isFinite()) 1f else 0f, opacity, 0f)
                assertEquals(0f, edge, .001f)
                assertEquals(116f, path.y, .001f)
                assertEquals(2400f, bottom, .001f)
            }
        }
    }

    @Test fun delayedPortraitBufferCoversTheWideToolbarBeforeTheTallCropOpens() {
        // Same 336 x 192 source and 360 x 800 host as WindowSurfaceTextureTest.
        // The compact toolbar must not grow to cover the taller viewport.
        for (arrival in listOf(0, 33, 60, 83, 100, 125, 143, 150)) {
            for (step in listOf(7, 11, 16, 24)) {
                val path = FullscreenGeometry(12, 180, 336, 192, 360, 762, 22f, 0f, 38)
                var previousWidth = 67.2f
                var previousTop = 180f
                for (ms in (0 until 300 step step) + 300) {
                    val t = ms / 300f
                    val readyAt = if (ms < arrival) Float.POSITIVE_INFINITY else arrival / 300f
                    val reveal = path.revealProgress(t, readyAt)
                    path.update(path.wideProgress(t), reveal)
                    val visible = path.layoutOpacity(t, readyAt) == 1f
                    if (!visible) assertEquals("arrival=$arrival elapsed=$ms", 0f, reveal, 0f)
                    if (ms < arrival) assertFalse(visible)
                    val marker = if (visible) 72f * path.coverScale(360, 762)
                        else 67.2f * path.frameScale(336, 192)
                    assertTrue("toolbar grew to $marker before handoff", marker <= 72.01f)
                    assertTrue("toolbar snapped back", marker >= previousWidth - .01f)
                    assertTrue("edge reversed", path.frameTop <= previousTop + .001f)
                    previousWidth = marker
                    previousTop = path.frameTop
                }
                assertEquals(72f, previousWidth, .001f)
                assertEquals(0f, previousTop, .001f)
            }
        }
    }

    @Test fun wideExpansionKeepsBothSideGapsInProportion() {
        for (left in listOf(0, 21, 348, 810)) {
            val path = FullscreenGeometry(left, 137, 1587, 907, 2400, 1080, 55f, 0f)
            assertFalse(path.turns)
            for (i in 0..144) {
                val t = i / 144f
                path.update(t, path.revealProgress(t, .24f))
                val space = 2400 - path.visibleWidth
                assertEquals(space * left / 813, path.x, .001f)
                assertTrue(path.x >= 0 && path.x <= space + .001f)
            }
        }
    }

    @Test fun aWideWindowAgainstTheLowerEdgeExpandsWithoutPullingAway() {
        for ((sw, sh) in listOf(1080 to 2400, 2160 to 1800)) {
            val gap = sh - 580
            for (top in listOf(0, 137, gap / 2, gap - 120, gap)) {
                val path = FullscreenGeometry(32, top, 1015, 580, sw, sh, 40f, 0f)
                var upper = top.toFloat()
                var lower = upper + 580
                for (i in 0..144) {
                    val t = i / 144f
                    path.update(t, path.revealProgress(t, .18f))
                    val bottom = path.frameTop + path.frameHeight
                    assertTrue(path.frameTop <= upper + .001f && bottom >= lower - .001f)
                    assertEquals((sh - path.frameHeight) * top / gap, path.frameTop, .001f)
                    upper = path.frameTop
                    lower = bottom
                }
                assertEquals(0f, upper, .001f)
                assertEquals(sh.toFloat(), lower, .001f)
            }
        }
    }

    @Test fun landscapeRelayoutSwitchesOnceAfterTheNewFrameIsReady() {
        for (turn in listOf(0, -90, 90)) for (bar in listOf(0, 116)) {
            val path = FullscreenGeometry(87, 90, 972, 554, 2400, 1080 - bar, 42f, 0f, bar, turn)
            for (at in listOf(0f, .12f, .24f, .48f, Float.POSITIVE_INFINITY)) {
                var last = 0f
                var switches = 0
                for (i in 0..144) {
                    val elapsed = i / 144f
                    val alpha = path.layoutOpacity(elapsed, at)
                    assertTrue(alpha in last..1f)
                    if (elapsed <= at + .08f) assertEquals(0f, alpha, 0f)
                    assertTrue(alpha == 0f || alpha == 1f)
                    if (alpha != last) switches++
                    if (elapsed < .33f && alpha == 0f) assertEquals(0f, path.revealProgress(elapsed, at), 0f)
                    last = alpha
                }
                assertEquals(if (at.isFinite()) 1 else 0, switches)
                assertEquals(if (at.isFinite()) 1f else 0f, last, 0f)
            }
        }
    }

    @Test fun lockedLandscapeKeepsThePhysicalCenterWithOrWithoutAStatusBar() {
        for (turn in listOf(-90, 90)) for (inset in listOf(0, 63, 116)) {
            val path = FullscreenGeometry(87, 923, 972, 554, 2400, 1080 - inset, 42f, 0f,
                contentTop = inset, quarterTurn = turn)
            assertFalse(path.turns)
            assertEquals(1080, path.displayHeight)
            for (i in 0..144) {
                val t = i / 144f
                path.update(t, path.revealProgress(t, .08f))
                assertEquals(573 - 33 * t, path.x + path.visibleWidth * .5f, .001f)
                assertEquals(1200f, path.frameTop + path.frameHeight * .5f, .001f)
                assertEquals(t * inset, path.y - path.frameTop, .001f)
                assertTrue(path.coverScale(2400, 1080 - inset) <= 1.00001f)
            }
            assertEquals(2400f, path.visibleWidth, 0f)
            assertEquals(1080f, path.frameHeight, 0f)
            assertEquals(1080f - inset, path.visibleHeight, 0f)
        }
    }

    @Test fun landscapeExpansionSettlesTheTurnAndBothEdgesTogether() {
        for (direction in listOf(90, -90)) for (bar in listOf(0, 116)) {
            val path = FullscreenGeometry(33, 910, 1014, 580, 2400, 1080 - bar, 42f, 0f, bar, direction)
            assertTrue(path.startsWide)
            var width = 1014f
            var height = 580f
            val turns = (0..300).map { ms ->
                val time = ms / 300f
                val p = path.wideProgress(time)
                path.update(p, path.revealProgress(time, .08f))
                assertTrue(path.visibleWidth >= width - .001f)
                assertTrue(path.frameHeight >= height - .001f)
                if (ms > 290) {
                    assertTrue(path.visibleWidth - width < .2f)
                    assertTrue(path.frameHeight - height < .1f)
                }
                width = path.visibleWidth
                height = path.frameHeight
                p
            }
            assertEquals(0f, turns.first(), 0f)
            assertEquals(1f, turns.last(), 0f)
            assertTrue(turns[100] - turns[50] > turns[50])
            assertTrue(turns[150] - turns[100] > turns[250] - turns[200])
            assertTrue(turns.last() - turns[250] < .02f)
            assertEquals(2400f, width, 0f)
            assertEquals(1080f, height, 0f)
        }
    }

    @Test fun landscapeStatusBarStaysInsideTheFrameWhenTheDisplayDoesNotTurn() {
        for (inset in listOf(0, 63, 116)) {
            val path = FullscreenGeometry(407, 140, 1586, 907, 2400, 1080 - inset, 42f, 0f, inset)
            var top = 140f
            var bottom = 1047f
            for (i in 0..144) {
                val t = i / 144f
                path.update(t, path.revealProgress(t, .13f))
                assertTrue(path.frameTop <= top + .001f)
                assertTrue(path.frameTop + path.frameHeight >= bottom - .001f)
                assertEquals(inset * t, path.statusHeight, .001f)
                assertTrue(path.coverScale(2400, 1080 - inset) <= 1.00001f)
                top = path.frameTop
                bottom = top + path.frameHeight
            }
            assertEquals(0f, top, .001f)
            assertEquals(inset.toFloat(), path.y, .001f)
            assertEquals(1080f, bottom, .001f)
        }
    }
}
