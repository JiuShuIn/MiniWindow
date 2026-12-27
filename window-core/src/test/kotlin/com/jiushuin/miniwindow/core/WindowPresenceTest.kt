package com.jiushuin.miniwindow.core

import org.junit.Assert.*
import org.junit.Test

class WindowPresenceTest {
    @Test fun noTrafficWhileIdleOrChangingWindows() {
        val source = WindowPresence()
        repeat(1000) { assertNull(source.publish(false)) }
        assertEquals(1L, source.publish(true))
        repeat(1000) { assertNull(source.publish(true)) }
        assertEquals(2L, source.publish(false))
        assertFalse(source.active)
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
