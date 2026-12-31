package blur.compose

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * Dual-channel Material 3 Expressive spring physics tokens:
 * - Spatial channel: damped spring for natural motion + non-overshooting SpatialClose
 * - Effects/Visual channel: critical damping (1.0), zero overshoot for opacity & colors
 */
object ExpressiveMotion {
    val SpatialFast = spring<Float>(dampingRatio = 0.72f, stiffness = 1100f)
    val SpatialMedium = spring<Float>(dampingRatio = 0.80f, stiffness = 420f)
    val SpatialClose = spring<Float>(dampingRatio = 0.96f, stiffness = 780f)
    val SpatialTrackThumb = spring<Float>(dampingRatio = 0.82f, stiffness = 520f)

    val SpatialMediumIntSize = spring<IntSize>(dampingRatio = 0.80f, stiffness = 420f)

    val EffectsFast = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 3800f)
    val ColorEffectsFast = spring<Color>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 3800f)
}

fun View.performBlurTick() {
    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
}

fun Modifier.expressiveClickable(
    enabled: Boolean = true,
    haptic: Boolean = true,
    pressedScale: Float = 0.97f,
    clipShape: Shape? = null,
    onClick: () -> Unit
): Modifier = composed {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = ExpressiveMotion.SpatialFast,
        label = "press_scale"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .then(if (clipShape != null) Modifier.clip(clipShape) else Modifier)
        .clickable(
            interactionSource = interactionSource,
            indication = LocalIndication.current,
            enabled = enabled
        ) {
            if (haptic) {
                view.performBlurTick()
            }
            onClick()
        }
}

// A single transition owns layout height. A second size animation on the
// surrounding card would chase the animated child and lag behind its chevron.
@Composable
fun BlurExpansion(
    visible: Boolean,
    modifier: Modifier = Modifier,
    anchor: Alignment.Vertical = Alignment.Top,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(ExpressiveMotion.SpatialMediumIntSize, anchor) +
            fadeIn(ExpressiveMotion.EffectsFast),
        exit = shrinkVertically(ExpressiveMotion.SpatialMediumIntSize, anchor) +
            fadeOut(ExpressiveMotion.EffectsFast)
    ) { content() }
}

@Composable
fun BlurExpansionChevron(
    open: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val angle by animateFloatAsState(
        targetValue = if (open) 180f else 0f,
        animationSpec = ExpressiveMotion.SpatialMedium,
        label = "expansionChevron"
    )
    Icon(Icons.Rounded.ExpandMore, null, modifier.graphicsLayer { rotationZ = angle }, tint)
}

@Composable
fun PredictiveBackPageContainer(
    pageKey: Any,
    enabled: Boolean,
    onRevealProgress: (Float) -> Unit,
    onPopFinished: () -> Unit,
    content: @Composable (requestExit: () -> Unit) -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val enterAnim = remember(pageKey) { Animatable(0f) }
    val exitAnim = remember(pageKey) { Animatable(0f) }
    val backPullAnim = remember(pageKey) { Animatable(0f) }
    var vertical by remember(pageKey) { mutableFloatStateOf(0f) }
    var swipeEdge by remember(pageKey) { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    var exitedByGesture by remember(pageKey) { mutableStateOf(false) }
    var isExiting by remember(pageKey) { mutableStateOf(false) }

    fun triggerExit() {
        if (isExiting) return
        isExiting = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withTimeoutOrNull(750L) {
                    exitAnim.animateTo(1f, ExpressiveMotion.SpatialClose)
                }
                onPopFinished()
            } finally {
                isExiting = false
            }
        }
    }

    LaunchedEffect(pageKey) {
        enterAnim.snapTo(0f)
        enterAnim.animateTo(1f, ExpressiveMotion.SpatialMedium)
    }

    LaunchedEffect(enabled) {
        if (!enabled) {
            backPullAnim.snapTo(0f)
            vertical = 0f
        }
    }
    val backPull = backEase(backPullAnim.value)
    val reveal = maxOf(1f - enterAnim.value, maxOf(backPull, exitAnim.value)).coerceIn(0f, 1f)
    LaunchedEffect(reveal) {
        onRevealProgress(reveal)
    }

    PredictiveBackHandler(enabled = enabled) { backFlow ->
        if (isExiting) {
            try {
                backFlow.collect { }
            } catch (_: CancellationException) {
            }
            return@PredictiveBackHandler
        }
        try {
            var startY: Float? = null
            val limit = with(density) { 20.dp.toPx() }
            backFlow.collect { ev ->
                val origin = startY ?: ev.touchY.also { startY = it }
                vertical = ((ev.touchY - origin) * 0.15f).coerceIn(-limit, limit)
                swipeEdge = ev.swipeEdge
                backPullAnim.snapTo(ev.progress.coerceIn(0f, 1f))
            }
            exitedByGesture = true
            triggerExit()
        } catch (_: CancellationException) {
            scope.launch {
                if (backPullAnim.value > 0f) {
                    backPullAnim.animateTo(0f, ExpressiveMotion.SpatialFast)
                }
            }
        }
    }

    // The mounted route owns hit testing, including the gap beside a predictive
    // back gesture. Dim layers below it are visual only, regardless of progress.
    BoxWithConstraints(modifier = Modifier.fillMaxSize().pointerInput(pageKey) {}) {
        val wPx = constraints.maxWidth.toFloat()
        val dirSign = if (swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val enterOffset = (1f - enterAnim.value) * (wPx / 7f)
        val pullOffset = dirSign * with(density) { 24.dp.toPx() } * backPull
        val exitOffset = (if (exitedByGesture || backPull > 0.05f) dirSign else 1f) * (wPx / 7f) * exitAnim.value
        val scale = lerp(0.96f, 1f, enterAnim.value.coerceIn(0f, 1f)) *
            (1f - 0.12f * backPull) *
            (1f - 0.04f * exitAnim.value)
        val alpha = (enterAnim.value.coerceIn(0f, 1f) * (1f - exitAnim.value)).coerceIn(0f, 1f)
        val cornerDp = (28f * maxOf(backPull, exitAnim.value * 0.6f)).dp

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (enabled && !isExiting) Modifier else Modifier.clearAndSetSemantics {})
                .graphicsLayer {
                    translationX = enterOffset + pullOffset + exitOffset
                    translationY = vertical * backPull
                    shape = RoundedCornerShape(cornerDp)
                    shadowElevation = 18.dp.toPx() * backPull
                    clip = cornerDp > 0.dp
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                }

        ) {
            CompositionLocalProvider(LocalLiveBlur provides
                (enabled && !isExiting && !enterAnim.isRunning && backPull == 0f)) {
                content { triggerExit() }
            }
            if (isExiting) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        }
                )
            }
        }
    }
}

internal fun backEase(progress: Float): Float {
    val rest = 1f - progress.coerceIn(0f, 1f)
    return 1f - rest * rest
}
