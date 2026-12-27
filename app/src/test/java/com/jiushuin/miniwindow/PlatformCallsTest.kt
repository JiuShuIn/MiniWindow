package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.host.runtime.ClientWindowLookup
import com.jiushuin.miniwindow.host.runtime.LayoutDeferral
import org.junit.Assert.*
import org.junit.Test

class PlatformCallsTest {
    private class Session
    private class Client
    private class OtherClient

    @Suppress("unused", "UNUSED_PARAMETER")
    private open class OldService {
        fun windowForClientLocked(session: Session, client: Client, throwOnMissing: Boolean): Any {
            check(!throwOnMissing)
            return client
        }
        fun windowForClientLocked(session: Session, other: OtherClient, throwOnMissing: Boolean): Any =
            error("wrong overload")
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    private class NewService : OldService() {
        fun windowForClient(session: Session, client: Client): Any = session
        fun windowForClient(session: Session, other: OtherClient): Any = error("wrong overload")
    }

    private val session = Session()
    private val client = Client()
    private fun lookup(host: Any) = ClientWindowLookup(host.javaClass, Session::class.java, Client::class.java)

    @Test fun modernHostUsesTheTwoParameterClientOverload() {
        val host = NewService()
        assertSame(session, lookup(host).find(host, session, client))
    }

    @Test fun oldHostKeepsTheSilentMissingWindowOption() {
        val host = OldService()
        assertSame(client, lookup(host).find(host, session, client))
        assertFalse(lookup(Any()).available)
    }

    private val events = mutableListOf<String>()

    @Suppress("unused")
    private inner class Tasks {
        fun deferWindowLayout() { events += "pause" }
        fun continueWindowLayout() { events += "resume" }
    }

    @Suppress("unused")
    private inner class Windows {
        fun deferSurfaceLayout() { events += "legacy pause" }
        fun continueSurfaceLayout() { events += "legacy resume" }
    }

    @Suppress("unused")
    private inner class Incomplete {
        fun deferWindowLayout() { events += "orphan" }
    }

    @Test fun failedMoveResumesExactlyOnceWithoutActivatingTwoServices() {
        val layout = LayoutDeferral(Tasks(), Windows())
        assertThrows(IllegalStateException::class.java) {
            layout.during { deferred ->
                assertTrue(deferred)
                events += "move"
                error("task disappeared")
            }
        }
        assertEquals(listOf("pause", "move", "resume"), events)
    }

    @Test fun noUnpairedPauseAndNoBlockedFallback() {
        LayoutDeferral(Incomplete(), Windows()).during { deferred ->
            assertTrue(deferred)
            events += "move"
        }
        LayoutDeferral(Incomplete(), Any()).during { deferred ->
            assertFalse(deferred)
            events += "direct"
        }
        assertEquals(listOf("legacy pause", "move", "legacy resume", "direct"), events)
    }
}
