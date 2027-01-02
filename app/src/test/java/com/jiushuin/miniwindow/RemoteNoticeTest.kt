package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.update.NoticeAction
import com.jiushuin.miniwindow.update.NoticeParseOutcome
import com.jiushuin.miniwindow.update.NoticeStorage
import com.jiushuin.miniwindow.update.NoticeTone
import com.jiushuin.miniwindow.update.RemoteNoticeController
import com.jiushuin.miniwindow.update.RemoteNoticeParser
import com.jiushuin.miniwindow.update.UpdateUrlPolicy
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class RemoteNoticeTest {
    private class MemoryNoticeStorage : NoticeStorage {
        override var cachedJson: String? = null
        override var cachedEtag: String? = null
        private val dismissed = linkedSetOf<String>()

        override fun saveCache(json: String, etag: String?) {
            cachedJson = json
            cachedEtag = etag
        }

        override fun dismissedIds(): Set<String> = dismissed.toSet()

        override fun addDismissedId(id: String) {
            dismissed.add(id)
        }

        override fun clearCache() {
            cachedJson = null
            cachedEtag = null
        }
    }

    private fun localhostPolicy(port: Int): UpdateUrlPolicy = object : UpdateUrlPolicy {
        private val prefix = "http://127.0.0.1:$port/"
        override fun isAllowedPageUrl(url: String) = url.startsWith(prefix)
        override fun isAllowedApiUrl(url: String) = url.startsWith(prefix)
        override fun isAllowedApkUrl(url: String) = url.startsWith(prefix)
        override fun isAllowedRedirectUrl(url: String) =
            url.startsWith(prefix) || UpdateUrlPolicy.DEFAULT.isAllowedRedirectUrl(url)
    }

    private fun withServer(setup: (HttpServer, Int) -> Unit, block: (Int) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        setup(server, port)
        server.start()
        try {
            block(port)
        } finally {
            server.stop(0)
        }
    }

    private fun RemoteNoticeController.fetch(force: Boolean = false) = runBlocking {
        withTimeout(5_000L) { checkNotNull(refresh(force)).join() }
    }

    @Test
    fun parserHandlesBilingualShorthandTonesActionsAndSafety() {
        val fullJson = """
            {
              "enabled": true,
              "id": "notice-2027-01-v121",
              "tone": "release",
              "dismissible": true,
              "minVersionCode": 90,
              "maxVersionCode": 98,
              "expiresAt": "2027-02-01T00:00:00Z",
              "badge": { "zh": "v1.2.1", "en": "v1.2.1" },
              "title": { "zh": "New Build", "en": "New Build EN" },
              "body": "Body fallback",
              "action": {
                "label": { "zh": "Open About", "en": "About" },
                "type": "route",
                "target": "ABOUT"
              }
            }
        """.trimIndent()
        val parsed = RemoteNoticeParser.parse(fullJson) as NoticeParseOutcome.Active
        val notice = parsed.notice
        assertEquals("notice-2027-01-v121", notice.id)
        assertEquals(NoticeTone.RELEASE, notice.tone)
        assertTrue(notice.dismissible)
        assertEquals("New Build", notice.title.resolve(isChinese = true))
        assertEquals("New Build EN", notice.title.resolve(isChinese = false))
        assertEquals("Body fallback", notice.body?.resolve(isChinese = false))
        assertEquals(NoticeAction.Route("about"), notice.action?.target)
        assertTrue(notice.isEligible(95L, Instant.parse("2027-01-15T00:00:00Z").toEpochMilli(), emptySet()))
        assertFalse(notice.isEligible(89L, Instant.parse("2027-01-15T00:00:00Z").toEpochMilli(), emptySet()))
        assertFalse(notice.isEligible(99L, Instant.parse("2027-01-15T00:00:00Z").toEpochMilli(), emptySet()))
        assertFalse(notice.isEligible(95L, Instant.parse("2027-02-01T00:00:00Z").toEpochMilli(), emptySet()))
        assertFalse(notice.isEligible(95L, Instant.parse("2027-01-15T00:00:00Z").toEpochMilli(), setOf("notice-2027-01-v121")))

        // Disabled flag
        val disabled = """{ "enabled": false, "id": "" }"""
        assertEquals(NoticeParseOutcome.Disabled, RemoteNoticeParser.parse(disabled))

        // Invalid expiry timestamp fails closed
        val badExpiry = """{ "enabled": true, "id": "x1", "title": "Hi", "expiresAt": "not-a-date" }"""
        assertEquals(NoticeParseOutcome.Invalid, RemoteNoticeParser.parse(badExpiry))

        // Disallowed URL or unknown route strips action while keeping notice intact
        val badAction = """
            {
              "enabled": true,
              "id": "x2",
              "tone": "warning",
              "title": "Notice",
              "action": { "label": "Open", "type": "url", "target": "https://evil.example.com/" }
            }
        """.trimIndent()
        val parsedBadAction = RemoteNoticeParser.parse(badAction) as NoticeParseOutcome.Active
        assertEquals(NoticeTone.WARNING, parsedBadAction.notice.tone)
        assertNull(parsedBadAction.notice.action)
    }

    @Test
    fun invalidConstraintsAndMalformedJsonAreRejectedWithoutRejectingZeroBounds() {
        val notice = """{"enabled":true,"id":"n","title":"Notice","minVersionCode":0,"maxVersionCode":0}"""
        val valid = RemoteNoticeParser.parse(notice) as NoticeParseOutcome.Active
        assertNull(valid.notice.minVersionCode)
        assertNull(valid.notice.maxVersionCode)
        val prefix = """{"enabled":true,"id":"n","title":"Notice","""
        for (field in listOf(
            """"minVersionCode":100,"maxVersionCode":99""",
            """"minVersionCode":0.5""", """"maxVersionCode":-1""", """"expiresAt":123""",
            """"minVersionCode":01""", """"minVersionCode":.2""", """"other":1.""",
            """"minVersionCode":"typo"""", """"other":""" + "[".repeat(5000) + "]".repeat(5000),
        )) {
            assertEquals(NoticeParseOutcome.Invalid, RemoteNoticeParser.parse(prefix + field + "}"))
        }
        assertEquals(NoticeParseOutcome.Invalid, RemoteNoticeParser.parse(notice + "{}"))
        assertEquals(NoticeParseOutcome.Invalid, RemoteNoticeParser.parse(notice.replace("Notice", "raw\nline")))
    }

    @Test
    fun pinnedNoticeCannotBeDismissed() {
        val storage = MemoryNoticeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pinned = """{"enabled":true,"id":"p","title":"Pinned","dismissible":false}"""
        storage.saveCache(pinned, "\"etag-pinned\"")
        val controller = RemoteNoticeController(
            currentVersionCodeProvider = { 107L }, storage = storage, scope = scope,
        )
        try {
            controller.loadCached()
            assertEquals("p", controller.notice.value?.id)
            controller.dismiss("p")
            assertEquals("p", controller.notice.value?.id)
            assertTrue(storage.dismissedIds().isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun coldRefreshShowsCachedNoticeAndAnInFlightResponseCannotUndoDismissal() {
        val entered = CountDownLatch(1)
        val respond = CountDownLatch(1)
        val body = """{"enabled":true,"id":"n","title":"Cached"}"""
        withServer({ server, _ ->
            server.createContext("/notice") { exchange ->
                entered.countDown()
                respond.await(5, TimeUnit.SECONDS)
                val bytes = body.replace("Cached", "Refreshed").toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }) { port ->
            val storage = MemoryNoticeStorage().apply { saveCache(body, "old") }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val controller = RemoteNoticeController(
                noticeUrl = "http://127.0.0.1:$port/notice",
                urlPolicy = localhostPolicy(port),
                currentVersionCodeProvider = { 101L }, storage = storage, scope = scope,
            )
            try {
                val job = checkNotNull(controller.refresh())
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                assertSame(job, controller.refresh(force = true))
                assertEquals("Cached", controller.notice.value?.title?.en)
                controller.dismiss("old-id")
                assertTrue(storage.dismissedIds().isEmpty())
                controller.dismiss("n")
                respond.countDown()
                runBlocking { withTimeout(5_000L) { job.join() } }
                assertTrue(storage.cachedJson?.contains("Refreshed") == true)
                assertNull(storage.cachedEtag)
                assertNull(controller.notice.value)
            } finally {
                respond.countDown()
                scope.cancel()
            }
        }
    }

    @Test
    fun controllerSupportsEtagCaching304DismissalCooldownAndCleanup() {
        val status = AtomicInteger(200)
        val payload = AtomicReference(
            """
            {
              "enabled": true,
              "id": "n1",
              "tone": "info",
              "title": { "zh": "Notice 1", "en": "Notice 1" },
              "action": { "label": "Docs", "type": "url", "target": "https://miniwindow.jiushuin.com/" }
            }
            """.trimIndent()
        )
        val etag = AtomicReference("\"etag-1\"")
        val receivedIfNoneMatch = AtomicReference<String?>(null)
        val hits = AtomicInteger(0)
        val nowMs = AtomicLong(Instant.parse("2027-01-10T00:00:00Z").toEpochMilli())

        withServer(
            setup = { server, _ ->
                server.createContext("/app/notice.json") { ex ->
                    hits.incrementAndGet()
                    receivedIfNoneMatch.set(ex.requestHeaders.getFirst("If-None-Match"))
                    val code = status.get()
                    when (code) {
                        204, 304, 404, 410, 500 -> {
                            ex.sendResponseHeaders(code, -1)
                            ex.close()
                        }
                        else -> {
                            val bytes = payload.get().toByteArray(Charsets.UTF_8)
                            ex.responseHeaders.add("ETag", etag.get())
                            ex.sendResponseHeaders(200, bytes.size.toLong())
                            ex.responseBody.use { it.write(bytes) }
                        }
                    }
                }
            },
            block = { port ->
                val storage = MemoryNoticeStorage()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = RemoteNoticeController(
                        noticeUrl = "http://127.0.0.1:$port/app/notice.json",
                        urlPolicy = localhostPolicy(port),
                        currentVersionCodeProvider = { 96L },
                        storage = storage,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )

                    // 1. Initial fetch loads and caches notice + ETag
                    controller.fetch()
                    assertEquals("n1", controller.notice.value?.id)
                    assertEquals(1, hits.get())
                    assertEquals("\"etag-1\"", storage.cachedEtag)

                    // 2. Refresh within cooldown is deduplicated
                    nowMs.addAndGet(60_000L)
                    assertNull(controller.refresh())
                    assertEquals(1, hits.get())

                    // 3. After cooldown, sends If-None-Match and 304 retains cache
                    nowMs.addAndGet(RemoteNoticeController.COOLDOWN_MS + 1_000L)
                    status.set(304)
                    controller.fetch()
                    assertEquals(2, hits.get())
                    assertEquals("\"etag-1\"", receivedIfNoneMatch.get())
                    assertNotNull(controller.notice.value)

                    // 4. Server 500 preserves existing valid cache
                    status.set(500)
                    controller.fetch(force = true)
                    assertEquals(3, hits.get())
                    assertEquals("n1", controller.notice.value?.id)

                    // 5. Dismiss hides current id even across fresh controller reload
                    controller.dismiss("n1")
                    assertNull(controller.notice.value)
                    val reloaded = RemoteNoticeController(
                        noticeUrl = "http://127.0.0.1:$port/app/notice.json",
                        urlPolicy = localhostPolicy(port),
                        currentVersionCodeProvider = { 96L },
                        storage = storage,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )
                    reloaded.loadCached()
                    assertNull(reloaded.notice.value)

                    // 6. New notice id shows again
                    status.set(200)
                    etag.set("\"etag-2\"")
                    payload.set("""{ "enabled": true, "id": "n2", "tone": "minimal", "title": "Notice 2" }""")
                    reloaded.fetch(force = true)
                    assertEquals("n2", reloaded.notice.value?.id)

                    // Malformed responses must not replace a valid JSON/ETag pair.
                    val original = payload.get()
                    for (invalid in listOf(original + "junk", " ".repeat(33 * 1024) + original)) {
                        payload.set(invalid)
                        etag.set("\"bad\"")
                        reloaded.fetch(force = true)
                        assertEquals("n2", reloaded.notice.value?.id)
                        assertEquals(original, storage.cachedJson)
                        assertEquals("\"etag-2\"", storage.cachedEtag)
                    }
                    payload.set(original)
                    etag.set("\"etag-2\"")

                    // 7. Explicit withdrawal always clears both values.
                    for (code in listOf(204, 404, 410)) {
                        status.set(code)
                        reloaded.fetch(force = true)
                        assertNull(reloaded.notice.value)
                        assertNull(storage.cachedJson)
                        assertNull(storage.cachedEtag)
                        status.set(200)
                        reloaded.fetch(force = true)
                        assertEquals("n2", reloaded.notice.value?.id)
                        assertNull(receivedIfNoneMatch.get())
                    }

                    // 8. enabled=false clears cache
                    status.set(200)
                    payload.set("""{ "enabled": true, "id": "n3", "title": "Notice 3" }""")
                    reloaded.fetch(force = true)
                    assertEquals("n3", reloaded.notice.value?.id)
                    payload.set("""{ "enabled": false, "id": "" }""")
                    reloaded.fetch(force = true)
                    assertNull(reloaded.notice.value)
                    assertNull(storage.cachedJson)

                    // 9. Expiry is applied on resume, even during cooldown.
                    val deadline = Instant.ofEpochMilli(nowMs.get() + 10_000L)
                    payload.set("""{"enabled":true,"id":"n4","title":"News","expiresAt":"$deadline"}""")
                    reloaded.fetch(force = true)
                    assertEquals("n4", reloaded.notice.value?.id)
                    nowMs.addAndGet(10_000L)
                    assertNull(reloaded.refresh())
                    assertNull(reloaded.notice.value)
                    assertNull(storage.cachedEtag)
                } finally {
                    scope.cancel()
                }
            },
        )
    }
}
