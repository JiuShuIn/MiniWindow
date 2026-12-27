package com.jiushuin.miniwindow.core

import org.junit.Assert.*
import org.junit.Test

class ExpansionPathTest {
    @Test fun endsInExactFullscreenState() {
        val motion = ExpansionPath(207, 176, 648, 1140, 1080, 2400, 52f, 96f)
        motion.update(-0.2f)
        assertEquals(648f, motion.scale * motion.screenWidth, 0.01f)
        assertEquals(1140f, motion.scale * motion.crop, 0.5f)
        assertEquals(207f, motion.x, 0f)
        assertEquals(176f, motion.y, 0f)
        var crop = motion.crop
        var alpha = motion.previewAlpha
        for (i in 1..144) {
            motion.update(i / 144f)
            assertTrue(motion.crop >= crop)
            assertTrue(motion.previewAlpha in 0f..alpha)
            assertTrue(motion.scale in 0.6f..1f)
            crop = motion.crop
            alpha = motion.previewAlpha
        }
        motion.update(1.2f)
        assertEquals(2400, motion.crop)
        assertEquals(1f, motion.scale, 0f)
        assertEquals(0f, motion.x, 0f)
        assertEquals(0f, motion.y, 0f)
        assertEquals(0f, motion.previewAlpha, 0f)
    }

    @Test fun heldTextureStaysAlignedWithTaskThroughExpansion() {
        val motion = ExpansionPath(43, 68, 540, 945, 1080, 2400, 28f, 72f)
        assertEquals(1f, motion.heldScale, 0f)
        for (i in 0..120) {
            motion.update(i / 120f)
            assertEquals(motion.scale * motion.screenWidth, motion.heldScale * 540, 0.001f)
        }
        assertEquals(2f, motion.heldScale, 0f)
    }

    @Test fun landscapeCropNeverExceedsSurface() {
        val motion = ExpansionPath(-10, 0, 1650, 1020, 2400, 1080, 44f, 58f)
        assertEquals(1080, motion.initialCrop)
        motion.update(0.8f)
        assertEquals(1080, motion.crop)
    }
}
