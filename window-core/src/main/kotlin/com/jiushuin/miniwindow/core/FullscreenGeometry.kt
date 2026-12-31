package com.jiushuin.miniwindow.core

/** Only the window preview moves. The task is transferred once the preview covers the screen. */
class FullscreenGeometry(
    private val left: Int,
    private val top: Int,
    private val width: Int,
    private val height: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    private val radiusAtStart: Float,
    private val radiusAtEnd: Float,
    // System bars are outside the compact display. The target starts at the app's first row.
    val contentTop: Int = 0,
    // An app locked to landscape needs a landscape buffer even before the
    // primary display rotates. Its overlay is still in portrait coordinates.
    val quarterTurn: Int = 0,
) {
    init {
        require(quarterTurn == 0 || quarterTurn == 90 || quarterTurn == -90)
        require(screenHeight > 0 && screenWidth > 0 && width > 0 && height > 0 && contentTop >= 0)
    }

    // Scale the original frame uniformly first. As the destination layout arrives,
    // the aperture exposes the extra space along the other axis.
    val displayHeight = screenHeight + contentTop
    val startsWide = width > height
    val turns = startsWide != (screenWidth > displayHeight)
    val wideToWide = startsWide && !turns
    private val blendLayouts = contentTop == 0 && screenWidth <= displayHeight
    private val wideToolbar = startsWide && turns && contentTop > 0
    private val fit = minOf(screenWidth.toFloat() / width, displayHeight.toFloat() / height)
    private val extraX = (screenWidth - width * fit).coerceAtLeast(0f)
    private val extraY = (displayHeight - height * fit).coerceAtLeast(0f)

    // Share the extra space in proportion to the original gaps. Splitting it
    // evenly would pull a wide card away from the bottom or side before it opens.
    private fun gapShare(extra: Float, origin: Int, free: Int) =
        if (free > 0) extra * (origin.toFloat() / free).coerceIn(0f, 1f) else 0f

    private val side = gapShare(extraX, left, screenWidth - width)
    private val above = when {
        width > height -> gapShare(extraY, top, displayHeight - height)
        contentTop > 0 -> 0f
        else -> minOf(top.coerceAtLeast(0).toFloat(), extraY * .5f)
    }

    var x = left.toFloat()
        private set
    var y = top.toFloat()
        private set
    var radius = radiusAtStart
        private set
    var visibleWidth = width.toFloat()
        private set
    var visibleHeight = height.toFloat()
        private set

    // The task excludes system bars. Its frame grows past the content origin into the
    // status area, while the toolbar follows the same path as the rest of the app.
    var statusHeight = 0f
        private set
    val frameTop get() = y - statusHeight
    val frameHeight get() = visibleHeight + statusHeight

    fun frameScale(bufferWidth: Int, bufferHeight: Int) =
        WindowGeometry.coverScale(visibleWidth, frameHeight, bufferWidth, bufferHeight)

    // The compact frame and the new layout always keep square pixels.
    fun coverScale(bufferWidth: Int, bufferHeight: Int) =
        WindowGeometry.coverScale(visibleWidth, visibleHeight, bufferWidth, bufferHeight)

    /**
     * The first resized buffer can show a centered copy of the old layout.
     * Keep the aligned toolbar opaque until the normal handoff would finish.
     * The first wide buffer can also be letterboxed until the app relayouts.
     * A wide task can keep its center but reflow both edges as its width changes.
     */
    fun layoutOpacity(elapsed: Float, readyAt: Float): Float {
        if (turns && contentTop == 0) {
            if (elapsed < readyAt) return 0f
            return WindowGeometry.rotationBlend(visibleWidth, visibleHeight, screenWidth > displayHeight)
        }
        if (blendLayouts) return ((elapsed - readyAt) / HANDOFF).coerceIn(0f, 1f)
        return if (elapsed > readyAt && elapsed >= switchAt(readyAt)) 1f else 0f
    }

    // In the status-bar fallback a wide source can grow several times taller
    // than its toolbar. Open that extra height only as the new layout takes
    // over. Keep half of the animation for the reveal even on a stalled app.
    private fun switchAt(readyAt: Float): Float =
        if (wideToolbar) minOf(readyAt + HANDOFF, .5f) else readyAt + HANDOFF

    /**
     * A compact layout should scale to fit until the new surface begins to cover it.
     * A missing buffer must still reach full coverage before the task moves.
     */
    fun revealProgress(elapsed: Float, readyAt: Float): Float {
        val start = if (wideToolbar) switchAt(readyAt)
            else (readyAt + if (blendLayouts) .08f else HANDOFF).coerceAtMost(.33f)
        val u = ((elapsed - start) / (1f - start)).coerceIn(0f, 1f)
        if (startsWide || (turns && contentTop > 0)) return wideProgress(u)
        return u * u * (3f - 2f * u)
    }

    // Keep the existing timing of the buffer switch through a square crop
    // when the source and destination have different orientations.
    fun wideProgress(elapsed: Float): Float {
        if (wideToWide) return WindowGeometry.landscapeProgress(elapsed)
        val t = elapsed.coerceIn(0f, 1f)
        val left = 1f - t
        return 1f - left * left * left * (1f + 3f * t)
    }

    fun update(progress: Float, reveal: Float = progress * progress) {
        val t = progress.coerceIn(0f, 1f)
        val remaining = 1f - t
        // With a hidden bar both layouts share the same center. A visible
        // bar anchors the incoming layout at the top of the usable area.
        val exposed = if (turns && contentTop == 0) t * t else reveal.coerceIn(0f, t)
        val opening = t - exposed
        // A wide card grows into both gaps. Reserve the status area inside
        // that frame so the bottom edge never pulls away on a low release.
        statusHeight = contentTop * if (turns) exposed else t
        radius = radiusAtStart * remaining + radiusAtEnd * t
        visibleWidth = width * remaining + screenWidth * t - extraX * opening
        visibleHeight = height * remaining + displayHeight * t - extraY * opening - statusHeight
        if (quarterTurn != 0) {
            x = (left + width * .5f) * remaining + displayHeight * .5f * t - visibleWidth * .5f
            y = (top + height * .5f) * remaining + screenWidth * .5f * t - frameHeight * .5f + statusHeight
        } else {
            x = left * remaining + side * opening
            y = top * remaining + above * opening + statusHeight
        }
    }

    private companion object {
        const val HANDOFF = .18f
    }
}
