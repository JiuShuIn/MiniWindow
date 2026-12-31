package blur.compose

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import blur.compose.internal.rendering.BLUR_SKSL
import kotlin.math.abs
import kotlin.math.roundToInt

private fun ValueAnimator?.cancelAndClear(): ValueAnimator? {
    this?.let {
        it.removeAllListeners()
        it.removeAllUpdateListeners()
        it.cancel()
    }
    return null
}

/**
 * Shared timing and easing standards for floating overlay windows and view-layer blur transitions.
 */
object BlurOverlayMotion {
    const val ENTER_DURATION_MS = 240L
    const val EXIT_DURATION_MS = 175L
    const val QUICK_ENTER_DURATION_MS = 200L
    const val QUICK_EXIT_DURATION_MS = 140L
    const val DEFAULT_BLUR_BEHIND_DP = 28f

    fun enterInterpolator(): TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    fun exitInterpolator(): TimeInterpolator = PathInterpolator(0.3f, 0f, 0.2f, 1f)
}

/**
 * Synchronizes a floating overlay's window blur-behind radius, scrim opacity, and foreground
 * content transitions across enter and exit animations so blur never pops in or out abruptly.
 */
class BlurWindowBackdropController(
    private val scrimView: View,
    scrimColor: Int,
    private val maxBlurRadiusPx: Int,
    private val onBlurRadiusChanged: (Int) -> Unit,
    private val onProgress: ((Float) -> Unit)? = null
) {
    private val scrimRgb = scrimColor and 0x00FFFFFF
    private val scrimMaxAlpha = Color.alpha(scrimColor)
    private var progress = 0f
    private var lastBlurPx = -1
    private var animator: ValueAnimator? = null

    var isDismissing: Boolean = false
        private set

    fun applyImmediate(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        progress = clamped
        val alpha = (scrimMaxAlpha * clamped).roundToInt().coerceIn(0, 255)
        scrimView.setBackgroundColor((alpha shl 24) or scrimRgb)
        val blurPx = (maxBlurRadiusPx.coerceAtLeast(0) * clamped).roundToInt()
        if (blurPx != lastBlurPx) {
            lastBlurPx = blurPx
            onBlurRadiusChanged(blurPx)
        }
        onProgress?.invoke(clamped)
    }

    fun animateEnter(durationMs: Long = BlurOverlayMotion.ENTER_DURATION_MS) {
        cancel()
        applyImmediate(0f)
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceAtLeast(1L)
            interpolator = BlurOverlayMotion.enterInterpolator()
            addUpdateListener { anim ->
                applyImmediate(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                }
            })
            start()
        }
    }

    fun animateExit(
        durationMs: Long = BlurOverlayMotion.EXIT_DURATION_MS,
        onFinished: () -> Unit
    ) {
        if (isDismissing) return
        isDismissing = true
        val startProgress = progress.coerceIn(0f, 1f)
        animator = animator.cancelAndClear()
        if (startProgress <= 0.001f) {
            applyImmediate(0f)
            onFinished()
            return
        }
        val scaledDuration = (durationMs * startProgress).roundToInt().toLong().coerceAtLeast(80L)
        var completed = false
        animator = ValueAnimator.ofFloat(startProgress, 0f).apply {
            duration = scaledDuration
            interpolator = BlurOverlayMotion.exitInterpolator()
            addUpdateListener { anim ->
                applyImmediate(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                    if (!completed) {
                        completed = true
                        applyImmediate(0f)
                        onFinished()
                    }
                }
            })
            start()
        }
    }

    fun cancel() {
        animator = animator.cancelAndClear()
        isDismissing = false
    }

    companion object {
        /**
         * Returns whether cross-window background blur is enabled by the OS and not suppressed
         * by power-saving, reduced-transparency, or high-contrast accessibility settings.
         */
        fun isCrossWindowBlurAvailable(context: Context, windows: WindowManager): Boolean =
            BlurEnvironment.isCrossWindowBlurAvailable(context, windows)
    }
}

/**
 * Android View container that records its child hierarchy into a hardware [RenderNode]
 * so sibling [BlurGlassEdgeView] instances can render real-time Haze progressive blur over it.
 */
class BlurBackdropSourceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var sourceNodeObj: Any? = null
    private val receivers = mutableListOf<BlurGlassEdgeView>()
    private var checkedFrame = -1L
    private var liveAvailable = false

    internal var hasSourceFrame: Boolean = false
        private set

    internal fun sourceNodeOrNull(): RenderNode? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) sourceNodeObj as? RenderNode else null

    internal fun attachReceiver(view: BlurGlassEdgeView) {
        if (view !in receivers) {
            receivers += view
            if (receivers.size == 1) invalidate()
        }
    }

    internal fun detachReceiver(view: BlurGlassEdgeView) {
        if (receivers.remove(view) && receivers.isEmpty()) {
            releaseSource()
            invalidate()
        }
    }

    // Source and both edges share the same drawing time. Recheck the environment
    // on the next frame so a power-saving change never requires rebinding.
    internal fun liveBlurAvailable(): Boolean {
        val frame = drawingTime
        if (frame == 0L || frame != checkedFrame) {
            checkedFrame = frame
            liveAvailable = BlurEnvironment.isLiveViewBlurAvailable(context, liveBlur = true)
        }
        return liveAvailable
    }

    fun invalidateBackdrop() {
        if (receivers.isEmpty()) return
        invalidate()
        if (hasSourceFrame) invalidateReceivers()
    }

    private fun invalidateReceivers() {
        for (i in receivers.indices) {
            val receiver = receivers[i]
            if (receiver.visibility == View.VISIBLE && receiver.currentProgress > 0.01f) {
                receiver.invalidate()
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && receivers.isNotEmpty() &&
            canvas.isHardwareAccelerated &&
            width > 0 && height > 0 && liveBlurAvailable()
        ) {
            val node = sourceNodeObj as? RenderNode
                ?: RenderNode("BlurBackdropSource").also { sourceNodeObj = it }
            node.setPosition(0, 0, width, height)
            val recording = node.beginRecording(width, height)
            try {
                super.dispatchDraw(recording)
            } finally {
                node.endRecording()
            }
            canvas.drawRenderNode(node)
            hasSourceFrame = true
            invalidateReceivers()
        } else {
            if (canvas.isHardwareAccelerated && hasSourceFrame) {
                releaseSource()
                invalidateReceivers()
            }
            super.dispatchDraw(canvas)
        }
    }

    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (hasSourceFrame) invalidateReceivers()
    }

    private fun releaseSource() {
        hasSourceFrame = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (sourceNodeObj as? RenderNode)?.discardDisplayList()
        }
        sourceNodeObj = null
    }

    override fun onDetachedFromWindow() {
        // An edge can outlive its source when siblings are removed independently.
        while (receivers.isNotEmpty()) receivers.removeAt(receivers.lastIndex).unbind()
        releaseSource()
        checkedFrame = -1L
        super.onDetachedFromWindow()
    }
}

/**
 * Non-interactive sibling overlay that renders Haze's progressive SKSL blur over a
 * [BlurBackdropSourceView], with automatic fallback to smooth gradient fading.
 */
class BlurGlassEdgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class EffectKey(
        val scaledW: Int,
        val scaledH: Int,
        val top: Boolean,
        val baseColor: Int,
        val isDark: Boolean,
        val spec: BlurEdgeSpec
    )

    private var source: BlurBackdropSourceView? = null
    private var top: Boolean = true
    private var baseColor: Int = Color.WHITE
    private var isDark: Boolean = false
    private var spec: BlurEdgeSpec = BlurEdgePresets.OverlayTop

    internal var currentProgress: Float = 0f
        private set

    private var progressAnimator: ValueAnimator? = null
    private var effectNodeObj: Any? = null
    private var cachedKey: EffectKey? = null

    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cachedFallbackHeight: Int = -1
    private var cachedFallbackKey: Int = 0

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(
        source: BlurBackdropSourceView,
        top: Boolean,
        baseColor: Int,
        isDark: Boolean,
        spec: BlurEdgeSpec = if (top) BlurEdgePresets.OverlayTop else BlurEdgePresets.ListEdge,
        liveBlur: Boolean = true
    ) {
        val liveSource = source.takeIf { liveBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU }
        if (this.source !== liveSource) {
            this.source?.detachReceiver(this)
            releaseEffect()
            this.source = liveSource
        }
        liveSource?.attachReceiver(this)
        this.top = top
        this.baseColor = baseColor
        this.isDark = isDark
        this.spec = spec.copy(feather = spec.feather.coerceIn(0.05f, 1f))
        invalidateCaches()
        invalidate()
    }

    fun updateFeather(feather: Float) {
        val next = feather.coerceIn(0.05f, 1f)
        if (abs(next - spec.feather) > 0.005f) {
            spec = spec.copy(feather = next)
            invalidateCaches()
            invalidate()
        }
    }

    /** Adjusts this edge view's height and feather span from a sibling overlay header height. */
    fun syncWithHeaderHeight(headerHeightPx: Int) {
        if (headerHeightPx <= 0) return
        val (targetH, nextFeather) = BlurEdgePresets.dynamicHeaderMetrics(headerHeightPx, resources.displayMetrics.density)
        layoutParams?.let { lp ->
            if (lp.height != targetH) {
                lp.height = targetH
                layoutParams = lp
            }
        }
        updateFeather(nextFeather)
    }

    /** Aligns this list-edge view's height with the shared [BlurEdgePresets.ListEdgeHeight]. */
    fun applyListEdgeHeight() {
        val targetH = (BlurEdgePresets.ListEdgeHeight.value * resources.displayMetrics.density).roundToInt()
        layoutParams?.let { lp ->
            if (lp.height != targetH) {
                lp.height = targetH
                layoutParams = lp
            }
        }
    }

    private fun invalidateCaches() {
        cachedKey = null
        cachedFallbackHeight = -1
    }

    fun setProgress(value: Float) {
        cancelProgressAnimator()
        applyProgress(value)
    }

    fun animateProgress(target: Float, durationMs: Long = 160L) {
        cancelProgressAnimator()
        val end = target.coerceIn(0f, 1f)
        if (abs(end - currentProgress) <= 0.002f) {
            applyProgress(end)
            return
        }
        progressAnimator = ValueAnimator.ofFloat(currentProgress, end).apply {
            duration = durationMs.coerceAtLeast(1L)
            interpolator = BlurOverlayMotion.enterInterpolator()
            addUpdateListener { anim ->
                applyProgress(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (progressAnimator === animation) progressAnimator = null
                    applyProgress(end)
                }
            })
            start()
        }
    }

    private fun applyProgress(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (abs(next - currentProgress) > 0.002f || ((next == 0f || next == 1f) && next != currentProgress)) {
            currentProgress = next
            invalidate()
        }
    }

    private fun cancelProgressAnimator() {
        progressAnimator = progressAnimator.cancelAndClear()
    }

    fun unbind() {
        cancelProgressAnimator()
        source?.detachReceiver(this)
        source = null
        invalidateCaches()
        releaseEffect()
        invalidate()
    }

    private fun releaseEffect() {
        cachedKey = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (effectNodeObj as? RenderNode)?.discardDisplayList()
        }
        effectNodeObj = null
    }

    override fun onDraw(canvas: Canvas) {
        if (currentProgress <= 0.01f || width <= 0 || height <= 0) return
        val src = source
        if (src != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            canvas.isHardwareAccelerated &&
            src.liveBlurAvailable()
        ) {
            if (src.hasSourceFrame) {
                drawLiveHaze(canvas, src)
                return
            }
            // An edge may be the first view redrawn after leaving power save.
            src.invalidate()
        } else if (canvas.isHardwareAccelerated && effectNodeObj != null) {
            releaseEffect()
        }
        drawFallbackGradient(canvas)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawLiveHaze(canvas: Canvas, src: BlurBackdropSourceView) {
        val srcNode = src.sourceNodeOrNull() ?: return
        val node = effectNodeObj as? RenderNode
            ?: RenderNode("BlurGlassEdge").also { effectNodeObj = it }
        val scaleFactor = 0.5f
        val scaledW = (width * scaleFactor).roundToInt().coerceAtLeast(1)
        val scaledH = (height * scaleFactor).roundToInt().coerceAtLeast(1)
        val opaqueBg = baseColor or 0xFF000000.toInt()

        node.setPosition(0, 0, scaledW, scaledH)
        val recording = node.beginRecording(scaledW, scaledH)
        try {
            recording.drawColor(opaqueBg)
            recording.scale(scaleFactor, scaleFactor)
            recording.translate((src.left - this.left).toFloat(), (src.top - getTop()).toFloat())
            recording.drawRenderNode(srcNode)
        } finally {
            node.endRecording()
        }

        // bind() and updateFeather() invalidate the other material parameters.
        val previous = cachedKey
        if (previous == null || previous.scaledW != scaledW || previous.scaledH != scaledH) {
            val key = EffectKey(scaledW, scaledH, top, baseColor, isDark, spec)
            node.setRenderEffect(buildProgressiveEffect(key, scaleFactor))
            cachedKey = key
        }

        node.alpha = currentProgress
        canvas.save()
        canvas.scale(1f / scaleFactor, 1f / scaleFactor)
        canvas.drawRenderNode(node)
        canvas.restore()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun buildProgressiveEffect(key: EffectKey, scaleFactor: Float): AndroidRenderEffect {
        val w = key.scaledW.toFloat()
        val h = key.scaledH.toFloat()
        val edge = key.spec
        val progColors = BlurEdgeCurve.sampleArgb(BlurEdgeCurve.PROGRESSIVE_STOPS, Color.MAGENTA) { x ->
            BlurEdgeCurve.intensity(x, key.top, edge.feather, edge.fadeToSolid)
        }
        val progressiveShader = LinearGradient(0f, 0f, 0f, h, progColors, null, Shader.TileMode.CLAMP)

        val blurRadiusPx = (edge.material.blurRadius.value * resources.displayMetrics.density * scaleFactor)
            .coerceIn(0f, 145f)

        fun blurPass(vertical: Boolean): AndroidRenderEffect {
            val shader = RuntimeShader(BLUR_SKSL).apply {
                setFloatUniform("blurRadius", blurRadiusPx)
                setIntUniform("direction", if (vertical) 1 else 0)
                setFloatUniform("crop", 0f, 0f, w, h)
                setInputShader("mask", progressiveShader)
            }
            return AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        }

        val blurred = AndroidRenderEffect.createChainEffect(
            blurPass(vertical = true),
            blurPass(vertical = false)
        )

        val tintAlpha = when {
            edge.fadeToSolid -> 1f
            key.isDark -> edge.material.darkAlpha
            else -> edge.material.lightAlpha
        }
        val tintColor = BlurEdgeCurve.sampleArgb(1, key.baseColor) { tintAlpha }[0]
        val tintLayer = AndroidRenderEffect.createColorFilterEffect(
            BlendModeColorFilter(tintColor, BlendMode.SRC_IN),
            AndroidRenderEffect.createShaderEffect(progressiveShader)
        )
        val tinted = AndroidRenderEffect.createBlendModeEffect(blurred, tintLayer, BlendMode.SRC_OVER)

        val maskColors = BlurEdgeCurve.sampleArgb(BlurEdgeCurve.MASK_STOPS, Color.BLACK) { x ->
            BlurEdgeCurve.maskAlpha(x, key.top, edge.feather, edge.fadeToSolid)
        }
        val edgeMaskShader = LinearGradient(0f, 0f, 0f, h, maskColors, null, Shader.TileMode.CLAMP)
        return AndroidRenderEffect.createBlendModeEffect(
            tinted,
            AndroidRenderEffect.createShaderEffect(edgeMaskShader),
            BlendMode.DST_IN
        )
    }

    private fun drawFallbackGradient(canvas: Canvas) {
        val stateHash = (((baseColor * 31 + (if (top) 1 else 0)) * 31 +
            (if (spec.fadeToSolid) 1 else 0)) * 31 + (spec.feather * 1000f).roundToInt())
        if (cachedFallbackHeight != height || cachedFallbackKey != stateHash) {
            val h = height.toFloat()
            val colors = BlurEdgeCurve.sampleArgb(BlurEdgeCurve.FALLBACK_STOPS, baseColor) { x ->
                BlurEdgeCurve.fallbackAlpha(x, top, spec.feather, spec.fadeToSolid)
            }
            fallbackPaint.shader = LinearGradient(0f, 0f, 0f, h, colors, null, Shader.TileMode.CLAMP)
            cachedFallbackHeight = height
            cachedFallbackKey = stateHash
        }
        fallbackPaint.alpha = (currentProgress * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackPaint)
    }

    override fun onDetachedFromWindow() {
        unbind()
        super.onDetachedFromWindow()
    }
}
