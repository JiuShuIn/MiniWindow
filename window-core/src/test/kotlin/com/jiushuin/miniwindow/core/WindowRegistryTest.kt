package com.jiushuin.miniwindow.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WindowRegistryTest {
    @Test fun frameRateChangesDoNotRequireWindowLayoutAndViceVersa() {
        val defaults = WindowOptions.DEFAULT
        for (changed in listOf(defaults.copy(focusedFps = 120), defaults.copy(unfocusedFps = 60),
                defaults.copy(miniFps = 20))) {
            assertTrue(changed.sameLayoutAs(defaults))
            assertFalse(changed.sameFrameRatesAs(defaults))
        }
        for (changed in listOf(defaults.copy(dpi = 320), defaults.copy(portrait = 70), defaults.copy(landscape = 85),
                defaults.copy(miniature = 25), defaults.copy(dim = 35))) {
            assertFalse(changed.sameLayoutAs(defaults))
            assertTrue(changed.sameFrameRatesAs(defaults))
        }
        assertTrue(defaults.copy(limit = 1).sameLayoutAs(defaults))
        assertTrue(defaults.copy(limit = 1).sameFrameRatesAs(defaults))
        assertTrue(defaults.copy(alwaysShowRotate = true).sameLayoutAs(defaults))
        assertTrue(defaults.copy(alwaysShowRotate = true).sameFrameRatesAs(defaults))
    }

    @Test fun focusAndOrderingAreIndependent() {
        val windowRegistry = WindowRegistry<Any>()
        val a = Any()
        val b = Any()
        assertFalse(windowRegistry.attach(0, a, true))
        assertTrue(windowRegistry.attach(11, a, true))
        assertTrue(windowRegistry.attach(12, b, false))
        val old = windowRegistry.state
        assertSame(a, old.focusTarget)
        assertSame(b, old.front)
        assertTrue(windowRegistry.promote(11, true))
        assertFalse(windowRegistry.promote(11, true))
        assertArrayEquals(intArrayOf(12,11), old.displays())
        assertArrayEquals(intArrayOf(11,12), windowRegistry.state.displays())
        assertFalse(windowRegistry.blur(12))
        assertTrue(windowRegistry.blur(11))
        assertNull(windowRegistry.state.focusTarget)
    }

    @Test fun noPublicationForRepeatedMovesToFront() {
        val windowRegistry = WindowRegistry<String>()
        windowRegistry.attach(1, "app", true)
        val before = windowRegistry.state
        repeat(10000) { windowRegistry.promote(1, true) }
        assertSame(before, windowRegistry.state)
    }

    @Test fun reusedDisplayCannotBeReleasedByOldCallback() {
        val windowRegistry = WindowRegistry<Any>()
        val a = Any()
        val b = Any()
        assertTrue(windowRegistry.attach(1, a, true))
        assertFalse(windowRegistry.attach(1, b, false))
        assertFalse(windowRegistry.attach(2, a, true))
        windowRegistry.route(60, 1)
        assertTrue(windowRegistry.detach(1, a))
        assertNull(windowRegistry.ownerOf(60))
        windowRegistry.attach(1, b, true)
        assertFalse(windowRegistry.detach(1, a))
        assertSame(b, windowRegistry.state.focusTarget)
    }

    @Test fun taskRemovalDoesNotCloseAnotherTaskOnSameDisplay() {
        val windowRegistry = WindowRegistry<String>()
        windowRegistry.attach(5, "chat", true)
        windowRegistry.attach(7, "notes", true)
        windowRegistry.route(102, 5)
        windowRegistry.route(103, 5)
        windowRegistry.route(102, 5)
        assertEquals(103, windowRegistry.topTask(5))
        assertNull(windowRegistry.route(103, 0))
        assertEquals(102, windowRegistry.topTask(5))
        assertEquals(5, windowRegistry.route(102, 7))
        assertNull(windowRegistry.route(102, 7))
        assertEquals(7, windowRegistry.route(102, 0))
        assertNull(windowRegistry.ownerOf(102))
    }

    @Test fun explicitForegroundEventPromotesAnExistingTask() {
        val windowRegistry = WindowRegistry<String>()
        windowRegistry.attach(4, "editor", true)
        windowRegistry.route(1, 4, front = true)
        windowRegistry.route(2, 4)
        windowRegistry.route(1, 4)
        assertEquals(2, windowRegistry.topTask(4))
        assertNull(windowRegistry.route(1, 4, front = true))
        assertEquals(listOf(2, 1), windowRegistry.tasks(4))
        assertNull(windowRegistry.route(1, -1))
        assertEquals(2, windowRegistry.topTask(4))
    }

    @Test fun randomTransitionsPreserveUniqueOwners() {
        val random = Random(660)
        val windowRegistry = WindowRegistry<Any>()
        val expected = mutableMapOf<Int,Int>()
        val displays = (1..12).associateWith { Any() }
        displays.forEach { (d, w) -> windowRegistry.attach(d, w, true) }
        repeat(20000) {
            val task = random.nextInt(1, 97)
            val dest = random.nextInt(-1, 16)
            if (dest in displays) expected[task] = dest else expected.remove(task)
            windowRegistry.route(task, dest)
            if (it % 71 == 0) {
                val d = random.nextInt(1, 13)
                windowRegistry.detach(d, displays.getValue(d))
                expected.values.removeAll { v -> v == d }
                windowRegistry.attach(d, displays.getValue(d), false)
                val actual = displays.keys.flatMap { id -> windowRegistry.tasks(id).map { t -> t to id } }
                assertEquals(expected.size, actual.size)
                assertEquals(expected, actual.toMap())
                for (t in 1..96) assertEquals(expected[t], windowRegistry.ownerOf(t))
            }
        }
    }

    @Test fun evictionSkipsClosingWindows() {
        val windowRegistry = WindowRegistry<String>()
        listOf("a","b","c","d","e").forEachIndexed { n, s -> windowRegistry.attach(n+1,s,true) }
        windowRegistry.promote(1, true)
        assertEquals(listOf("b", "d"), windowRegistry.overflow(2) { it != "c" })
        assertTrue(windowRegistry.overflow(0) { true }.isEmpty())
    }

    @Test fun staleSwipeCannotClaimAnUpdatedTicketOrAnotherProfile() {
        val key = HandoffKey(7, WindowKey("notes",0))
        val handoff = Handoff<String>()
        val old = handoff.stage(key, "first")
        assertEquals("first", handoff.remove(old))
        handoff.stage(key, "second")
        assertNull(handoff.remove(old))
        assertNull(handoff.take(key.copy(app = WindowKey("notes",10))))
        assertNull(handoff.take(key.copy(taskId = 8)))
        assertEquals("second", handoff.take(key))
        assertNull(handoff.take(key))
    }

    @Test fun invalidSettingsAreNormalizedTogether() {
        val bad = WindowOptions(99, 200, -1, 100, 180, -1).normalized()
        assertEquals(WindowOptions(0, 90, 40, 45, 100, 0), bad)
        assertEquals(160, WindowOptions(dpi = 120).normalized().dpi)
        assertEquals(560, WindowOptions(dpi = 800).normalized().dpi)
        assertEquals(32, WindowOptions(limit = 200).normalized().limit)
    }

    @Test fun noTrafficWhileIdleOrChangingWindows() {
        val source = WindowPresence()
        repeat(1000) { assertNull(source.publish(false)) }
        assertEquals(1L, source.publish(true))
        repeat(1000) { assertNull(source.publish(true)) }
        assertEquals(2L, source.publish(false))
        assertFalse(source.active)
    }

    @Test fun miniWindowsNeedNoPrimaryInputUntilFocusOrPickerReturns() {
        val source = WindowPresence()
        assertNull(source.publishInputDemand(focused = false, pickerShowing = false))
        assertEquals(1L, source.publishInputDemand(focused = true, pickerShowing = false))
        assertEquals(2L, source.publishInputDemand(focused = false, pickerShowing = false))
        assertEquals(3L, source.publishInputDemand(focused = false, pickerShowing = true))
        assertNull(source.publishInputDemand(focused = true, pickerShowing = true))
        assertNull(source.publishInputDemand(focused = true, pickerShowing = false))
        assertEquals(4L, source.publishInputDemand(focused = false, pickerShowing = false))
    }

    @Test fun asynchronousUpdateBeatsOlderRegistrationReply() {
        val remote = WindowPresence()
        remote.receive(3)
        remote.receive(0)
        remote.receive(2)
        assertTrue(remote.active)
        remote.receive(4)
        remote.receive(3)
        assertFalse(remote.active)
    }
}
