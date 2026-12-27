package com.jiushuin.miniwindow.host.runtime

import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager.LayoutParams
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField

/** Shared parameters and layer ordering for the scene and its edge capsule. */
internal object OverlayLayout {
    private val extras by lazy { runCatching { LayoutParams::class.java.getField("privateFlags") }.getOrNull() }
    private const val NO_MOVE_ANIMATION = 0x40
    private const val TRUSTED_OVERLAY = 0x20000000

    fun configure(lp: LayoutParams) {
        lp.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        lp.fitInsetsTypes = 0
        val field = extras ?: return
        runCatching { field.setInt(lp, field.getInt(lp) or TRUSTED_OVERLAY or NO_MOVE_ANIMATION) }
    }

    fun create(width: Int, height: Int, x: Int, y: Int, window: Boolean): LayoutParams {
        val lp = LayoutParams()
        lp.type = LayoutParams.TYPE_APPLICATION_OVERLAY
        lp.format = PixelFormat.TRANSLUCENT
        lp.width = width
        lp.height = height
        lp.x = x
        lp.y = y
        lp.gravity = Gravity.CENTER
        val geometry = LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val input = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_NOT_FOCUSABLE
        val content = if (window) LayoutParams.FLAG_ALT_FOCUSABLE_IM or LayoutParams.FLAG_SPLIT_TOUCH else 0
        lp.flags = geometry or input or content or LayoutParams.FLAG_HARDWARE_ACCELERATED
        configure(lp)
        return lp
    }

    fun raise(view: View) {
        val root = callMethod(view, "getViewRootImpl") ?: return
        val handle = getObjectField(root, "mWindow") ?: return
        val wm = AndroidHost.iWindowManager
        synchronized(getObjectField(wm, "mGlobalLock")) {
            val children = getObjectField(wm, "mWindowMap") as? Map<*, *> ?: return
            val node = children[handle] ?: return
            val token = callMethod(node, "getParent") ?: return
            val area = callMethod(token, "getParent") ?: return
            callMethod(area, "positionChildAt", Int.MAX_VALUE, token, false)
            callMethod(getObjectField(wm, "mWindowPlacerLocked"), "requestTraversal")
        }
    }
}
