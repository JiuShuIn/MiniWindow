package com.jiushuin.miniwindow

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.data.windowOptions
import com.jiushuin.miniwindow.ipc.DispatchResult
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.ipc.WindowCommandService
import com.jiushuin.miniwindow.ipc.WindowLaunchReceiver
import com.jiushuin.miniwindow.ipc.WindowMode
import com.jiushuin.miniwindow.ipc.WindowOpenRequest
import com.jiushuin.miniwindow.ipc.launchableComponent
import com.jiushuin.miniwindow.ipc.IWindowHost
import com.jiushuin.miniwindow.ipc.IWindowPresence
import com.jiushuin.miniwindow.ipc.ISwipePreviewCallback
import com.jiushuin.miniwindow.data.AppSelectionDatabase
import com.jiushuin.miniwindow.feature.sidebar.LetterIndex
import com.jiushuin.miniwindow.platform.profileId
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DeviceSmokeTest {
    private val app: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun profileIdUsesTheAndroidParcelFormat() {
        val profile = Process.myUserHandle()
        assertEquals(Process.myUid() / 100000, profile.profileId())
        for (id in listOf(0, 10, 125, 999)) {
            assertEquals(id, android.os.UserHandle.getUserHandleForUid(id * 100000 + 10012).profileId())
        }
    }

    @Test fun publicEntryResolvesOnlyAccessibleTargets() {
        val id = Process.myUserHandle().profileId()
        val start = ComponentName(app, com.jiushuin.miniwindow.ui.MainActivity::class.java)
        val internal = ComponentName(app.packageName, "${app.packageName}.ui.InternalDetailActivity")
        assertEquals(start, app.launchableComponent(start, id, recent = false))
        assertNull(app.launchableComponent(start, -1, recent = false))
        assertNull(app.launchableComponent(start, 21475, recent = true))
        assertNull(app.launchableComponent(internal, id, recent = false))
        assertEquals(start, app.launchableComponent(internal, id, recent = true))
    }

    @Test fun licensesAndKernelEntryAreReadableOffline() {
        val paths = mapOf(
            "miniwindow/LICENSE" to "GNU GENERAL PUBLIC LICENSE",
            "miniwindow/NOTICE" to "MiniWindow",
            "miniwindow/android-dependencies.txt" to "androidx.room:",
            "blur-compose/LICENSE.txt" to "Apache License",
            "blur-compose/NOTICE.txt" to "Haze 1.3.1",
        )
        for ((path, marker) in paths) {
            val text = app.assets.open("licenses/$path").bufferedReader().use { it.readText() }
            assertTrue(path, marker in text)
        }
        val notice = app.assets.open("licenses/miniwindow/NOTICE").bufferedReader().use { it.readText() }
        assertTrue("miniwindow/NOTICE", "JiuShuIn" in notice)
        val entry = app.assets.open("xposed_init").bufferedReader().use { it.readText().trim() }
        assertEquals("com.jiushuin.miniwindow.host.hook.MiniWindowModule", entry)
    }

    @Test fun pinyinIndexAndLatinIndexAgree() {
        val list = listOf("音乐", "Clock", "桌面", "相机", "设置", " Phone", "微信", "123")
        val index = LetterIndex(list) { it }
        for ((label, letter) in list.zip(listOf("Y", "C", "Z", "X", "S", "P", "W"))) {
            val position = index.position(letter)
            assertTrue("Missing ICU bucket $letter", position >= 0)
            assertEquals(label, index.rows[position])
        }
        assertEquals(-1, index.position("B"))
        assertEquals(-1, index.position("#"))
        assertEquals("123", index.rows.last())
    }

    @Test fun publicAndLegacyRequestsKeepTheirOwnFields() {
        val name = ComponentName("example", "example.Front")
        val outer = Intent(WindowLaunchReceiver.ACTION_LAUNCH)
            .putExtra("package", name.packageName).putExtra("activity", name.className)
            .putExtra("anchor_x", 40).putExtra("prefer_landscape", true)
        assertEquals(WindowOpenRequest(name), WindowOpenRequest.fromBroadcast(outer))
        assertNull(WindowOpenRequest.fromCommand(outer))
        val alternate = ComponentName("other", "other.Front")
        outer.putExtra(Intent.EXTRA_INTENT, Intent().setComponent(alternate).putExtra("user", 27))
            .putExtra("user", 10).putExtra("anchor_y", 90).putExtra("mini", true).putExtra("task_id", 7)
        assertEquals(WindowOpenRequest(alternate, 10, 7, 40, 90, mode = WindowMode.MINI),
            WindowOpenRequest.fromBroadcast(outer))
        assertNull(WindowOpenRequest.fromBroadcast(outer.putExtra("user", -1)))
        val command = Intent(WindowCommandService.ACTION_OPEN_WINDOW)
            .putExtra(Intent.EXTRA_USER, 11)
            .putExtra(WindowCommandService.EXTRA_PREFER_LANDSCAPE, false)
        assertNull(WindowOpenRequest.fromCommand(command))
        assertNull(WindowOpenRequest.fromBroadcast(command))
        command.putExtra(WindowCommandService.EXTRA_TASK_ID, 36)
        assertEquals(WindowOpenRequest(null, 11, 36, preferLandscape = false),
            WindowOpenRequest.fromCommand(command))
        command.putExtra(Intent.EXTRA_COMPONENT_NAME, name)
        assertEquals(name, WindowOpenRequest.fromCommand(command)?.component)
    }

    @Test fun preferencesMatchTheCoreDefaultsAndCompatibilityLimits() {
        val name = "settings-" + java.util.UUID.randomUUID()
        try {
            val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
            assertEquals(WindowOptions.DEFAULT, prefs.windowOptions())
            prefs.edit().putInt(PrefKeys.WINDOW_DPI, 108)
                .putInt(PrefKeys.WINDOW_LIMIT, 90).putInt(PrefKeys.MINI_SCALE_PCT, 11)
                .putInt(PrefKeys.FOCUSED_WINDOW_FPS, 240)
                .putInt(PrefKeys.UNFOCUSED_WINDOW_FPS, 5)
                .putInt(PrefKeys.MINI_WINDOW_FPS, -1)
                .putBoolean(PrefKeys.ALWAYS_SHOW_ROTATE, true)
                .apply()
            assertEquals(
                WindowOptions(
                    dpi = 160,
                    limit = 32,
                    miniature = 14,
                    focusedFps = 144,
                    unfocusedFps = 10,
                    miniFps = 0,
                    alwaysShowRotate = true,
                ),
                prefs.windowOptions(),
            )
            assertEquals(12, WindowOptions.EDITABLE_LIMIT_RANGE.last)
        } finally {
            app.deleteSharedPreferences(name)
        }
    }

    @Test fun lateConnectionFlushesOnceAndDeduplicatesConfiguration() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val expired = CountDownLatch(33)
        val calls = CopyOnWriteArrayList<String>()
        val results = CopyOnWriteArrayList<DispatchResult>()
        repeat(33) {
            WindowClient.resetWindowPreferences {
                results.add(it)
                expired.countDown()
            }
        }
        assertTrue("Unanswered commands expire", expired.await(4, TimeUnit.SECONDS))
        assertEquals(32, results.count { it == DispatchResult.TIMED_OUT })
        assertEquals(1, results.count { it == DispatchResult.QUEUE_FULL })
        results.clear()
        val fake = object : IWindowHost.Stub() {
            override fun getVersionName() = "0.1.0"
            override fun getVersionCode() = 1
            override fun getUid() = Process.myUid()
            override fun createWindow(
                app: ComponentName?, profile: Int, task: Int,
                density: Int, portrait: Int, landscape: Int, miniature: Int, dim: Int,
                reserved: Boolean, x: Int, y: Int
            ) { calls.add("createWindow($x,$y)") }
            override fun createMiniWindow(
                app: ComponentName?, profile: Int, task: Int,
                density: Int, portrait: Int, landscape: Int, miniature: Int, dim: Int,
                reserved: Boolean
            ) { calls.add("createMiniWindow") }
            override fun destroyWindow(display: Int) { calls.add("destroyWindow") }
            override fun destroyAllWindows() { calls.add("destroyAllWindows") }
            override fun moveWindowToTop(display: Int) { calls.add("moveWindowToTop") }
            override fun getOpenWindowCount() = 0
            override fun launchFromSwipeGesture(
                app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean
            ) { calls.add("launchFromSwipeGesture") }
            override fun prepareSwipeWindow(
                app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean
            ) { calls.add("prepareSwipeWindow") }
            override fun commitSwipeWindow(
                app: ComponentName?, profile: Int, task: Int, x: Int, y: Int, wide: Boolean
            ) { calls.add("commitSwipeWindow") }
            override fun cancelSwipeWindow(task: Int) { calls.add("cancelSwipeWindow") }
            override fun getSwipeTargetWidthPx(wide: Boolean) = 0
            override fun getSwipeConfiguration(widths: IntArray?) = ""
            override fun shouldInterceptSystemBack() = false
            override fun interceptSystemBack() = false
            override fun onDisplay0TouchDown(x: Float, y: Float) { calls.add("onDisplay0TouchDown") }
            override fun collapseStatusBarPanel() { calls.add("collapseStatusBarPanel") }
            override fun updateConfig(
                density: Int, portrait: Int, landscape: Int,
                miniature: Int, dim: Int, reserved: Boolean, limit: Int
            ) { calls.add("updateConfig") }
            override fun resetWindowPreferences() { calls.add("resetWindowPreferences") }
            override fun isServiceReady(): Boolean {
                calls.add("isServiceReady")
                return true
            }
            override fun observeWindows(listener: IWindowPresence?) = 0L
            override fun prepareSwipeWindowBounds(
                app: ComponentName?, profile: Int, task: Int,
                left: Int, top: Int, width: Int, height: Int, wide: Boolean
            ) { calls.add("prepareSwipeWindowBounds") }
            override fun revealSwipeWindow(
                task: Int, left: Int, top: Int, width: Int, height: Int
            ) = false
            override fun revealSwipePreview(
                task: Int, left: Int, top: Int, width: Int, height: Int, callback: ISwipePreviewCallback?
            ) { callback?.onPreviewSubmitted() }
            override fun updateFrameRateConfig(
                focusedFps: Int, unfocusedFps: Int, miniFps: Int
            ) { calls.add("updateFrameRateConfig($focusedFps,$unfocusedFps,$miniFps)") }
            override fun updateAppLanguage(languageTag: String?) {
                calls.add("updateAppLanguage(${languageTag.orEmpty()})")
            }
            override fun getAppLanguage() = ""
            override fun updateAlwaysShowRotate(alwaysShow: Boolean) {
                calls.add("updateAlwaysShowRotate($alwaysShow)")
            }
        }
        val done = CountDownLatch(6)
        val callback: (DispatchResult) -> Unit = { results.add(it); done.countDown() }
        val target = WindowOpenRequest(ComponentName(app, com.jiushuin.miniwindow.ui.MainActivity::class.java),
            Process.myUserHandle().profileId(), x = 12, y = 23)
        WindowClient.openWindow(target, callback)
        WindowClient.accept(fake)
        repeat(10) { WindowClient.synchronize() }
        WindowClient.openWindow(target.copy(mode = WindowMode.MINI), callback)
        WindowClient.openWindow(target.copy(preferLandscape = true), callback)
        WindowClient.openWindow(app.packageName, target.userId, callback)
        WindowClient.openWindow(target.copy(userId = -1), callback)
        WindowClient.resetWindowPreferences(callback)
        assertTrue(done.await(4, TimeUnit.SECONDS))
        assertEquals(1, WindowClient.runtimeBuild)
        assertEquals(listOf(DispatchResult.SENT, DispatchResult.SENT, DispatchResult.SENT,
            DispatchResult.SENT, DispatchResult.INVALID_TARGET, DispatchResult.SENT), results.toList())
        assertEquals(
            listOf("isServiceReady", "updateConfig", "updateFrameRateConfig(0,0,0)",
                "updateAlwaysShowRotate(false)",
                "updateAppLanguage()",
                "createWindow(12,23)", "createMiniWindow",
                "launchFromSwipeGesture", "createWindow(-1,-1)", "resetWindowPreferences"),
            calls.toList()
        )
    }

    @Test fun windowStorePersistsFavoritesAndNotifications() {
        val name = "store-" + java.util.UUID.randomUUID() + ".db"
        try {
            val store = Room.databaseBuilder(app, AppSelectionDatabase::class.java, name).build()
            try {
                val rows = store.selections()
                rows.pin("beta", 10)
                rows.pin("alpha", 0)
                rows.pin("beta", 10)
                rows.pin("beta", 23)
                val items = rows.favorites()
                assertEquals(listOf("beta", "alpha", "beta"), items.map { it.packageName })
                assertEquals(listOf(10, 0, 23), items.map { it.userId })

                val (first, second) = items
                rows.replaceSlots(first.copy(position = second.position), second.copy(position = first.position))
                assertEquals(listOf("alpha", "beta", "beta"), rows.favorites().map { it.packageName })
                rows.unpin("beta", 10)
                assertEquals(23, rows.favorites().last().userId)

                rows.listen("media", 10)
                assertEquals(10, rows.notifications().single().userId)
                rows.listen("media", 23)
                assertEquals(23, rows.notifications().single().userId)
                rows.mute("media", 10)
                assertEquals(23, rows.notifications().single().userId)
                rows.mute("media", 23)
                assertTrue(rows.notifications().isEmpty())
            } finally {
                store.close()
            }
        } finally {
            app.deleteDatabase(name)
        }
    }
}
