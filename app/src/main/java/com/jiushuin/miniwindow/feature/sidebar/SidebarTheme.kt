package com.jiushuin.miniwindow.feature.sidebar

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * Dynamic Material 3 Expressive + blur-compose design tokens for overlay sidebar & app picker.
 * Mirrors blur-compose/src/main/java/blur/compose/BlurTheme.kt light/dark surface tiers and fallbacks.
 */
internal data class SidebarPalette(
    val isDark: Boolean,
    val canvas: Int,
    val card: Int,
    val cardTranslucent: Int,
    val sheetSurface: Int,
    val sheetRim: Int,
    val sheetSheen: Int,
    val control: Int,
    val controlBorder: Int,
    val divider: Int,
    val indexTrack: Int,
    val indexTrackActive: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val onAccent: Int,
    val accentContainer: Int,
    val onAccentContainer: Int,
    val scrimQuick: Int,
    val scrimSheet: Int,
    val shadowSpot: Int,
    val handleFill: Int,
    val handleRim: Int,
    val handleGlow: Int,
    val pressOverlay: Int,
) {
    companion object {
        val EASE_EXPRESSIVE = PathInterpolator(0.2f, 0f, 0f, 1f)
        val PRESS_OVERSHOOT = OvershootInterpolator(1.1f)

        fun resolve(context: Context): SidebarPalette {
            val nightMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val isDark = nightMode == Configuration.UI_MODE_NIGHT_YES

            fun sysColor(resId: Int, fallback: Int): Int =
                runCatching { ContextCompat.getColor(context, resId) }.getOrDefault(fallback)

            return if (isDark) {
                val n1_900 = sysColor(android.R.color.system_neutral1_900, 0xFF141B24.toInt())
                val n1_800 = sysColor(android.R.color.system_neutral1_800, 0xFF212B39.toInt())
                val n1_100 = sysColor(android.R.color.system_neutral1_100, 0xFFF2F4F7.toInt())
                val n2_700 = sysColor(android.R.color.system_neutral2_700, 0xFF2D394A.toInt())
                val n2_200 = sysColor(android.R.color.system_neutral2_200, 0xFFC4CDD8.toInt())
                val a1_200 = sysColor(android.R.color.system_accent1_200, 0xFF84ADFF.toInt())
                val a1_800 = sysColor(android.R.color.system_accent1_800, 0xFF062E6F.toInt())
                val a1_700 = sysColor(android.R.color.system_accent1_700, 0xFF163D85.toInt())
                val a1_100 = sysColor(android.R.color.system_accent1_100, 0xFFDAE6FF.toInt())

                val cardBase = blendArgb(n1_900, n1_800, 0.25f)
                val controlBase = blendArgb(n1_900, n1_800, 0.72f)
                SidebarPalette(
                    isDark = true,
                    canvas = n1_900,
                    card = cardBase,
                    cardTranslucent = withAlpha(cardBase, 0.90f),
                    sheetSurface = withAlpha(cardBase, 0.91f),
                    sheetRim = 0x24FFFFFF,
                    sheetSheen = 0xFFFFFFFF.toInt(),
                    control = controlBase,
                    controlBorder = withAlpha(n2_700, 0.52f),
                    divider = withAlpha(n2_700, 0.44f),
                    indexTrack = withAlpha(controlBase, 0.56f),
                    indexTrackActive = withAlpha(controlBase, 0.90f),
                    textPrimary = n1_100,
                    textSecondary = n2_200,
                    accent = a1_200,
                    onAccent = a1_800,
                    accentContainer = a1_700,
                    onAccentContainer = a1_100,
                    scrimQuick = 0x2E000000,
                    scrimSheet = 0x66000000,
                    shadowSpot = 0x66000000,
                    handleFill = 0xD9F0F4FA.toInt(),
                    handleRim = 0x52FFFFFF,
                    handleGlow = 0x4D000000,
                    pressOverlay = 0x1FFFFFFF,
                )
            } else {
                val n1_50 = sysColor(android.R.color.system_neutral1_50, 0xFFF3F6FB.toInt())
                val n1_10 = sysColor(android.R.color.system_neutral1_10, 0xFFFFFFFF.toInt())
                val n1_100 = sysColor(android.R.color.system_neutral1_100, 0xFFE9EFF8.toInt())
                val n1_900 = sysColor(android.R.color.system_neutral1_900, 0xFF101828.toInt())
                val n2_200 = sysColor(android.R.color.system_neutral2_200, 0xFFD9E2EC.toInt())
                val n2_600 = sysColor(android.R.color.system_neutral2_600, 0xFF475467.toInt())
                val a1_600 = sysColor(android.R.color.system_accent1_600, 0xFF155EEF.toInt())
                val a1_100 = sysColor(android.R.color.system_accent1_100, 0xFFDAE6FF.toInt())
                val a1_900 = sysColor(android.R.color.system_accent1_900, 0xFF001A43.toInt())

                val cardBase = n1_10
                val controlBase = blendArgb(n1_10, n1_100, 0.62f)
                SidebarPalette(
                    isDark = false,
                    canvas = n1_50,
                    card = cardBase,
                    cardTranslucent = withAlpha(cardBase, 0.92f),
                    sheetSurface = withAlpha(cardBase, 0.94f),
                    sheetRim = 0xD9FFFFFF.toInt(),
                    sheetSheen = 0xFFFFFFFF.toInt(),
                    control = controlBase,
                    controlBorder = withAlpha(n2_200, 0.48f),
                    divider = withAlpha(n2_200, 0.44f),
                    indexTrack = withAlpha(controlBase, 0.72f),
                    indexTrackActive = withAlpha(controlBase, 0.96f),
                    textPrimary = n1_900,
                    textSecondary = n2_600,
                    accent = a1_600,
                    onAccent = 0xFFFFFFFF.toInt(),
                    accentContainer = a1_100,
                    onAccentContainer = a1_900,
                    scrimQuick = 0x24000000,
                    scrimSheet = 0x58000000,
                    shadowSpot = 0x28101828,
                    handleFill = 0xD9F8FAFF.toInt(),
                    handleRim = 0x45101828,
                    handleGlow = 0x33000000,
                    pressOverlay = 0x14101828,
                )
            }
        }

        fun withAlpha(color: Int, alphaFraction: Float): Int {
            val a = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            return (color and 0x00FFFFFF) or (a shl 24)
        }

        fun blendArgb(start: Int, end: Int, fraction: Float): Int {
            val t = fraction.coerceIn(0f, 1f)
            val sa = Color.alpha(start)
            val sr = Color.red(start)
            val sg = Color.green(start)
            val sb = Color.blue(start)
            val ea = Color.alpha(end)
            val er = Color.red(end)
            val eg = Color.green(end)
            val eb = Color.blue(end)
            return Color.argb(
                (sa + (ea - sa) * t).roundToInt().coerceIn(0, 255),
                (sr + (er - sr) * t).roundToInt().coerceIn(0, 255),
                (sg + (eg - sg) * t).roundToInt().coerceIn(0, 255),
                (sb + (eb - sb) * t).roundToInt().coerceIn(0, 255),
            )
        }
    }
}

internal fun roundedBackground(
    fillColor: Int,
    radiusPx: Float,
    strokeWidthPx: Int = 0,
    strokeColor: Int = 0,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    setColor(fillColor)
    cornerRadius = radiusPx
    if (strokeWidthPx > 0) {
        setStroke(strokeWidthPx, strokeColor)
    }
}

internal fun frostedSheetBackground(
    fillColor: Int,
    topSheenColor: Int,
    radiusPx: Float,
    strokeWidthPx: Int,
    strokeColor: Int,
    isDark: Boolean,
): Drawable {
    val topColor = SidebarPalette.blendArgb(fillColor, topSheenColor, if (isDark) 0.04f else 0.08f)
    val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(topColor, fillColor)).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
    }
    val rim = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Color.TRANSPARENT)
        cornerRadius = radiusPx
        if (strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }
    return LayerDrawable(arrayOf(base, rim))
}

internal fun applyRoundedOutline(view: View, radiusPx: Float) {
    view.clipToOutline = true
    view.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(v: View, outline: Outline) {
            outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
internal fun attachPressScale(
    view: View,
    pressedScale: Float = 0.94f,
    pressOverlay: GradientDrawable? = null,
    normalColor: Int = Color.TRANSPARENT,
    pressedColor: Int = 0,
) {
    view.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressOverlay?.setColor(pressedColor)
                v.animate().cancel()
                v.animate()
                    .scaleX(pressedScale)
                    .scaleY(pressedScale)
                    .setDuration(75L)
                    .start()
            }
            MotionEvent.ACTION_UP -> {
                pressOverlay?.setColor(normalColor)
                v.animate().cancel()
                v.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(130L)
                    .setInterpolator(SidebarPalette.PRESS_OVERSHOOT)
                    .start()
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            MotionEvent.ACTION_CANCEL -> {
                pressOverlay?.setColor(normalColor)
                v.animate().cancel()
                v.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(120L)
                    .setInterpolator(SidebarPalette.PRESS_OVERSHOOT)
                    .start()
            }
        }
        false
    }
}
