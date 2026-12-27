package com.jiushuin.miniwindow.feature.sidebar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.jiushuin.miniwindow.R
import kotlin.math.min

/**
 * Minimal A-Z vertical quick-index bar for the floating all-apps picker.
 */
class AlphabetIndexBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val letters = ('A'..'Z').map { it.toString() }
    private val density = resources.displayMetrics.density
    private var accentColor = runCatching {
        ContextCompat.getColor(context, R.color.color_primary)
    }.getOrDefault(0xFF1A73E8.toInt())
    private var onAccentColor = Color.WHITE
    private var textIdleColor = 0xFF8A909A.toInt()
    private var textActiveColor = 0xFF5F6570.toInt()

    private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 10f * density
        color = textIdleColor
    }
    private val activePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }
    private val metrics = Paint.FontMetrics()
    private val pillRect = RectF()

    private var selectedIndex = -1
    private var isScrubbing = false
    private var onLetterSelected: ((String) -> Unit)? = null
    private var onScrubStateChanged: ((letter: String?, yFraction: Float) -> Unit)? = null

    fun applyPalette(accent: Int, onAccent: Int, textIdle: Int, textActive: Int) {
        accentColor = accent
        onAccentColor = onAccent
        textIdleColor = textIdle
        textActiveColor = textActive
        activePillPaint.color = accent
        invalidate()
    }

    fun setOnLetterSelectedListener(listener: (String) -> Unit) {
        onLetterSelected = listener
    }

    fun setOnScrubStateChangedListener(listener: (letter: String?, yFraction: Float) -> Unit) {
        onScrubStateChanged = listener
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availH <= 0f || width <= 0) return

        val stepH = availH / letters.size
        val cx = width / 2f
        val maxSize = min(width * 0.62f, stepH * 0.78f).coerceAtLeast(7f * density)
        letterPaint.textSize = maxSize
        letterPaint.getFontMetrics(metrics)
        val baselineOffset = -(metrics.ascent + metrics.descent) / 2f
        val pillRadius = min(width * 0.42f, stepH * 0.48f)

        for (i in letters.indices) {
            val cy = paddingTop + stepH * (i + 0.5f)
            if (isScrubbing && i == selectedIndex) {
                pillRect.set(cx - pillRadius, cy - pillRadius, cx + pillRadius, cy + pillRadius)
                canvas.drawRoundRect(pillRect, pillRadius, pillRadius, activePillPaint)
                letterPaint.color = onAccentColor
            } else {
                letterPaint.color = if (isScrubbing) textActiveColor else textIdleColor
            }
            canvas.drawText(letters[i], cx, cy + baselineOffset, letterPaint)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availH <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                isScrubbing = true
                val ratio = ((event.y - paddingTop) / availH).coerceIn(0f, 0.9999f)
                val idx = (ratio * letters.size).toInt().coerceIn(0, letters.lastIndex)
                val centerFraction = (idx + 0.5f) / letters.size
                if (idx != selectedIndex) {
                    selectedIndex = idx
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onLetterSelected?.invoke(letters[idx])
                    invalidate()
                }
                onScrubStateChanged?.invoke(letters[idx], centerFraction)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                isScrubbing = false
                selectedIndex = -1
                onScrubStateChanged?.invoke(null, 0f)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
