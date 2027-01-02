package com.jiushuin.miniwindow.host.window

import android.content.Context
import android.graphics.Rect
import android.view.Display
import android.view.Surface
import com.jiushuin.miniwindow.core.WindowGeometry
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.host.runtime.AndroidHostServices
import com.jiushuin.miniwindow.host.runtime.DisplayChangeObserver
import com.jiushuin.miniwindow.host.runtime.WindowRuntime
import com.jiushuin.miniwindow.platform.systemDimenPx
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One scene's physical viewport, task buffer, and placement in window-manager coordinates. */
internal class WindowLayout(
    private val context: Context,
    private val initialLandscape: Boolean?,
    private val cascadeIndex: Int,
) {
    private var density = context.resources.displayMetrics.density
    var screenRotation: Int =
        AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    var lastLandscapeRotation = screenRotation
    var taskLandscape = initialLandscape ?: !screenIsPortrait()

    private var cachedViewport: WindowGeometry.Viewport? = null
    val viewport get() = cachedViewport ?: refreshDisplayMetricsCache()
    private val realScreenWidth get() = viewport.width
    private val realScreenHeight get() = viewport.height

    fun refreshDisplayMetricsCache(): WindowGeometry.Viewport {
        val b = resolveRealDisplayBounds()
        val isPortrait = screenIsPortrait()
        val width = if (isPortrait) min(b.width(), b.height()) else max(b.width(), b.height())
        val height = if (isPortrait) max(b.width(), b.height()) else min(b.width(), b.height())
        val current = WindowGeometry.Viewport(width, height, density, statusBarHeightPx, navBarHeightPx, topPillHeightPx)
        cachedViewport = current.takeIf { width > 0 && height > 0 }
        cornerFraction = WindowGeometry.cornerFraction(width, height, density)
        return current
    }

    private fun resolveRealDisplayBounds(): Rect {
        DisplayChangeObserver.displayBounds()?.let { return it }
        val bounds = runCatching { AndroidHostServices.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        if (bounds != null && !bounds.isEmpty) return bounds
        val size = android.graphics.Point()
        val displayOk = runCatching {
            @Suppress("DEPRECATION")
            AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(size)
            size.x > 0 && size.y > 0
        }.getOrDefault(false)
        if (displayOk) {
            return Rect(0, 0, size.x, size.y)
        }
        val dm = context.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
    }

    val topPillHeightPx: Int get() = (38f * density).roundToInt()
    var statusBarHeightPx = 0
        private set
    var navBarHeightPx = 0
        private set
    private val miniScreenPaddingX: Int get() = (14f * density).roundToInt()
    private val miniScreenPaddingY: Int get() = (96f * density).roundToInt()

    var displayWidth = 0
        private set
    @Volatile
    var displayHeight = 0
        private set
    var displayDpi = 320

    var normalWidth = 0
    var normalHeight = 0
    var savedNormalX = 0
    var savedNormalY = 0
    var savedNormalW = 0
    var savedNormalH = 0

    var miniWidth = 0
        private set
    var miniHeight = 0
        private set
    var cornerFraction = 0f
        private set

    fun radius(w: Int, h: Int) =
        WindowGeometry.radius(w.toFloat(), h.toFloat(), cornerFraction)

    fun screenIsPortrait(): Boolean =
        screenRotation == Surface.ROTATION_0 || screenRotation == Surface.ROTATION_180

    fun contentAspectRatio(): Float =
        displayWidth.toFloat() / displayHeight.toFloat().coerceAtLeast(1f)

    fun initConfig(config: WindowOptions) {
        density = context.resources.displayMetrics.density
        statusBarHeightPx = context.systemDimenPx("status_bar_height", 32f)
        navBarHeightPx = context.systemDimenPx("navigation_bar_height", 24f)
        refreshDisplayMetricsCache()
        displayDpi = if (config.dpi > 100) config.dpi else context.resources.displayMetrics.densityDpi
        val shortSide = min(realScreenWidth, realScreenHeight)
        val longSide = (shortSide / WindowGeometry.PORTRAIT_ASPECT).roundToInt()
        if (taskLandscape) {
            displayWidth = longSide
            displayHeight = shortSide
        } else {
            displayWidth = shortSide
            displayHeight = longSide
        }
        initMiniSize(config)
        computeInitialNormalSize(config)
    }

    fun swapDisplayAxes() {
        val oldWidth = displayWidth
        displayWidth = displayHeight
        displayHeight = oldWidth
    }

    fun initMiniSize(config: WindowOptions) {
        val factor = config.miniatureScale.coerceIn(0.14f, 0.45f)
        val ratio = contentAspectRatio()
        val base = if (screenIsPortrait()) realScreenHeight else realScreenWidth
        if (taskLandscape) {
            miniWidth = (base * factor).roundToInt().coerceAtLeast((140f * density).roundToInt())
            miniHeight = (miniWidth / ratio).roundToInt().coerceAtLeast((88f * density).roundToInt())
        } else {
            miniHeight = (base * factor).roundToInt().coerceAtLeast((156f * density).roundToInt())
            miniWidth = (miniHeight * ratio).roundToInt().coerceAtLeast((92f * density).roundToInt())
        }
    }

    fun computeInitialNormalSize(config: WindowOptions) {
        val wide = taskLandscape
        val preferred = if (!wide && screenIsPortrait()) WindowRuntime.preferredPortraitWidthPx else 0
        val size = WindowGeometry.initialSize(realScreenWidth, realScreenHeight, density, wide, config, preferred)
        normalWidth = size.width
        normalHeight = size.height
    }

    fun cascadePosition(): IntArray {
        val offset = when (cascadeIndex.coerceAtLeast(0) % 4) {
            1 -> -1
            2 -> 1
            3 -> -2
            else -> 0
        }
        val ax = (realScreenWidth / 2f + offset * 22f * density).roundToInt()
        val ay = (realScreenHeight * 0.46f + (if (offset == -2) 2 else offset) * 26f * density).roundToInt()
        return viewport.clampLaunchAnchor(ax, ay, normalWidth, normalHeight)
    }

    fun miniEdgeX(onLeft: Boolean): Int {
        return if (onLeft) (realScreenWidth - miniWidth - miniScreenPaddingX) / -2
        else (realScreenWidth - miniWidth - miniScreenPaddingX) / 2
    }

    fun miniTopY(): Int = (miniHeight - realScreenHeight + miniScreenPaddingY) / 2
    fun miniBottomY(): Int = (realScreenHeight - miniHeight - miniScreenPaddingY) / 2

    fun clampMiniY(targetY: Int): Int {
        val t = miniTopY()
        val b = miniBottomY()
        return targetY.coerceIn(min(t, b), max(t, b))
    }

    fun normalizeMiniLocation(location: IntArray): IntArray {
        val minX = miniEdgeX(true)
        val maxX = miniEdgeX(false)
        return intArrayOf(
            location[0].coerceIn(min(minX, maxX), max(minX, maxX)),
            clampMiniY(location[1])
        )
    }

    fun swipeBounds(home: Rect): Rect {
        if (initialLandscape != true || home.width() >= home.height()) return home
        val halfW = home.height() / 2
        val halfH = home.width() / 2
        return WindowGeometry.swipePreviewPose(home.centerX(), home.centerY(), realScreenWidth, realScreenHeight,
            screenRotation == Surface.ROTATION_270) { x, y, _ ->
            Rect(x - halfW, y - halfH, x + halfW, y + halfH)
        }
    }

    fun initialPosition(explicitBounds: Rect?, anchorX: Int, anchorY: Int): IntArray {
        return if (explicitBounds != null && !explicitBounds.isEmpty) {
            val initial = swipeBounds(explicitBounds)
            val ew = (initial.width() / 2) * 2
            val eh = (initial.height() / 2) * 2
            normalWidth = ew.coerceAtLeast(2)
            normalHeight = eh.coerceAtLeast(2)
            intArrayOf(
                (initial.centerX() - realScreenWidth / 2f).roundToInt(),
                (initial.centerY() - realScreenHeight / 2f).roundToInt()
            )
        } else if (anchorX >= 0 && anchorY >= 0) {
            val mappedAnchorX: Int
            val mappedAnchorY: Int
            if (initialLandscape == true && screenIsPortrait() &&
                (anchorX > realScreenWidth || anchorY <= min(realScreenWidth, realScreenHeight))
            ) {
                val srcW = max(realScreenWidth, realScreenHeight).coerceAtLeast(1)
                val srcH = min(realScreenWidth, realScreenHeight).coerceAtLeast(1)
                mappedAnchorX = (anchorX.toFloat() / srcW * realScreenWidth).roundToInt()
                mappedAnchorY = (anchorY.toFloat() / srcH * realScreenHeight).roundToInt()
            } else {
                mappedAnchorX = anchorX
                mappedAnchorY = anchorY
            }
            viewport.clampLaunchAnchor(mappedAnchorX, mappedAnchorY, normalWidth, normalHeight)
        } else {
            cascadePosition()
        }
    }

    fun saveNormal(x: Int, y: Int, width: Int = normalWidth, height: Int = normalHeight) {
        savedNormalX = x
        savedNormalY = y
        savedNormalW = width
        savedNormalH = height
    }
}
