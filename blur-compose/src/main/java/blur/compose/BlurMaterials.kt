package blur.compose

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Standard 4-tier optical material thicknesses per JSI-DEV-STD-3.0 §5.
 */
enum class BlurMaterialThickness(
    val blurRadius: Dp,
    val lightAlpha: Float,
    val darkAlpha: Float
) {
    ULTRA_THIN(12.dp, 0.50f, 0.50f),
    THIN(18.dp, 0.60f, 0.60f),
    REGULAR(22.dp, 0.74f, 0.75f),
    THICK(28.dp, 0.84f, 0.84f)
}

enum class BlurFallbackMode {
    LIQUID_GLASS,
    POWER_SAVE_GRADIENT,
    SOLID_REDUCED_TRANSPARENCY
}

/**
 * Immutable edge blur specification shared by Compose chrome and Android View overlays
 * so tuning thickness, feather span, or fade behavior updates every consumer together.
 */
@Immutable
data class BlurEdgeSpec(
    val material: BlurMaterialThickness,
    val feather: Float,
    val fadeToSolid: Boolean = false
)

object BlurEdgePresets {
    val TopBar = BlurEdgeSpec(BlurMaterialThickness.REGULAR, feather = 0.40f, fadeToSolid = false)
    val BottomBar = BlurEdgeSpec(BlurMaterialThickness.REGULAR, feather = 0.46f, fadeToSolid = false)
    val OverlayTop = BlurEdgeSpec(BlurMaterialThickness.THIN, feather = 0.42f, fadeToSolid = false)
    val ListEdge = BlurEdgeSpec(BlurMaterialThickness.ULTRA_THIN, feather = 1f, fadeToSolid = true)
    val ListEdgeHeight: Dp = 44.dp
    const val OVERLAY_TOP_EXTENSION_DP = 44f
    const val OVERLAY_TOP_FEATHER_DP = 66f

    /** Returns `(targetBlurHeightPx, normalizedFeather)` for a dynamic overlay header height. */
    fun dynamicHeaderMetrics(headerHeightPx: Int, density: Float): Pair<Int, Float> {
        val targetH = headerHeightPx + (OVERLAY_TOP_EXTENSION_DP * density + 0.5f).toInt()
        val feather = (OVERLAY_TOP_FEATHER_DP * density / targetH.coerceAtLeast(1)).coerceIn(0.36f, 0.54f)
        return targetH to feather
    }
}

/** Remember one state per independent scrolling surface. */
sealed interface BlurBackdropState

@Composable
fun rememberBlurBackdropState(): BlurBackdropState = rememberBlurRenderer()

val LocalBlurFallback = compositionLocalOf { BlurFallbackMode.LIQUID_GLASS }
val LocalLiveBlur = compositionLocalOf { true }

@Composable
fun rememberBlurFallbackMode(): BlurFallbackMode {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var mode by remember(context) { mutableStateOf(BlurFallbackMode.POWER_SAVE_GRADIENT) }
    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            mode = withContext(Dispatchers.IO) { BlurEnvironment.resolveFallbackMode(context) }
        }
    }
    return mode
}

fun Modifier.captureBlurBackdrop(state: BlurBackdropState, base: Color): Modifier =
    recordBlurContent(state).background(base)

internal fun LazyListState.blurScrollKey(): Long =
    (firstVisibleItemIndex.toLong() shl 32) or (firstVisibleItemScrollOffset.toLong() and 0xFFFFFFFFL)

@Composable
fun BlurGlassTopBackdrop(
    state: BlurBackdropState,
    progress: () -> Float,
    modifier: Modifier,
    scrollKey: () -> Long = { 0L },
    spec: BlurEdgeSpec = BlurEdgePresets.TopBar
) = GlassEdge(state, true, progress, modifier, BlurColors.surfaces.canvas, spec, scrollKey)

@Composable
fun BlurGlassBottomBackdrop(
    state: BlurBackdropState,
    modifier: Modifier,
    scrollKey: () -> Long = { 0L },
    spec: BlurEdgeSpec = BlurEdgePresets.BottomBar,
    progress: () -> Float = { 1f }
) = GlassEdge(state, false, progress, modifier, BlurColors.surfaces.canvas, spec, scrollKey)

// The two receivers are siblings of their source. Only the feather fades out,
// keeping text under the toolbar blurred even on a tall cutout display.
@Composable
private fun GlassEdge(
    state: BlurBackdropState,
    top: Boolean,
    progress: () -> Float,
    modifier: Modifier,
    base: Color,
    spec: BlurEdgeSpec,
    scrollKey: () -> Long = { 0L }
) {
    val visible by remember(progress) { derivedStateOf { progress() > 0.01f } }
    if (!visible) return
    val mode = LocalBlurFallback.current
    val live = LocalLiveBlur.current
    val fade = remember(base, top, spec.feather, spec.fadeToSolid) {
        Brush.verticalGradient(
            colors = BlurEdgeCurve.sample(BlurEdgeCurve.FALLBACK_STOPS) { x ->
                base.copy(alpha = BlurEdgeCurve.fallbackAlpha(x, top, spec.feather, spec.fadeToSolid))
            }
        )
    }
    val faded = modifier.graphicsLayer { alpha = progress().coerceIn(0f, 1f) }
    if (mode == BlurFallbackMode.SOLID_REDUCED_TRANSPARENCY) {
        if (spec.fadeToSolid) {
            Box(faded.background(fade))
        } else {
            Box(faded.background(BlurColors.surfaces.barBg.copy(alpha = 0.98f))) {
                HorizontalDivider(
                    Modifier.align(if (top) Alignment.BottomCenter else Alignment.TopCenter),
                    thickness = 0.5.dp, color = BlurColors.surfaces.divider
                )
            }
        }
        return
    }
    if (!live || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || mode == BlurFallbackMode.POWER_SAVE_GRADIENT) {
        Box(faded.background(fade))
        return
    }
    RenderBlurGlass(state, top, progress, modifier, base, spec, fade, scrollKey)
}
