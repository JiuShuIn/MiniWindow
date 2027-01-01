package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.update.AppUpdateController
import com.jiushuin.miniwindow.update.AppVersion
import com.jiushuin.miniwindow.update.ReleaseInfo
import com.jiushuin.miniwindow.update.UpdateError
import com.jiushuin.miniwindow.update.UpdateParser
import com.jiushuin.miniwindow.update.UpdateUiState
import com.jiushuin.miniwindow.update.UpdateUrlPolicy
import com.jiushuin.miniwindow.update.hasUpdate
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AppUpdateTest {
    private fun localhostPolicy(port: Int): UpdateUrlPolicy = object : UpdateUrlPolicy {
        private val prefix = "http://127.0.0.1:$port/"
        override fun isAllowedPageUrl(url: String) = url.startsWith(prefix)
        override fun isAllowedApiUrl(url: String) = url.startsWith(prefix)
        override fun isAllowedApkUrl(url: String) =
            url.startsWith(prefix) && url.substringBefore('?').lowercase().endsWith(".apk")
        override fun isAllowedRedirectUrl(url: String) = url.startsWith(prefix)
    }

    private fun awaitState(
        controller: AppUpdateController,
        timeoutMs: Long = 5_000L,
        predicate: (UpdateUiState) -> Boolean,
    ): UpdateUiState {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val current = controller.state.value
            if (predicate(current)) return current
            Thread.sleep(15L)
        }
        throw AssertionError("Timed out waiting for state; last=${controller.state.value}")
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("miniwindow-update-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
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

    private fun sampleDownloadHtml(
        version: String,
        apkHref: String,
        apiUrl: String,
        releaseHref: String = apkHref.substringBeforeLast('/'),
    ): String = """
        <!doctype html>
        <main class="mx-auto" data-download-page data-locale="zh-cn" data-api="$apiUrl">
          <span data-dl-version class="tnum">$version</span>
          <a data-dl-apk href="$apkHref" target="_blank"><span>下载 APK $version</span></a>
          <a data-dl-release-url href="$releaseHref" target="_blank"><span>GitHub Release</span></a>
        </main>
    """.trimIndent()

    private fun sampleReleaseJson(
        tag: String,
        apkUrl: String,
        apkSize: Long,
        draft: Boolean = false,
        assetName: String = "MiniWindow-release.apk",
    ): String = """
        {
          "tag_name": "$tag",
          "name": "MiniWindow $tag",
          "html_url": "https://github.com/JiuShuIn/MiniWindow/releases/tag/$tag",
          "draft": $draft,
          "assets": [
            {
              "name": "MiniWindow-source.zip",
              "size": 123456,
              "browser_download_url": "https://github.com/JiuShuIn/MiniWindow/releases/download/$tag/MiniWindow-source.zip"
            },
            {
              "name": "$assetName",
              "size": $apkSize,
              "browser_download_url": "$apkUrl"
            }
          ]
        }
    """.trimIndent()

    private fun fakeApkBytes(size: Int = 4096): ByteArray {
        val bytes = ByteArray(size) { 0x41 }
        bytes[0] = 0x50
        bytes[1] = 0x4B
        bytes[2] = 0x03
        bytes[3] = 0x04
        return bytes
    }

    private fun isFakeApk(file: File, @Suppress("UNUSED_PARAMETER") release: ReleaseInfo): Boolean {
        if (!file.isFile || file.length() < 2048L) return false
        val header = ByteArray(4)
        val read = file.inputStream().use { it.read(header) }
        return read == 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }

    @Test
    fun appVersionParsesAndComparesAccurately() {
        val v110 = AppVersion.parse("V1.1.0")!!
        assertEquals("1.1.0", v110.normalized)
        assertEquals("v1.1.0", v110.displayTag)
        assertEquals(0, v110.compareTo(AppVersion.parse("1.1")!!))
        assertEquals(0, v110.compareTo(AppVersion.parse("v1.1.0+build.90")!!))
        assertTrue(AppVersion.parse("1.10.0")!! > AppVersion.parse("1.2.0")!!)
        assertTrue(AppVersion.parse("1.2.0")!! > AppVersion.parse("1.2.0-beta.2")!!)
        assertTrue(AppVersion.parse("1.2.0-beta.10")!! > AppVersion.parse("1.2.0-beta.2")!!)
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse("v"))
        assertNull(AppVersion.parse("1.2.x"))
        assertNull(AppVersion.parse("1.2.0-"))
    }

    @Test
    fun sameVersionUpdatesRequireAnExplicitHigherCode() {
        val installed = AppVersion.parse("1.2.0")!!
        val url = "https://github.com/JiuShuIn/MiniWindow/releases/download/v1.2.0/app.apk"
        fun parse(tag: String) = UpdateParser.parseGitHubReleaseJson(sampleReleaseJson(tag, url, 4096))!!
        assertFalse(parse("v1.2.0").newerThan(installed, 95))
        assertFalse(parse("v1.2.0+95").newerThan(installed, 95))
        assertFalse(parse("v1.1.0+98").newerThan(installed, 95))
        assertFalse(parse("v1.3.0+94").newerThan(installed, 95))
        assertTrue(parse("v1.3.0").newerThan(installed, 95))
        assertTrue(parse("v1.2.0+build.96").newerThan(installed, 95))
        assertEquals("1.2.0+96", parse("v1.2.0 (96)").cacheKey)
        val json = """{"tag_name":"v1.2.0","versionCode":96}"""
        assertTrue(UpdateParser.parseGitHubReleaseJson(json)!!.newerThan(installed, 95))
        val page = UpdateParser.parseDownloadPage(
            """<main data-dl-version-code="96"><span data-dl-version>v1.2.0</span></main>"""
        )
        assertEquals("v1.2.0", page.versionTag)
        assertEquals(96L, page.versionCode)
        assertNull(AppVersion.parse("v1.2.0-rc/../bad"))
    }

    @Test
    fun cacheRestoreSurvivesOfflineStartupAndPermissionReturn() = withTempDir { dir ->
        val apk = File(dir, "MiniWindow-1.2.0+96.apk").apply { writeBytes(fakeApkBytes()) }
        val stale = File(dir, "MiniWindow-1.2.0+95.apk").apply { writeBytes(fakeApkBytes()) }
        val restoring = CountDownLatch(1)
        val finishRestore = CountDownLatch(1)
        val requests = AtomicInteger()
        withServer(
            setup = { server, _ ->
                server.createContext("/download/") { ex ->
                    requests.incrementAndGet()
                    ex.sendResponseHeaders(503, -1)
                    ex.close()
                }
            },
            block = { port ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.2.0")!! },
                        currentVersionCode = 95L,
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { false },
                        apkValidator = { file, release ->
                            restoring.countDown()
                            finishRestore.await(5, TimeUnit.SECONDS) && release.versionCode == 96L &&
                                isFakeApk(file, release)
                        },
                        scope = scope,
                    )
                    controller.initialize()
                    assertTrue(restoring.await(5, TimeUnit.SECONDS))
                    controller.checkForUpdates(manual = false)
                    finishRestore.countDown()
                    runBlocking { withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() } }
                    val ready = controller.state.value as UpdateUiState.ReadyToInstall
                    assertFalse(stale.exists())
                    assertEquals(apk.absolutePath, ready.apkPath)
                    controller.checkForUpdates(manual = false, force = true)
                    assertTrue(controller.state.value === ready)
                    runBlocking {
                        assertEquals(apk, controller.verifyForInstall(ready))
                        withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() }
                    }
                    assertTrue(controller.state.value === ready)
                    assertEquals(2, requests.get())
                } finally {
                    finishRestore.countDown()
                    scope.cancel()
                }
            },
        )
    }

    @Test
    fun downloadPageParserHandlesLiveMarkupAndReorderedAttributes() {
        val liveLike = """
            <main data-download-page data-locale="zh-cn" data-api="https://api.github.com/repos/JiuShuIn/MiniWindow/releases/latest">
              <span data-dl-version class="tnum font-extrabold">V1.1.0</span>
              <a data-dl-apk href="https://github.com/JiuShuIn/MiniWindow/releases/download/V1.1.0/MiniWindow-release.apk"><span>下载</span></a>
              <a href='https://github.com/JiuShuIn/MiniWindow/releases/tag/V1.1.0?a=1&amp;b=2' data-dl-release-url><span>Release</span></a>
            </main>
        """.trimIndent()
        val parsed = UpdateParser.parseDownloadPage(liveLike)
        assertEquals("V1.1.0", parsed.versionTag)
        assertEquals("https://api.github.com/repos/JiuShuIn/MiniWindow/releases/latest", parsed.apiUrl)
        assertEquals(
            "https://github.com/JiuShuIn/MiniWindow/releases/download/V1.1.0/MiniWindow-release.apk",
            parsed.apkUrl,
        )
        assertEquals("https://github.com/JiuShuIn/MiniWindow/releases/tag/V1.1.0?a=1&b=2", parsed.releaseUrl)
    }

    @Test
    fun githubReleaseJsonParserAndUrlPolicyEnforceSafety() {
        val json = sampleReleaseJson(
            tag = "V1.2.0",
            apkUrl = "https://github.com/JiuShuIn/MiniWindow/releases/download/V1.2.0/MiniWindow-release.apk",
            apkSize = 2_924_710L,
        )
        val parsed = UpdateParser.parseGitHubReleaseJson(json)
        assertNotNull(parsed)
        assertEquals("V1.2.0", parsed!!.tag)
        assertEquals(AppVersion.parse("1.2.0"), parsed.version)
        assertEquals(2_924_710L, parsed.apkSizeBytes)

        // Draft release skipped
        val draftJson = sampleReleaseJson(
            tag = "V2.0.0",
            apkUrl = "https://github.com/JiuShuIn/MiniWindow/releases/download/V2.0.0/MiniWindow-release.apk",
            apkSize = 1000L,
            draft = true,
        )
        assertNull(UpdateParser.parseGitHubReleaseJson(draftJson))

        // Disallowed APK host leaves apkUrl empty
        val evilJson = sampleReleaseJson(
            tag = "V1.3.0",
            apkUrl = "https://evil.example.com/MiniWindow-release.apk",
            apkSize = 1000L,
        )
        val evilParsed = UpdateParser.parseGitHubReleaseJson(evilJson)
        assertNotNull(evilParsed)
        assertEquals("", evilParsed!!.apkUrl)

        val policy = UpdateUrlPolicy.DEFAULT
        assertTrue(policy.isAllowedPageUrl("https://miniwindow.jiushuin.com/download/"))
        assertFalse(policy.isAllowedPageUrl("http://miniwindow.jiushuin.com/download/"))
        assertTrue(policy.isAllowedApiUrl("https://api.github.com/repos/JiuShuIn/MiniWindow/releases/latest"))
        assertFalse(policy.isAllowedApiUrl("https://evil.example.com/api"))
        assertTrue(policy.isAllowedApkUrl("https://github.com/JiuShuIn/MiniWindow/releases/download/V1.1.0/MiniWindow-release.apk"))
        assertTrue(policy.isAllowedApkUrl("https://objects.githubusercontent.com/github-production-release-asset/foo.apk?token=1"))
        assertFalse(policy.isAllowedApkUrl("https://github.com/Other/Repo/releases/download/V1/app.apk"))
        assertFalse(policy.isAllowedApkUrl("https://github.com/JiuShuIn/MiniWindow/releases/download/V1/app.zip"))
        assertTrue(policy.isAllowedRedirectUrl("https://release-assets.githubusercontent.com/abc"))
        assertFalse(policy.isAllowedRedirectUrl("http://github.com/JiuShuIn/MiniWindow/releases"))
    }

    @Test
    fun manualCheckAndDownloadWithProgressAndRedirect() = withTempDir { dir ->
        val apkData = fakeApkBytes(256 * 1024)
        withServer(
            setup = { server, port ->
                val base = "http://127.0.0.1:$port"
                server.createContext("/download/") { ex ->
                    val body = sampleDownloadHtml("V1.2.0", "$base/dl/old.apk", "$base/api/latest")
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/api/latest") { ex ->
                    val body = sampleReleaseJson("V1.2.0", "$base/dl/redirect.apk", apkData.size.toLong())
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/dl/redirect.apk") { ex ->
                    ex.responseHeaders.add("Location", "$base/dl/final.apk")
                    ex.sendResponseHeaders(302, -1)
                    ex.close()
                }
                server.createContext("/dl/final.apk") { ex ->
                    ex.sendResponseHeaders(200, apkData.size.toLong())
                    ex.responseBody.use { out ->
                        var pos = 0
                        while (pos < apkData.size) {
                            val chunk = minOf(32 * 1024, apkData.size - pos)
                            out.write(apkData, pos, chunk)
                            out.flush()
                            pos += chunk
                            Thread.sleep(10L)
                        }
                    }
                }
            },
            block = { port ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.1.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { false },
                        autoDownloadEnabled = { false },
                        apkValidator = ::isFakeApk,
                        scope = scope,
                    )
                    controller.checkForUpdates(manual = true)
                    val available = awaitState(controller) { it is UpdateUiState.Available } as UpdateUiState.Available
                    assertEquals("V1.2.0", available.release.tag)
                    assertTrue(available.hasUpdate)

                    val seenProgress = CopyOnWriteArrayList<Long>()
                    val collector = scope.run {
                        val started = AtomicBoolean(false)
                        Thread {
                            runBlocking {
                                controller.state.takeWhile {
                                    if (it is UpdateUiState.Downloading) {
                                        started.set(true)
                                        seenProgress.add(it.downloadedBytes)
                                    }
                                    !(started.get() && it is UpdateUiState.ReadyToInstall)
                                }.collect {}
                            }
                        }.apply { start() }
                    }

                    controller.startDownload(available.release)
                    val ready = awaitState(controller) { it is UpdateUiState.ReadyToInstall } as UpdateUiState.ReadyToInstall
                    collector.join(2_000L)
                    assertEquals(apkData.size.toLong(), File(ready.apkPath).length())
                    assertTrue("Expected intermediate progress updates, got $seenProgress", seenProgress.size >= 2)
                    assertTrue(ready.hasUpdate)
                } finally {
                    scope.cancel()
                }
            },
        )
    }

    @Test
    fun autoCheckAndAutoDownloadChainAndToggleBehavior() = withTempDir { dir ->
        val apkData = fakeApkBytes(32 * 1024)
        val autoDownload = AtomicBoolean(true)
        val checkHits = AtomicInteger(0)
        val nowMs = AtomicLong(1_000L)
        withServer(
            setup = { server, port ->
                val base = "http://127.0.0.1:$port"
                server.createContext("/download/") { ex ->
                    checkHits.incrementAndGet()
                    val body = sampleDownloadHtml("V1.3.0", "$base/app.apk", "$base/api/latest")
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/api/latest") { ex ->
                    val body = sampleReleaseJson("V1.3.0", "$base/app.apk", apkData.size.toLong())
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/app.apk") { ex ->
                    ex.sendResponseHeaders(200, apkData.size.toLong())
                    ex.responseBody.use { it.write(apkData) }
                }
            },
            block = { port ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.1.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { autoDownload.get() },
                        apkValidator = ::isFakeApk,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )
                    // Auto-check + auto-download immediately reaches ReadyToInstall
                    controller.checkForUpdates(manual = false)
                    val ready = awaitState(controller) { it is UpdateUiState.ReadyToInstall } as UpdateUiState.ReadyToInstall
                    assertTrue(File(ready.apkPath).isFile)

                    // Auto-check within cooldown should be deduplicated
                    nowMs.addAndGet(20_000L)
                    controller.checkForUpdates(manual = false)
                    Thread.sleep(100L)
                    assertEquals(1, checkHits.get())

                    // After cooldown with autoDownload OFF and cache cleared -> stays in Available
                    File(ready.apkPath).delete()
                    autoDownload.set(false)
                    nowMs.addAndGet(AppUpdateController.AUTO_CHECK_COOLDOWN_MS)
                    controller.checkForUpdates(manual = false)
                    awaitState(controller) { it is UpdateUiState.Available }
                    assertEquals(2, checkHits.get())

                    // Turning auto-download ON triggers download of the already-discovered release
                    autoDownload.set(true)
                    controller.onAutoDownloadEnabled()
                    awaitState(controller) { it is UpdateUiState.ReadyToInstall }
                } finally {
                    scope.cancel()
                }
            },
        )
    }

    @Test
    fun upToDateFallsBackFromApiFailureAndPrunesStaleApks() = withTempDir { dir ->
        val stale = File(dir, "MiniWindow-1.0.9.apk").apply { writeBytes(fakeApkBytes(4096)) }
        val partial = File(dir, "MiniWindow-1.2.0.apk.part").apply { writeBytes(fakeApkBytes(4096)) }
        withServer(
            setup = { server, port ->
                val base = "http://127.0.0.1:$port"
                server.createContext("/download/") { ex ->
                    val body = sampleDownloadHtml("V1.1.0", "$base/v110.apk", "$base/api/fail")
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/api/fail") { ex ->
                    ex.sendResponseHeaders(500, -1)
                    ex.close()
                }
            },
            block = { port ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.1.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { true },
                        apkValidator = ::isFakeApk,
                        scope = scope,
                    )
                    controller.checkForUpdates(manual = true)
                    val upToDate = awaitState(controller) { it is UpdateUiState.UpToDate }
                    assertFalse(upToDate.hasUpdate)
                    assertFalse(stale.exists())
                    assertFalse(partial.exists())
                } finally {
                    scope.cancel()
                }
            },
        )
    }

    @Test
    fun invalidApkAndTruncationAndCancelCleanUpPartFiles() = withTempDir { dir ->
        withServer(
            setup = { server, port ->
                val base = "http://127.0.0.1:$port"
                server.createContext("/download/") { ex ->
                    val body = sampleDownloadHtml("V1.4.0", "$base/bad.apk", "$base/missing")
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/missing") { ex ->
                    ex.sendResponseHeaders(404, -1)
                    ex.close()
                }
                server.createContext("/bad.apk") { ex ->
                    val garbage = "not an apk".repeat(300).toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, garbage.size.toLong())
                    ex.responseBody.use { it.write(garbage) }
                }
                server.createContext("/truncated.apk") { ex ->
                    val partial = fakeApkBytes(4096)
                    ex.sendResponseHeaders(200, 16384L)
                    ex.responseBody.use {
                        it.write(partial)
                        it.flush()
                    }
                }
                server.createContext("/slow.apk") { ex ->
                    val chunk = fakeApkBytes(8192)
                    ex.sendResponseHeaders(200, (chunk.size * 50).toLong())
                    ex.responseBody.use { out ->
                        runCatching {
                            repeat(50) {
                                out.write(chunk)
                                out.flush()
                                Thread.sleep(60L)
                            }
                        }
                    }
                }
            },
            block = { port ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.1.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { false },
                        autoDownloadEnabled = { false },
                        apkValidator = ::isFakeApk,
                        scope = scope,
                    )
                    // 1. HTML fallback when API returns 404 -> invalid APK rejected
                    controller.checkForUpdates(manual = true)
                    val available = awaitState(controller) { it is UpdateUiState.Available } as UpdateUiState.Available
                    controller.startDownload(available.release)
                    val failed = awaitState(controller) { it is UpdateUiState.Failed } as UpdateUiState.Failed
                    assertEquals(UpdateError.INVALID_APK, failed.error)
                    assertTrue(dir.listFiles().orEmpty().isEmpty())

                    // 2. Truncated response rejected and .part removed
                    val truncatedRelease = available.release.copy(apkUrl = "http://127.0.0.1:$port/truncated.apk")
                    controller.startDownload(truncatedRelease)
                    val truncFailed = awaitState(controller) {
                        it is UpdateUiState.Failed && it.error == UpdateError.DOWNLOAD_FAILED
                    } as UpdateUiState.Failed
                    assertEquals(UpdateError.DOWNLOAD_FAILED, truncFailed.error)
                    assertTrue(dir.listFiles().orEmpty().isEmpty())

                    // 3. Cancel mid-download deletes .part and reverts to Available
                    val slowRelease = available.release.copy(apkUrl = "http://127.0.0.1:$port/slow.apk")
                    controller.startDownload(slowRelease)
                    awaitState(controller) { it is UpdateUiState.Downloading && it.downloadedBytes > 0L }
                    controller.cancelDownload()
                    awaitState(controller) { it is UpdateUiState.Available }
                    assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
                } finally {
                    scope.cancel()
                }
            },
        )
    }

    @Test
    fun automaticChecksRevalidateFinalResourcesAndManualChecksBypassValidators() = withTempDir { dir ->
        val headers = CopyOnWriteArrayList<String>()
        val modified = "Mon, 01 Jan 2024 00:00:00 GMT"
        withServer(
            setup = { server, port ->
                val base = "http://127.0.0.1:$port"
                server.createContext("/download/") { ex ->
                    headers += "redirect=" + ex.requestHeaders.getFirst("If-None-Match")
                    ex.responseHeaders.add("Location", "/page")
                    ex.sendResponseHeaders(302, -1)
                    ex.close()
                }
                server.createContext("/page") { ex ->
                    val tag = ex.requestHeaders.getFirst("If-None-Match")
                    headers += "page=$tag"
                    if (tag != null) {
                        ex.sendResponseHeaders(304, -1)
                        ex.close()
                    } else {
                        val bytes = sampleDownloadHtml("v1.2", "$base/test.apk", "$base/api").toByteArray()
                        ex.responseHeaders.add("ETag", "\"v1\"")
                        ex.sendResponseHeaders(200, bytes.size.toLong())
                        ex.responseBody.use { it.write(bytes) }
                    }
                }
                server.createContext("/api") { ex ->
                    val since = ex.requestHeaders.getFirst("If-Modified-Since")
                    headers += "api=$since"
                    if (since != null) {
                        ex.sendResponseHeaders(304, -1)
                        ex.close()
                    } else {
                        val bytes = sampleReleaseJson("v1.3", "$base/test.apk", 2048).toByteArray()
                        ex.responseHeaders.add("Last-Modified", modified)
                        ex.sendResponseHeaders(200, bytes.size.toLong())
                        ex.responseBody.use { it.write(bytes) }
                    }
                }
            },
            block = { port ->
                val now = AtomicLong(1_000L)
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.1")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { false },
                        apkValidator = ::isFakeApk,
                        clockMs = now::get,
                        scope = scope,
                    )
                    for (manual in listOf(false, false, true)) {
                        controller.checkForUpdates(manual)
                        runBlocking { withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() } }
                        val available = controller.state.value as UpdateUiState.Available
                        assertEquals("v1.3", available.release.tag)
                        if (headers.size == 3) now.addAndGet(AppUpdateController.AUTO_CHECK_COOLDOWN_MS)
                    }
                    assertEquals(
                        listOf(
                            "redirect=null", "page=null", "api=null",
                            "redirect=null", "page=\"v1\"", "api=$modified",
                            "redirect=null", "page=null", "api=null",
                        ),
                        headers.toList(),
                    )
                } finally {
                    scope.cancel()
                }
            },
        )
    }

    @Test
    fun oversizedChunkedMetadataIsRejectedBeforeParsing() = withTempDir { dir ->
        withServer(
            setup = { server, port ->
                server.createContext("/download/") { ex ->
                    ex.sendResponseHeaders(200, 0)
                    ex.responseBody.use { out ->
                        val html = sampleDownloadHtml("v1.2", "http://127.0.0.1:$port/app.apk", "")
                        out.write(html.toByteArray())
                        val padding = ByteArray(8192) { 32 }
                        repeat(256) { out.write(padding) }
                    }
                }
            },
            block = { port ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.1")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { false },
                        autoDownloadEnabled = { false },
                        apkValidator = ::isFakeApk,
                        scope = scope,
                    )
                    controller.checkForUpdates(manual = true)
                    val state = awaitState(controller) { it !is UpdateUiState.Checking }
                    assertEquals(UpdateError.CHECK_FAILED, (state as UpdateUiState.Failed).error)
                } finally {
                    scope.cancel()
                }
            },
        )
    }

    @Test
    fun initializeRestoresNewerCachedApkAndRemovesStaleFiles() = withTempDir { dir ->
        val oldApk = File(dir, "MiniWindow-1.0.5.apk").apply { writeBytes(fakeApkBytes(4096)) }
        val partFile = File(dir, "MiniWindow-1.5.0.apk.part").apply { writeBytes(fakeApkBytes(4096)) }
        val validNew = File(dir, "MiniWindow-1.5.0.apk").apply { writeBytes(fakeApkBytes(8192)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val controller = AppUpdateController(
                currentVersionProvider = { AppVersion.parse("1.1.0")!! },
                updatesDir = dir,
                urlPolicy = localhostPolicy(80),
                autoCheckEnabled = { false },
                autoDownloadEnabled = { false },
                apkValidator = ::isFakeApk,
                scope = scope,
            )
            runBlocking { controller.initialize().join() }
            val ready = controller.state.value as UpdateUiState.ReadyToInstall
            assertEquals(validNew.absolutePath, ready.apkPath)
            assertEquals(AppVersion.parse("1.5.0"), ready.release.version)
            assertFalse(oldApk.exists())
            assertFalse(partFile.exists())
            assertTrue(ready.hasUpdate)
            runBlocking {
                assertEquals(validNew, controller.verifyForInstall(ready))
                validNew.writeText("corrupt")
                assertNull(controller.verifyForInstall(ready))
                assertFalse(validNew.exists())
                // Restored offline files have no known URL for a direct retry.
                assertEquals(UpdateUiState.Idle, controller.state.value)
                // A stale action must not delete a later download with the same file name.
                validNew.writeText("replacement")
                assertNull(controller.verifyForInstall(ready))
                assertTrue(validNew.exists())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun installPromptFiresOnlyForAutoDownloadedUpdatesAndDeduplicatesPerVersion() = withTempDir { dir ->
        val apkData = fakeApkBytes(64 * 1024)
        val autoDownload = AtomicBoolean(true)
        val nowMs = AtomicLong(1_000L)
        withServer(
            setup = { server, port ->
                val base = "http://127.0.0.1:$port"
                server.createContext("/download/") { ex ->
                    val body = sampleDownloadHtml("V1.3.0", "$base/app.apk", "$base/api/latest")
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/api/latest") { ex ->
                    val body = sampleReleaseJson("V1.3.0", "$base/app.apk", apkData.size.toLong())
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/app.apk") { ex ->
                    ex.sendResponseHeaders(200, apkData.size.toLong())
                    ex.responseBody.use { out ->
                        var pos = 0
                        while (pos < apkData.size) {
                            val chunk = minOf(8 * 1024, apkData.size - pos)
                            out.write(apkData, pos, chunk)
                            out.flush()
                            pos += chunk
                            Thread.sleep(15L)
                        }
                    }
                }
            },
            block = { port ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    // 1. Auto-check + auto-download ON -> emits install prompt once
                    val controller = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.2.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { autoDownload.get() },
                        apkValidator = ::isFakeApk,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )
                    controller.checkForUpdates(manual = false)
                    awaitState(controller) { it is UpdateUiState.ReadyToInstall }
                    assertEquals("V1.3.0", controller.installPromptRelease.value?.tag)

                    // 2. Dismiss + re-check hitting cached APK in same session -> does NOT re-emit
                    controller.dismissInstallPrompt()
                    assertNull(controller.installPromptRelease.value)
                    nowMs.addAndGet(AppUpdateController.AUTO_CHECK_COOLDOWN_MS)
                    controller.checkForUpdates(manual = false)
                    awaitState(controller) { it is UpdateUiState.ReadyToInstall }
                    assertNull(controller.installPromptRelease.value)

                    // 3. Fresh controller hitting cached APK with autoDownload ON -> emits prompt once
                    val freshWithCache = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.2.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { true },
                        apkValidator = ::isFakeApk,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )
                    freshWithCache.checkForUpdates(manual = false)
                    awaitState(freshWithCache) { it is UpdateUiState.ReadyToInstall }
                    assertEquals("V1.3.0", freshWithCache.installPromptRelease.value?.tag)

                    // 4. Manual download with autoDownload OFF -> NO install prompt
                    File(dir, "MiniWindow-1.3.0.apk").delete()
                    autoDownload.set(false)
                    val manualController = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.2.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { autoDownload.get() },
                        apkValidator = ::isFakeApk,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )
                    manualController.checkForUpdates(manual = true)
                    val avail = awaitState(manualController) { it is UpdateUiState.Available } as UpdateUiState.Available
                    manualController.startDownload(avail.release)
                    awaitState(manualController) { it is UpdateUiState.ReadyToInstall }
                    assertNull(manualController.installPromptRelease.value)

                    // 5. Turning autoDownload ON from Available triggers download and emits prompt
                    File(dir, "MiniWindow-1.3.0.apk").delete()
                    val toggleController = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.2.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { autoDownload.get() },
                        apkValidator = ::isFakeApk,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )
                    toggleController.checkForUpdates(manual = false)
                    awaitState(toggleController) { it is UpdateUiState.Available }
                    autoDownload.set(true)
                    toggleController.onAutoDownloadEnabled()
                    awaitState(toggleController) { it is UpdateUiState.ReadyToInstall }
                    assertEquals("V1.3.0", toggleController.installPromptRelease.value?.tag)

                    // 6. Turning autoDownload OFF mid-download suppresses install prompt
                    File(dir, "MiniWindow-1.3.0.apk").delete()
                    val cancelPromptController = AppUpdateController(
                        currentVersionProvider = { AppVersion.parse("1.2.0")!! },
                        updatesDir = dir,
                        downloadPageUrl = "http://127.0.0.1:$port/download/",
                        urlPolicy = localhostPolicy(port),
                        autoCheckEnabled = { true },
                        autoDownloadEnabled = { autoDownload.get() },
                        apkValidator = ::isFakeApk,
                        clockMs = { nowMs.get() },
                        scope = scope,
                    )
                    cancelPromptController.checkForUpdates(manual = false)
                    awaitState(cancelPromptController) { it is UpdateUiState.Downloading }
                    autoDownload.set(false)
                    awaitState(cancelPromptController) { it is UpdateUiState.ReadyToInstall }
                    assertNull(cancelPromptController.installPromptRelease.value)
                } finally {
                    scope.cancel()
                }
            },
        )
    }
}
