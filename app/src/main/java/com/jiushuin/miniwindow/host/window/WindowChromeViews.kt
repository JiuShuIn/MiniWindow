package com.jiushuin.miniwindow.host.window

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object WindowChromeTheme {
    const val CARD_BG = 0xFF141416.toInt()
    const val BORDER_OUTER_DARK = 0x2A000000
    const val BORDER_IDLE = 0x26FFFFFF
    const val BORDER_FOCUSED = 0x58FFFFFF
    const val CORNER_RADIUS_PORTRAIT_DP = 22f
    const val CORNER_RADIUS_COMPACT_DP = 14f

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
    private var cornerRadiusPx = WindowChromeTheme.CORNER_RADIUS_PORTRAIT_DP * density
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
        if (cornerRadiusPx == radiusPx) return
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
        val arcR = (cornerRadiusPx - inset).coerceIn(10f * density, 22f * density)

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
    private var radiusPx = WindowChromeTheme.CORNER_RADIUS_PORTRAIT_DP * density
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

        addView(createActionItem(GLYPH_MAXIMIZE, "放大", onMaximize))
        addView(createDivider())
        addView(createActionItem(GLYPH_MINIMIZE, "缩小", onMinimize))
        addView(createDivider())
        addView(createActionItem(GLYPH_CLOSE, "关闭", onClose))
        addView(createDivider())
        addView(createActionItem(GLYPH_ROTATE, "旋转", onRotate))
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

internal class HiddenCapsuleView(context: Context, onRightEdge: Boolean) : View(context) {
    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD6181A1E.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x45FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xECFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val bgPath = Path()
    private val rect = RectF()
    private val radius = 13f * density
    private val rightCorners = floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
    private val leftCorners = floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
    private var rightEdge = onRightEdge

    fun setSide(onRightEdge: Boolean) {
        if (rightEdge == onRightEdge) return
        rightEdge = onRightEdge
        updateOutline()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Hand Android a fresh immutable snapshot only when the bounds change.
        systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
        updateOutline()
    }

    private fun updateOutline() {
        val w = width.toFloat()
        val h = height.toFloat()
        val radii = if (rightEdge) rightCorners else leftCorners
        val halfStroke = borderPaint.strokeWidth / 2f
        val bleed = 4f * density
        if (rightEdge) {
            rect.set(halfStroke, halfStroke, w + bleed, h - halfStroke)
        } else {
            rect.set(-bleed, halfStroke, w - halfStroke, h - halfStroke)
        }
        bgPath.reset()
        bgPath.addRoundRect(rect, radii, Path.Direction.CW)
        val hw = 3.2f * density
        val hx = if (rightEdge) w - 7.5f * density - hw else 7.5f * density
        val hh = h * 0.46f
        val hy = (h - hh) / 2f
        rect.set(hx, hy, hx + hw, hy + hh)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(bgPath, bgPaint)
        canvas.drawPath(bgPath, borderPaint)
        val endRadius = rect.width() / 2f
        canvas.drawRoundRect(rect, endRadius, endRadius, handlePaint)
    }
}

@SuppressLint("ClickableViewAccessibility")
internal class HiddenAppPickerView(
    context: Context,
    items: List<PickerItem>,
    onExpandAll: () -> Unit,
    onCloseAll: () -> Unit,
    private val onOutsideTouch: () -> Unit,
    maxListHeightPx: Int = 0
) : LinearLayout(context) {

    data class PickerItem(
        val id: Int,
        val icon: Drawable?,
        val labelChar: String,
        val onClick: () -> Unit
    )

    private val density = resources.displayMetrics.density
    private val pressOvershoot = OvershootInterpolator(1.2f)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val pad = (6f * density).toInt()
        setPadding(pad, pad, pad, pad)
        elevation = 0f
        background = GradientDrawable().apply {
            setColor(0xF21E2026.toInt())
            cornerRadius = 18f * density
            setStroke((0.85f * density).toInt().coerceAtLeast(1), 0x3DFFFFFF)
        }

        val itemSize = (40f * density).toInt()
        val iconSize = (32f * density).toInt()
        val gap = (4f * density).toInt()

        val listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        items.forEachIndexed { index, item ->
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
            }
            val cell = FrameLayout(context).apply {
                layoutParams = LayoutParams(itemSize, itemSize).apply {
                    if (index > 0) topMargin = gap
                }
                background = bg
                contentDescription = item.labelChar
                isClickable = true
                isFocusable = true
                setOnClickListener { item.onClick() }
                setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            bg.setColor(0x26FFFFFF)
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
            }
            val circularBitmap = item.icon?.let { icon ->
                runCatching { createCircularIconBitmap(icon, iconSize) }.getOrNull()
            }
            if (circularBitmap != null) {
                cell.addView(
                    ImageView(context).apply {
                        setImageBitmap(circularBitmap)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
                )
            } else {
                cell.addView(
                    TextView(context).apply {
                        text = item.labelChar
                        setTextColor(0xF5FFFFFF.toInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        typeface = Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(0x383D8BFF)
                        }
                    },
                    FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
                )
            }
            listContainer.addView(cell)
        }

        val rawListH = items.size * itemSize + (items.size - 1).coerceAtLeast(0) * gap
        val scrollHeight = if (maxListHeightPx > 0 && rawListH > maxListHeightPx) {
            maxListHeightPx
        } else {
            LayoutParams.WRAP_CONTENT
        }
        val scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(listContainer, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scrollView, LayoutParams(LayoutParams.WRAP_CONTENT, scrollHeight))

        // Hairline divider
        addView(View(context).apply {
            layoutParams = LayoutParams(
                (26f * density).toInt(),
                (0.8f * density).toInt().coerceAtLeast(1)
            ).apply {
                topMargin = (6f * density).toInt()
                bottomMargin = (4f * density).toInt()
            }
            setBackgroundColor(0x22FFFFFF)
        })

        // Expand-all button
        val actionHeight = (32f * density).toInt()
        val gSz = (18f * density).toInt()
        val expandBg = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = 11f * density
        }
        val expandBtn = FrameLayout(context).apply {
            layoutParams = LayoutParams(itemSize, actionHeight)
            background = expandBg
            contentDescription = "全部展开"
            isClickable = true
            isFocusable = true
            setOnClickListener { onExpandAll() }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        expandBg.setColor(0x26FFFFFF)
                        v.animate().cancel()
                        v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(70L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        expandBg.setColor(Color.TRANSPARENT)
                        v.animate().cancel()
                        v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(120L)
                            .setInterpolator(pressOvershoot)
                            .start()
                    }
                }
                false
            }
            addView(ExpandAllGlyphView(context), FrameLayout.LayoutParams(gSz, gSz, Gravity.CENTER))
        }
        addView(expandBtn)

        // Close-all (trash) button
        val closeAllBg = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = 11f * density
        }
        val closeAllBtn = FrameLayout(context).apply {
            layoutParams = LayoutParams(itemSize, actionHeight).apply {
                topMargin = (4f * density).toInt()
            }
            background = closeAllBg
            contentDescription = "全部删除"
            isClickable = true
            isFocusable = true
            setOnClickListener { onCloseAll() }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        closeAllBg.setColor(0x30FF5252)
                        v.animate().cancel()
                        v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(70L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        closeAllBg.setColor(Color.TRANSPARENT)
                        v.animate().cancel()
                        v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(120L)
                            .setInterpolator(pressOvershoot)
                            .start()
                    }
                }
                false
            }
            addView(TrashAllGlyphView(context), FrameLayout.LayoutParams(gSz, gSz, Gravity.CENTER))
        }
        addView(closeAllBtn)
    }

    private fun createCircularIconBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val s = sizePx.coerceAtLeast(1)
        val safeDrawable = drawable.constantState?.newDrawable(resources)?.mutate() ?: drawable.mutate()
        val srcBmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val srcCanvas = Canvas(srcBmp)

        if (safeDrawable is AdaptiveIconDrawable) {
            val inset = (s * AdaptiveIconDrawable.getExtraInsetFraction()).roundToInt()
            val bg = safeDrawable.background
            if (bg != null) {
                bg.setBounds(-inset, -inset, s + inset, s + inset)
                bg.draw(srcCanvas)
            } else {
                srcCanvas.drawColor(0xFFF4F6FA.toInt())
            }
            val fg = safeDrawable.foreground
            if (fg != null) {
                fg.setBounds(-inset, -inset, s + inset, s + inset)
                fg.draw(srcCanvas)
            }
        } else {
            val rawBmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val rawCanvas = Canvas(rawBmp)
            safeDrawable.setBounds(0, 0, s, s)
            safeDrawable.draw(rawCanvas)

            val maxIdx = (s - 1).coerceAtLeast(0)
            val p1 = 1.coerceAtMost(maxIdx)
            val p2 = (s - 2).coerceAtLeast(0)
            val mid = (s / 2).coerceIn(0, maxIdx)

            fun alphaAt(x: Int, y: Int): Int = (rawBmp.getPixel(x, y) ushr 24) and 0xFF

            val cTL = alphaAt(p1, p1)
            val cTR = alphaAt(p2, p1)
            val cBL = alphaAt(p1, p2)
            val cBR = alphaAt(p2, p2)
            val allCornersOpaque = cTL > 200 && cTR > 200 && cBL > 200 && cBR > 200
            val allCornersTransparent = cTL < 30 && cTR < 30 && cBL < 30 && cBR < 30
            val allMidEdgesOpaque = alphaAt(mid, p1) > 200 &&
                alphaAt(mid, p2) > 200 &&
                alphaAt(p1, mid) > 200 &&
                alphaAt(p2, mid) > 200

            if (allCornersOpaque || (allCornersTransparent && allMidEdgesOpaque)) {
                srcCanvas.drawBitmap(rawBmp, 0f, 0f, null)
            } else {
                val pixels = IntArray(s * s)
                rawBmp.getPixels(pixels, 0, s, 0, 0, s, s)
                var minX = s
                var minY = s
                var maxX = -1
                var maxY = -1
                for (y in 0 until s) {
                    val rowOff = y * s
                    for (x in 0 until s) {
                        val a = (pixels[rowOff + x] ushr 24) and 0xFF
                        if (a > 16) {
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                            if (y < minY) minY = y
                            if (y > maxY) maxY = y
                        }
                    }
                }
                if (maxX < minX || maxY < minY) {
                    srcCanvas.drawBitmap(rawBmp, 0f, 0f, null)
                } else {
                    val bw = maxX - minX + 1
                    val bh = maxY - minY + 1
                    val cMinX = (minX + 1).coerceAtMost(maxX)
                    val cMaxX = (maxX - 1).coerceAtLeast(minX)
                    val cMinY = (minY + 1).coerceAtMost(maxY)
                    val cMaxY = (maxY - 1).coerceAtLeast(minY)
                    val tightCornersOpaque =
                        ((pixels[cMinY * s + cMinX] ushr 24) and 0xFF) > 200 &&
                        ((pixels[cMinY * s + cMaxX] ushr 24) and 0xFF) > 200 &&
                        ((pixels[cMaxY * s + cMinX] ushr 24) and 0xFF) > 200 &&
                        ((pixels[cMaxY * s + cMaxX] ushr 24) and 0xFF) > 200
                    val aspectOk = min(bw, bh).toFloat() / max(bw, bh).toFloat() >= 0.85f
                    val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    val srcRect = Rect(minX, minY, maxX + 1, maxY + 1)
                    if (aspectOk && tightCornersOpaque) {
                        srcCanvas.drawBitmap(
                            rawBmp,
                            srcRect,
                            RectF(0f, 0f, s.toFloat(), s.toFloat()),
                            filterPaint
                        )
                    } else {
                        srcCanvas.drawColor(0xFFF4F6FA.toInt())
                        val pad = (s * 0.14f).roundToInt()
                        val avail = (s - pad * 2).coerceAtLeast(1).toFloat()
                        val fitScale = min(avail / bw.toFloat(), avail / bh.toFloat())
                        val drawW = bw * fitScale
                        val drawH = bh * fitScale
                        val left = (s - drawW) / 2f
                        val top = (s - drawH) / 2f
                        srcCanvas.drawBitmap(
                            rawBmp,
                            srcRect,
                            RectF(left, top, left + drawW, top + drawH),
                            filterPaint
                        )
                    }
                }
            }
            rawBmp.recycle()
        }

        val outBmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(outBmp)
        val r = s / 2f
        val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(srcBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        outCanvas.drawCircle(r, r, r, shaderPaint)
        srcBmp.recycle()

        val rimStroke = 0.6f * density
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x22FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = rimStroke
        }
        outCanvas.drawCircle(r, r, (r - rimStroke / 2f).coerceAtLeast(0f), rimPaint)
        return outBmp
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch()
            return true
        }
        return super.onTouchEvent(event)
    }

    private class ExpandAllGlyphView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE8FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val s = min(width, height) / 24f
            if (s <= 0f) return
            paint.strokeWidth = 2.0f * s
            rect.set(3.5f * s, 4.5f * s, 14.5f * s, 15.5f * s)
            canvas.drawRoundRect(rect, 2.5f * s, 2.5f * s, paint)
            rect.set(9.5f * s, 8.5f * s, 20.5f * s, 19.5f * s)
            canvas.drawRoundRect(rect, 2.5f * s, 2.5f * s, paint)
        }
    }

    private class TrashAllGlyphView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF0FF7070.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val handlePath = Path()
        private val bodyPath = Path()

        override fun onDraw(canvas: Canvas) {
            val s = min(width, height) / 24f
            if (s <= 0f) return
            paint.strokeWidth = 1.9f * s

            // Lid line
            canvas.drawLine(4.5f * s, 6.5f * s, 19.5f * s, 6.5f * s, paint)

            // Lid handle with subtle rounded upper corners
            handlePath.reset()
            handlePath.moveTo(9.2f * s, 6.5f * s)
            handlePath.lineTo(9.2f * s, 5.2f * s)
            handlePath.quadTo(9.2f * s, 4.4f * s, 10.0f * s, 4.4f * s)
            handlePath.lineTo(14.0f * s, 4.4f * s)
            handlePath.quadTo(14.8f * s, 4.4f * s, 14.8f * s, 5.2f * s)
            handlePath.lineTo(14.8f * s, 6.5f * s)
            canvas.drawPath(handlePath, paint)

            // Tapered rounded bin body
            bodyPath.reset()
            bodyPath.moveTo(6.3f * s, 6.5f * s)
            bodyPath.lineTo(7.3f * s, 18.6f * s)
            bodyPath.quadTo(7.5f * s, 20.2f * s, 9.0f * s, 20.2f * s)
            bodyPath.lineTo(15.0f * s, 20.2f * s)
            bodyPath.quadTo(16.5f * s, 20.2f * s, 16.7f * s, 18.6f * s)
            bodyPath.lineTo(17.7f * s, 6.5f * s)
            canvas.drawPath(bodyPath, paint)

            // Inner vertical ribs
            canvas.drawLine(10.2f * s, 10.2f * s, 10.5f * s, 16.6f * s, paint)
            canvas.drawLine(13.8f * s, 10.2f * s, 13.5f * s, 16.6f * s, paint)
        }
    }
}
