package blur.compose

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class SemanticColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val danger: Color,
    val onDanger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color
)

@Immutable
data class SurfaceTiers(
    val canvas: Color,
    val barBg: Color,
    val card: Color,
    val control: Color,
    val controlBorder: Color,
    val divider: Color,
    val codeBg: Color,
    val isDark: Boolean
)

private val LightSemanticColors = SemanticColors(
    success = Color(0xFF0E7C44),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFD1FADF),
    onSuccessContainer = Color(0xFF084C2B),
    warning = Color(0xFF93370D),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFEF0C7),
    onWarningContainer = Color(0xFF7A2E0E),
    danger = Color(0xFFB42318),
    onDanger = Color(0xFFFFFFFF),
    dangerContainer = Color(0xFFFEE4E2),
    onDangerContainer = Color(0xFF7A271A)
)

private val DarkSemanticColors = SemanticColors(
    success = Color(0xFF6CE9A6),
    onSuccess = Color(0xFF062E19),
    successContainer = Color(0xFF0B3B24),
    onSuccessContainer = Color(0xFFD1FADF),
    warning = Color(0xFFFEC84B),
    onWarning = Color(0xFF3E2B07),
    warningContainer = Color(0xFF3E2B07),
    onWarningContainer = Color(0xFFFEF0C7),
    danger = Color(0xFFFDA29B),
    onDanger = Color(0xFF541411),
    dangerContainer = Color(0xFF541411),
    onDangerContainer = Color(0xFFFEE4E2)
)

private val FallbackLightColors = lightColorScheme(
    primary = Color(0xFF155EEF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDAE6FF),
    onPrimaryContainer = Color(0xFF001A43),
    secondary = Color(0xFF475467),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDAE6FF),
    onSecondaryContainer = Color(0xFF0F1D3A),
    tertiary = Color(0xFF00677D),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFB6EBFF),
    onTertiaryContainer = Color(0xFF001F27),
    background = Color(0xFFF3F6FB),
    onBackground = Color(0xFF101828),
    surface = Color(0xFFF3F6FB),
    onSurface = Color(0xFF101828),
    surfaceVariant = Color(0xFFE9EFF8),
    onSurfaceVariant = Color(0xFF475467),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F6FB),
    surfaceContainer = Color(0xFFE9EFF8),
    surfaceContainerHigh = Color(0xFFE1E8F3),
    surfaceContainerHighest = Color(0xFFD9E2EC),
    outline = Color(0xFF667085),
    outlineVariant = Color(0xFFD9E2EC)
)

private val FallbackDarkColors = darkColorScheme(
    primary = Color(0xFF84ADFF),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF163D85),
    onPrimaryContainer = Color(0xFFDAE6FF),
    secondary = Color(0xFFBEC8D8),
    onSecondary = Color(0xFF212B39),
    secondaryContainer = Color(0xFF283548),
    onSecondaryContainer = Color(0xFFDAE6FF),
    tertiary = Color(0xFF8CD0E9),
    onTertiary = Color(0xFF003642),
    tertiaryContainer = Color(0xFF004E5F),
    onTertiaryContainer = Color(0xFFB6EBFF),
    background = Color(0xFF0F141B),
    onBackground = Color(0xFFF2F4F7),
    surface = Color(0xFF0F141B),
    onSurface = Color(0xFFF2F4F7),
    surfaceVariant = Color(0xFF212B39),
    onSurfaceVariant = Color(0xFFC4CDD8),
    surfaceContainerLowest = Color(0xFF0B0F15),
    surfaceContainerLow = Color(0xFF141B24),
    surfaceContainer = Color(0xFF18202B),
    surfaceContainerHigh = Color(0xFF212B39),
    surfaceContainerHighest = Color(0xFF2A3544),
    outline = Color(0xFF8E9BAE),
    outlineVariant = Color(0xFF2D394A)
)

object BlurLayout {
    val card = RoundedCornerShape(26.dp)
    val control = RoundedCornerShape(16.dp)
    val iconContainer = RoundedCornerShape(12.dp)
    val hairline = 0.75.dp
    val gutter = 18.dp
    val rowInset = 20.dp
    val iconRowInset = 72.dp
    val top = 64.dp
    val homeTitleTravel = 32.dp
    val homeContentTopGap = 34.dp
    val detailTop = 64.dp
    val topFeather = 36.dp
    val dock = 64.dp
    val bottomFeather = 32.dp
    val reveal = 24.dp
    val minGap = 14.dp
    val pageTopGap = 16.dp
    val pageBottomGap = 20.dp
    val sectionGap = 18.dp
    val homeSectionGap = 20.dp
}

val BlurShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

val BlurTypography = Typography(
    displaySmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 38.sp,
        lineHeight = 46.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.6).sp
    ),
    headlineMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 34.sp,
        lineHeight = 44.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 19.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.15).sp
    ),
    titleMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.1).sp
    ),
    titleSmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 14.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.15.sp
    ),
    bodyLarge = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 15.5.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.1.sp
    ),
    labelLarge = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.05.sp
    ),
    labelMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp
    ),
    labelSmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.15.sp
    )
)

fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

fun blurTypography(fontFamily: FontFamily? = null): Typography {
    if (fontFamily == null) return BlurTypography
    return Typography(
        displayLarge = BlurTypography.displayLarge.copy(fontFamily = fontFamily),
        displayMedium = BlurTypography.displayMedium.copy(fontFamily = fontFamily),
        displaySmall = BlurTypography.displaySmall.copy(fontFamily = fontFamily),
        headlineLarge = BlurTypography.headlineLarge.copy(fontFamily = fontFamily),
        headlineMedium = BlurTypography.headlineMedium.copy(fontFamily = fontFamily),
        headlineSmall = BlurTypography.headlineSmall.copy(fontFamily = fontFamily),
        titleLarge = BlurTypography.titleLarge.copy(fontFamily = fontFamily),
        titleMedium = BlurTypography.titleMedium.copy(fontFamily = fontFamily),
        titleSmall = BlurTypography.titleSmall.copy(fontFamily = fontFamily),
        bodyLarge = BlurTypography.bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = BlurTypography.bodyMedium.copy(fontFamily = fontFamily),
        bodySmall = BlurTypography.bodySmall.copy(fontFamily = fontFamily),
        labelLarge = BlurTypography.labelLarge.copy(fontFamily = fontFamily),
        labelMedium = BlurTypography.labelMedium.copy(fontFamily = fontFamily),
        labelSmall = BlurTypography.labelSmall.copy(fontFamily = fontFamily),
    )
}

val LocalSemanticColors = staticCompositionLocalOf { LightSemanticColors }
val LocalSurfaceTiers = staticCompositionLocalOf {
    SurfaceTiers(
        canvas = FallbackLightColors.surfaceContainerLow,
        barBg = FallbackLightColors.surfaceContainerLowest,
        card = FallbackLightColors.surfaceContainerLowest,
        control = lerp(FallbackLightColors.surfaceContainerLowest, FallbackLightColors.surfaceContainer, 0.62f),
        controlBorder = FallbackLightColors.outlineVariant.copy(alpha = 0.34f),
        divider = FallbackLightColors.outlineVariant.copy(alpha = 0.34f),
        codeBg = Color(0xFF0F172A),
        isDark = false
    )
}

object BlurColors {
    val semantic: SemanticColors
        @Composable get() = LocalSemanticColors.current

    val surfaces: SurfaceTiers
        @Composable get() = LocalSurfaceTiers.current
}

private fun resolveSurfaceTiers(scheme: ColorScheme, darkTheme: Boolean): SurfaceTiers =
    if (darkTheme) {
        SurfaceTiers(
            canvas = scheme.surface,
            barBg = scheme.surfaceContainerLow,
            card = scheme.surfaceContainer,
            control = scheme.surfaceContainerHigh,
            controlBorder = scheme.outlineVariant.copy(alpha = 0.44f),
            divider = scheme.outlineVariant.copy(alpha = 0.42f),
            codeBg = Color(0xFF090D14),
            isDark = true
        )
    } else {
        SurfaceTiers(
            canvas = scheme.surfaceContainerLow,
            barBg = scheme.surfaceContainerLowest,
            card = scheme.surfaceContainerLowest,
            control = lerp(scheme.surfaceContainerLowest, scheme.surfaceContainer, 0.62f),
            controlBorder = scheme.outlineVariant.copy(alpha = 0.34f),
            divider = scheme.outlineVariant.copy(alpha = 0.34f),
            codeBg = Color(0xFF0F172A),
            isDark = false
        )
    }

@Composable
fun BlurTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    scheme: ColorScheme? = null,
    fontFamily: FontFamily? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = scheme ?: when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> FallbackDarkColors
        else -> FallbackLightColors
    }
    val semantic = if (darkTheme) DarkSemanticColors else LightSemanticColors
    val surfaces = resolveSurfaceTiers(colorScheme, darkTheme)
    val typography = remember(fontFamily) { blurTypography(fontFamily) }

    CompositionLocalProvider(
        LocalSemanticColors provides semantic,
        LocalSurfaceTiers provides surfaces
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = BlurShapes,
            typography = typography,
            content = content
        )
    }
}

/** Install once above the navigation host. Pass the app's scheme to retain its palette. */
@Composable
fun BlurRoot(
    darkTheme: Boolean = isSystemInDarkTheme(),
    scheme: ColorScheme? = null,
    liveBlur: Boolean = true,
    fontFamily: FontFamily? = null,
    content: @Composable () -> Unit
) {
    BlurTheme(darkTheme = darkTheme, scheme = scheme, fontFamily = fontFamily) {
        val overlay = rememberExpressiveOverlayController()
        val systemMode = rememberBlurFallbackMode()
        val mode = if (!liveBlur && systemMode == BlurFallbackMode.LIQUID_GLASS) {
            BlurFallbackMode.POWER_SAVE_GRADIENT
        } else systemMode
        CompositionLocalProvider(
            LocalOverlayController provides overlay,
            LocalBlurFallback provides mode
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = BlurColors.surfaces.canvas,
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Box(Modifier.fillMaxSize()) {
                    val background = if (overlay.activeRequest != null) {
                        Modifier.clearAndSetSemantics {}
                    } else Modifier
                    Box(Modifier.fillMaxSize().then(background)) { content() }
                    ExpressiveModalHost(overlay)
                }
            }
        }
    }
}
