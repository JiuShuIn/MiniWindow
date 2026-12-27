package com.jiushuin.miniwindow.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WindowBookTest {
    @Test fun focusAndOrderingAreIndependent() {
        val book = WindowBook<Any>()
        val a = Any()
        val b = Any()
        assertFalse(book.attach(0, a, true))
        assertTrue(book.attach(11, a, true))
        assertTrue(book.attach(12, b, false))
        val old = book.state
        assertSame(a, old.focusTarget)
        assertSame(b, old.front)
        assertTrue(book.promote(11, true))
        assertFalse(book.promote(11, true))
        assertArrayEquals(intArrayOf(12,11), old.displays())
        assertArrayEquals(intArrayOf(11,12), book.state.displays())
        assertFalse(book.blur(12))
        assertTrue(book.blur(11))
        assertNull(book.state.focusTarget)
    }

    @Test fun noPublicationForRepeatedMovesToFront() {
        val book = WindowBook<String>()
        book.attach(1, "app", true)
        val before = book.state
        repeat(10000) { book.promote(1, true) }
        assertSame(before, book.state)
    }

    @Test fun reusedDisplayCannotBeReleasedByOldCallback() {
        val book = WindowBook<Any>()
        val a = Any()
        val b = Any()
        assertTrue(book.attach(1, a, true))
        assertFalse(book.attach(1, b, false))
        assertFalse(book.attach(2, a, true))
        book.route(60, 1)
        assertTrue(book.detach(1, a))
        assertNull(book.ownerOf(60))
        book.attach(1, b, true)
        assertFalse(book.detach(1, a))
        assertSame(b, book.state.focusTarget)
    }

    @Test fun taskRemovalDoesNotCloseAnotherTaskOnSameDisplay() {
        val book = WindowBook<String>()
        book.attach(5, "chat", true)
        book.attach(7, "notes", true)
        book.route(102, 5)
        book.route(103, 5)
        book.route(102, 5)
        assertEquals(103, book.topTask(5))
        assertNull(book.route(103, 0))
        assertEquals(102, book.topTask(5))
        assertEquals(5, book.route(102, 7))
        assertNull(book.route(102, 7))
        assertEquals(7, book.route(102, 0))
        assertNull(book.ownerOf(102))
    }

    @Test fun explicitForegroundEventPromotesAnExistingTask() {
        val book = WindowBook<String>()
        book.attach(4, "editor", true)
        book.route(1, 4, front = true)
        book.route(2, 4)
        book.route(1, 4)
        assertEquals(2, book.topTask(4))
        assertNull(book.route(1, 4, front = true))
        assertEquals(listOf(2, 1), book.tasks(4))
        assertNull(book.route(1, -1))
        assertEquals(2, book.topTask(4))
    }

    @Test fun randomTransitionsPreserveUniqueOwners() {
        val random = Random(660)
        val book = WindowBook<Any>()
        val expected = mutableMapOf<Int,Int>()
        val displays = (1..12).associateWith { Any() }
        displays.forEach { (d, w) -> book.attach(d, w, true) }
        repeat(20000) {
            val task = random.nextInt(1, 97)
            val dest = random.nextInt(-1, 16)
            if (dest in displays) expected[task] = dest else expected.remove(task)
            book.route(task, dest)
            if (it % 71 == 0) {
                val d = random.nextInt(1, 13)
                book.detach(d, displays.getValue(d))
                expected.values.removeAll { v -> v == d }
                book.attach(d, displays.getValue(d), false)
                val actual = displays.keys.flatMap { id -> book.tasks(id).map { t -> t to id } }
                assertEquals(expected.size, actual.size)
                assertEquals(expected, actual.toMap())
                for (t in 1..96) assertEquals(expected[t], book.ownerOf(t))
            }
        }
    }

    @Test fun evictionSkipsClosingWindows() {
        val book = WindowBook<String>()
        listOf("a","b","c","d","e").forEachIndexed { n, s -> book.attach(n+1,s,true) }
        book.promote(1, true)
        assertEquals(listOf("b", "d"), book.overflow(2) { it != "c" })
        assertTrue(book.overflow(0) { true }.isEmpty())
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
        val bad = WindowOptions(99,200,-1,100,180,true,-1).normalized()
        assertEquals(WindowOptions(0,90,40,45,100,true,0), bad)
        assertEquals(160, WindowOptions(dpi = 120).normalized().dpi)
        assertEquals(560, WindowOptions(dpi = 800).normalized().dpi)
        assertEquals(32, WindowOptions(limit = 200).normalized().limit)
    }
}
