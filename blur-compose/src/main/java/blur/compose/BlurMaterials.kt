package blur.compose

import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
    ULTRA_THIN(14.dp, 0.58f, 0.56f),
    THIN(20.dp, 0.66f, 0.64f),
    REGULAR(24.dp, 0.78f, 0.78f),
    THICK(30.dp, 0.88f, 0.88f)
}

/**
 * 4-tier foreground vibrancy text labels per JSI-DEV-STD-3.0 §5.
 * Prohibits weak quaternary labels over ultra-thin / thin blurred glass.
 */
enum class BlurVibrancyLabel(val alpha: Float) {
    PRIMARY(0.88f),
    SECONDARY(0.62f),
    TERTIARY(0.40f),
    QUATERNARY(0.24f)
}

enum class BlurFallbackMode {
    LIQUID_GLASS,
    POWER_SAVE_GRADIENT,
    SOLID_REDUCED_TRANSPARENCY
}

/** Remember one state per independent scrolling surface. */
sealed interface BlurBackdropState

@Composable
fun rememberBlurBackdropState(): BlurBackdropState = rememberBlurRenderer()

internal val LocalBlurBackdropLayer = staticCompositionLocalOf<BlurBackdropState?> { null }
val LocalBlurFallback = compositionLocalOf { BlurFallbackMode.LIQUID_GLASS }
val LocalLiveBlur = compositionLocalOf { true }

@Composable
fun rememberBlurFallbackMode(): BlurFallbackMode {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun evaluate(): BlurFallbackMode {
        val cr = context.contentResolver
        val reduceTransparency = runCatching {
            Settings.Global.getInt(cr, "accessibility_reduce_transparency", 0) == 1
        }.getOrDefault(false)
        val highContrast = runCatching {
            Settings.Secure.getInt(cr, "accessibility_high_text_contrast_enabled", 0) == 1
        }.getOrDefault(false)
        if (reduceTransparency || highContrast) {
            return BlurFallbackMode.SOLID_REDUCED_TRANSPARENCY
        }
        val powerSave = runCatching {
            context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        }.getOrDefault(false)
        if (powerSave || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return BlurFallbackMode.POWER_SAVE_GRADIENT
        }
        return BlurFallbackMode.LIQUID_GLASS
    }

    var mode by remember(context) { mutableStateOf(BlurFallbackMode.POWER_SAVE_GRADIENT) }
    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            mode = withContext(Dispatchers.IO) { evaluate() }
        }
    }
    return mode
}

@Composable
fun blurMaterialColor(
    thickness: BlurMaterialThickness = BlurMaterialThickness.REGULAR
): Color {
    val surfaces = BlurColors.surfaces
    val alpha = if (surfaces.isDark) thickness.darkAlpha else thickness.lightAlpha
    val base = if (surfaces.isDark) surfaces.card else Color.White
    return base.copy(alpha = alpha)
}

@Composable
fun blurVibrancyColor(
    level: BlurVibrancyLabel,
    thickness: BlurMaterialThickness = BlurMaterialThickness.REGULAR
): Color {
    val effectiveAlpha = if (
        level == BlurVibrancyLabel.QUATERNARY &&
        (thickness == BlurMaterialThickness.ULTRA_THIN || thickness == BlurMaterialThickness.THIN)
    ) {
        BlurVibrancyLabel.TERTIARY.alpha
    } else {
        level.alpha
    }
    return MaterialTheme.colorScheme.onSurface.copy(alpha = effectiveAlpha)
}

fun Modifier.captureBlurBackdrop(state: BlurBackdropState, base: Color): Modifier =
    recordBlurContent(state).background(base)

@Composable
fun BlurGlassTopBackdrop(state: BlurBackdropState, progress: () -> Float, modifier: Modifier) =
    GlassEdge(state, true, progress, modifier, BlurColors.surfaces.canvas)

@Composable
fun BlurGlassBottomBackdrop(
    state: BlurBackdropState, modifier: Modifier, progress: () -> Float = { 1f }
) = GlassEdge(state, false, progress, modifier, BlurColors.surfaces.canvas)

// The two receivers are siblings of their source. Only the feather fades out,
// keeping text under the toolbar blurred even on a tall cutout display.
@Composable
private fun GlassEdge(
    state: BlurBackdropState, top: Boolean, progress: () -> Float, modifier: Modifier,
    base: Color, feather: Float = if (top) 0.18f else 0.25f
) {
    val visible by remember(progress) { derivedStateOf { progress() > 0.01f } }
    if (!visible) return
    val mode = LocalBlurFallback.current
    val live = LocalLiveBlur.current
    val material = BlurMaterialThickness.REGULAR
    val fade = remember(base, top, feather) {
        val solid = base.copy(alpha = 0.96f)
        val clear = base.copy(alpha = 0f)
        if (top) Brush.verticalGradient(0f to solid, 1f - feather to solid, 1f to clear)
        else Brush.verticalGradient(0f to clear, feather to solid, 1f to solid)
    }
    val faded = modifier.graphicsLayer { alpha = progress().coerceIn(0f, 1f) }
    if (mode == BlurFallbackMode.SOLID_REDUCED_TRANSPARENCY) {
        Box(faded.background(BlurColors.surfaces.barBg.copy(alpha = 0.98f))) {
            HorizontalDivider(
                Modifier.align(if (top) Alignment.BottomCenter else Alignment.TopCenter),
                thickness = 0.6.dp, color = BlurColors.surfaces.controlBorder
            )
        }
        return
    }
    if (!live || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || mode == BlurFallbackMode.POWER_SAVE_GRADIENT) {
        Box(faded.background(fade))
        return
    }
    RenderBlurGlass(state, top, progress, modifier, base, feather, material, fade)
}

@Composable
fun BlurPickerList(
    modifier: Modifier, verticalArrangement: Arrangement.Vertical,
    content: LazyListScope.() -> Unit
) {
    val scroll = rememberLazyListState()
    val state = rememberBlurBackdropState()
    val base = BlurColors.surfaces.card
    Box(modifier) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().captureBlurBackdrop(state, base),
            state = scroll, verticalArrangement = verticalArrangement, content = content
        )
        for (top in listOf(true, false)) {
            val edge = if (top) Alignment.TopCenter else Alignment.BottomCenter
            GlassEdge(state, top, {
                if (if (top) scroll.canScrollBackward else scroll.canScrollForward) 1f else 0f
            }, Modifier.fillMaxWidth().height(18.dp).align(edge), base, 1f)
        }
    }
}
