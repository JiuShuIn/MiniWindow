package blur.compose

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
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
    val card = RoundedCornerShape(24.dp)
    val control = RoundedCornerShape(16.dp)
    val hairline = 0.85.dp
    val gutter = 16.dp
    val top = 60.dp
    val homeTitleTravel = 28.dp
    val detailTop = 60.dp
    val topFeather = 14.dp
    val dock = 60.dp
    val bottomFeather = 24.dp
    val reveal = 24.dp
    val minGap = 12.dp
}

val BlurShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

val BlurTypography = Typography(
    displaySmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 36.sp,
        lineHeight = 42.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.3).sp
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
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium
    ),
    titleMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp
    ),
    titleSmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium
    ),
    bodyLarge = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontFeatureSettings = "tnum",
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    )
)

fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

val LocalSemanticColors = staticCompositionLocalOf { LightSemanticColors }
val LocalSurfaceTiers = staticCompositionLocalOf {
    SurfaceTiers(
        canvas = FallbackLightColors.surfaceContainerLow,
        barBg = FallbackLightColors.surfaceContainerLowest,
        card = FallbackLightColors.surfaceContainerLowest,
        control = FallbackLightColors.surfaceContainer,
        controlBorder = FallbackLightColors.outlineVariant.copy(alpha = 0.42f),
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
            controlBorder = scheme.outlineVariant.copy(alpha = 0.48f),
            codeBg = Color(0xFF090D14),
            isDark = true
        )
    } else {
        SurfaceTiers(
            canvas = scheme.surfaceContainerLow,
            barBg = scheme.surfaceContainerLowest,
            card = scheme.surfaceContainerLowest,
            control = androidx.compose.ui.graphics.lerp(scheme.surfaceContainerLowest, scheme.surfaceContainer, 0.72f),
            controlBorder = scheme.outlineVariant.copy(alpha = 0.42f),
            codeBg = Color(0xFF0F172A),
            isDark = false
        )
    }

@Composable
fun BlurTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    scheme: ColorScheme? = null,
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

    CompositionLocalProvider(
        LocalSemanticColors provides semantic,
        LocalSurfaceTiers provides surfaces
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = BlurShapes,
            typography = BlurTypography,
            content = content
        )
    }
}
