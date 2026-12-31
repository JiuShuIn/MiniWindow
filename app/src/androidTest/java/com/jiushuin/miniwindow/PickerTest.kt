package com.jiushuin.miniwindow

import android.app.Presentation
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.EditText
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import com.jiushuin.miniwindow.feature.sidebar.AppPicker
import com.jiushuin.miniwindow.feature.sidebar.AppCatalog
import com.jiushuin.miniwindow.feature.sidebar.PickerSurface
import com.jiushuin.miniwindow.platform.profileId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The surface is local to this test. It has no permission to overlap another application. */
class PickerTest {
    private val runner get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext
    private class Panel(val host: FrameLayout? = null) : PickerSurface {
        override val bounds = Rect(0, 0, 1080, 2400)
        var root: FrameLayout? = null
        var mounts = 0
        var removals = 0
        override fun attach(root: View, quick: Boolean) {
            check(this.root == null)
            this.root = root as FrameLayout
            host?.addView(root)
            mounts++
        }
        override fun detach(root: View) {
            check(this.root === root)
            host?.removeView(root)
            this.root = null
            removals++
        }
        fun layout(): FrameLayout {
            val frame = checkNotNull(root)
            fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
            frame.measure(exact(bounds.width()), exact(bounds.height()))
            frame.layout(0, 0, bounds.width(), bounds.height())
            return frame
        }
    }

    @Test fun catalogSeesLauncherAppsWithNarrowPackageQueries() {
        val apps = runBlocking { AppCatalog(app).all() }
        val ownId = Process.myUserHandle().profileId()
        val own = apps.filter { it.userId == ownId }.map { it.packageName }.toSet()
        val entries = app.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PackageManager.ResolveInfoFlags.of(0L)
        ).map { it.activityInfo.packageName }.toSet()
        assertTrue(app.packageName in own)
        // Report counts only. The test output never lists the user's apps.
        runner.sendStatus(2, Bundle().apply {
            putString("launcherCoverage", "visible=${entries.size}, indexed=${own.size}, missing=${(entries - own).size}")
        })
        assertEquals(0, (entries - own).size)
        val expected = InstrumentationRegistry.getArguments().getString("launcherCount")?.toIntOrNull()
        if (expected != null) assertTrue("Expected at least $expected launchable apps, got ${own.size}", own.size >= expected)
    }

    @Test fun quickToGridAndOutsideDismissReleaseBothPanels() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val buffers = ImageReader.newInstance(1080, 2400, PixelFormat.RGBA_8888, 3)
        buffers.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
        val manager = app.getSystemService(DisplayManager::class.java)
        val virtual = checkNotNull(manager.createVirtualDisplay("MiniWindow picker test", 1080, 2400, 420,
            buffers.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION))
        var presentation: Presentation? = null
        var picker: AppPicker? = null
        lateinit var panel: Panel
        lateinit var grid: RecyclerView
        var closed = 0
        try {
            runner.runOnMainSync {
                val display = Presentation(app, virtual.display)
                presentation = display
                display.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                val context = ContextThemeWrapper(display.context, R.style.Theme_MiniWindow)
                val host = FrameLayout(context)
                display.setContentView(host)
                display.show()
                panel = Panel(host)
                picker = AppPicker(context, panel) { closed++ }.also { it.open(right = true) }
            }
            runner.waitForIdleSync()
            runner.runOnMainSync {
                val quick = panel.layout().findViewById<RecyclerView>(R.id.picker_quick_list)
                assertTrue(quick.adapter!!.itemCount >= 2)
                val all = requireNotNull(quick.findViewHolderForAdapterPosition(0))
                assertTrue(all.itemView.callOnClick())
                assertNull(quick.adapter)
                assertEquals(2, panel.mounts)
                assertEquals(1, panel.removals)
                panel.layout().findViewById<EditText>(R.id.picker_search_input).setText("___no_matching_app___")
            }
            val deadline = SystemClock.uptimeMillis() + 5000
            var count = -1
            while (count < 0 && SystemClock.uptimeMillis() < deadline) {
                runner.runOnMainSync {
                    val grid = panel.root?.findViewById<RecyclerView>(R.id.picker_grid)
                    count = grid?.adapter?.itemCount ?: -1
                }
                if (count < 0) SystemClock.sleep(16)
            }
            assertEquals("Input typed during catalog loading must apply", 0, count)
            runner.runOnMainSync {
                val search = panel.layout().findViewById<EditText>(R.id.picker_search_input)
                val adapter = requireNotNull(panel.layout().findViewById<RecyclerView>(R.id.picker_grid).adapter)
                search.setText(app.packageName)
                val matches = adapter.itemCount
                assertTrue(matches > 0)
                search.setText("  " + app.packageName.uppercase() + "  ")
                assertEquals(matches, adapter.itemCount)
                search.text.clear()
                assertTrue(adapter.itemCount >= matches)
            }
            runner.waitForIdleSync()
            runner.runOnMainSync {
                grid = panel.layout().findViewById(R.id.picker_grid)
                assertTrue(grid.isAttachedToWindow)
                assertTrue(grid.childCount > 0)
                repeat(12) { grid.scrollBy(0, 224) }
                repeat(12) { grid.scrollBy(0, -224) }
                val root = requireNotNull(panel.root)
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now, action, 2f, 2f, 0)
                    try { assertTrue(root.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
            }
            // View posts its click action on ACTION_UP. Assert after that queue drains.
            runner.waitForIdleSync()
            runner.runOnMainSync {
                assertNull(grid.adapter)
                assertNull(panel.root)
                assertEquals(2, panel.removals)
                assertEquals(1, closed)
            }
        } finally {
            runner.runOnMainSync {
                picker?.dispose()
                presentation?.dismiss()
                buffers.setOnImageAvailableListener(null, null)
            }
            virtual.release()
            buffers.close()
        }
    }

    @Test fun immediateDismissCannotReattachAfterAnAsyncQuery() {
        assumeTrue(app.packageName.endsWith(".verification"))
        val panel = Panel()
        runner.runOnMainSync {
            val picker = AppPicker(ContextThemeWrapper(app, R.style.Theme_MiniWindow), panel) {
                fail("Disposing the host must not invoke its render callback")
            }
            picker.open(right = false)
            picker.dispose()
            picker.dispose()
        }
        runner.waitForIdleSync()
        assertNull(panel.root)
        assertEquals(1, panel.mounts)
        assertEquals(1, panel.removals)
    }
}
