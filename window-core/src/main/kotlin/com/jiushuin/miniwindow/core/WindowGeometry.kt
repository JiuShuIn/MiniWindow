package com.jiushuin.miniwindow.core

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pixel coordinates shared by Quickstep, the system host and the visible card. */
object WindowGeometry {
    const val PORTRAIT_ASPECT = 20f / 35f
    const val LANDSCAPE_ASPECT = 35f / 20f
    const val DEFAULT_CORNER_DP = 22f
    const val NORMAL_DRAG_EDGE_FRACTION = 0.12f
    const val DRAG_INERTIA_DECAY = 14f
    const val DRAG_INERTIA_STIFFNESS = DRAG_INERTIA_DECAY * DRAG_INERTIA_DECAY
    const val DRAG_INERTIA_DAMPING = 1f
    const val DRAG_INERTIA_MIN_SPEED_DP = 18f
    const val DRAG_INERTIA_MAX_SPEED_DP = 1000f
    const val DRAG_INERTIA_OVERSHOOT_DP = 14f

    data class Size(val width: Int, val height: Int)
    data class DragGlide(val targetX: Int, val targetY: Int, val vx: Float, val vy: Float) {
        val hasVelocity get() = vx != 0f || vy != 0f
    }

    /** Hyperbolic rubber-band compression for boundary overshoot during momentum glides. */
    fun rubberBand(overshoot: Float, limit: Float): Float =
        if (overshoot <= 0f || limit <= 0f) 0f else overshoot * limit / (overshoot + limit)

    class Viewport(
        val width: Int,
        val height: Int,
        private val density: Float,
        private val statusBarHeightPx: Int,
        private val navBarHeightPx: Int,
        private val topPillHeightPx: Int,
    ) {
        /** Keep the grip reachable while allowing part of the card to extend past the edge. */
        fun clampDragOffset(offsetX: Int, offsetY: Int, w: Int, h: Int): IntArray {
            val halfScreenW = width / 2f
            val halfScreenH = height / 2f
            val left = halfScreenW + offsetX - w / 2f
            val top = halfScreenH + offsetY - h / 2f

            val minLeft = -(w * 0.6f)
            val maxLeft = width - (w * 0.4f)
            val minTop = statusBarHeightPx.toFloat()
            val maxTop = (height - navBarHeightPx - topPillHeightPx - 36f * density).coerceAtLeast(minTop)

            val clampedLeft = left.coerceIn(minLeft, maxLeft)
            val clampedTop = top.coerceIn(minTop, maxTop)
            return intArrayOf(
                (clampedLeft + w / 2f - halfScreenW).roundToInt(),
                (clampedTop + h / 2f - halfScreenH).roundToInt()
            )
        }

        /** Project release velocity to a clamped normal-zone rest point for viscous inertia glides. */
        fun projectDragGlide(
            startOffsetX: Float,
            startOffsetY: Float,
            w: Int,
            h: Int,
            rawVx: Float,
            rawVy: Float,
            blockedTop: Boolean = false,
            blockedBottom: Boolean = false,
            edgeMarginFraction: Float = NORMAL_DRAG_EDGE_FRACTION,
        ): DragGlide {
            var vx = if (rawVx.isFinite()) rawVx else 0f
            var vy = if (rawVy.isFinite()) rawVy else 0f
            if (blockedTop && vy < 0f) vy = 0f
            if (blockedBottom && vy > 0f) vy = 0f
            val speed = hypot(vx, vy)
            val minSpeed = DRAG_INERTIA_MIN_SPEED_DP * density
            val maxSpeed = DRAG_INERTIA_MAX_SPEED_DP * density
            if (speed < minSpeed) {
                vx = 0f
                vy = 0f
            } else if (speed > maxSpeed) {
                val scale = maxSpeed / speed
                vx *= scale
                vy *= scale
            }
            val minOffsetX = -(w * 0.6f) + w / 2f - width / 2f
            val maxOffsetX = (width - w * 0.4f) + w / 2f - width / 2f
            val minTop = statusBarHeightPx.toFloat()
            val maxTop = (height - navBarHeightPx - topPillHeightPx - 36f * density).coerceAtLeast(minTop)
            val minOffsetY = minTop + h / 2f - height / 2f
            val maxOffsetY = maxTop + h / 2f - height / 2f

            val rawEdgeMinX = (width * edgeMarginFraction - width / 2f).coerceIn(minOffsetX, maxOffsetX)
            val rawEdgeMaxX = (width * (1f - edgeMarginFraction) - width / 2f).coerceIn(minOffsetX, maxOffsetX)
            val safeStartX = startOffsetX.coerceIn(minOffsetX, maxOffsetX)
            val glideMinX = min(safeStartX, min(rawEdgeMinX, rawEdgeMaxX))
            val glideMaxX = max(safeStartX, max(rawEdgeMinX, rawEdgeMaxX))

            val projX = (startOffsetX + vx / DRAG_INERTIA_DECAY).coerceIn(glideMinX, glideMaxX)
            val projY = (startOffsetY + vy / DRAG_INERTIA_DECAY).coerceIn(minOffsetY, maxOffsetY)
            val clamped = clampDragOffset(projX.roundToInt(), projY.roundToInt(), w, h)
            return DragGlide(clamped[0], clamped[1], vx, vy)
        }

        @PublishedApi
        internal fun cushionX(
            offsetX: Float,
            startOffsetX: Float,
            targetX: Int,
            w: Int,
            edgeMarginFraction: Float,
        ): Float {
            val minOffsetX = -(w * 0.6f) + w / 2f - width / 2f
            val maxOffsetX = (width - w * 0.4f) + w / 2f - width / 2f
            val rawEdgeMinX = (width * edgeMarginFraction - width / 2f).coerceIn(minOffsetX, maxOffsetX)
            val rawEdgeMaxX = (width * (1f - edgeMarginFraction) - width / 2f).coerceIn(minOffsetX, maxOffsetX)
            val boundMinX = minOf(min(rawEdgeMinX, rawEdgeMaxX), targetX.toFloat(), startOffsetX)
            val boundMaxX = maxOf(max(rawEdgeMinX, rawEdgeMaxX), targetX.toFloat(), startOffsetX)
            val limit = DRAG_INERTIA_OVERSHOOT_DP * density
            return when {
                offsetX < boundMinX -> boundMinX - rubberBand(boundMinX - offsetX, limit)
                offsetX > boundMaxX -> boundMaxX + rubberBand(offsetX - boundMaxX, limit)
                else -> offsetX
            }
        }

        @PublishedApi
        internal fun cushionY(
            offsetY: Float,
            startOffsetY: Float,
            targetY: Int,
            h: Int,
        ): Float {
            val minTop = statusBarHeightPx.toFloat()
            val maxTop = (height - navBarHeightPx - topPillHeightPx - 36f * density).coerceAtLeast(minTop)
            val minOffsetY = minTop + h / 2f - height / 2f
            val maxOffsetY = maxTop + h / 2f - height / 2f
            val boundMinY = minOf(minOffsetY, targetY.toFloat(), startOffsetY)
            val boundMaxY = maxOf(maxOffsetY, targetY.toFloat(), startOffsetY)
            val limit = DRAG_INERTIA_OVERSHOOT_DP * density
            return when {
                offsetY < boundMinY -> boundMinY - rubberBand(boundMinY - offsetY, limit)
                offsetY > boundMaxY -> boundMaxY + rubberBand(offsetY - boundMaxY, limit)
                else -> offsetY
            }
        }

        /** C1-compress only spring excursions past the glide bounds while keeping interior paths exact. */
        inline fun cushionDragOffset(
            offsetX: Float,
            offsetY: Float,
            startOffsetX: Float,
            startOffsetY: Float,
            targetX: Int,
            targetY: Int,
            w: Int,
            h: Int,
            edgeMarginFraction: Float = NORMAL_DRAG_EDGE_FRACTION,
            apply: (x: Float, y: Float) -> Unit,
        ) {
            apply(
                cushionX(offsetX, startOffsetX, targetX, w, edgeMarginFraction),
                cushionY(offsetY, startOffsetY, targetY, h),
            )
        }

        /** Convert a screen-space launch anchor to offsets from the center of the display. */
        fun clampLaunchAnchor(ax: Int, ay: Int, w: Int, h: Int): IntArray {
            val sideSafe = 8f * density
            val topSafe = statusBarHeightPx + 8f * density
            val bottomSafe = height - navBarHeightPx - 8f * density
            val minLeft = sideSafe
            val maxLeft = (width - w - sideSafe).coerceAtLeast(minLeft)
            val minTop = topSafe
            val maxTop = (bottomSafe - h).coerceAtLeast(minTop)

            val left = (ax - w / 2f).coerceIn(minLeft, maxLeft)
            val top = (ay - h / 2f).coerceIn(minTop, maxTop)
            return intArrayOf(
                (left + w / 2f - width / 2f).roundToInt(),
                (top + h / 2f - height / 2f).roundToInt()
            )
        }
    }

    fun maxWidth(width: Int) = (width * .94f).roundToInt().coerceAtLeast(2)
    fun maxHeight(height: Int) = (height * .84f).roundToInt().coerceAtLeast(2)
    fun minWidth(width: Int, density: Float) =
        max(160f * density, width * .36f).roundToInt().coerceIn(2, maxWidth(width))

    /** Keep the user-selected portrait size independent from the landscape preference. */
    fun initialSize(
        width: Int, height: Int, density: Float, wide: Boolean,
        options: WindowOptions = WindowOptions.DEFAULT, preferredWidth: Int = 0,
    ): Size {
        val portraitScreen = width <= height
        val ratio = if (wide) LANDSCAPE_ASPECT else PORTRAIT_ASPECT
        val scale = when {
            !portraitScreen -> (options.landscapeScale * .72f).coerceIn(.40f, .85f)
            wide -> options.landscapeScale
            else -> options.portraitScale
        }
        val requested = if (preferredWidth > 0) preferredWidth else (width * scale).roundToInt()
        val limit = maxHeight(height)
        val widest = min(maxWidth(width), (limit * ratio).roundToInt()).coerceAtLeast(2)
        val w = requested.coerceIn(minWidth(width, density).coerceAtMost(widest), widest)
        return Size(w, (w / ratio).roundToInt().coerceIn(2, limit))
    }

    /** Resolve the cached width on the home screen, whose axes may differ
     * from the app that started the gesture. Clamp only after choosing axes.
     */
    fun swipeSize(width: Int, height: Int, density: Float, wide: Boolean, cachedWidth: Int): Size {
        if (!wide || cachedWidth <= 0) return initialSize(width, height, density, wide, preferredWidth = cachedWidth)
        val percent = (cachedWidth * 100f / min(width, height).coerceAtLeast(1)).roundToInt()
        val options = if (percent in WindowOptions.LANDSCAPE_RANGE) WindowOptions(landscape = percent)
            else WindowOptions.DEFAULT
        return initialSize(width, height, density, true, options)
    }

    /** Calibrate once at the default portrait size. A drag never changes this reference. */
    fun cornerFraction(width: Int, height: Int, density: Float): Float {
        val reference = initialSize(min(width, height), max(width, height), density, false)
        return (DEFAULT_CORNER_DP * density / reference.width).coerceIn(0f, .5f)
    }

    /** Fit the crop without distorting it, including wide windows on landscape displays. */
    fun coverScale(width: Float, height: Float, sourceWidth: Int, sourceHeight: Int) =
        max(width / sourceWidth.coerceAtLeast(1), height / sourceHeight.coerceAtLeast(1))

    /** Suppress the spring's initial velocity impulse, rejoining its exact path at handoff. */
    fun swipeDisplacementWeight(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return t * (2f - t)
    }

    /** Use elapsed time, not the number of spring callbacks per refresh. */
    fun swipeFollowFraction(elapsedMs: Long, durationScale: Float): Float {
        if (durationScale <= 0f) return 1f
        val dt = elapsedMs.coerceAtLeast(0).toFloat()
        return dt / (dt + 18f * durationScale)
    }

    fun swipeAligned(progress: Float, edgeError: Float, shortEdge: Float) =
        progress >= .985f && edgeError <= max(2f, shortEdge * .012f)

    /** Align the app's content origin, not the middle of the space above and below it.
     * On a 1080 x 2400 phone a centered 1080 x 1890 crop can remove 255 px
     * even though only 116 px belong to the status bar.
     */
    fun swipeAnchor(screenWidth: Int, screenHeight: Int, width: Int, height: Int, topInset: Int): Float {
        if (width <= 0 || height <= width || screenHeight <= screenWidth || topInset <= 0) return .5f
        val excess = screenHeight - screenWidth * (height.toFloat() / width)
        return if (excess > 0f) (topInset / excess).coerceIn(0f, 1f) else .5f
    }

    /** Quarter turns change the axes used by Quickstep's home-space rectangle.
     * Crop the original task in its own axes even when the launcher is portrait.
     */
    fun swappedSwipeAxes(sourceW: Float, sourceH: Float, startW: Float, startH: Float): Boolean =
        sourceW > sourceH && startH > startW && startW > 0f

    /** One clock for the landscape pose. The slope is zero at both ends,
     * with half the travel between the first quarter and the midpoint.
     */
    fun landscapeProgress(elapsed: Float): Float {
        val t = elapsed.coerceIn(0f, 1f)
        val left = 1f - t
        val travel = 3f * t * t
        return travel / (travel + left * left)
    }

    // Quickstep's scale spring can reach its target before the first visible
    // rotation. Drive the live task's entire pose from the release clock.
    fun swipeTurnFraction(elapsedMs: Long, durationScale: Float): Float {
        if (durationScale <= 0f) return 1f
        return landscapeProgress(elapsedMs / (280f * durationScale))
    }

    /** The leading corner needs space early in the turn. Ease towards the
     * middle before it reaches an edge, without pinning the center there. */
    fun swipeAcrossShortSide(turn: Float): Float {
        val left = 1f - turn
        return 1f - left * left * left * (1f - .5f * turn)
    }

    /** Rotate the live task about its center. Its diagonal may be longer
     * than the short side of the display, even when both endpoints fit.
     */
    inline fun swipeTurn(
        width: Float, height: Float, centerY: Float, shortSide: Float, fraction: Float,
        previousDistance: Float = Float.POSITIVE_INFINITY,
        apply: (scale: Float, shiftY: Float) -> Unit,
    ) {
        if (fraction <= 0f || fraction >= 1f || shortSide <= 0f) return apply(1f, 0f)
        val radians = fraction * (Math.PI * .5)
        val extent = (width * sin(radians).toFloat() + height * cos(radians).toFloat()).coerceAtLeast(1f)
        // Round the transition into the fit constraint. A hard min here
        // abruptly shrinks the card as its diagonal reaches the screen.
        val arc = 4f * fraction * (1f - fraction)
        val band = shortSide * .12f * arc
        val excess = extent - 2f * min(centerY, shortSide - centerY)
        val trim = when {
            excess <= -band -> 0f
            excess >= band -> excess
            else -> (excess + band) * (excess + band) / (4f * band)
        }
        val scale = min(shortSide / extent, max(1f - .13f * arc, 1f - trim / extent))
        // The diagonal gets shorter again near the end. Newly available
        // room must not pull a card away from a center it has already reached.
        val middle = shortSide * .5f
        val gap = min(previousDistance, middle - extent * scale * .5f).coerceAtLeast(0f)
        apply(scale, centerY.coerceIn(middle - gap, middle + gap) - centerY)
    }

    /** Map a landscape finger position into the coordinate space of a
     * portrait launcher. The short axis reverses on a clockwise turn.
     */
    inline fun homeAnchor(x: Int, y: Int, width: Int, height: Int, reverse: Boolean,
        use: (x: Int, y: Int) -> Unit,
    ) {
        if (reverse) use(y, height - x) else use(width - y, x)
    }

    /** Map the home-space center and angle together, using the size of the
     * buffer being drawn. Display rotation notifications can precede that buffer.
     */
    inline fun <T> swipePreviewPose(x: Int, y: Int, width: Int, height: Int, reverse: Boolean,
        use: (x: Int, y: Int, rotation: Float) -> T,
    ): T = when {
        width <= height -> use(x, y, 0f)
        reverse -> use(width - y, x, 90f)
        else -> use(y, height - x, -90f)
    }

    /** The old and new buffers have equal pixel scale at a square aperture.
     * Blend only around this point. Both layers always use a uniform crop.
     */
    fun rotationBlend(width: Float, height: Float, toWide: Boolean): Float {
        val span = min(width, height).coerceAtLeast(1f)
        val delta = if (toWide) width - height else height - width
        return (.5f + delta / (span * .22f)).coerceIn(0f, 1f)
    }

    /** Close the old long edge before opening up the new one. Preserve the
     * path of each edge, including the case where both sizes grow or shrink.
     */
    fun turningSide(from: Int, to: Int, progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        // The window curve already eases both endpoints. Doubling the initial
        // shrink speed causes a large first step on tall cards.
        val amount = if (to > from) t * t else t
        return from + (to - from) * amount
    }

    // A cutout is optional padding for the app, not a strip of pixels to
    // discard. Keep the entire leading edge, including edge-to-edge buttons.
    fun swipeAnchorX(wide: Boolean, rtl: Boolean) = if (!wide) .5f else if (rtl) 1f else 0f

    // Keep both ends at their original scale. Let the middle of the temporary
    // preview absorb the width change and the removal of the status area.
    const val PREVIEW_DIVISIONS = 5
    const val PREVIEW_COORDINATES = (PREVIEW_DIVISIONS + 1) * (PREVIEW_DIVISIONS + 1) * 2

    fun landscapePreview(
        points: FloatArray, width: Float, height: Float, fullWidth: Float,
        top: Float, anchor: Float, progress: Float,
    ) {
        val extra = (fullWidth - width).coerceAtLeast(0f)
        val t = progress.coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t)
        // Finish removing the full-size status strip before the width settles.
        // The incoming compact task already starts at its own top edge.
        val rise = (t * 1.5f).coerceAtMost(1f)
        val lifted = top * rise * rise * (3f - 2f * rise)
        val edge = min(fullWidth / PREVIEW_DIVISIONS, width * .3f)
        var index = 0
        for (row in 0..PREVIEW_DIVISIONS) {
            val y = height * row / PREVIEW_DIVISIONS
            // Keep the toolbar and first content row together as the status
            // inset goes away. Taper further down to keep the bottom fixed.
            val dy = lifted * ((PREVIEW_DIVISIONS - 1 - row).toFloat() / (PREVIEW_DIVISIONS - 3)).coerceIn(0f, 1f)
            for (column in 0..PREVIEW_DIVISIONS) {
                val x = fullWidth * column / PREVIEW_DIVISIONS
                val share = ((x - edge) / (fullWidth - 2f * edge)).coerceIn(0f, 1f)
                points[index++] = x - extra * (anchor + (share - anchor) * eased)
                points[index++] = y - dy
            }
        }
    }

    /** The launcher and the preview use the same fractions of the unused source. */
    inline fun frameCrop(
        sourceWidth: Float, sourceHeight: Float, width: Float, height: Float, anchorY: Float = .5f,
        anchorX: Float = .5f,
        use: (left: Float, top: Float, right: Float, bottom: Float) -> Unit,
    ) {
        if (sourceWidth <= 0f || sourceHeight <= 0f || width <= 0f || height <= 0f) return
        val scale = max(width / sourceWidth, height / sourceHeight)
        val spare = (sourceWidth - width / scale).coerceAtLeast(0f)
        val left = spare * anchorX.coerceIn(0f, 1f)
        val extra = (sourceHeight - height / scale).coerceAtLeast(0f)
        val top = extra * anchorY.coerceIn(0f, 1f)
        use(left, top, sourceWidth - (spare - left), sourceHeight - (extra - top))
    }

    fun radius(width: Float, height: Float, fraction: Float) =
        min(width, height).coerceAtLeast(0f) * fraction.coerceIn(0f, .5f)
}

/** Scale only the pixels covered by the input method into the app's buffer. */
object ImeProjection {
    fun height(contentTop: Int, contentBottom: Int, keyboardTop: Int, keyboardBottom: Int,
        bufferHeight: Int, displayHeight: Int): Int {
        val span = contentBottom.toLong() - contentTop
        if (span <= 0 || bufferHeight <= 0 || displayHeight <= 0) return 0
        val intersection = minOf(contentBottom, keyboardBottom).toLong() - maxOf(contentTop, keyboardTop)
        if (intersection <= 0) return 0
        val pixels = (intersection * bufferHeight + span / 2) / span
        return pixels.coerceAtMost(displayHeight.toLong()).toInt()
    }
}
