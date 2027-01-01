package com.jiushuin.miniwindow

import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.update.AppUpdateManager
import com.jiushuin.miniwindow.update.AppVersion
import com.jiushuin.miniwindow.update.DOWNLOAD_PAGE_URL
import com.jiushuin.miniwindow.update.UpdateParser
import com.jiushuin.miniwindow.update.UpdateUrlPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class AppUpdateDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun fileProviderServesUpdatesCacheDirectory() {
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "MiniWindow-test.apk")
        try {
            apk.writeBytes("not a real apk".toByteArray())
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.update.fileprovider", apk)
            assertEquals("content", uri.scheme)
            assertEquals("${app.packageName}.update.fileprovider", uri.authority)
            assertTrue(uri.toString().contains("MiniWindow-test.apk"))
            assertFalse(AppUpdateManager.isValidUpdateApk(app, apk))
        } finally {
            apk.delete()
        }
    }

    @Test
    fun liveWebsiteDownloadPageParsesIfReachable() {
        val conn = runCatching {
            (URL(DOWNLOAD_PAGE_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                requestMethod = "GET"
            }
        }.getOrNull() ?: return
        try {
            val code = runCatching { conn.responseCode }.getOrNull() ?: return
            if (code !in 200..299) return
            val html = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val snapshot = UpdateParser.parseDownloadPage(html)
            assertNotNull("Missing data-dl-version", AppVersion.parse(snapshot.versionTag))
            assertTrue(
                "Unexpected APK url: ${snapshot.apkUrl}",
                snapshot.apkUrl != null && UpdateUrlPolicy.DEFAULT.isAllowedApkUrl(snapshot.apkUrl),
            )
            assertTrue(
                "Unexpected API url: ${snapshot.apiUrl}",
                snapshot.apiUrl != null && UpdateUrlPolicy.DEFAULT.isAllowedApiUrl(snapshot.apiUrl),
            )
        } finally {
            conn.disconnect()
        }
    }
}
