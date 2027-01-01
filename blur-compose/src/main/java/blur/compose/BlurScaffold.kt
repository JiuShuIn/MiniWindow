package blur.compose

import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal fun blurDockedBottomGap(inset: Dp) = maxOf(inset, BlurLayout.minGap)

@Composable
internal fun dockGap() = blurDockedBottomGap(
    WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
)

@Composable
private fun topSystemInset(): Dp =
    WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()

/** Gradient and solid edges draw their own backgrounds and never sample the page. */
@Composable
private fun Modifier.pageBackdrop(layer: BlurBackdropState, base: Color): Modifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocalBlurFallback.current == BlurFallbackMode.LIQUID_GLASS)
        captureBlurBackdrop(layer, base)
    else background(base)

@Composable
private fun rememberScrollRevealProgress(list: LazyListState): () -> Float {
    val threshold = with(LocalDensity.current) { BlurLayout.reveal.toPx() }
    return remember(list, threshold) {
        {
            if (list.firstVisibleItemIndex > 0) 1f
            else (list.firstVisibleItemScrollOffset / threshold).coerceIn(0f, 1f)
        }
    }
}

@Composable
private fun TopGlassBarChrome(
    layer: BlurBackdropState,
    list: LazyListState,
    barBottom: Dp,
    progress: () -> Float,
    isBusy: Boolean
) {
    BlurGlassTopBackdrop(
        state = layer,
        progress = progress,
        modifier = Modifier.fillMaxWidth().height(barBottom + BlurLayout.topFeather),
        scrollKey = { list.blurScrollKey() }
    )
    if (isBusy) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = barBottom).height(2.dp))
    }
}

internal fun focusDistance(offset: Float, size: Float, height: Float, top: Float, bottom: Float): Float {
    val end = height - bottom
    return when {
        offset < top || size > end - top -> offset - top
        offset + size > end -> offset + size - end
        else -> 0f
    }
}

private val LocalPageList = staticCompositionLocalOf<LazyListState> { error("Missing page host") }

// Keep the position while the home page is covered, but never carry a drag or fling
// across a page change, a system gesture or a window focus change.
@Composable
internal fun HomeList(
    state: LazyListState,
    insets: PaddingValues,
    active: Boolean,
    content: LazyListScope.() -> Unit
) {
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(state, active, focused) {
        if (!active || !focused) state.stopScroll(MutatePriority.PreventUserInput)
    }
    BlurPageList(
        insets = insets,
        state = state,
        scrollEnabled = active,
        topGap = BlurLayout.homeTitleTravel + BlurLayout.homeContentTopGap,
        bottomGap = BlurLayout.pageBottomGap,
        itemGap = BlurLayout.homeSectionGap,
        content = content
    )
}

@Composable
fun BlurHomeRow(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    showBadgeDot: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .expressiveClickable(clipShape = BlurLayout.control, pressedScale = 0.988f) { onClick() }
            .heightIn(min = 64.dp)
            .padding(start = BlurLayout.rowInset, end = 16.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(36.dp)) {
            BlurIconBadge(icon = icon, tint = iconTint)
            if (showBadgeDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 2.dp, y = (-2).dp)
                        .size(9.dp)
                        .background(BlurColors.semantic.danger, CircleShape)
                        .border(1.5.dp, BlurColors.surfaces.card, CircleShape)
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(12.dp))
        Icon(
            Icons.Rounded.ChevronRight,
            null,
            Modifier.size(18.dp),
            tint = colors.onSurfaceVariant.copy(alpha = 0.55f)
        )
    }
}

@Composable
fun BlurHomeScaffold(
    title: String,
    active: Boolean = true,
    isBusy: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit
) {
    val scroll = rememberLazyListState()
    val layer = rememberBlurBackdropState()
    val available = active && LocalOverlayController.current.activeRequest == null
    val topInset = topSystemInset()
    val barBottom = topInset + BlurLayout.top
    val progress = rememberScrollRevealProgress(scroll)
    fun offsetPx() = if (scroll.firstVisibleItemIndex > 0) Float.MAX_VALUE
        else scroll.firstVisibleItemScrollOffset.toFloat()
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().pageBackdrop(layer, BlurColors.surfaces.canvas)) {
            HomeList(
                state = scroll,
                insets = PaddingValues(top = barBottom, bottom = dockGap()),
                active = available,
                content = content
            )
        }
        TopGlassBarChrome(layer, scroll, barBottom, progress, isBusy)
        Row(
            Modifier.fillMaxWidth().padding(top = topInset, start = 24.dp, end = 12.dp)
                .offset {
                    IntOffset(0, (BlurLayout.homeTitleTravel.toPx() - offsetPx()).coerceAtLeast(0f).roundToInt())
                }
                .height(BlurLayout.top),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // One title follows the list until it docks. Keep the scroll read out of composition.
            Text(
                text = title,
                modifier = Modifier.weight(1f).graphicsLayer {
                    val travel = BlurLayout.homeTitleTravel.toPx()
                    val remaining = (travel - offsetPx()).coerceIn(0f, travel)
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    scaleX = (22f + 12f * remaining / travel) / 34f
                    scaleY = scaleX
                }.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false
            )
            actions()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BlurPageList(
    insets: PaddingValues,
    state: LazyListState = LocalPageList.current,
    scrollEnabled: Boolean = true,
    topGap: Dp = BlurLayout.pageTopGap,
    bottomGap: Dp = BlurLayout.pageBottomGap,
    itemGap: Dp = BlurLayout.sectionGap,
    content: LazyListScope.() -> Unit
) {
    val density = LocalDensity.current
    val top = insets.calculateTopPadding()
    val bottom = insets.calculateBottomPadding()
    val spec = remember(top, bottom, density) {
        val first = with(density) { top.toPx() }
        val last = with(density) { bottom.toPx() }
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
                focusDistance(offset, size, containerSize, first, last)
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            userScrollEnabled = scrollEnabled,
            contentPadding = PaddingValues(
                start = BlurLayout.gutter, end = BlurLayout.gutter,
                top = top + topGap, bottom = bottom + bottomGap
            ),
            verticalArrangement = Arrangement.spacedBy(itemGap),
            content = content
        )
    }
}

/**
 * One visual card per section, one lazy item per row. Only the two outer edges are rounded.
 * The host list uses zero item spacing and puts the gaps on its headings.
 */
fun <T> LazyListScope.blurCardRows(
    rows: List<T>,
    rowType: String,
    id: (T) -> String,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    itemsIndexed(rows, key = { _, row -> "$rowType:${id(row)}" }, contentType = { _, _ -> rowType }) { index, row ->
        val shape = when {
            rows.size == 1 -> BlurLayout.card
            index == 0 -> BlurLayout.card.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp))
            index == rows.lastIndex -> BlurLayout.card.copy(topStart = CornerSize(0.dp), topEnd = CornerSize(0.dp))
            else -> RectangleShape
        }
        ExpressiveCard(cardShape = shape) { content(row) }
    }
}

@Composable
fun SettingsSubPageScaffold(
    title: String,
    isBusy: Boolean = false,
    onNavigateBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    list: LazyListState = rememberLazyListState(),
    titleContent: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    val view = LocalView.current
    val layer = rememberBlurBackdropState()
    val topInset = topSystemInset()
    val barHeight = BlurLayout.detailTop
    val barBottom = topInset + barHeight
    val progress = rememberScrollRevealProgress(list)
    val bottom = dockGap()
    val bg = BlurColors.surfaces.canvas
    CompositionLocalProvider(LocalPageList provides list) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().pageBackdrop(layer, bg)) {
                content(PaddingValues(top = barBottom, bottom = bottom))
            }
            TopGlassBarChrome(layer, list, barBottom, progress, isBusy)
            Row(
                Modifier.fillMaxWidth().padding(top = topInset, start = 6.dp, end = 10.dp)
                    .height(barHeight),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { view.performBlurTick(); onNavigateBack() }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.blur_navigate_back))
                }
                Spacer(Modifier.width(8.dp))
                if (titleContent != null) {
                    Box(Modifier.weight(1f)) { titleContent() }
                } else {
                    Text(
                        title, Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
                    )
                }
                actions()
            }
        }
    }
}
