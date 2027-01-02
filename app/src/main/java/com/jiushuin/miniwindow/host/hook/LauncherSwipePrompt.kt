package com.jiushuin.miniwindow.host.hook

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import com.jiushuin.miniwindow.host.runtime.HostStrings
import com.jiushuin.miniwindow.platform.systemDimenPx
import kotlin.math.abs
import kotlin.math.roundToInt

/** Owns at most one small, non-interactive launcher overlay. */
internal class LauncherSwipePrompt(private val recentsFor: (Any) -> View?) {
    private companion object {
        const val PROMPT_WIDTH_DP = 220f
        const val PROMPT_HEIGHT_DP = 116f
        const val TYPE_NAVIGATION_BAR_PANEL = 2024
        const val PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000
        const val RETIRE_DELAY_MS = 480L
        val privateFlags = runCatching { WindowManager.LayoutParams::class.java.getField("privateFlags") }.getOrNull()
    }

    private class Layer(val view: PromptView, val remove: () -> Unit) {
        val configuration = Configuration(view.resources.configuration)
    }
    private val main = Handler(Looper.getMainLooper())
    private var attached: Layer? = null
    private var parked: Layer? = null
    private val retire = Runnable {
        val old = parked ?: return@Runnable
        parked = null
        runCatching(old.remove).onFailure { HostLog.w("Prompt detach failed", it) }
    }
    private var preferredType = TYPE_NAVIGATION_BAR_PANEL
    private var fadingOut = false
    val visible get() = attached != null
    val current get() = attached?.view

    fun show(handler: Any): PromptView? {
        val layer = attached ?: run {
            val recents = recentsFor(handler) ?: return null
            val old = parked
            if (old != null) main.removeCallbacks(retire)
            if (old != null && old.view.isAttachedToWindow && old.view.context === recents.context &&
                old.configuration == recents.resources.configuration &&
                (old.view.parent !is ViewGroup || old.view.parent === recents.parent)
            ) {
                parked = null
                old
            } else {
                if (old != null) retire.run()
                runCatching { attach(recents) }.getOrNull() ?: return null
            }
        }
        if (attached == null || fadingOut) {
            attached = layer
            fadingOut = false
            val view = layer.view
            view.refreshLabels()
            view.animate().cancel()
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(110L)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        return layer.view
    }

    fun hide(immediate: Boolean, shrink: Boolean = false) {
        val layer = attached ?: return
        if (immediate) return release(layer)
        if (fadingOut) return
        fadingOut = true
        val anim = layer.view.animate()
        anim.cancel()
        if (shrink) anim.scaleX(0.84f).scaleY(0.84f)
        anim.alpha(0f).setDuration(95L).setInterpolator(DecelerateInterpolator())
            .withEndAction { if (fadingOut) release(layer) }
            .start()
    }

    private fun release(layer: Layer) {
        if (attached !== layer) return
        attached = null
        fadingOut = false
        layer.view.animate().cancel()
        layer.view.resetForReuse()
        // Do not synchronously remove a WMS window in the middle of Quickstep's
        // spring. A second swipe can reuse the same layer before the timeout.
        parked = layer
        main.postDelayed(retire, RETIRE_DELAY_MS)
    }

    private fun buildOverlayParams(type: Int, context: Context, statusBarH: Int): WindowManager.LayoutParams {
        val dp = context.resources.displayMetrics.density
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        return WindowManager.LayoutParams(
            (PROMPT_WIDTH_DP * dp).roundToInt(),
            (PROMPT_HEIGHT_DP * dp).roundToInt(),
            type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = statusBarH + (4f * dp).roundToInt()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            runCatching {
                privateFlags?.let { it.setInt(this, it.getInt(this) or PRIVATE_FLAG_TRUSTED_OVERLAY) }
            }
            title = "MiniWindowSwipePrompt"
        }
    }

    /** Keep at most one prompt and no launcher activity after dismissal. */
    private fun attach(recents: View): Layer? {
        val context = recents.context
        val bar = context.systemDimenPx("status_bar_height", 32f)
        val view = PromptView(context).apply {
            alpha = 0f
            scaleX = 0.90f
            scaleY = 0.90f
        }
        val wm = context.getSystemService(WindowManager::class.java)
        if (wm != null) {
            val other = if (preferredType == TYPE_NAVIGATION_BAR_PANEL) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else TYPE_NAVIGATION_BAR_PANEL
            for (type in intArrayOf(preferredType, other)) {
                if (runCatching { wm.addView(view, buildOverlayParams(type, context, bar)) }.isSuccess) {
                    preferredType = type
                    return Layer(view) { wm.removeViewImmediate(view) }
                }
            }
        }
        val parent = recents.parent as? ViewGroup ?: return null
        val dp = context.resources.displayMetrics.density
        val width = (PROMPT_WIDTH_DP * dp).roundToInt()
        val height = (PROMPT_HEIGHT_DP * dp).roundToInt()
        val lp = if (parent is FrameLayout) {
            FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = bar + (4f * dp).roundToInt()
            }
        } else ViewGroup.LayoutParams(width, height)
        parent.addView(view, lp)
        view.elevation = 24f * dp
        view.bringToFront()
        return Layer(view) { parent.removeView(view) }
    }

    /**
     * Compact non-touchable overlay drawing the domestic-ROM-style floating icon pod
     * in a small top-centered window (minimal overdraw, zero per-frame allocations).
     */
    internal class PromptView(
        context: Context
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val overshoot = OvershootInterpolator(2.2f)
        private val decelerate = DecelerateInterpolator()

        private val podSize = 52f * density
        private val podHalf = podSize / 2f

        private val podPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6181B22.toInt()
            style = Paint.Style.FILL
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3AFFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 1.0f * density
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x003D8BFF
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * density
        }
        private val phonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }
        private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x24FFFFFF
            style = Paint.Style.FILL
        }
        private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF2FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.7f * density
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF2FFFFFF.toInt()
            style = Paint.Style.FILL
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE0181B22.toInt()
            style = Paint.Style.FILL
        }
        private val badgeAccentDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3D8BFF.toInt()
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
            textAlign = Paint.Align.CENTER
            color = 0xB8FFFFFF.toInt()
        }

        // Origin-centered reusable geometry (GPU-native drawRoundRect/drawArc, zero allocations per frame)
        private val ringHalf = podHalf + 2.6f * density
        private val ringRectLocal = RectF(-ringHalf, -ringHalf, ringHalf, ringHalf)
        private val iconRectLocal = RectF()
        private val badgeRect = RectF()

        private var parallaxX = 0f
        private var pullFraction = 0f
        private var isArmed = false
        private var podScale = 1f
        private var pulseProgress = 0f
        private var pulseAnimator: ValueAnimator? = null
        private var bounceAnimator: ValueAnimator? = null

        private var labelPull = HostStrings.swipePull(context)
        private var labelArmed = HostStrings.swipeArmed(context)
        private var labelPullWidth = textPaint.measureText(labelPull)
        private var labelArmedWidth = textPaint.measureText(labelArmed)
        private val textBaselineOffset = -(textPaint.fontMetrics.ascent + textPaint.fontMetrics.descent) / 2f

        fun refreshLabels() {
            val nextPull = HostStrings.swipePull(context)
            val nextArmed = HostStrings.swipeArmed(context)
            if (nextPull != labelPull || nextArmed != labelArmed) {
                labelPull = nextPull
                labelArmed = nextArmed
                labelPullWidth = textPaint.measureText(nextPull)
                labelArmedWidth = textPaint.measureText(nextArmed)
                invalidate()
            }
        }

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        private fun currentPodCx(): Float = width / 2f + parallaxX
        private fun currentPodCy(): Float = 38f * density + 10f * density * pullFraction

        fun updateState(offsetX: Float, fraction: Float, armed: Boolean) {
            val clamped = fraction.coerceIn(0f, 1f)
            val armedChanged = armed != isArmed
            if (!armedChanged && abs(offsetX - parallaxX) < 0.25f && abs(clamped - pullFraction) < 0.005f) {
                return
            }
            parallaxX = offsetX
            pullFraction = clamped
            if (armedChanged) {
                isArmed = armed
                if (armed) {
                    startArmPulse()
                } else {
                    cancelAnimations()
                    podScale = 1f
                    pulseProgress = 0f
                }
            }
            invalidate()
        }

        fun resetForReuse() {
            cancelAnimations()
            alpha = 0f
            scaleX = .9f
            scaleY = .9f
            isArmed = false
            podScale = 1f
            pulseProgress = 0f
            pullFraction = 0f
            parallaxX = 0f
            invalidate()
        }

        private fun cancelAnimations() {
            pulseAnimator?.cancel()
            pulseAnimator = null
            bounceAnimator?.cancel()
            bounceAnimator = null
        }

        private fun startArmPulse() {
            pulseAnimator?.cancel()
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 280L
                interpolator = decelerate
                addUpdateListener {
                    pulseProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            bounceAnimator?.cancel()
            bounceAnimator = ValueAnimator.ofFloat(1.0f, 1.14f, 1.03f).apply {
                duration = 240L
                interpolator = overshoot
                addUpdateListener {
                    podScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            cancelAnimations()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = currentPodCx()
            val cy = currentPodCy()

            // Expanding glow pulse ring when armed
            if (pulseProgress > 0f && pulseProgress < 1f) {
                val glowRadius = podHalf + 9f * density * pulseProgress
                val alpha = ((1f - pulseProgress) * 0x70).toInt().coerceIn(0, 255)
                glowPaint.color = (alpha shl 24) or 0x003D8BFF
                canvas.drawCircle(cx, cy, glowRadius, glowPaint)
            }

            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(podScale, podScale)

            // Frosted circular pod + rim
            canvas.drawCircle(0f, 0f, podHalf, podPaint)
            rimPaint.color = if (isArmed) 0xFF3D8BFF.toInt() else 0x3AFFFFFF
            canvas.drawCircle(0f, 0f, podHalf, rimPaint)

            // GPU-native concentric progress arc (zero CPU path tessellation)
            if (pullFraction > 0.01f) {
                ringPaint.color = lerpArgb(
                    0x99FFFFFF.toInt(),
                    0xFF3D8BFF.toInt(),
                    if (isArmed) 1f else pullFraction
                )
                canvas.drawArc(ringRectLocal, -90f, 360f * pullFraction, false, ringPaint)
            }

            drawPodGlyph(canvas)
            canvas.restore()

            // Compact badge cleanly below the pod
            if (isArmed || pullFraction > 0.25f) {
                drawStatusBadge(canvas, cx, cy + 43f * density)
            }
        }

        private fun drawPodGlyph(canvas: Canvas) {
            phonePaint.color = 0x66FFFFFF
            val phoneHalfW = 9.5f * density
            val phoneHalfH = 12f * density
            iconRectLocal.set(-phoneHalfW, -phoneHalfH, phoneHalfW, phoneHalfH)
            canvas.drawRoundRect(iconRectLocal, 4f * density, 4f * density, phonePaint)

            val shift = (1f - pullFraction) * 3.5f * density
            val cardScale = 0.84f + 0.21f * pullFraction
            val cardHalfW = 6f * density
            val cardHalfH = 7.5f * density

            canvas.save()
            canvas.translate(shift, shift)
            canvas.scale(cardScale, cardScale)
            iconRectLocal.set(-cardHalfW, -cardHalfH, cardHalfW, cardHalfH)
            cardFillPaint.color = lerpArgb(0x24FFFFFF, 0x403D8BFF, if (isArmed) 1f else pullFraction * 0.5f)
            cardStrokePaint.color = lerpArgb(0xF2FFFFFF.toInt(), 0xFF6EA8FF.toInt(), if (isArmed) 1f else pullFraction * 0.4f)
            canvas.drawRoundRect(iconRectLocal, 3.2f * density, 3.2f * density, cardFillPaint)
            canvas.drawRoundRect(iconRectLocal, 3.2f * density, 3.2f * density, cardStrokePaint)

            dotPaint.color = cardStrokePaint.color
            val dotY = -cardHalfH + 3.0f * density
            val dotR = 0.85f * density
            canvas.drawCircle(-2.3f * density, dotY, dotR, dotPaint)
            canvas.drawCircle(0f, dotY, dotR, dotPaint)
            canvas.drawCircle(2.3f * density, dotY, dotR, dotPaint)
            canvas.restore()
        }

        private fun drawStatusBadge(canvas: Canvas, cx: Float, badgeCy: Float) {
            val label = if (isArmed) labelArmed else labelPull
            val textW = if (isArmed) labelArmedWidth else labelPullWidth
            val dotExtra = if (isArmed) 8.5f * density else 0f
            val badgeW = textW + dotExtra + 14f * density
            val badgeH = 18f * density
            badgeRect.set(cx - badgeW / 2f, badgeCy - badgeH / 2f, cx + badgeW / 2f, badgeCy + badgeH / 2f)
            badgeBgPaint.color = if (isArmed) 0xE8181B22.toInt() else 0xB8181B22.toInt()
            canvas.drawRoundRect(badgeRect, badgeH / 2f, badgeH / 2f, badgeBgPaint)

            val baseline = badgeCy + textBaselineOffset
            if (isArmed) {
                val dotCx = cx - (textW + dotExtra) / 2f + 2.5f * density
                badgeAccentDotPaint.color = 0xFF3D8BFF.toInt()
                canvas.drawCircle(dotCx, badgeCy, 2.2f * density, badgeAccentDotPaint)
                textPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawText(label, cx + dotExtra / 2f, baseline, textPaint)
            } else {
                textPaint.color = 0xB8FFFFFF.toInt()
                canvas.drawText(label, cx, baseline, textPaint)
            }
        }

        private fun lerpArgb(start: Int, end: Int, t: Float): Int {
            val f = t.coerceIn(0f, 1f)
            val sa = (start ushr 24) and 0xFF
            val sr = (start ushr 16) and 0xFF
            val sg = (start ushr 8) and 0xFF
            val sb = start and 0xFF
            val ea = (end ushr 24) and 0xFF
            val er = (end ushr 16) and 0xFF
            val eg = (end ushr 8) and 0xFF
            val eb = end and 0xFF
            val a = (sa + ((ea - sa) * f).toInt()).coerceIn(0, 255)
            val r = (sr + ((er - sr) * f).toInt()).coerceIn(0, 255)
            val g = (sg + ((eg - sg) * f).toInt()).coerceIn(0, 255)
            val b = (sb + ((eb - sb) * f).toInt()).coerceIn(0, 255)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
