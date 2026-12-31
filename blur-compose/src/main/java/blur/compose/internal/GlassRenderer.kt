@file:OptIn(blur.compose.internal.rendering.ExperimentalGlassApi::class)

package blur.compose

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import blur.compose.internal.rendering.*
import kotlin.math.pow

private class GlassBuffer : BlurBackdropState {
    val layer = GlassState()
}

private val ownedAreas: (GlassArea) -> Boolean = { true }

@Composable
internal fun rememberBlurRenderer(): BlurBackdropState = remember { GlassBuffer() }

internal fun Modifier.recordBlurContent(state: BlurBackdropState): Modifier =
    glassSource((state as GlassBuffer).layer)

@Composable
internal fun RenderBlurGlass(
    state: BlurBackdropState,
    top: Boolean,
    progress: () -> Float,
    modifier: Modifier,
    base: Color,
    spec: BlurEdgeSpec,
    fade: Brush,
    scrollKey: () -> Long = { 0L }
) {
    val test = Build.FINGERPRINT.contains("robolectric", ignoreCase = true)
    val opacity = when {
        spec.fadeToSolid -> 1f
        BlurColors.surfaces.isDark -> spec.material.darkAlpha
        else -> spec.material.lightAlpha
    }
    val tint = remember(base, opacity) { listOf(GlassTint(base.copy(alpha = opacity))) }
    val fallback = remember(fade) { GlassTint(fade) }
    val gradient = remember(top, spec.feather, spec.fadeToSolid) {
        GlassProgressive.verticalGradient(
            easing = Easing { x -> BlurEdgeCurve.intensity(x, top, spec.feather, spec.fadeToSolid) },
            startIntensity = 0f,
            endIntensity = 1f,
            preferPerformance = true
        )
    }
    val edgeMask = remember(top, spec.feather, spec.fadeToSolid) {
        Brush.verticalGradient(
            colors = BlurEdgeCurve.sample(BlurEdgeCurve.MASK_STOPS) { x ->
                Color.Black.copy(alpha = BlurEdgeCurve.maskAlpha(x, top, spec.feather, spec.fadeToSolid))
            }
        )
    }
    Box(modifier.glassEffect((state as GlassBuffer).layer) {
        blurEnabled = true
        blurRadius = spec.material.blurRadius
        alpha = progress().coerceIn(0f, 1f)
        redrawKey = scrollKey()
        noiseFactor = 0f
        backgroundColor = base.copy(alpha = 1f)
        tints = tint
        fallbackTint = fallback
        canDrawArea = ownedAreas
        inputScale = if (test) GlassInputScale.None else GlassInputScale.Auto
        mask = if (test) fade else edgeMask
        progressive = if (test) null else gradient
    })
}

/**
 * Shared C2-continuous quintic easing and stop generators for progressive blur,
 * edge alpha masks, and gradient fallbacks across Compose and Android View layers.
 */
internal object BlurEdgeCurve {
    const val PROGRESSIVE_STOPS = 48
    const val MASK_STOPS = 32
    const val FALLBACK_STOPS = 24
    const val FADE_TO_SOLID_MARGIN = 0.06f

    /** Perlin quintic smootherstep: zero 1st and 2nd derivatives at both endpoints. */
    fun smootherstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * x * (x * (x * 6f - 15f) + 10f)
    }

    /**
     * Progressive blur & tint intensity at normalized vertical coordinate x in [0, 1]
     * (0 = top of edge box, 1 = bottom of edge box).
     */
    fun intensity(x: Float, top: Boolean, feather: Float, fadeToSolid: Boolean): Float {
        val f = feather.coerceIn(0.05f, 1f)
        val solidMargin = if (fadeToSolid) FADE_TO_SOLID_MARGIN else 0f
        val activeSpan = (f - solidMargin).coerceAtLeast(0.05f)
        val inward = if (top) {
            ((1f - x) / activeSpan).coerceIn(0f, 1f)
        } else {
            (x / activeSpan).coerceIn(0f, 1f)
        }
        return smootherstep(inward).pow(1.12f)
    }

    /**
     * Smooth C2 alpha mask for compositing the downsampled blur layer over sharp content
     * without piecewise-linear Mach bands or mid-band double exposure.
     */
    fun maskAlpha(x: Float, top: Boolean, feather: Float, fadeToSolid: Boolean): Float {
        val f = feather.coerceIn(0.05f, 1f)
        val maskRatio = if (fadeToSolid) 0.50f else 0.38f
        val maskSpan = (f * maskRatio).coerceIn(0.08f, 1f)
        val inward = if (top) {
            ((1f - x) / maskSpan).coerceIn(0f, 1f)
        } else {
            (x / maskSpan).coerceIn(0f, 1f)
        }
        return smootherstep(inward)
    }

    /** Smooth C2 opacity curve for non-blur gradient fallbacks. */
    fun fallbackAlpha(x: Float, top: Boolean, feather: Float, fadeToSolid: Boolean): Float {
        if (fadeToSolid) {
            return intensity(x, top, feather, fadeToSolid = true)
        }
        val f = feather.coerceIn(0.05f, 1f)
        val span = (f * 0.78f).coerceAtLeast(0.08f)
        val inward = if (top) {
            ((1f - x) / span).coerceIn(0f, 1f)
        } else {
            (x / span).coerceIn(0f, 1f)
        }
        return smootherstep(inward)
    }

    inline fun <T> sample(count: Int, block: (Float) -> T): List<T> {
        val denom = (count - 1).coerceAtLeast(1).toFloat()
        return List(count) { i -> block(i / denom) }
    }

    inline fun sampleArgb(count: Int, color: Int, alphaAt: (Float) -> Float): IntArray {
        val denom = (count - 1).coerceAtLeast(1).toFloat()
        val rgb = color and 0x00FFFFFF
        return IntArray(count) { i ->
            val a = (alphaAt(i / denom).coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            rgb or (a shl 24)
        }
    }
}

/**
 * Shared system capability and accessibility fallback checks for both Compose
 * and Android View glass rendering paths.
 */
internal object BlurEnvironment {
    fun isPowerSaveMode(context: Context): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }.getOrDefault(false)

    fun isReducedTransparency(context: Context): Boolean {
        val cr = context.contentResolver
        val reduce = runCatching {
            Settings.Global.getInt(cr, "accessibility_reduce_transparency", 0) == 1
        }.getOrDefault(false)
        val highContrast = runCatching {
            Settings.Secure.getInt(cr, "accessibility_high_text_contrast_enabled", 0) == 1
        }.getOrDefault(false)
        return reduce || highContrast
    }

    fun resolveFallbackMode(context: Context): BlurFallbackMode = when {
        isReducedTransparency(context) -> BlurFallbackMode.SOLID_REDUCED_TRANSPARENCY
        isPowerSaveMode(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.S ->
            BlurFallbackMode.POWER_SAVE_GRADIENT
        else -> BlurFallbackMode.LIQUID_GLASS
    }

    fun isLiveViewBlurAvailable(context: Context, liveBlur: Boolean): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            liveBlur &&
            !isPowerSaveMode(context) &&
            !isReducedTransparency(context)

    fun isCrossWindowBlurAvailable(context: Context, windows: WindowManager): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val crossBlur = runCatching { windows.isCrossWindowBlurEnabled }.getOrDefault(false)
        return crossBlur && !isPowerSaveMode(context) && !isReducedTransparency(context)
    }
}
