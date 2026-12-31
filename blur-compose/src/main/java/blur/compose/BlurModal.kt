package blur.compose

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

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

internal fun Modifier.optionalModalAnchor(
    id: String?,
    controller: ExpressiveOverlayController?
): Modifier = if (id != null && controller != null) modalAnchor(id, controller) else this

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
    val targetCornerPx = with(density) { 26.dp.toPx() }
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
                                            PointerEventPass.Initial
                                        ).changes.forEach { it.consume() }
                                    }
                                } else Modifier)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {}
                            )
                            .padding(24.dp)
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
                        Spacer(modifier = Modifier.height(18.dp))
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

@Composable
fun ModalConfirmContent(
    message: String,
    confirmText: String,
    cancelText: String = stringResource(R.string.blur_cancel),
    isDanger: Boolean = false,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    acknowledgement: (@Composable () -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium.tnum(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        acknowledgement?.invoke()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
        ) {
            TextButton(
                onClick = onCancel,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(cancelText, maxLines = 2, softWrap = false)
            }
            Button(
                onClick = onConfirm,
                enabled = confirmEnabled,
                shape = CircleShape,
                colors = if (isDanger) {
                    ButtonDefaults.buttonColors(
                        containerColor = BlurColors.semantic.danger,
                        contentColor = BlurColors.semantic.onDanger
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(confirmText, maxLines = 2, softWrap = false)
            }
        }
    }
}
