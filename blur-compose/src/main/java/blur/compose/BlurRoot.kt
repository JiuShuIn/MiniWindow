package blur.compose

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics

/** Install once above the navigation host. Pass the app's scheme to retain its palette. */
@Composable
fun BlurRoot(
    darkTheme: Boolean = isSystemInDarkTheme(),
    scheme: ColorScheme? = null,
    liveBlur: Boolean = true,
    content: @Composable () -> Unit
) {
    BlurTheme(darkTheme = darkTheme, scheme = scheme) {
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

/** Pass true from custom navigation while the screen is moving. */
@Composable
fun BlurTransitionGuard(inTransition: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalLiveBlur provides (LocalLiveBlur.current && !inTransition),
        content = content
    )
}
