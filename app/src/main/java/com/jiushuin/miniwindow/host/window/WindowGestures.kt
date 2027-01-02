package com.jiushuin.miniwindow.host.window

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import com.jiushuin.miniwindow.core.WindowGeometry
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class DragZone { NONE, MINI, FULLSCREEN, CLOSE }

/** Drag inputs stay in screen space while the moving window changes its local origin. */
internal open class WindowDrag(private val context: Context) {
    private var tracker: VelocityTracker? = null
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    protected var slop = 0f
        private set

    val active get() = pointerId != MotionEvent.INVALID_POINTER_ID
    var dragging = false
        private set
    var dx = 0f
        private set
    var dy = 0f
        private set
    val pointerY get() = downY + dy
    var vx = 0f
        private set
    var vy = 0f
        private set

    fun containsPointer(event: MotionEvent) = active && event.findPointerIndex(pointerId) >= 0
    fun pointerLifted(event: MotionEvent) = active && event.getPointerId(event.actionIndex) == pointerId

    fun begin(event: MotionEvent) {
        cancel()
        dx = 0f
        dy = 0f
        vx = 0f
        vy = 0f
        slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        pointerId = event.getPointerId(0)
        tracker = VelocityTracker.obtain()
        record(event)
        downX = event.rawX
        downY = event.rawY
    }

    private fun record(event: MotionEvent) {
        val offsetX = event.rawX - event.x
        val offsetY = event.rawY - event.y
        event.offsetLocation(offsetX, offsetY)
        try {
            tracker?.addMovement(event)
        } finally {
            event.offsetLocation(-offsetX, -offsetY)
        }
    }

    /** True only on the first movement large enough to switch from tapping to dragging. */
    fun move(event: MotionEvent): Boolean {
        val index = event.findPointerIndex(pointerId)
        if (index < 0) return false
        record(event)
        dx = event.getRawX(index) - downX
        dy = event.getRawY(index) - downY
        if (!dragging && hypot(dx, dy) >= slop) {
            dragging = true
            return true
        }
        return false
    }

    /** Keep the final velocities available for docking or a spring launch. */
    fun finish(event: MotionEvent): Boolean {
        val moved = dragging
        record(event)
        if (moved) {
            tracker?.computeCurrentVelocity(1000, ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat())
            vx = tracker?.getXVelocity(pointerId) ?: 0f
            vy = tracker?.getYVelocity(pointerId) ?: 0f
        }
        cancel()
        return moved
    }

    fun cancel() {
        tracker?.recycle()
        tracker = null
        pointerId = MotionEvent.INVALID_POINTER_ID
        dragging = false
    }
}

/** The pull hysteresis, release direction and edge thresholds belong to the top handle. */
internal class TopDrag(
    context: Context,
    private val density: Float,
    private val statusBar: Int,
    private val navigationBar: Int,
    private val pillHeight: Int,
) : WindowDrag(context) {
    private var startLeft = 0f
    private var startTop = 0f
    private var rawTop = 0f
    var width = 0
        private set
    var height = 0
        private set
    var centerX = 0f
        private set
    var top = 0f
        private set
    var overTop = 0f
        private set
    var overBottom = 0f
        private set

    fun position(bounds: Rect) {
        width = bounds.width().coerceAtLeast(2)
        height = bounds.height().coerceAtLeast(2)
        startLeft = bounds.left.toFloat()
        startTop = bounds.top.toFloat()
        centerX = bounds.exactCenterX()
        rawTop = startTop
        top = startTop
        overTop = 0f
        overBottom = 0f
    }

    private fun maxTop(screenHeight: Int) =
        (screenHeight - navigationBar - pillHeight - 36f * density).coerceAtLeast(statusBar.toFloat())

    private fun nearEdge(screenWidth: Int) =
        centerX <= screenWidth * WindowGeometry.NORMAL_DRAG_EDGE_FRACTION ||
            centerX >= screenWidth * (1f - WindowGeometry.NORMAL_DRAG_EDGE_FRACTION)

    fun update(rawY: Float, screenWidth: Int, screenHeight: Int, previous: DragZone): DragZone {
        val min = statusBar.toFloat()
        val max = maxTop(screenHeight)
        rawTop = startTop + dy
        top = rawTop.coerceIn(min, max)
        centerX = startLeft + width / 2f + dx
        overTop = (min - rawTop).coerceAtLeast(0f)
        overBottom = (rawTop - max).coerceAtLeast(0f)
        val trigger = 22f * density
        val release = 10f * density
        val expand = if (previous == DragZone.FULLSCREEN) {
            overTop >= release || rawY <= statusBar * .95f
        } else {
            overTop >= trigger || (rawY <= statusBar * .82f && rawTop <= min + 8f * density && dy < -slop)
        }
        if (expand) return DragZone.FULLSCREEN
        val close = if (previous == DragZone.CLOSE) {
            overBottom >= release || rawY >= screenHeight - navigationBar - 36f * density
        } else {
            overBottom >= trigger ||
                (rawY >= screenHeight - navigationBar - 24f * density && rawTop >= max - 12f * density && dy > slop)
        }
        return when {
            close -> DragZone.CLOSE
            nearEdge(screenWidth) -> DragZone.MINI
            else -> DragZone.NONE
        }
    }

    // Inline the transform so a drag frame needs neither a bounds object nor a callback allocation.
    inline fun render(
        screenWidth: Int,
        screenHeight: Int,
        topExpandFactor: Float,
        bottomCloseFactor: Float,
        draw: (Float, Float, Float, Float, Float) -> Unit,
    ) {
        val expandPullT = (overTop / (overTop + 64f * density)).coerceIn(0f, 1f)
        val closePullT = (overBottom / (overBottom + 72f * density)).coerceIn(0f, 1f)
        val maxExpandW = screenWidth * 0.96f
        val maxExpandH = (screenHeight - statusBar - navigationBar - 8f * density)
            .coerceAtLeast(height.toFloat())
        val expandCapScale = min(
            maxExpandW / width.coerceAtLeast(1),
            maxExpandH / height.coerceAtLeast(1)
        ).coerceAtLeast(1f)
        val expandScale = (1f + (0.05f + 0.06f * expandPullT) * topExpandFactor).coerceIn(1f, expandCapScale)
        val closeScale = (1f - (0.10f + 0.08f * closePullT) * bottomCloseFactor).coerceIn(0.75f, 1f)
        val totalScale = expandScale * closeScale
        val visW = width * totalScale
        val visH = height * totalScale
        val sideSafe = 8f * density
        val visLeft = if (topExpandFactor > 0.01f) {
            (centerX - visW / 2f).coerceIn(sideSafe, (screenWidth - visW - sideSafe).coerceAtLeast(sideSafe))
        } else {
            centerX - visW / 2f
        }
        val baseTop = if (topExpandFactor > 0.01f) {
            top + (statusBar.toFloat() - top) * topExpandFactor
        } else {
            top
        }
        val visTop = baseTop + (14f * density * closePullT + 10f * density) * bottomCloseFactor
        val visAlpha = (1f - (0.14f + 0.14f * closePullT) * bottomCloseFactor).coerceIn(0.65f, 1f)
        draw(visLeft, visTop, visW, visH, visAlpha)
    }

    private val horizontalFling get() = abs(vx) > 2000f && abs(vx) > abs(vy) * 1.4f

    fun dockLeft(screenWidth: Int) = if (horizontalFling) vx < 0f else centerX < screenWidth / 2f

    fun releaseZone(rawY: Float, screenWidth: Int, screenHeight: Int, current: DragZone): DragZone {
        val vertical = abs(vy) > abs(vx) * 1.4f
        val up = vy < -1800f && vertical &&
            (rawTop <= statusBar + 44f * density || rawY <= statusBar + 88f * density)
        val down = vy > 1800f && vertical &&
            (rawTop >= maxTop(screenHeight) - 44f * density || rawY >= screenHeight - navigationBar - 110f * density)
        return when {
            current == DragZone.FULLSCREEN || up -> DragZone.FULLSCREEN
            current == DragZone.CLOSE || down -> DragZone.CLOSE
            current == DragZone.MINI || horizontalFling || nearEdge(screenWidth) -> DragZone.MINI
            else -> DragZone.NONE
        }
    }
}

internal class MiniDrag(context: Context) : WindowDrag(context) {
    companion object {
        fun flingToEdge(velocity: Float) = abs(velocity) > 3000f
    }

    private var startLeft = 0f
    private var startTop = 0f
    val left get() = startLeft + dx
    val top get() = startTop + dy
    var offsetX = 0
        private set
    var offsetY = 0
        private set
    var tucked = false
        private set

    fun begin(event: MotionEvent, bounds: Rect, screen: WindowGeometry.Viewport) {
        begin(event)
        startLeft = bounds.left.toFloat()
        startTop = bounds.top.toFloat()
        offsetX = (bounds.exactCenterX() - screen.width / 2f).roundToInt()
        offsetY = (bounds.exactCenterY() - screen.height / 2f).roundToInt()
        tucked = false
    }

    /** Return true only on a threshold crossing, for a single haptic tick. */
    fun updatePosition(sizes: WindowLayout): Boolean {
        val screen = sizes.viewport
        offsetX = (left + sizes.miniWidth / 2f - screen.width / 2f).roundToInt()
        offsetY = (top + sizes.miniHeight / 2f - screen.height / 2f).roundToInt()
        val wasTucked = tucked
        tucked = pastEdge(offsetX, screen.width, sizes.miniWidth)
        return tucked != wasTucked
    }

    fun shouldHide(sizes: WindowLayout): Boolean =
        tucked || pastEdge(offsetX, sizes.viewport.width, sizes.miniWidth) || flungOut(offsetX)

    private fun pastEdge(x: Int, screenWidth: Int, miniWidth: Int) = abs(x.toFloat()) >= (screenWidth - miniWidth * .62f) / 2f
    private fun flungOut(x: Int) = (x < 0 && vx < -1400f) || (x > 0 && vx > 1400f)
    fun dockLeft(x: Int) = if (flingToEdge(vx)) vx < 0 else x <= 0
}

/** Independent state per corner. Reuse the result fields for every move in this drag. */
internal class CornerResize(
    private val isLeft: Boolean,
    private val density: Float,
    private val statusBar: Int,
    private val navigationBar: Int,
) {
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var startLeft = 0f
    private var startRight = 0f
    private var startTop = 0f
    val active get() = pointerId != MotionEvent.INVALID_POINTER_ID
    var startWidth = 0
        private set
    var startHeight = 0
        private set
    var width = 0f
        private set
    var height = 0f
        private set
    var left = 0f
        private set
    var top = 0f
        private set
    var minWidth = 0
        private set
    var maxWidth = 0
        private set
    var maxHeight = 0
        private set

    fun begin(event: MotionEvent, bounds: Rect) {
        pointerId = event.getPointerId(0)
        downX = event.rawX
        downY = event.rawY
        startWidth = bounds.width().coerceAtLeast(2)
        startHeight = bounds.height().coerceAtLeast(2)
        startLeft = bounds.left.toFloat()
        startRight = bounds.right.toFloat()
        startTop = bounds.top.toFloat()
        width = startWidth.toFloat()
        height = startHeight.toFloat()
        left = startLeft
        top = startTop
    }

    fun containsPointer(event: MotionEvent) = active && event.findPointerIndex(pointerId) >= 0
    fun pointerLifted(event: MotionEvent) = active && event.getPointerId(event.actionIndex) == pointerId

    fun finish() {
        pointerId = MotionEvent.INVALID_POINTER_ID
    }

    fun anchoredLeft(w: Int) = if (isLeft) startRight - w else startLeft

    fun limits(screenWidth: Int, screenHeight: Int, ratio: Float) {
        maxHeight = WindowGeometry.maxHeight(screenHeight)
        val ratioWidth = (maxHeight * ratio).roundToInt()
        minWidth = WindowGeometry.minWidth(screenWidth, density).coerceAtMost(ratioWidth.coerceAtLeast(2)) / 2 * 2
        maxWidth = min(WindowGeometry.maxWidth(screenWidth), ratioWidth) / 2 * 2
    }

    fun update(event: MotionEvent, screenWidth: Int, screenHeight: Int, ratio: Float): DragZone {
        limits(screenWidth, screenHeight, ratio)
        val index = event.findPointerIndex(pointerId)
        if (index < 0) return DragZone.NONE
        val dx = event.getRawX(index) - downX
        val rawY = event.getRawY(index)
        val a = (if (isLeft) -dx else dx) / startWidth
        val b = (rawY - downY) / startHeight
        val denom = abs(a) + abs(b)
        val scaleDelta = if (denom > 1e-5f) (a * abs(a) + b * abs(b)) / denom else 0f
        val rawWidth = startWidth * (1f + scaleDelta)
        val trigger = 24f * density
        val zone = when {
            rawWidth > maxWidth -> {
                val over = rawWidth - maxWidth
                val capHeight = (screenHeight - statusBar - navigationBar - 8f * density)
                    .coerceAtLeast(maxHeight.toFloat())
                val capWidth = min(screenWidth * .97f, capHeight * ratio).coerceAtLeast(maxWidth.toFloat())
                val extra = (capWidth - maxWidth).coerceAtLeast(24f * density)
                width = maxWidth + extra * (over / (over + 110f * density))
                height = (width / ratio).coerceAtMost(capHeight)
                if (over >= trigger || (rawY >= screenHeight - 40f * density && over > 6f * density)) {
                    DragZone.FULLSCREEN
                } else DragZone.NONE
            }
            rawWidth < minWidth -> {
                val under = minWidth - rawWidth
                val scale = (1f - .24f * (under / (under + 76f * density))).coerceIn(.76f, 1f)
                width = minWidth * scale
                height = (minWidth / ratio) * scale
                if (under >= trigger) DragZone.MINI else DragZone.NONE
            }
            else -> {
                width = rawWidth
                height = (rawWidth / ratio).coerceAtMost(maxHeight.toFloat())
                DragZone.NONE
            }
        }
        val sidePad = 8f * density
        val minLeft = min(startLeft, sidePad)
        val maxLeft = (max(startRight, screenWidth - sidePad) - width).coerceAtLeast(minLeft)
        left = (if (isLeft) startRight - width else startLeft).coerceIn(minLeft, maxLeft)
        val maxBottom = screenHeight - navigationBar - 4f * density
        top = if (startTop + height > maxBottom) (maxBottom - height).coerceAtLeast(statusBar.toFloat()) else startTop
        return zone
    }
}
