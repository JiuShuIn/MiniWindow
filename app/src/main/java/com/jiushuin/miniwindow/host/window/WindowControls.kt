package com.jiushuin.miniwindow.host.window

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.jiushuin.miniwindow.core.WindowGeometry
import com.jiushuin.miniwindow.host.runtime.HostStrings
import com.jiushuin.miniwindow.host.runtime.PreviewAlignment
import com.jiushuin.miniwindow.host.runtime.VirtualDisplaySession
import com.jiushuin.miniwindow.host.runtime.mainHandler
import com.jiushuin.miniwindow.host.runtime.previewWorker
import kotlin.math.min
import kotlin.math.roundToInt

/** Owns the card's controls. The scene decides which window operation a tap performs. */
internal class WindowControls(
    private val cardContainer: FrameLayout,
    private val topPillHeightPx: Int,
    initialWidth: Int,
    radius: Float,
    private val onAction: (Action) -> Unit,
) {
    enum class Action { MAXIMIZE, MINIMIZE, CLOSE, ROTATE }

    private val context = cardContainer.context
    private val density = context.resources.displayMetrics.density
    private val topPillMaxWidthPx = (112f * density).roundToInt()
    val topPill = ImmersiveTopPillView(context)
    val leftCornerHandle = CornerArcHandleView(context, isLeft = true).apply { setCornerRadiusPx(radius) }
    val rightCornerHandle = CornerArcHandleView(context, isLeft = false).apply { setCornerRadiusPx(radius) }
    val borderView = HairlineBorderView(context).apply { setStyle(radius, true) }
    private val handles = arrayOf(topPill, leftCornerHandle, rightCornerHandle)
    private lateinit var actionHintPill: ActionHintPillView
    private lateinit var popupMenu: TopActionMenuView
    private var isMenuOpen = false

    init {
        val size = (48f * density).roundToInt()
        cardContainer.addView(topPill, FrameLayout.LayoutParams(
            computeTopPillWidth(initialWidth), topPillHeightPx, Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ))
        cardContainer.addView(leftCornerHandle, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.START))
        cardContainer.addView(rightCornerHandle, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.END))
        cardContainer.addView(borderView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    private fun computeTopPillWidth(winW: Int): Int =
        min(topPillMaxWidthPx, (winW * 0.42f).roundToInt()).coerceAtLeast((56f * density).roundToInt())

    fun updateTopPillWidth(winW: Int) {
        val targetW = computeTopPillWidth(winW)
        val lp = topPill.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.width != targetW) {
            lp.width = targetW
            topPill.layoutParams = lp
        }
    }

    fun setMiniMode(mini: Boolean, width: Int) {
        val visibility = if (mini) View.GONE else View.VISIBLE
        for (handle in handles) handle.visibility = visibility
        if (!mini) {
            leftCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
            rightCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
            updateTopPillWidth(width)
        }
        borderView.setAccentOverride(null, false)
        hideActionHint()
        hidePopupMenu()
    }

    fun setHandleAlpha(alpha: Float) {
        for (handle in handles) handle.alpha = alpha
    }

    fun revealHandles(delay: Long = 0L, duration: Long = 110L) {
        for (handle in handles) {
            handle.animate().cancel()
            handle.animate().setStartDelay(delay).alpha(1f).setDuration(duration)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    fun fadeHandlesForMini(stillMini: () -> Boolean) {
        for (handle in handles) handle.animate().cancel()
        for (handle in handles) {
            handle.animate().setStartDelay(0L).alpha(0f).setDuration(90L).withEndAction {
                if (stillMini()) {
                    handle.visibility = View.GONE
                    handle.alpha = 1f
                }
            }.start()
        }
    }

    fun cancelAnimations() {
        for (handle in handles) handle.animate().cancel()
        if (::popupMenu.isInitialized) popupMenu.animate().cancel()
        if (::actionHintPill.isInitialized) actionHintPill.animate().cancel()
    }

    fun resetInverseScale() {
        for (handle in handles) {
            handle.scaleX = 1f
            handle.scaleY = 1f
        }
        if (::actionHintPill.isInitialized) {
            actionHintPill.scaleX = 1f
            actionHintPill.scaleY = 1f
        }
    }

    fun applyInverseScale(sx: Float, sy: Float) {
        val invX = (1f / sx.coerceAtLeast(0.1f)).coerceIn(0.4f, 3.0f)
        val invY = (1f / sy.coerceAtLeast(0.1f)).coerceIn(0.4f, 3.0f)
        if (topPill.width > 0) {
            topPill.pivotX = topPill.width / 2f
            topPill.pivotY = 0f
            topPill.scaleX = invX
            topPill.scaleY = invY
        }
        if (leftCornerHandle.width > 0) {
            leftCornerHandle.pivotX = 0f
            leftCornerHandle.pivotY = leftCornerHandle.height.toFloat()
            leftCornerHandle.scaleX = invX
            leftCornerHandle.scaleY = invY
        }
        if (rightCornerHandle.width > 0) {
            rightCornerHandle.pivotX = rightCornerHandle.width.toFloat()
            rightCornerHandle.pivotY = rightCornerHandle.height.toFloat()
            rightCornerHandle.scaleX = invX
            rightCornerHandle.scaleY = invY
        }
        if (::actionHintPill.isInitialized && actionHintPill.width > 0 && actionHintPill.visibility == View.VISIBLE) {
            val lp = actionHintPill.layoutParams as? FrameLayout.LayoutParams
            val atTop = (lp?.gravity ?: 0) and Gravity.TOP == Gravity.TOP
            actionHintPill.pivotX = actionHintPill.width / 2f
            actionHintPill.pivotY = if (atTop) 0f else actionHintPill.height.toFloat()
            actionHintPill.scaleX = invX
            actionHintPill.scaleY = invY
        }
    }

    private fun dispatch(action: Action) {
        hidePopupMenu(immediate = true)
        onAction(action)
    }

    private fun createPopupMenu() {
        popupMenu = TopActionMenuView(
            context = context,
            onMaximize = { dispatch(Action.MAXIMIZE) },
            onMinimize = { dispatch(Action.MINIMIZE) },
            onClose = { dispatch(Action.CLOSE) },
            onRotate = { dispatch(Action.ROTATE) },
        ).apply { visibility = View.GONE }
        cardContainer.addView(popupMenu, cardContainer.indexOfChild(borderView),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = topPillHeightPx })
    }

    fun togglePopupMenu() {
        if (isMenuOpen) hidePopupMenu() else showPopupMenu()
    }

    private fun showPopupMenu() {
        if (!::popupMenu.isInitialized) createPopupMenu()
        popupMenu.refreshLabels()
        isMenuOpen = true
        popupMenu.animate().cancel()
        popupMenu.pivotY = 0f
        popupMenu.pivotX = (popupMenu.width.takeIf { it > 0 } ?: (164f * density).toInt()) / 2f
        popupMenu.visibility = View.VISIBLE
        popupMenu.alpha = 0f
        popupMenu.scaleX = 0.60f
        popupMenu.scaleY = 0.60f
        popupMenu.translationY = -8f * density
        popupMenu.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(170L)
            .setInterpolator(OvershootInterpolator(1.08f))
            .start()
    }

    fun hidePopupMenu(immediate: Boolean = false) {
        if (!::popupMenu.isInitialized) return
        if (!isMenuOpen && popupMenu.visibility == View.GONE) return
        isMenuOpen = false
        popupMenu.animate().cancel()
        if (immediate || popupMenu.visibility != View.VISIBLE || !popupMenu.isAttachedToWindow) {
            popupMenu.visibility = View.GONE
            popupMenu.alpha = 1f
            popupMenu.scaleX = 1f
            popupMenu.scaleY = 1f
            popupMenu.translationY = 0f
            return
        }
        popupMenu.pivotY = 0f
        popupMenu.pivotX = (popupMenu.width.takeIf { it > 0 } ?: (164f * density).toInt()) / 2f
        popupMenu.animate()
            .alpha(0f)
            .scaleX(0.65f)
            .scaleY(0.65f)
            .translationY(-6f * density)
            .setDuration(120L)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                if (!isMenuOpen) {
                    popupMenu.visibility = View.GONE
                    popupMenu.alpha = 1f
                    popupMenu.scaleX = 1f
                    popupMenu.scaleY = 1f
                    popupMenu.translationY = 0f
                }
            }
            .start()
    }

    fun showTopHint(text: String) {
        showActionHint(text, atTop = true)
        runCatching { topPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }

    fun activateCorner(isLeft: Boolean) {
        leftCornerHandle.setState(
            if (isLeft) WindowChromeTheme.ARC_ACTIVE else WindowChromeTheme.ARC_IDLE,
            isLeft
        )
        rightCornerHandle.setState(
            if (!isLeft) WindowChromeTheme.ARC_ACTIVE else WindowChromeTheme.ARC_IDLE,
            !isLeft
        )
    }

    fun showCornerFeedback(zone: DragZone, isLeft: Boolean) {
        val handle = if (isLeft) leftCornerHandle else rightCornerHandle
        runCatching { handle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        when (zone) {
            DragZone.MINI -> {
                leftCornerHandle.setState(WindowChromeTheme.ARC_MINI, true)
                rightCornerHandle.setState(WindowChromeTheme.ARC_MINI, true)
                showActionHint(HostStrings.hintReleaseMini(context))
            }
            DragZone.FULLSCREEN -> {
                leftCornerHandle.setState(WindowChromeTheme.ARC_FULLSCREEN, true)
                rightCornerHandle.setState(WindowChromeTheme.ARC_FULLSCREEN, true)
                showActionHint(HostStrings.hintReleaseFullscreen(context))
            }
            else -> {
                activateCorner(isLeft)
                hideActionHint()
            }
        }
    }

    fun resetCorners() {
        hideActionHint()
        leftCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
        rightCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
    }

    fun updateCornerRadius(radius: Float) {
        leftCornerHandle.setCornerRadiusPx(radius)
        rightCornerHandle.setCornerRadiusPx(radius)
    }

    fun positionForRotation(deltaWidth: Int, deltaHeight: Int, radius: Float) {
        topPill.translationX = deltaWidth * .5f
        rightCornerHandle.translationX = deltaWidth.toFloat()
        leftCornerHandle.translationY = deltaHeight.toFloat()
        rightCornerHandle.translationY = leftCornerHandle.translationY
        updateCornerRadius(radius)
    }

    fun finishRotation() {
        topPill.translationX = 0f
        rightCornerHandle.translationX = 0f
        leftCornerHandle.translationY = 0f
        rightCornerHandle.translationY = 0f
        borderView.alpha = 1f
    }

    private fun showActionHint(text: String, atTop: Boolean = false) {
        if (!::actionHintPill.isInitialized) {
            actionHintPill = ActionHintPillView(context).apply { visibility = View.GONE }
            val above = if (::popupMenu.isInitialized) popupMenu else borderView
            cardContainer.addView(actionHintPill, cardContainer.indexOfChild(above),
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply { bottomMargin = (14f * density).roundToInt() })
        }
        val lp = actionHintPill.layoutParams as? FrameLayout.LayoutParams
        val desiredGravity = (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        if (lp != null && lp.gravity != desiredGravity) {
            lp.gravity = desiredGravity
            if (atTop) {
                lp.topMargin = topPillHeightPx + (4f * density).roundToInt()
                lp.bottomMargin = 0
            } else {
                lp.topMargin = 0
                lp.bottomMargin = (14f * density).roundToInt()
            }
            actionHintPill.layoutParams = lp
        }
        if (actionHintPill.text != text) actionHintPill.text = text
        if (actionHintPill.visibility != View.VISIBLE) {
            actionHintPill.alpha = 0f
            actionHintPill.visibility = View.VISIBLE
            actionHintPill.animate().alpha(1f).setDuration(110).start()
        }
    }

    fun hideActionHint() {
        if (!::actionHintPill.isInitialized) return
        if (actionHintPill.visibility != View.GONE) {
            actionHintPill.animate().cancel()
            actionHintPill.visibility = View.GONE
        }
    }
}

internal object WindowChromeTheme {
    const val CARD_BG = 0xFF141416.toInt()
    const val BORDER_OUTER_DARK = 0x2A000000
    const val BORDER_IDLE = 0x26FFFFFF
    const val BORDER_FOCUSED = 0x58FFFFFF

    const val PILL_BG_FOCUSED = 0x7A1A1C20
    const val PILL_BG_IDLE = 0x451A1C20
    const val PILL_RIM_FOCUSED = 0x48FFFFFF
    const val PILL_RIM_IDLE = 0x24FFFFFF
    const val DOTS_FOCUSED = 0xF2FFFFFF.toInt()
    const val DOTS_IDLE = 0x80FFFFFF.toInt()

    const val ARC_IDLE = 0xB07A828E.toInt()
    const val ARC_ACTIVE = 0xF05C7CFA.toInt()
    const val ARC_MINI = 0xFF00C896.toInt()
    const val ARC_FULLSCREEN = 0xFF2979FF.toInt()
}

/**
 * Compact centered translucent pill overlaid directly on top of the app content.
 * Keeps top-left and top-right app buttons completely unobstructed and clickable.
 */
internal class ImmersiveTopPillView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WindowChromeTheme.PILL_BG_FOCUSED
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WindowChromeTheme.PILL_RIM_FOCUSED
        style = Paint.Style.STROKE
        strokeWidth = 0.75f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WindowChromeTheme.DOTS_FOCUSED
        style = Paint.Style.FILL
    }
    private val pillRect = RectF()
    private var isWindowFocused = true

    fun setFocusedState(focused: Boolean) {
        if (isWindowFocused == focused) return
        isWindowFocused = focused
        pillPaint.color = if (focused) WindowChromeTheme.PILL_BG_FOCUSED else WindowChromeTheme.PILL_BG_IDLE
        rimPaint.color = if (focused) WindowChromeTheme.PILL_RIM_FOCUSED else WindowChromeTheme.PILL_RIM_IDLE
        dotPaint.color = if (focused) WindowChromeTheme.DOTS_FOCUSED else WindowChromeTheme.DOTS_IDLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val pillW = 38f * density
        val pillH = 13f * density
        val top = 5f * density
        val cy = top + pillH / 2f

        pillRect.set(cx - pillW / 2f, top, cx + pillW / 2f, top + pillH)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillPaint)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, rimPaint)

        val dotRadius = 1.85f * density
        val gap = 6.5f * density
        canvas.drawCircle(cx - gap, cy, dotRadius, dotPaint)
        canvas.drawCircle(cx, cy, dotRadius, dotPaint)
        canvas.drawCircle(cx + gap, cy, dotRadius, dotPaint)
    }
}

/**
 * Compact bottom corner curved resize / mini / fullscreen arc handle.
 * Draws a single uniform full-width bar so color transitions fill 100% of the handle thickness.
 */
internal class CornerArcHandleView(
    context: Context,
    private val isLeft: Boolean
) : View(context) {
    private val density = resources.displayMetrics.density
    private val idleStrokePx = 3.5f * density
    private val activeStrokePx = 4.4f * density
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WindowChromeTheme.ARC_IDLE
        style = Paint.Style.STROKE
        strokeWidth = idleStrokePx
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect = RectF()
    private var cornerRadiusPx = WindowGeometry.DEFAULT_CORNER_DP * density
    private var currentColor = WindowChromeTheme.ARC_IDLE
    private var targetColor = WindowChromeTheme.ARC_IDLE
    private var isActive = false
    private var colorAnimator: ValueAnimator? = null

    fun setState(color: Int, active: Boolean) {
        if (targetColor == color && isActive == active) return
        targetColor = color
        isActive = active
        colorAnimator?.cancel()
        colorAnimator = null

        val endStroke = if (active) activeStrokePx else idleStrokePx
        if (!isAttachedToWindow) {
            currentColor = color
            arcPaint.color = color
            arcPaint.strokeWidth = endStroke
            invalidate()
            return
        }

        val startStroke = arcPaint.strokeWidth
        colorAnimator = ValueAnimator.ofArgb(currentColor, color).apply {
            duration = 110L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val c = anim.animatedValue as Int
                currentColor = c
                arcPaint.color = c
                val f = anim.animatedFraction
                arcPaint.strokeWidth = startStroke + (endStroke - startStroke) * f
                invalidate()
            }
            start()
        }
    }

    fun setCornerRadiusPx(radiusPx: Float) {
        if (kotlin.math.abs(cornerRadiusPx - radiusPx) < .25f) return
        cornerRadiusPx = radiusPx
        invalidate()
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        colorAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = 5.0f * density
        val arcR = (cornerRadiusPx - inset).coerceIn(0f, ((minOf(w, h) - inset) / 2f).coerceAtLeast(0f))
        if (arcR == 0f) return

        if (isLeft) {
            arcRect.set(inset, h - inset - 2f * arcR, inset + 2f * arcR, h - inset)
            canvas.drawArc(arcRect, 98f, 74f, false, arcPaint)
        } else {
            arcRect.set(w - inset - 2f * arcR, h - inset - 2f * arcR, w - inset, h - inset)
            canvas.drawArc(arcRect, 8f, 74f, false, arcPaint)
        }
    }
}

internal class ActionHintPillView(context: Context) : TextView(context) {
    private val density = resources.displayMetrics.density

    init {
        setTextColor(0xF5FFFFFF.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        gravity = Gravity.CENTER
        isSingleLine = true
        val hPad = (12f * density).toInt()
        val vPad = (5f * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        elevation = 0f
        background = GradientDrawable().apply {
            setColor(0xE0181A1E.toInt())
            cornerRadius = 16f * density
            setStroke((0.85f * density).toInt().coerceAtLeast(1), 0x40FFFFFF)
        }
        isClickable = false
        isFocusable = false
    }
}

internal class HairlineBorderView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val outerStrokePx = 0.9f * density
    private val innerStrokePx = 0.85f * density
    private val accentStrokePx = 2.2f * density
    private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WindowChromeTheme.BORDER_OUTER_DARK
        style = Paint.Style.STROKE
        strokeWidth = outerStrokePx
    }
    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WindowChromeTheme.BORDER_FOCUSED
        style = Paint.Style.STROKE
        strokeWidth = innerStrokePx
    }
    private val rect = RectF()
    private var radiusPx = WindowGeometry.DEFAULT_CORNER_DP * density
    private var strokeScale = 1f
    private var focusedState = true
    private var accentColor: Int? = null
    private var accentThick: Boolean = false

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setStyle(radiusPx: Float, focused: Boolean, strokeScale: Float = 1f) {
        val nextScale = strokeScale.coerceIn(0.4f, 3.0f)
        if (kotlin.math.abs(this.radiusPx - radiusPx) < 0.35f &&
            this.focusedState == focused &&
            kotlin.math.abs(this.strokeScale - nextScale) < 0.02f
        ) return
        this.radiusPx = radiusPx
        this.focusedState = focused
        this.strokeScale = nextScale
        if (accentColor == null) {
            innerPaint.color = if (focused) WindowChromeTheme.BORDER_FOCUSED else WindowChromeTheme.BORDER_IDLE
            innerPaint.strokeWidth = innerStrokePx * nextScale
        } else {
            innerPaint.strokeWidth = (if (accentThick) accentStrokePx else innerStrokePx) * nextScale
        }
        outerPaint.strokeWidth = outerStrokePx * nextScale
        invalidate()
    }

    fun setAccentOverride(color: Int?, thick: Boolean = false) {
        if (accentColor == color && accentThick == thick) return
        accentColor = color
        accentThick = thick
        if (color != null) {
            innerPaint.color = color
            innerPaint.strokeWidth = (if (thick) accentStrokePx else innerStrokePx) * strokeScale
        } else {
            innerPaint.color = if (focusedState) WindowChromeTheme.BORDER_FOCUSED else WindowChromeTheme.BORDER_IDLE
            innerPaint.strokeWidth = innerStrokePx * strokeScale
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val curOuterStroke = outerPaint.strokeWidth
        val outerHalf = curOuterStroke / 2f
        val outerRadius = (radiusPx - outerHalf).coerceAtLeast(0f)
        rect.set(outerHalf, outerHalf, width - outerHalf, height - outerHalf)
        canvas.drawRoundRect(rect, outerRadius, outerRadius, outerPaint)

        val curInnerStroke = innerPaint.strokeWidth
        val innerInset = curOuterStroke + curInnerStroke / 2f
        val innerRadius = (radiusPx - innerInset).coerceAtLeast(0f)
        rect.set(innerInset, innerInset, width - innerInset, height - innerInset)
        canvas.drawRoundRect(rect, innerRadius, innerRadius, innerPaint)
    }
}

@SuppressLint("ClickableViewAccessibility")
internal class TopActionMenuView(
    context: Context,
    onMaximize: () -> Unit,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
    onRotate: () -> Unit
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val pressOvershoot = OvershootInterpolator(1.2f)
    private val maximizeBtn: FrameLayout
    private val minimizeBtn: FrameLayout
    private val closeBtn: FrameLayout
    private val rotateBtn: FrameLayout

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        val hPad = (6f * density).toInt()
        val vPad = (4f * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        elevation = 0f
        background = GradientDrawable().apply {
            setColor(0xF21E2026.toInt())
            cornerRadius = 20f * density
            setStroke((0.85f * density).toInt().coerceAtLeast(1), 0x3DFFFFFF)
        }

        maximizeBtn = createActionItem(GLYPH_MAXIMIZE, HostStrings.actionMaximize(context), onMaximize)
        minimizeBtn = createActionItem(GLYPH_MINIMIZE, HostStrings.actionMinimize(context), onMinimize)
        closeBtn = createActionItem(GLYPH_CLOSE, HostStrings.actionClose(context), onClose)
        rotateBtn = createActionItem(GLYPH_ROTATE, HostStrings.actionRotate(context), onRotate)
        addView(maximizeBtn)
        addView(createDivider())
        addView(minimizeBtn)
        addView(createDivider())
        addView(closeBtn)
        addView(createDivider())
        addView(rotateBtn)
    }

    fun refreshLabels() {
        maximizeBtn.contentDescription = HostStrings.actionMaximize(context)
        minimizeBtn.contentDescription = HostStrings.actionMinimize(context)
        closeBtn.contentDescription = HostStrings.actionClose(context)
        rotateBtn.contentDescription = HostStrings.actionRotate(context)
    }

    private fun createDivider(): View {
        return View(context).apply {
            layoutParams = LayoutParams(
                (0.8f * density).toInt().coerceAtLeast(1),
                (14f * density).toInt()
            ).apply {
                marginStart = (2f * density).toInt()
                marginEnd = (2f * density).toInt()
            }
            setBackgroundColor(0x22FFFFFF)
        }
    }

    private fun createActionItem(glyphType: Int, desc: String, onClick: () -> Unit): FrameLayout {
        val bg = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = 14f * density
        }
        return FrameLayout(context).apply {
            layoutParams = LayoutParams((36f * density).toInt(), (30f * density).toInt())
            background = bg
            contentDescription = desc
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        bg.setColor(0x24FFFFFF)
                        v.animate().cancel()
                        v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(70L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bg.setColor(Color.TRANSPARENT)
                        v.animate().cancel()
                        v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(120L)
                            .setInterpolator(pressOvershoot)
                            .start()
                    }
                }
                false
            }

            val sz = (20f * density).toInt()
            addView(
                GlyphIconView(context, glyphType),
                FrameLayout.LayoutParams(sz, sz, Gravity.CENTER)
            )
        }
    }

    private class GlyphIconView(context: Context, private val type: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF5FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val s = min(width, height) / 24f
            if (s <= 0f) return
            paint.strokeWidth = 1.9f * s
            path.reset()
            when (type) {
                GLYPH_MAXIMIZE -> {
                    // Top-right outward arrowhead & shaft
                    path.moveTo(14.5f * s, 4.5f * s)
                    path.lineTo(19.5f * s, 4.5f * s)
                    path.lineTo(19.5f * s, 9.5f * s)
                    path.moveTo(19.2f * s, 4.8f * s)
                    path.lineTo(14.0f * s, 10.0f * s)
                    // Bottom-left outward arrowhead & shaft
                    path.moveTo(9.5f * s, 19.5f * s)
                    path.lineTo(4.5f * s, 19.5f * s)
                    path.lineTo(4.5f * s, 14.5f * s)
                    path.moveTo(4.8f * s, 19.2f * s)
                    path.lineTo(10.0f * s, 14.0f * s)
                    canvas.drawPath(path, paint)
                }
                GLYPH_MINIMIZE -> {
                    // Top-right inward arrowhead & shaft
                    path.moveTo(14.2f * s, 5.2f * s)
                    path.lineTo(14.2f * s, 9.8f * s)
                    path.lineTo(18.8f * s, 9.8f * s)
                    path.moveTo(19.5f * s, 4.5f * s)
                    path.lineTo(14.4f * s, 9.6f * s)
                    // Bottom-left inward arrowhead & shaft
                    path.moveTo(5.2f * s, 14.2f * s)
                    path.lineTo(9.8f * s, 14.2f * s)
                    path.lineTo(9.8f * s, 18.8f * s)
                    path.moveTo(4.5f * s, 19.5f * s)
                    path.lineTo(9.6f * s, 14.4f * s)
                    canvas.drawPath(path, paint)
                }
                GLYPH_CLOSE -> {
                    path.moveTo(6.8f * s, 6.8f * s)
                    path.lineTo(17.2f * s, 17.2f * s)
                    path.moveTo(17.2f * s, 6.8f * s)
                    path.lineTo(6.8f * s, 17.2f * s)
                    canvas.drawPath(path, paint)
                }
                GLYPH_ROTATE -> {
                    val cx = 12f * s
                    val cy = 12.5f * s
                    val r = 6.2f * s
                    rect.set(cx - r, cy - r, cx + r, cy + r)
                    canvas.drawArc(rect, 45f, 275f, false, paint)
                    val tipX = cx + r * 0.766f
                    val tipY = cy - r * 0.643f
                    val wingLen = 3.5f * s
                    path.moveTo(tipX - 0.978f * wingLen, tipY - 0.208f * wingLen)
                    path.lineTo(tipX, tipY)
                    path.lineTo(tipX - 0.035f * wingLen, tipY - 0.999f * wingLen)
                    canvas.drawPath(path, paint)
                }
            }
        }
    }

    companion object {
        private const val GLYPH_MAXIMIZE = 0
        private const val GLYPH_MINIMIZE = 1
        private const val GLYPH_CLOSE = 2
        private const val GLYPH_ROTATE = 3
    }
}

/** Holds the last submitted task image across swipe, rotation and fullscreen handoffs. */
internal class SnapshotBridgeView(
    context: Context,
    var aspectRatio: Float
) : View(context) {
    private var snapshot: Bitmap? = null
    private var recycleOwnedBitmap = false
    private var cropAnchorY = .5f
    private var cropAnchorX = .5f
    private var landscapePoints: FloatArray? = null
    private var landscapeTop = 0f
    private var landscapeProgress = 0f
    private var landscapeDuration = 0f
    private var lastDraw = 0L
    private var sample: PreviewAlignment? = null
    @Volatile private var sampleTask: Runnable? = null
    private var pan: ValueAnimator? = null
    private var releaseAfterPan = false
    val hasCenteredArtwork get() = sample?.centeredArtwork == true
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun cancelSample() {
        val task = sampleTask
        sampleTask = null
        if (task != null) previewWorker.remove(task)
        sample = null
    }

    fun setSnapshot(bmp: Bitmap, recycleOnClear: Boolean = false, anchorY: Float = .5f, anchorX: Float = .5f) {
        cancelPan()
        cancelSample()
        // The immutable task buffer stays owned by this preview. Publish it immediately,
        // then prepare a small reference off the host and launcher rendering threads.
        if (anchorY != .5f && bmp.config == Bitmap.Config.HARDWARE &&
            bmp.height > bmp.width && bmp.width > PreviewAlignment.WIDTH
        ) {
            val task = object : Runnable {
                override fun run() {
                    if (sampleTask !== this) return
                    val reference = PreviewAlignment.sample(bmp)
                    if (sampleTask !== this) return
                    mainHandler.post {
                        if (sampleTask === this) {
                            sampleTask = null
                            sample = reference
                        }
                    }
                }
            }
            sampleTask = task
            previewWorker.execute(task)
        }
        cropAnchorY = anchorY
        cropAnchorX = anchorX
        val prev = snapshot
        val prevOwned = recycleOwnedBitmap
        snapshot = bmp
        recycleOwnedBitmap = recycleOnClear
        alpha = 1f
        visibility = VISIBLE
        invalidate()
        if (prevOwned && prev != null && prev !== bmp && !prev.isRecycled && prev.config != Bitmap.Config.HARDWARE) {
            prev.recycle()
        }
    }

    // Compare only the first incoming buffer. The normal frame commit never waits for the copy.
    fun checkFirstFrame(session: VirtualDisplaySession, onMatch: (Boolean) -> Unit) {
        val reference = sample ?: return
        if (reference.centeredArtwork) return onMatch(true)
        val w = PreviewAlignment.WIDTH
        val h = (w / aspectRatio).roundToInt()
        if (h !in w..4 * w || session.capturing) return
        session.capture(w, h) { copy ->
            if (copy == null) return@capture
            try {
                if (sample === reference) onMatch(reference.prefersCenter(copy, cropAnchorY))
            } finally {
                copy.recycle()
            }
        }
    }

    // A known center can move while the task is still in transit. Keep the
    // aligned image until the live surface is ready, even if the pan ends first.
    fun panToCenter(releaseOnEnd: Boolean = true) {
        releaseAfterPan = releaseOnEnd
        if (pan != null) return
        if (cropAnchorY == .5f || !ValueAnimator.areAnimatorsEnabled()) {
            if (releaseOnEnd) return clear()
            cropAnchorY = .5f
            invalidate()
            return
        }
        val move = ValueAnimator.ofFloat(cropAnchorY, .5f).apply {
            duration = 112L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                cropAnchorY = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pan = null
                    if (releaseAfterPan) clear()
                }
            })
        }
        pan = move
        move.start()
    }

    // Start while WMS moves the task. The first live frame and the last
    // preview draw may arrive in either order. Never expose an empty texture.
    fun settleLandscape(topInset: Int, sourceHeight: Int, releaseOnEnd: Boolean) {
        releaseAfterPan = releaseOnEnd
        if (landscapePoints != null) {
            if (releaseOnEnd && landscapeProgress >= 1f) clear()
            return
        }
        val bmp = snapshot ?: return
        val scale = ValueAnimator.getDurationScale()
        if (height <= 0 || width <= height || sourceHeight <= 0 || scale <= 0f ||
            bmp.width.toFloat() / bmp.height < aspectRatio ||
            (topInset == 0 && bmp.width.toFloat() / bmp.height - aspectRatio < .01f)) {
            if (releaseOnEnd) clear()
            return
        }
        landscapeTop = topInset.toFloat().coerceIn(0f, sourceHeight * .3f) / sourceHeight
        landscapeDuration = 160f * scale
        landscapeProgress = 0f
        lastDraw = 0L
        landscapePoints = FloatArray(WindowGeometry.PREVIEW_COORDINATES)
        invalidate()
    }

    fun finishPan() {
        if (pan != null || landscapePoints != null) clear()
    }

    private fun cancelPan() {
        landscapePoints = null
        releaseAfterPan = false
        pan?.removeAllListeners()
        pan?.cancel()
        pan = null
    }

    fun clear() {
        cancelPan()
        cancelSample()
        val prev = snapshot
        val prevOwned = recycleOwnedBitmap
        snapshot = null
        recycleOwnedBitmap = false
        visibility = GONE
        alpha = 0f
        invalidate()
        if (prevOwned && prev != null && !prev.isRecycled && prev.config != Bitmap.Config.HARDWARE) {
            prev.recycle()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = snapshot ?: return
        if (bmp.isRecycled || width <= 0 || height <= 0) return
        landscapePoints?.let { points ->
            // Count rendered intervals only. A blocked rotation transaction
            // must not consume the whole animation before the next draw.
            val now = drawingTime
            if (lastDraw > 0L) {
                val dt = (now - lastDraw).coerceIn(0L, 18L)
                landscapeProgress = (landscapeProgress + dt / landscapeDuration).coerceAtMost(1f)
            }
            lastDraw = now
            val fullWidth = height * (bmp.width.toFloat() / bmp.height)
            WindowGeometry.landscapePreview(points, width.toFloat(), height.toFloat(),
                fullWidth, height * landscapeTop, cropAnchorX, landscapeProgress)
            val count = WindowGeometry.PREVIEW_DIVISIONS
            if (runCatching { canvas.drawBitmapMesh(bmp, count, count, points, 0, null, 0, paint) }.isSuccess) {
                if (landscapeProgress < 1f) postInvalidateOnAnimation()
                else if (releaseAfterPan) postOnAnimation { if (landscapePoints === points) clear() }
                return
            }
            landscapePoints = null
            if (releaseAfterPan) post { if (snapshot === bmp) clear() }
        }
        WindowGeometry.frameCrop(bmp.width.toFloat(), bmp.height.toFloat(), aspectRatio, 1f, cropAnchorY, cropAnchorX) { l, t, r, b ->
            srcRect.set(l.roundToInt(), t.roundToInt(), r.roundToInt(), b.roundToInt())
        }
        dstRect.set(0, 0, width, height)
        runCatching { canvas.drawBitmap(bmp, srcRect, dstRect, paint) }
    }
}
