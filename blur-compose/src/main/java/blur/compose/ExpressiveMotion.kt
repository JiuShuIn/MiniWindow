package blur.compose

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalFocusManager
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

/**
 * Dual-channel Material 3 Expressive spring physics tokens:
 * - Spatial channel: damped spring for natural motion + non-overshooting SpatialClose
 * - Effects/Visual channel: critical damping (1.0), zero overshoot for opacity & colors
 */
object ExpressiveMotion {
    val SpatialFast = spring<Float>(dampingRatio = 0.72f, stiffness = 1100f)
    val SpatialMedium = spring<Float>(dampingRatio = 0.80f, stiffness = 420f)
    val SpatialSlow = spring<Float>(dampingRatio = 0.82f, stiffness = 240f)
    val SpatialClose = spring<Float>(dampingRatio = 0.96f, stiffness = 780f)

    val SpatialMediumIntOffset = spring<IntOffset>(dampingRatio = 0.80f, stiffness = 420f)
    val SpatialMediumIntSize = spring<IntSize>(dampingRatio = 0.80f, stiffness = 420f)
    val SpatialMediumDp = spring<Dp>(dampingRatio = 0.80f, stiffness = 420f)

    val EffectsFast = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 3800f)
    val EffectsMedium = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1600f)

    val EmphasizedDecel = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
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
            backFlow.collect { ev ->
                if (startY == null) startY = ev.touchY
                val limit = with(density) { 20.dp.toPx() }
                vertical = ((ev.touchY - (startY ?: ev.touchY)) * 0.15f).coerceIn(-limit, limit)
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

data class ExpressiveModalRequest(
    val anchorId: String?,
    val sourceCornerRadius: Dp = 16.dp,
    val title: String,
    val maxWidth: Dp = 420.dp,
    val dismissOnScrim: Boolean = true,
    val headerTrailing: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
    val content: @Composable (dismiss: () -> Unit) -> Unit
)

@Stable
class ExpressiveOverlayController(
    private val scope: CoroutineScope
) {
    // Coordinates are sampled once per opening. Scrolling never invalidates composition.
    private val anchorBounds = mutableMapOf<String, Rect>()
    var origin: Rect? = null
        private set
    val visible get() = activeRequest != null && !isClosing
    var activeRequest by mutableStateOf<ExpressiveModalRequest?>(null)
        private set
    var activeAnchorId by mutableStateOf<String?>(null)
        private set
    var isClosing by mutableStateOf(false)
        private set

    internal val progress = Animatable(0.01f)
    internal val backPull = Animatable(0f)
    private var sessionToken = 0

    fun updateAnchor(id: String, rect: Rect) {
        if (!rect.isEmpty) {
            anchorBounds[id] = rect
        }
    }

    fun removeAnchor(id: String) {
        anchorBounds.remove(id)
    }

    fun open(request: ExpressiveModalRequest) {
        val token = ++sessionToken
        origin = request.anchorId?.let(anchorBounds::get)
        activeRequest = request
        activeAnchorId = request.anchorId
        isClosing = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progress.snapTo(0.01f)
            backPull.snapTo(0f)
            progress.animateTo(1f, ExpressiveMotion.SpatialMedium)
            if (sessionToken == token) {
                isClosing = false
            }
        }
    }

    fun clear() {
        sessionToken++
        activeRequest = null
        activeAnchorId = null
        origin = null
        isClosing = false
    }

    fun dismiss() {
        if (!visible) return
        val token = ++sessionToken
        isClosing = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withTimeoutOrNull(if (origin == null) 500L else 750L) {
                    progress.animateTo(0f, ExpressiveMotion.SpatialClose)
                }
            } finally {
                if (token == sessionToken) clear()
            }
        }
    }
}

val LocalOverlayController = staticCompositionLocalOf<ExpressiveOverlayController> {
    error("LocalOverlayController not provided")
}

@Composable
fun rememberExpressiveOverlayController(): ExpressiveOverlayController {
    val scope = rememberCoroutineScope()
    return remember(scope) { ExpressiveOverlayController(scope) }
}

fun Modifier.modalAnchor(
    id: String,
    controller: ExpressiveOverlayController
): Modifier = composed {
    DisposableEffect(id, controller) {
        onDispose {
            controller.removeAnchor(id)
        }
    }
    val hidden = controller.activeAnchorId == id
    onGloballyPositioned { coords ->
        controller.updateAnchor(id, coords.boundsInRoot())
    }
        .alpha(if (hidden) 0f else 1f)
        .then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier)
}

private class MorphRectHolder {
    var left: Float = 0f
    var top: Float = 0f
    var width: Float = 0f
    var height: Float = 0f
    var radiusPx: Float = 0f
}

/**
 * Root-level fullscreen overlay host covering status bar, display cutout, top bar,
 * and bottom gesture bar with predictive back support and symmetrical shared-bounds morphing.
 */
@Composable
fun ExpressiveModalHost(
    controller: ExpressiveOverlayController,
    modifier: Modifier = Modifier
) {
    val req = controller.activeRequest ?: return
    val scope = rememberCoroutineScope()
    val p = controller.progress.value
    val visualP = p.coerceIn(0f, 1f)
    val pull = backEase(controller.backPull.value)
    var direction by remember(req) { mutableFloatStateOf(1f) }
    val pullScale = 1f - 0.10f * pull
    val focusManager = LocalFocusManager.current
    LaunchedEffect(controller.isClosing) {
        if (controller.isClosing) focusManager.clearFocus(force = true)
    }
    val contentAlpha = ((visualP - 0.18f) / 0.82f).coerceIn(0f, 1f)
    val scrimAlpha = (0.44f * visualP * (1f - 0.45f * pull)).coerceIn(0f, 0.44f)

    PredictiveBackHandler(enabled = controller.visible) { backFlow ->
        try {
            backFlow.collect { ev ->
                direction = if (ev.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
                controller.backPull.snapTo(ev.progress.coerceIn(0f, 1f))
            }
            controller.dismiss()
        } catch (_: CancellationException) {
            scope.launch {
                controller.backPull.animateTo(0f, ExpressiveMotion.SpatialFast)
            }
        }
    }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeTopPx = WindowInsets.safeDrawing.getTop(density).toFloat()
    val safeBottomPx = maxOf(
        WindowInsets.safeDrawing.getBottom(density),
        WindowInsets.ime.getBottom(density)
    ).toFloat()
    val safeStartPx = WindowInsets.safeDrawing.getLeft(density, layoutDirection).toFloat()
    val safeEndPx = WindowInsets.safeDrawing.getRight(density, layoutDirection).toFloat()
    val marginPx = with(density) { 16.dp.toPx() }
    val targetCornerPx = with(density) { 24.dp.toPx() }
    val sourceCornerPx = with(density) { req.sourceCornerRadius.toPx() }
    val cardColor = BlurColors.surfaces.card

    val holder = remember(req) { MorphRectHolder() }
    val noInteraction = remember { MutableInteractionSource() }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = scrimAlpha)) }
                .then(if (controller.visible) Modifier.clickable(
                    interactionSource = noInteraction, indication = null
                ) {
                    if (req.dismissOnScrim) controller.dismiss()
                } else Modifier)
        )

        val totalW = constraints.maxWidth.toFloat()
        val totalH = constraints.maxHeight.toFloat()
        val availLeft = safeStartPx + marginPx
        val availRight = (totalW - safeEndPx - marginPx).coerceAtLeast(availLeft + 180f)
        val availTop = safeTopPx + marginPx
        val availBottom = (totalH - safeBottomPx - marginPx).coerceAtLeast(availTop + 160f)
        val availW = (availRight - availLeft).coerceAtLeast(180f)
        val availH = (availBottom - availTop).coerceAtLeast(160f)

        val maxModalW = minOf(availW.roundToInt(), with(density) { req.maxWidth.roundToPx() })
        val minModalW = minOf(maxModalW, with(density) { 296.dp.roundToPx() })
        val maxModalH = availH.roundToInt().coerceAtLeast(160)

        val anchorRect = controller.origin

        Layout(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    if (holder.width >= 1f && holder.height >= 1f) {
                        val cr = CornerRadius(holder.radiusPx, holder.radiusPx)
                        val r = RoundRect(
                            left = holder.left,
                            top = holder.top,
                            right = holder.left + holder.width,
                            bottom = holder.top + holder.height,
                            cornerRadius = cr
                        )
                        val clipP = Path().apply { addRoundRect(r) }
                        clipPath(clipP) {
                            drawRoundRect(
                                color = cardColor,
                                topLeft = Offset(holder.left, holder.top),
                                size = Size(holder.width, holder.height),
                                cornerRadius = cr
                            )
                            this@drawWithContent.drawContent()
                        }
                    }
                },
            content = {
                CompositionLocalProvider(
                    LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                    LocalLiveBlur provides (controller.visible && !controller.progress.isRunning && visualP == 1f && pull == 0f)
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(min = with(density) { minModalW.toDp() }, max = req.maxWidth)
                            .then(if (controller.isClosing) Modifier.clearAndSetSemantics {}
                                .pointerInput(Unit) {
                                    // Prevent a second confirmation on the outgoing card only.
                                    awaitPointerEventScope {
                                        while (true) awaitPointerEvent(
                                            androidx.compose.ui.input.pointer.PointerEventPass.Initial
                                        ).changes.forEach { it.consume() }
                                    }
                                } else Modifier)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {}
                            )
                            .padding(20.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = req.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            req.headerTrailing?.invoke { controller.dismiss() }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        req.content { controller.dismiss() }
                    }
                }
            }
        ) { measurables, _ ->
            val modalPlaceable = measurables[0].measure(
                Constraints(
                    minWidth = minModalW,
                    maxWidth = maxModalW,
                    minHeight = 0,
                    maxHeight = maxModalH
                )
            )
            val tgtW = modalPlaceable.width.toFloat().coerceAtLeast(1f)
            val tgtH = modalPlaceable.height.toFloat().coerceAtLeast(1f)
            val tgtLeft = availLeft + (availW - tgtW) / 2f
            val tgtTop = availTop + (availH - tgtH) / 2f

            val src = if (anchorRect != null && !anchorRect.isEmpty) {
                anchorRect
            } else {
                val sw = tgtW * 0.86f
                val sh = tgtH * 0.86f
                Rect(
                    left = tgtLeft + (tgtW - sw) / 2f,
                    top = tgtTop + (tgtH - sh) / 2f,
                    right = tgtLeft + (tgtW + sw) / 2f,
                    bottom = tgtTop + (tgtH + sh) / 2f
                )
            }

            val rawLeft = lerp(src.left, tgtLeft, p)
            val rawTop = lerp(src.top, tgtTop, p)
            val rawW = lerp(src.width, tgtW, p).coerceAtLeast(1f)
            val rawH = lerp(src.height, tgtH, p).coerceAtLeast(1f)
            val scaledW = (rawW * pullScale).coerceAtLeast(1f)
            val scaledH = (rawH * pullScale).coerceAtLeast(1f)

            holder.left = rawLeft + (rawW - scaledW) / 2f + direction * 18.dp.toPx() * pull * visualP
            holder.top = rawTop + (rawH - scaledH) / 2f + 12.dp.toPx() * pull * visualP
            holder.width = scaledW
            holder.height = scaledH
            holder.radiusPx = lerp(sourceCornerPx, targetCornerPx, visualP).coerceAtLeast(0f)

            val cx = holder.left + holder.width / 2f
            val cy = holder.top + holder.height / 2f
            val contentScale = (holder.width / tgtW).coerceIn(0.84f, 1.03f)

            layout(totalW.roundToInt(), totalH.roundToInt()) {
                modalPlaceable.placeWithLayer(
                    x = (cx - tgtW / 2f).roundToInt(),
                    y = (cy - tgtH / 2f).roundToInt()
                ) {
                    alpha = contentAlpha * (1f - 0.25f * pull)
                    scaleX = contentScale
                    scaleY = contentScale
                    transformOrigin = TransformOrigin.Center
                }
            }
        }
    }
}
