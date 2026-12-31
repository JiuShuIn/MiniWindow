package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.host.runtime.ClientWindowLookup
import com.jiushuin.miniwindow.host.runtime.LayoutDeferral
import com.jiushuin.miniwindow.host.runtime.LocalInsetsMethods
import org.junit.Assert.*
import org.junit.Test

class WindowManagerCompatTest {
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

    private open inner class LegacyArea {
        fun addLocalInsetsFrameProvider(provider: Client) {
            assertSame(client, provider)
            events += "add"
        }

        fun removeLocalInsetsFrameProvider(provider: Client) {
            assertSame(client, provider)
            events += "clear"
        }
    }

    private inner class Area : LegacyArea() {
        var fail = false
        fun addLocalInsetsFrameProvider(provider: Client, owner: Session) {
            assertSame(client, provider)
            assertSame(session, owner)
            events += "register"
            check(!fail)
        }
        fun removeLocalInsetsFrameProvider(provider: Client, owner: Session) {
            assertSame(client, provider)
            assertSame(session, owner)
            events += "unregister"
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private inner class PartialArea {
        fun addLocalInsetsFrameProvider(provider: Client, owner: Session) { events += "orphan" }
        fun removeLocalInsetsFrameProvider(provider: Client) { events += "wrong" }
    }

    @Suppress("UNUSED_PARAMETER")
    private inner class MixedArea : LegacyArea() {
        fun addLocalInsetsFrameProvider(provider: Client, owner: Session) { events += "orphan" }
    }

    @Test fun incompleteModernInsetsFallBackToTheCompleteLegacyPair() {
        val clear = attach(MixedArea())
        clear()
        assertEquals(listOf("add", "clear"), events)
    }

    private fun attach(area: Any) = LocalInsetsMethods(area.javaClass, Client::class.java, Session::class.java)
        .attach(area, client, session)

    @Test fun statusInsetsUseMatchingMethodsAndRetainTheOriginalOwner() {
        val clear = attach(Area())
        assertEquals(listOf("register"), events)
        clear()
        attach(LegacyArea()).invoke()
        assertEquals(listOf("register", "unregister", "add", "clear"), events)
    }

    @Test fun statusInsetsSkipMismatchedMethodsAndRollBackFailedRegistration() {
        assertThrows(IllegalStateException::class.java) { attach(PartialArea()) }
        assertTrue(events.isEmpty())
        assertThrows(ReflectiveOperationException::class.java) { attach(Area().apply { fail = true }) }
        assertEquals(listOf("register", "unregister"), events)
    }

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
