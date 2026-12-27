@file:OptIn(blur.compose.internal.rendering.ExperimentalGlassApi::class)

package blur.compose

import android.os.Build
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import blur.compose.internal.rendering.*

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
    state: BlurBackdropState, top: Boolean, progress: () -> Float, modifier: Modifier,
    base: Color, feather: Float, material: BlurMaterialThickness, fade: Brush
) {
    val test = Build.FINGERPRINT.contains("robolectric", ignoreCase = true)
    val opacity = if (BlurColors.surfaces.isDark) material.darkAlpha else material.lightAlpha
    val tint = remember(base, opacity) { listOf(GlassTint(base.copy(alpha = opacity))) }
    val fallback = remember(fade) { GlassTint(fade) }
    val gradient = remember(top, feather) {
        GlassProgressive.verticalGradient(
            easing = Easing { x ->
                if (top) ((x - 1f + feather) / feather).coerceIn(0f, 1f)
                else (x / feather).coerceIn(0f, 1f)
            },
            startIntensity = if (top) 1f else 0f,
            endIntensity = if (top) 0f else 1f,
            preferPerformance = true
        )
    }
    Box(modifier.glassEffect((state as GlassBuffer).layer) {
        blurEnabled = true
        blurRadius = material.blurRadius
        alpha = progress().coerceIn(0f, 1f)
        noiseFactor = 0f
        backgroundColor = base.copy(alpha = 1f)
        tints = tint
        fallbackTint = fallback
        canDrawArea = ownedAreas
        inputScale = if (test) GlassInputScale.None else GlassInputScale.Auto
        mask = if (test) fade else null
        progressive = if (test) null else gradient
    })
}
