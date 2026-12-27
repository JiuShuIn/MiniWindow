package blur.compose

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun BlurHomeRow(
    title: String,
    icon: ImageVector,
    value: String? = null,
    warning: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val large = LocalDensity.current.fontScale > 1.2f
    Row(
        Modifier.fillMaxWidth()
            .expressiveClickable(clipShape = BlurLayout.control, pressedScale = 0.989f) { onClick() }
            .heightIn(min = 58.dp)
            .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = colors.onSurfaceVariant)
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (large && value != null) {
                Text(value, style = MaterialTheme.typography.bodySmall.tnum(),
                    color = if (warning) BlurColors.semantic.warning else colors.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(8.dp))
        if (!large && value != null) {
            Text(value, style = MaterialTheme.typography.bodyMedium.tnum(),
                color = if (warning) BlurColors.semantic.warning else colors.onSurfaceVariant)
        }
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = colors.outline)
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
    val topInset = WindowInsets.statusBars.union(WindowInsets.displayCutout)
        .asPaddingValues().calculateTopPadding()
    val barBottom = topInset + BlurLayout.top
    val threshold = with(LocalDensity.current) { BlurLayout.reveal.toPx() }
    fun offsetPx() = if (scroll.firstVisibleItemIndex > 0) Float.MAX_VALUE
        else scroll.firstVisibleItemScrollOffset.toFloat()
    val progress = remember(scroll, threshold) {
        { (offsetPx() / threshold).coerceIn(0f, 1f) }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().captureBlurBackdrop(layer, BlurColors.surfaces.canvas)) {
            HomeList(
                state = scroll,
                insets = PaddingValues(top = barBottom, bottom = dockGap()),
                active = available,
                content = content
            )
        }
        BlurGlassTopBackdrop(layer, progress,
            Modifier.fillMaxWidth().height(barBottom + BlurLayout.topFeather))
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
                    scaleX = (22f + 8f * remaining / travel) / 30f
                    scaleY = scaleX
                }.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 40.sp),
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false
            )
            actions()
        }
        if (isBusy) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = barBottom).height(2.dp))
        }
    }
}
