package com.jiushuin.miniwindow.core

import org.junit.Assert.*
import org.junit.Test

class SwipeArbiterTest {
    @Test fun smallChangesAcrossPromptAndReleaseThresholdsAreNeverDropped() {
        for (boundary in listOf(SwipeProgress.HIDE, SwipeProgress.SHOW, SwipeProgress.EXIT, SwipeProgress.ENTER)) {
            assertTrue(SwipeProgress.shouldUpdate(boundary - .001f, boundary))
            assertTrue(SwipeProgress.shouldUpdate(boundary, boundary - .001f))
            assertFalse(SwipeProgress.shouldUpdate(boundary, boundary + .001f))
        }
    }

    @Test fun progressIsCoalescedOnlyUntilTheChangeIsVisible() {
        assertFalse(SwipeProgress.shouldUpdate(2.2f, 2.201f))
        assertFalse(SwipeProgress.shouldUpdate(2.2f, 2.203f))
        assertTrue(SwipeProgress.shouldUpdate(2.2f, 2.205f))
        assertFalse(SwipeProgress.shouldUpdate(2.2f, Float.NaN))
    }

    @Test fun nextSwipeInvalidatesEvenTheSameTask() {
        val state = SwipeArbiter()
        val first = state.begin()
        assertTrue(state.prepare(first, 72))
        assertEquals(72, state.cancel())
        val second = state.begin()
        assertTrue(state.prepare(second, 72))
        assertFalse(state.commit(first))
        assertTrue(state.commit(second))
        assertFalse(state.commit(second))
        assertNull(state.cancel())
    }

    @Test fun lateCallbacksAfterCancelCannotOpenAWindow() {
        val state = SwipeArbiter()
        val first = state.begin()
        assertNull(state.cancel())
        assertFalse(state.prepare(first, 99))
        val second = state.begin()
        assertTrue(state.prepare(second, 100))
        assertFalse(state.prepare(second, 101))
        assertEquals(100, state.cancel())
        assertFalse(state.current(second))
        assertFalse(state.commit(second))
        assertNull(state.cancel())
    }

    @Test fun missingTaskIdFallsBackToComponentLaunchOnce() {
        val state = SwipeArbiter()
        val swipe = state.begin()
        assertTrue(state.prepare(swipe, -1))
        assertTrue(state.commit(swipe))
        assertFalse(state.prepare(swipe, 5))
        assertNull(state.cancel())
    }
}
