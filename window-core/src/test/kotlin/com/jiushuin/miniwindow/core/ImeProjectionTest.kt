package com.jiushuin.miniwindow.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ImeProjectionTest {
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
