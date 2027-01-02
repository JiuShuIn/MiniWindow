package com.jiushuin.miniwindow.feature.sidebar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.icu.text.AlphabeticIndex
import android.icu.text.Collator
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jiushuin.miniwindow.R
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

private val letters = Array(26) { ('A' + it).toString() }

/** Native ICU supplies pinyin buckets, including contextual labels for non-Latin names. */
internal class LetterIndex<T>(items: List<T>, label: (T) -> String) {
    private companion object {
        val index by lazy {
            AlphabeticIndex<String>(Locale.SIMPLIFIED_CHINESE)
                .addLabels(Locale.ENGLISH).buildImmutableIndex()
        }
        val order by lazy { Collator.getInstance(Locale.SIMPLIFIED_CHINESE).freeze() }
    }

    private val offsets = IntArray(letters.size) { -1 }
    private var unindexedStart = items.size
    val rows: List<T>

    init {
        val buckets = Array(27) { mutableListOf<Pair<String,T>>() }
        for (item in items) {
            val name = label(item).trimStart()
            val bucket = index.getBucket(index.getBucketIndex(name))
            val key = bucket?.label?.uppercase(Locale.ROOT)?.singleOrNull()
            val slot = if (key != null && key in 'A'..'Z') key - 'A' else 26
            buckets[slot] += name to item
        }
        rows = buildList(items.size) {
            for ((slot, members) in buckets.withIndex()) {
                if (members.isEmpty()) continue
                if (slot < offsets.size) offsets[slot] = size else unindexedStart = size
                members.sortWith { a, b -> order.compare(a.first, b.first) }
                members.forEach { add(it.second) }
            }
        }
    }

    fun position(letter: String): Int {
        val key = letter.singleOrNull()?.uppercaseChar() ?: return -1
        return offsets.getOrNull(key - 'A') ?: -1
    }

    fun availableMask(): BooleanArray = BooleanArray(26) { offsets[it] >= 0 }

    fun letterAt(position: Int): String? {
        if (position < 0 || position >= unindexedStart) return null
        for (slot in offsets.lastIndex downTo 0) {
            if (offsets[slot] in 0..position) return letters[slot]
        }
        return null
    }
}

/** Owns index scrolling and bubble feedback for one all-apps grid. */
internal class AppAlphabetIndex(
    content: View,
    colors: SidebarPalette,
    private val items: RecyclerView,
    private val grid: GridLayoutManager,
    private val onScroll: () -> Unit,
) : RecyclerView.OnScrollListener() {
    private val density = content.resources.displayMetrics.density
    private val indexBar = content.findViewById<AlphabetIndexBarView>(R.id.picker_index_bar).apply {
        applyPalette(
            accent = colors.accent,
            onAccent = colors.onAccent,
            textIdle = colors.textSecondary,
            textActive = colors.textPrimary,
            trackIdle = colors.indexTrack,
            trackActive = colors.indexTrackActive,
        )
    }
    private val scrubBubble = content.findViewById<TextView>(R.id.picker_scrub_bubble).apply {
        background = roundedBackground(colors.accent, 26f * density)
        setTextColor(colors.onAccent)
        elevation = 10f * density
        outlineAmbientShadowColor = colors.shadowSpot
        outlineSpotShadowColor = colors.shadowSpot
        alpha = 0f
        scaleX = 0.85f
        scaleY = 0.85f
    }
    private val bubbleHeight = (52f * density).roundToInt()
    private var bubbleShown = false
    private var index: LetterIndex<*>? = null

    fun alignTop(padding: Int) {
        val params = indexBar.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.topMargin == padding) return
        params.topMargin = padding
        indexBar.layoutParams = params
    }

    fun bind(letters: LetterIndex<*>) {
        index = letters
        indexBar.setAvailableLetters(letters.availableMask())
        items.addOnScrollListener(this)
        indexBar.setOnLetterSelectedListener { letter ->
            val position = letters.position(letter)
            if (position >= 0) {
                grid.scrollToPositionWithOffset(position, 0)
                items.post {
                    if (index === letters && indexBar.visibility == View.VISIBLE) {
                        onScroll()
                        indexBar.setActiveLetter(letter)
                    }
                }
            }
        }
        indexBar.setOnScrubStateChangedListener { letter, fraction ->
            if (letter != null) {
                scrubBubble.text = letter
                val center = (indexBar.height.coerceAtLeast(1) * fraction).roundToInt()
                val top = indexBar.top
                val maxTop = (indexBar.bottom - bubbleHeight).coerceAtLeast(top)
                scrubBubble.translationY = (top + center - bubbleHeight / 2).coerceIn(top, maxTop).toFloat()
            }
            setBubbleVisible(letter != null)
        }
    }

    fun unbind() {
        index = null
        items.removeOnScrollListener(this)
        indexBar.setOnLetterSelectedListener(null)
        indexBar.setOnScrubStateChangedListener(null)
        scrubBubble.animate().cancel()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
        onScroll()
        syncActiveLetter()
    }

    fun syncActiveLetter() {
        if (indexBar.visibility == View.VISIBLE) {
            indexBar.setActiveLetter(index?.letterAt(grid.findFirstVisibleItemPosition()))
        }
    }

    fun setFiltering(filtering: Boolean) {
        indexBar.visibility = if (filtering) View.GONE else View.VISIBLE
        if (filtering) setBubbleVisible(false)
    }

    private fun setBubbleVisible(visible: Boolean) {
        if (visible == bubbleShown) return
        bubbleShown = visible
        scrubBubble.animate().cancel()
        if (visible) scrubBubble.visibility = View.VISIBLE
        val scale = if (visible) 1f else 0.85f
        scrubBubble.animate()
            .alpha(if (visible) 1f else 0f)
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(if (visible) 130L else 110L)
            .setInterpolator(SidebarPalette.EASE_EXPRESSIVE)
            .withEndAction {
                if (!bubbleShown) scrubBubble.visibility = View.GONE
            }
            .start()
    }
}

/**
 * Minimal A-Z vertical quick-index bar for the floating all-apps picker.
 */
class AlphabetIndexBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private var accentColor = runCatching {
        ContextCompat.getColor(context, R.color.color_primary)
    }.getOrDefault(0xFF1A73E8.toInt())
    private var onAccentColor = Color.WHITE
    private var textIdleColor = 0xFF8A909A.toInt()
    private var textActiveColor = 0xFF5F6570.toInt()
    private var trackIdleColor = Color.TRANSPARENT
    private var trackActiveColor = Color.TRANSPARENT

    private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = runCatching {
            Typeface.create(context.resources.getFont(R.font.google_sans_family), 500, false)
        }.getOrElse {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        textSize = 10f * density
        color = textIdleColor
    }
    private val activePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = trackIdleColor
    }
    private val metrics = Paint.FontMetrics()
    private val pillRect = RectF()
    private val trackRect = RectF()

    private var availableLetters: BooleanArray? = null
    private var activeIndex = -1
    private var selectedIndex = -1
    private var isScrubbing = false
    private var onLetterSelected: ((String) -> Unit)? = null
    private var onScrubStateChanged: ((letter: String?, yFraction: Float) -> Unit)? = null

    fun applyPalette(
        accent: Int,
        onAccent: Int,
        textIdle: Int,
        textActive: Int,
        trackIdle: Int = Color.TRANSPARENT,
        trackActive: Int = Color.TRANSPARENT,
    ) {
        accentColor = accent
        onAccentColor = onAccent
        textIdleColor = textIdle
        textActiveColor = textActive
        trackIdleColor = trackIdle
        trackActiveColor = trackActive
        activePillPaint.color = accent
        invalidate()
    }

    fun setAvailableLetters(mask: BooleanArray) {
        availableLetters = mask.copyOf()
        invalidate()
    }

    fun setActiveLetter(letter: String?) {
        val next = letter?.singleOrNull()?.uppercaseChar()?.let { ch ->
            if (ch in 'A'..'Z') ch - 'A' else -1
        } ?: -1
        if (next != activeIndex) {
            activeIndex = next
            invalidate()
        }
    }

    fun setOnLetterSelectedListener(listener: ((String) -> Unit)?) {
        onLetterSelected = listener
    }

    fun setOnScrubStateChangedListener(listener: ((letter: String?, yFraction: Float) -> Unit)?) {
        onScrubStateChanged = listener
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availH <= 0f || width <= 0) return

        val stepH = availH / letters.size
        val cx = width / 2f
        val railHalfW = min(width * 0.44f, 9f * density)
        val railTop = (paddingTop - 4f * density).coerceAtLeast(0f)
        val railBottom = (height - paddingBottom + 4f * density).coerceAtMost(height.toFloat())
        trackPaint.color = if (isScrubbing) trackActiveColor else trackIdleColor
        if (Color.alpha(trackPaint.color) > 0) {
            trackRect.set(cx - railHalfW, railTop, cx + railHalfW, railBottom)
            canvas.drawRoundRect(trackRect, railHalfW, railHalfW, trackPaint)
        }

        val maxSize = min(width * 0.56f, stepH * 0.76f).coerceAtLeast(7f * density)
        letterPaint.textSize = maxSize
        letterPaint.getFontMetrics(metrics)
        val baselineOffset = -(metrics.ascent + metrics.descent) / 2f
        val pillRadius = min(railHalfW * 0.92f, stepH * 0.48f)

        for (i in letters.indices) {
            val cy = paddingTop + stepH * (i + 0.5f)
            val available = availableLetters?.getOrNull(i) ?: true
            when {
                isScrubbing && i == selectedIndex -> {
                    pillRect.set(cx - pillRadius, cy - pillRadius, cx + pillRadius, cy + pillRadius)
                    canvas.drawRoundRect(pillRect, pillRadius, pillRadius, activePillPaint)
                    letterPaint.color = onAccentColor
                }
                !isScrubbing && i == activeIndex && available -> {
                    letterPaint.color = accentColor
                }
                else -> {
                    val base = if (isScrubbing) textActiveColor else textIdleColor
                    letterPaint.color = if (available) {
                        base
                    } else {
                        SidebarPalette.withAlpha(base, (Color.alpha(base) / 255f) * 0.28f)
                    }
                }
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
                    onScrubStateChanged?.invoke(letters[idx], centerFraction)
                    invalidate()
                }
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
