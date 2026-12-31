package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.feature.sidebar.DragPosition
import com.jiushuin.miniwindow.feature.sidebar.SidebarGesture
import org.junit.Assert.*
import org.junit.Test

class DragPositionTest {
    @Test fun gradualInwardSwipeStillOpensAfterPassingTouchSlop() {
        var gesture = SidebarGesture.TAP
        for (dx in 1..17) {
            gesture = gesture.move(dx.toFloat(), 2f, 8, 18f)
            assertEquals(if (dx <= 8) SidebarGesture.TAP else SidebarGesture.PENDING, gesture)
        }
        assertEquals(SidebarGesture.OPEN, gesture.move(18f, 3f, 8, 18f))
        assertEquals(SidebarGesture.OPEN, SidebarGesture.TAP.move(20f, 4f, 8, 18f))
    }

    @Test fun verticalDragStaysLockedIfFingerDriftsInward() {
        val drag = SidebarGesture.TAP.move(4f, -10f, 8, 18f)
        assertEquals(SidebarGesture.DRAG, drag)
        assertEquals(drag, drag.move(22f, -12f, 8, 18f))
    }

    @Test fun returningFromOutwardSwipeDoesNotCountAsATap() {
        val pending = SidebarGesture.TAP.move(-22f, 2f, 8, 18f)
        assertEquals(SidebarGesture.PENDING, pending)
        assertEquals(pending, pending.move(0f, 1f, 8, 18f))
        assertEquals(SidebarGesture.DRAG, pending.move(-3f, 12f, 8, 18f))
    }

    @Test fun coalescesTouchMovesAndKeepsLatestPixel() {
        val drag = DragPosition()
        drag.begin(400f,65)
        assertFalse(drag.move(400.3f,100))
        assertTrue(drag.move(404f,100))
        repeat(1000) { assertFalse(drag.move(410f + it,100)) }
        assertEquals(100,drag.consume())
        assertFalse(drag.scheduled)
        assertFalse(drag.move(800f,100))
        assertTrue(drag.move(0f,100))
        assertEquals(-100,drag.consume())
    }

    @Test fun centeredOffsetsAreStableAcrossSuccessiveDrags() {
        val drag = DragPosition()
        drag.begin(700f,-38)
        drag.move(750f,200)
        val offset = drag.consume()
        assertEquals(12,offset)
        drag.begin(90f,offset)
        assertFalse(drag.move(90f,200))
        assertTrue(drag.move(50f,200))
        assertEquals(-28,drag.consume())
    }
}
