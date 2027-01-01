package com.jiushuin.miniwindow.core

import org.junit.Assert.*
import org.junit.Test

class SwipeArbiterTest {
    @Test fun missingOrPortraitHomeRotationAloneDoesNotOverrideTheSourceTouch() {
        val gesture = SwipeArbiter().begin()
        assertTrue(gesture.sourceWide(null, startedWide = true))
        assertTrue(gesture.sourceWide(false, startedWide = true))
        assertTrue(gesture.sourceWide(true, startedWide = false))
        assertTrue(gesture.sourceWide(null, startedWide = false))
        assertFalse(gesture.sourceWide(false, startedWide = true))
        assertFalse(gesture.sourceWide(null, startedWide = true))
        assertTrue(gesture.sourceWide(true, startedWide = false))
    }

    @Test fun aTurnOfTheSourceTaskInvalidatesOnlyTheOldPreview() {
        val original = HandoffKey(19, WindowKey("example", 0), wide = true)
        val turned = original.copy(wide = false)
        val handoff = Handoff<String>()
        val old = handoff.stage(original, "wide")
        assertNull(handoff.take(turned))
        assertEquals("wide", handoff.remove(old))
        handoff.stage(turned, "tall")
        assertNull(handoff.remove(old))
        assertNull(handoff.take(original))
        assertEquals("tall", handoff.take(turned))
    }

    @Test fun previewSubmissionIsDeliveredOnceEvenWhenCommitWinsTheRace() {
        for (commitFirst in listOf(false, true)) {
            val submission = PreviewSubmission()
            var notifications = 0
            if (commitFirst) submission.commit()
            submission.observe {
                assertTrue(submission.submitted)
                notifications++
                submission.commit()
            }
            assertEquals(if (commitFirst) 1 else 0, notifications)
            submission.commit()
            submission.observe { notifications++ }
            submission.commit()
            assertEquals(1, notifications)
            submission.cancel()
            assertFalse(submission.submitted)
        }
    }

    @Test fun cancelledAndExpiredPreviewsNeverNotifyTheNextGesture() {
        val stale = PreviewSubmission()
        stale.observe { fail("Cancelled preview") }
        stale.cancel()
        stale.commit()
        stale.observe { fail("Late callback") }
        assertFalse(stale.submitted)

        val missing = PreviewSubmission()
        missing.observe { fail("No preview before live fallback") }
        missing.stopListening()
        missing.commit()
        assertFalse(missing.submitted)
        val next = PreviewSubmission()
        next.commit()
        assertTrue(next.submitted)
    }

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

    @Test fun holdingRenewsBeforeTheHostReclaimsThePreviewButEventuallyStops() {
        val start = 123L
        val lease = SwipePrewarm(start)
        var last = start
        repeat(20) {
            val now = lease.nextCheckMs
            assertTrue(now > last && now - last < SwipePrewarm.HOST_TIMEOUT_MS)
            if (lease.expired(now)) {
                assertTrue(now - start > SwipePrewarm.HOST_TIMEOUT_MS)
                assertFalse(lease.renew(now))
                assertFalse(lease.rearm(now))
                return
            }
            assertFalse(lease.renew(now - 1))
            assertTrue(lease.renew(now))
            last = now
        }
        fail("missing touch-up kept renewing a preview indefinitely")
    }

    @Test fun briefRetreatPreservesTheOriginalRenewalDeadline() {
        val lease = SwipePrewarm(0)
        val renew = lease.nextCheckMs
        lease.retreat(renew - 50)
        assertFalse(lease.renew(renew))
        assertTrue(lease.rearm(renew + 10))
        assertEquals(renew, lease.nextCheckMs)
        assertTrue(lease.renew(renew + 10))
    }

    @Test fun aLongRetreatOrMissedHostDeadlineCannotRenewAnExpiredPreview() {
        val lease = SwipePrewarm(0)
        lease.retreat(100)
        val cutoff = lease.nextCheckMs
        lease.retreat(cutoff - 1)
        assertEquals(cutoff, lease.nextCheckMs)
        assertTrue(lease.expired(cutoff))
        assertFalse(lease.rearm(cutoff))
        val delayed = SwipePrewarm(0)
        assertFalse(delayed.renew(SwipePrewarm.HOST_TIMEOUT_MS))
        assertFalse(delayed.rearm(SwipePrewarm.HOST_TIMEOUT_MS))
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
