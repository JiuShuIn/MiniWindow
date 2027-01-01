package com.jiushuin.miniwindow.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRatePolicyTest {
    @Test fun onlyPausedProducersGetTheIdleRate() {
        val custom = WindowOptions(focusedFps = 144, unfocusedFps = 90, miniFps = 24)
        for (options in listOf(WindowOptions.DEFAULT, custom)) {
            for (role in WindowFrameRole.entries) {
                assertEquals(options.targetFps(role), options.producerFps(role, paused = false))
                val idle = if (role == WindowFrameRole.BYPASS) 0 else 10
                assertEquals(idle, options.producerFps(role, paused = true))
            }
        }
        assertEquals(24, custom.producerFps(WindowFrameRole.HIDDEN, paused = false))
        assertEquals(0, WindowOptions.DEFAULT.producerFps(WindowFrameRole.FOCUSED, paused = false))
    }

    @Test fun hiddenUidNeverCapsVisibleSiblingsAndIsClearedWhenRestored() {
        val options = WindowOptions.DEFAULT
        val idle = options.producerFps(WindowFrameRole.HIDDEN, paused = true)
        val visible = options.producerFps(WindowFrameRole.MINI, paused = false)
        val windows = mapOf(0 to setOf(10101), 4 to setOf(10101, 10102, 10103, 10104),
            5 to setOf(10102), 6 to setOf(10103))
        val targets = mapOf(4 to idle, 5 to visible, 6 to 120)
        val background = FrameRateAggregator.forDisplays(targets, windows, 0)
        assertEquals(mapOf(10103 to 120, 10104 to 10), background)
        val restored = FrameRateAggregator.forDisplays(targets + (4 to visible), windows, 0)
        assertEquals(listOf(10103 to 0, 10104 to 0), FrameRateAggregator.diff(background, restored))
        assertTrue(FrameRateAggregator.forDisplays(targets, null, 0).isEmpty())
    }

    @Test
    fun primaryLookupSkipsAllUidsSharedWithAnUnrestrictedDisplay() {
        val managed = mapOf(6 to setOf(10001, 10002), 7 to setOf(10002, 10003), 8 to setOf(10004))
        val pending = FrameRateAggregator.primaryCandidates(managed, listOf(7))
        assertEquals(setOf(10001, 10004), pending)
        pending.remove(10001)
        assertEquals(setOf(10001, 10002), managed[6])
        assertTrue(FrameRateAggregator.primaryCandidates(managed, listOf(6, 7, 8)).isEmpty())
    }

    @Test
    fun filteredPrimarySnapshotPreservesLimitsAndBypassForEveryWindowRole() {
        val managed = mapOf(4 to setOf(10001, 10002), 5 to setOf(10002, 10003))
        val primary = setOf(10001, 10002, 10004)
        for (a in listOf(0, 10, 120)) for (b in listOf(0, 20, 144)) {
            val targets = mapOf(4 to a, 5 to b)
            val unrestricted = targets.filterValues { it == 0 }.keys.toList()
            val candidates = FrameRateAggregator.primaryCandidates(managed, unrestricted)
            val all = FrameRateAggregator.planForDisplays(targets, managed + (0 to primary), 0)
            val filtered = FrameRateAggregator.planForDisplays(targets, managed + (0 to primary.intersect(candidates)), 0)
            assertEquals(all.limits, filtered.limits)
            assertEquals(all.primaryBypass, filtered.primaryBypass)
        }
    }

    @Test
    fun freshBufferSizeGetsAnImmediateFirstFrameAndKeepsItsRate() {
        val clock = TextureFramePacer()
        clock.setRate(10, pending = false)
        clock.delivered(1_000_000_000L)
        assertEquals(97L, clock.delayMs(1_003_000_000L))
        clock.reset()
        assertEquals(0L, clock.delayMs(1_003_000_000L))
        clock.delivered(1_003_000_000L)
        assertEquals(99L, clock.delayMs(1_004_000_000L))
    }

    @Test
    fun rateChangesReuseTheLastPresentationOnlyForAnAlreadyPendingFrame() {
        val clock = TextureFramePacer()
        clock.setRate(20, pending = false)
        clock.delivered(1_000_000_000L)
        clock.setRate(40, pending = true)
        assertEquals(15L, clock.delayMs(1_010_000_000L))
        clock.setRate(0, pending = true)
        assertEquals(0L, clock.delayMs(1_010_000_000L))
        clock.setRate(20, pending = false)
        assertEquals(0L, clock.delayMs(1_011_000_000L))
    }

    @Test
    fun pacingToleratesJitterAndSkipsCatchUpBurstsAfterStalls() {
        val clock = TextureFramePacer()
        clock.setRate(20, pending = false)
        clock.delivered(1_000_000_000L)
        assertEquals(0L, clock.delayMs(1_049_000_000L))
        clock.delivered(1_049_000_000L)
        assertEquals(49L, clock.delayMs(1_051_000_000L))
        clock.delivered(1_149_000_000L)
        assertEquals(49L, clock.delayMs(1_150_000_000L))
    }

    @Test
    fun lastLimitedUidStaysObservableWhileItUsesThePrimaryDisplay() {
        val updates = mutableListOf<Int>()
        val overrides = FrameRateOverrides { _, fps -> updates.add(fps) }
        fun refresh(primary: Set<Int>): Boolean {
            val plan = FrameRateAggregator.planForDisplays(
                mapOf(6 to 20), mapOf(0 to primary, 6 to setOf(10001)), 0,
            )
            overrides.update(plan.limits)
            return plan.primaryBypass
        }
        assertFalse(refresh(emptySet()))
        assertTrue(overrides.active)
        assertTrue(refresh(setOf(10001)))
        assertFalse(overrides.active)
        assertTrue(refresh(setOf(10001)))
        assertFalse(refresh(setOf(10002)))
        assertTrue(overrides.active)
        assertEquals(listOf(20, 0, 20), updates)
    }

    @Test
    fun unlimitedWindowsAndIncompleteSamplesNeverRequestPrimaryTracking() {
        val snapshot = mapOf(0 to setOf(10001), 3 to setOf(10001), 4 to setOf(10001))
        for (targets in listOf(mapOf(3 to 0, 4 to 20), mapOf(4 to 20, 3 to 0), mapOf(3 to 20, 5 to 20))) {
            val plan = FrameRateAggregator.planForDisplays(targets, snapshot, 0)
            assertTrue(plan.limits.isEmpty())
            assertFalse(plan.primaryBypass)
        }
    }

    @Test
    fun displaySnapshotMustExcludeVisibleAndUnlimitedAppsEvenWhenTheyAlsoHaveAMiniWindow() {
        val targets = mapOf(5 to 20, 6 to 0)
        val windows = mapOf(5 to setOf(10001, 10002, 10003), 6 to setOf(10002))
        val visible = windows + (0 to setOf(10001))
        assertEquals(mapOf(10003 to 20), FrameRateAggregator.forDisplays(targets, visible, 0))
        assertEquals(
            mapOf(10001 to 20, 10003 to 20),
            FrameRateAggregator.forDisplays(targets, windows + (0 to emptySet<Int>()), 0),
        )
        assertTrue(FrameRateAggregator.forDisplays(targets, null, 0).isEmpty())
        assertTrue(FrameRateAggregator.forDisplays(targets, windows, 0).isEmpty())
        assertTrue(FrameRateAggregator.forDisplays(targets, visible - 6, 0).isEmpty())
    }

    @Test
    fun returningMultiPackageTaskOnlyLiftsItsOwnActiveCaps() {
        val calls = mutableListOf<Pair<Int, Int>>()
        val overrides = FrameRateOverrides { uid, fps -> calls.add(uid to fps) }
        overrides.update(mapOf(10001 to 10, 10002 to 24, 10003 to 30))
        calls.clear()
        assertFalse(overrides.releaseForForeground(setOf(10111)))
        assertTrue(calls.isEmpty())
        assertTrue(overrides.releaseForForeground(setOf(10111, 10001, 10003)))
        assertTrue(overrides.active)
        assertFalse(overrides.releaseForForeground(setOf(10001)))
        assertEquals(listOf(10001 to 0, 10003 to 0), calls)
        overrides.update(mapOf(10002 to 24))
        assertEquals(2, calls.size)
    }

    @Test
    fun vanishedTaskLiftsCapsUntilACompleteVisibilityCheck() {
        val calls = mutableListOf<Pair<Int, Int>>()
        val overrides = FrameRateOverrides { uid, fps -> calls.add(uid to fps) }
        overrides.update(mapOf(10001 to 10, 10002 to 10))
        assertTrue(overrides.releaseForForeground(null))
        assertFalse(overrides.active)
        val restored = FrameRateAggregator.forDisplays(
            mapOf(2 to 10), mapOf(2 to setOf(10001, 10002), 0 to setOf(10002)), 0,
        )
        overrides.update(restored)
        assertEquals(listOf(10001 to 10, 10002 to 10, 10001 to 0, 10002 to 0, 10001 to 10), calls)
    }

    @Test
    fun failedForegroundClearKeepsItsRetryBudget() {
        val calls = mutableListOf<Int>()
        val overrides = FrameRateOverrides { _, fps ->
            calls.add(fps)
            fps != 0 || calls.size == 3
        }
        overrides.update(mapOf(10001 to 10))
        repeat(2) { assertTrue(overrides.releaseForForeground(setOf(10001))) }
        assertTrue(overrides.needsRetry)
        assertEquals(listOf(10, 0), calls)
        overrides.retryClears()
        assertFalse(overrides.active)
        assertFalse(overrides.needsRetry)
        assertEquals(listOf(10, 0, 0), calls)
    }

    @Test
    fun failedClearIsRetriedTwiceAndStillTrackedOnNextLifecycleEvent() {
        val attempts = mutableListOf<Int>()
        val overrides = FrameRateOverrides { _, fps ->
            attempts.add(fps)
            fps > 0 || attempts.size == 5
        }
        overrides.update(mapOf(10001 to 20))
        overrides.update(emptyMap())
        assertTrue(overrides.needsRetry)
        repeat(3) { overrides.retryClears() }
        assertEquals(listOf(20, 0, 0, 0), attempts)
        assertFalse(overrides.needsRetry)
        assertTrue(overrides.active)
        overrides.update(emptyMap())
        assertFalse(overrides.active)
    }

    @Test
    fun renewedDemandCancelsAnOldClearAndFailedIncreasesDropTheOldCap() {
        val attempts = mutableListOf<Int>()
        val overrides = FrameRateOverrides { _, fps ->
            attempts.add(fps)
            fps != 120 && attempts.size != 2
        }
        overrides.update(mapOf(10001 to 20))
        overrides.update(emptyMap())
        overrides.update(mapOf(10001 to 20))
        assertFalse(overrides.needsRetry)
        overrides.retryClears()
        assertEquals(listOf(20, 0), attempts)
        overrides.update(mapOf(10001 to 120))
        assertEquals(listOf(20, 0, 120, 0), attempts)
        assertFalse(overrides.active)
    }

    @Test
    fun normalizeFpsClampsAndPreservesZero() {
        assertEquals(0, WindowOptions.normalizeFps(-10))
        assertEquals(0, WindowOptions.normalizeFps(0))
        assertEquals(10, WindowOptions.normalizeFps(1))
        assertEquals(10, WindowOptions.normalizeFps(9))
        assertEquals(10, WindowOptions.normalizeFps(10))
        assertEquals(60, WindowOptions.normalizeFps(60))
        assertEquals(144, WindowOptions.normalizeFps(144))
        assertEquals(144, WindowOptions.normalizeFps(240))

        val normalized = WindowOptions(
            focusedFps = 200,
            unfocusedFps = 5,
            miniFps = -3,
        ).normalized()
        assertEquals(144, normalized.focusedFps)
        assertEquals(10, normalized.unfocusedFps)
        assertEquals(0, normalized.miniFps)
    }

    @Test
    fun targetFpsMapsEveryRole() {
        val options = WindowOptions(focusedFps = 90, unfocusedFps = 30, miniFps = 20)
        assertEquals(90, options.targetFps(WindowFrameRole.FOCUSED))
        assertEquals(30, options.targetFps(WindowFrameRole.UNFOCUSED))
        assertEquals(20, options.targetFps(WindowFrameRole.MINI))
        assertEquals(20, options.targetFps(WindowFrameRole.HIDDEN))
        assertEquals(0, options.targetFps(WindowFrameRole.BYPASS))
    }

    @Test
    fun aggregatorHandlesSwitchingUnlimitedMaxAndBypass() {
        // Single window switching focused -> unfocused -> mini
        assertEquals(mapOf(10001 to 60), FrameRateAggregator.computeOverrides(listOf(UidFrameDemand(10001, 60))))
        assertEquals(mapOf(10001 to 30), FrameRateAggregator.computeOverrides(listOf(UidFrameDemand(10001, 30))))
        assertEquals(mapOf(10001 to 20), FrameRateAggregator.computeOverrides(listOf(UidFrameDemand(10001, 20))))

        // Same UID with one limited + one unlimited window must not be throttled
        assertTrue(
            FrameRateAggregator.computeOverrides(
                listOf(UidFrameDemand(10001, 20), UidFrameDemand(10001, 0))
            ).isEmpty()
        )
        assertTrue(
            FrameRateAggregator.computeOverrides(
                listOf(UidFrameDemand(10001, 0), UidFrameDemand(10001, 60))
            ).isEmpty()
        )

        // Same UID with two limited windows uses the higher FPS
        assertEquals(
            mapOf(10001 to 60, 10002 to 20),
            FrameRateAggregator.computeOverrides(
                listOf(
                    UidFrameDemand(10001, 20),
                    UidFrameDemand(10001, 60),
                    UidFrameDemand(10002, 20),
                    UidFrameDemand(0, 15),
                )
            )
        )

        // Bypassed UID (e.g. visible on Display 0 or expanding to fullscreen) is cleared
        assertEquals(
            mapOf(10002 to 20),
            FrameRateAggregator.computeOverrides(
                demands = listOf(UidFrameDemand(10001, 30), UidFrameDemand(10002, 20)),
                bypassedUids = setOf(10001),
            )
        )
    }

    @Test
    fun diffEmitsSortedChangesAndClearsRemovedUids() {
        val prev = mapOf(10005 to 30, 10001 to 60, 10003 to 20)
        val next = mapOf(10001 to 60, 10003 to 45, 10008 to 15)
        assertEquals(
            listOf(10003 to 45, 10005 to 0, 10008 to 15),
            FrameRateAggregator.diff(prev, next),
        )
        assertTrue(FrameRateAggregator.diff(next, next).isEmpty())
    }
}
