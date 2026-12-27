package com.jiushuin.miniwindow.core

import kotlin.math.roundToInt

/**
 * A uniform transform shared by the live task and its preview. The input width
 * determines scale. Excess height is revealed by expanding the crop, never by
 * stretching the app. The same object is reused for every frame.
 */
class ExpansionPath(
    private val left: Int,
    private val top: Int,
    width: Int,
    height: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    private val radiusAtStart: Float,
    private val radiusAtEnd: Float,
) {
    init {
        require(screenHeight > 0 && screenWidth > 0 && width > 0 && height > 0)
    }

    val initialScale = width.toFloat() / screenWidth
    /** A held texture starts at the window's own size, unlike the full-width task layer. */
    val heldScale get() = scale / initialScale
    val initialCrop = (height / initialScale).roundToInt().coerceIn(1, screenHeight)
    var x = left.toFloat()
        private set
    var y = top.toFloat()
        private set
    var scale = initialScale
        private set
    var crop = initialCrop
        private set
    var radius = radiusAtStart
        private set
    var previewAlpha = 1f
        private set

    fun update(progress: Float) {
        val t = progress.coerceIn(0f, 1f)
        val remaining = 1f - t
        x = left * remaining
        y = top * remaining
        scale = initialScale * remaining + t
        crop = initialCrop + ((screenHeight - initialCrop) * t).roundToInt()
        radius = radiusAtStart * remaining + radiusAtEnd * t
        val fade = ((t - 0.10f) / 0.35f).coerceIn(0f, 1f)
        previewAlpha = 1 - fade * fade * (3 - 2 * fade)
    }
}
