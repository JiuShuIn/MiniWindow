package com.jiushuin.miniwindow.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import blur.compose.BlurColors
import blur.compose.BlurLayout
import blur.compose.BlurPageList
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import com.jiushuin.miniwindow.R

private enum class GestureDiagram {
    SWIPE_UP,
    SIDEBAR_TILE,
    TOP_PILL,
    TOP_BOTTOM_EDGES,
    CORNER_RESIZE,
    MINI_AND_DOCK,
}

@Composable
fun GestureGuideScreen(onBack: () -> Unit) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.guide_title),
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("launch") {
                SettingsGroup(stringResource(R.string.guide_group_launch)) {
                    GestureGuideRow(
                        diagram = GestureDiagram.SWIPE_UP,
                        title = stringResource(R.string.guide_swipe_title),
                        description = stringResource(R.string.guide_swipe_desc)
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    GestureGuideRow(
                        diagram = GestureDiagram.SIDEBAR_TILE,
                        title = stringResource(R.string.guide_sidebar_title),
                        description = stringResource(R.string.guide_sidebar_desc)
                    )
                }
            }
            item("window") {
                SettingsGroup(stringResource(R.string.guide_group_window)) {
                    GestureGuideRow(
                        diagram = GestureDiagram.TOP_PILL,
                        title = stringResource(R.string.guide_pill_title),
                        description = stringResource(R.string.guide_pill_desc)
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    GestureGuideRow(
                        diagram = GestureDiagram.TOP_BOTTOM_EDGES,
                        title = stringResource(R.string.guide_edges_title),
                        description = stringResource(R.string.guide_edges_desc)
                    )
                }
            }
            item("resize") {
                SettingsGroup(stringResource(R.string.guide_group_resize)) {
                    GestureGuideRow(
                        diagram = GestureDiagram.CORNER_RESIZE,
                        title = stringResource(R.string.guide_corner_title),
                        description = stringResource(R.string.guide_corner_desc)
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    GestureGuideRow(
                        diagram = GestureDiagram.MINI_AND_DOCK,
                        title = stringResource(R.string.guide_mini_title),
                        description = stringResource(R.string.guide_mini_desc)
                    )
                }
            }
        }
    }
}

@Composable
private fun GestureGuideRow(
    diagram: GestureDiagram,
    title: String,
    description: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = BlurLayout.rowInset, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        GestureDiagramFrame(diagram = diagram)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun GestureDiagramFrame(diagram: GestureDiagram) {
    val primary = MaterialTheme.colorScheme.primary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val surfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val outline = MaterialTheme.colorScheme.outlineVariant
    val cardBg = BlurColors.surfaces.card
    val controlBg = BlurColors.surfaces.control
    val shape = RoundedCornerShape(14.dp)

    Box(
        modifier = Modifier
            .size(width = 72.dp, height = 94.dp)
            .clip(shape)
            .background(controlBg)
            .border(BlurLayout.hairline, BlurColors.surfaces.controlBorder, shape)
            .padding(8.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val phoneStroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val phoneCorner = CornerRadius(w * 0.16f, w * 0.16f)

            // Phone outline frame
            val px = w * 0.08f
            val py = h * 0.04f
            val pw = w * 0.84f
            val ph = h * 0.92f
            drawRoundRect(
                color = cardBg.copy(alpha = 0.72f),
                topLeft = Offset(px, py),
                size = Size(pw, ph),
                cornerRadius = phoneCorner
            )
            drawRoundRect(
                color = outline,
                topLeft = Offset(px, py),
                size = Size(pw, ph),
                cornerRadius = phoneCorner,
                style = phoneStroke
            )

            when (diagram) {
                GestureDiagram.SWIPE_UP -> drawSwipeUp(px, py, pw, ph, primary, primaryContainer, surfaceVariant)
                GestureDiagram.SIDEBAR_TILE -> drawSidebarTile(px, py, pw, ph, primary, primaryContainer, surfaceVariant)
                GestureDiagram.TOP_PILL -> drawTopPill(px, py, pw, ph, primary, primaryContainer, surfaceVariant)
                GestureDiagram.TOP_BOTTOM_EDGES -> drawTopBottomEdges(px, py, pw, ph, primary, primaryContainer, surfaceVariant)
                GestureDiagram.CORNER_RESIZE -> drawCornerResize(px, py, pw, ph, primary, primaryContainer, surfaceVariant)
                GestureDiagram.MINI_AND_DOCK -> drawMiniAndDock(px, py, pw, ph, primary, primaryContainer, surfaceVariant)
            }
        }
    }
}

private fun DrawScope.drawMiniCard(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    fill: Color,
    stroke: Color,
    dashed: Boolean = false
) {
    val radius = CornerRadius(minOf(width, height) * 0.22f)
    drawRoundRect(color = fill, topLeft = Offset(left, top), size = Size(width, height), cornerRadius = radius)
    drawRoundRect(
        color = stroke,
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = radius,
        style = Stroke(
            width = 1.4.dp.toPx(),
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.5.dp.toPx())) else null
        )
    )
}

private fun DrawScope.drawArrow(
    start: Offset,
    end: Offset,
    color: Color,
    headSize: Float = 4.5.dp.toPx(),
    strokeWidth: Float = 1.8.dp.toPx()
) {
    drawLine(color = color, start = start, end = end, strokeWidth = strokeWidth, cap = StrokeCap.Round)
    val dx = end.x - start.x
    val dy = end.y - start.y
    val len = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
    val ux = dx / len
    val uy = dy / len
    val nx = -uy
    val ny = ux
    val wing1 = Offset(end.x - ux * headSize + nx * headSize * 0.65f, end.y - uy * headSize + ny * headSize * 0.65f)
    val wing2 = Offset(end.x - ux * headSize - nx * headSize * 0.65f, end.y - uy * headSize - ny * headSize * 0.65f)
    val head = Path().apply {
        moveTo(wing1.x, wing1.y)
        lineTo(end.x, end.y)
        lineTo(wing2.x, wing2.y)
    }
    drawPath(head, color = color, style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawSwipeUp(
    px: Float, py: Float, pw: Float, ph: Float,
    primary: Color, primaryContainer: Color, muted: Color
) {
    val cx = px + pw * 0.5f
    // Target emerging small window card
    drawMiniCard(
        left = px + pw * 0.22f,
        top = py + ph * 0.19f,
        width = pw * 0.56f,
        height = ph * 0.42f,
        fill = primaryContainer.copy(alpha = 0.85f),
        stroke = primary.copy(alpha = 0.7f),
        dashed = true
    )
    // Bottom nav indicator pill
    val barW = pw * 0.42f
    val barH = 2.6.dp.toPx()
    drawRoundRect(
        color = muted.copy(alpha = 0.45f),
        topLeft = Offset(cx - barW / 2f, py + ph * 0.89f),
        size = Size(barW, barH),
        cornerRadius = CornerRadius(barH)
    )
    // Touch dot & upward swipe arrow
    val startY = py + ph * 0.84f
    val endY = py + ph * 0.46f
    drawCircle(color = primary.copy(alpha = 0.28f), radius = 4.2.dp.toPx(), center = Offset(cx, startY))
    drawCircle(color = primary, radius = 2.1.dp.toPx(), center = Offset(cx, startY))
    drawArrow(start = Offset(cx, startY - 2.dp.toPx()), end = Offset(cx, endY), color = primary)
}

private fun DrawScope.drawSidebarTile(
    px: Float, py: Float, pw: Float, ph: Float,
    primary: Color, primaryContainer: Color, muted: Color
) {
    // Highlighted right-edge sidebar handle
    val handleW = 3.2.dp.toPx()
    val handleH = ph * 0.3f
    val handleLeft = px + pw - handleW * 0.65f
    val handleTop = py + ph * 0.32f
    drawRoundRect(
        color = primary,
        topLeft = Offset(handleLeft, handleTop),
        size = Size(handleW, handleH),
        cornerRadius = CornerRadius(handleW)
    )
    // Floating app picker panel
    val panelW = pw * 0.46f
    val panelH = ph * 0.56f
    val panelLeft = px + pw * 0.34f
    val panelTop = py + ph * 0.19f
    drawMiniCard(panelLeft, panelTop, panelW, panelH, primaryContainer.copy(alpha = 0.8f), primary.copy(alpha = 0.65f))
    // App icon dots inside panel
    val dotR = 2.1.dp.toPx()
    for (row in 0..2) {
        val dy = panelTop + panelH * (0.24f + row * 0.26f)
        drawCircle(color = primary.copy(alpha = 0.72f), radius = dotR, center = Offset(panelLeft + panelW * 0.33f, dy))
        drawCircle(color = muted.copy(alpha = 0.45f), radius = dotR, center = Offset(panelLeft + panelW * 0.69f, dy))
    }
    // Pull inward arrow from right handle
    drawArrow(
        start = Offset(handleLeft - 1.dp.toPx(), handleTop + handleH * 0.5f),
        end = Offset(px + pw * 0.16f, handleTop + handleH * 0.5f),
        color = primary,
        headSize = 3.8.dp.toPx()
    )
}

private fun DrawScope.drawTopPill(
    px: Float, py: Float, pw: Float, ph: Float,
    primary: Color, primaryContainer: Color, muted: Color
) {
    val winL = px + pw * 0.16f
    val winT = py + ph * 0.2f
    val winW = pw * 0.68f
    val winH = ph * 0.6f
    drawMiniCard(winL, winT, winW, winH, primaryContainer.copy(alpha = 0.45f), muted.copy(alpha = 0.55f))
    // Highlighted top pill with 3 dots
    val pillW = winW * 0.52f
    val pillH = 5.4.dp.toPx()
    val pillL = winL + (winW - pillW) / 2f
    val pillT = winT + 3.5.dp.toPx()
    drawRoundRect(color = primary, topLeft = Offset(pillL, pillT), size = Size(pillW, pillH), cornerRadius = CornerRadius(pillH))
    val dotR = 0.9.dp.toPx()
    for (i in -1..1) {
        drawCircle(color = primaryContainer, radius = dotR, center = Offset(pillL + pillW / 2f + i * 3.8.dp.toPx(), pillT + pillH / 2f))
    }
    // Expanded menu bar beneath pill
    val menuW = winW * 0.78f
    val menuH = 8.5.dp.toPx()
    val menuL = winL + (winW - menuW) / 2f
    val menuT = pillT + pillH + 3.5.dp.toPx()
    drawRoundRect(
        color = primaryContainer.copy(alpha = 0.95f),
        topLeft = Offset(menuL, menuT),
        size = Size(menuW, menuH),
        cornerRadius = CornerRadius(menuH)
    )
    for (i in 0..3) {
        val x = menuL + menuW * (0.18f + i * 0.21f)
        drawCircle(color = primary.copy(alpha = 0.85f), radius = 1.4.dp.toPx(), center = Offset(x, menuT + menuH / 2f))
    }
    // Subtle drag cross indicator below menu
    val cx = winL + winW / 2f
    val dragY = winT + winH * 0.68f
    drawArrow(Offset(cx, dragY), Offset(cx + winW * 0.22f, dragY), muted.copy(alpha = 0.6f), headSize = 2.8.dp.toPx(), strokeWidth = 1.3.dp.toPx())
    drawArrow(Offset(cx, dragY), Offset(cx - winW * 0.22f, dragY), muted.copy(alpha = 0.6f), headSize = 2.8.dp.toPx(), strokeWidth = 1.3.dp.toPx())
}

private fun DrawScope.drawTopBottomEdges(
    px: Float, py: Float, pw: Float, ph: Float,
    primary: Color, primaryContainer: Color, muted: Color
) {
    val cx = px + pw * 0.5f
    // Top edge fullscreen zone
    val zoneH = 3.2.dp.toPx()
    val zoneW = pw * 0.56f
    drawRoundRect(
        color = primary,
        topLeft = Offset(cx - zoneW / 2f, py + ph * 0.05f),
        size = Size(zoneW, zoneH),
        cornerRadius = CornerRadius(zoneH)
    )
    // Bottom edge close zone
    drawRoundRect(
        color = muted.copy(alpha = 0.72f),
        topLeft = Offset(cx - zoneW / 2f, py + ph * 0.91f),
        size = Size(zoneW, zoneH),
        cornerRadius = CornerRadius(zoneH)
    )
    // Floating window card in center
    val winL = px + pw * 0.2f
    val winT = py + ph * 0.31f
    val winW = pw * 0.6f
    val winH = ph * 0.38f
    drawMiniCard(winL, winT, winW, winH, primaryContainer.copy(alpha = 0.55f), primary.copy(alpha = 0.65f))
    // Up arrow to fullscreen edge
    drawArrow(Offset(cx, winT - 2.dp.toPx()), Offset(cx, py + ph * 0.13f), primary, headSize = 3.8.dp.toPx())
    // Down arrow to close edge
    drawArrow(Offset(cx, winT + winH + 2.dp.toPx()), Offset(cx, py + ph * 0.87f), muted.copy(alpha = 0.8f), headSize = 3.8.dp.toPx())
}

private fun DrawScope.drawCornerResize(
    px: Float, py: Float, pw: Float, ph: Float,
    primary: Color, primaryContainer: Color, muted: Color
) {
    val winL = px + pw * 0.16f
    val winT = py + ph * 0.18f
    val winW = pw * 0.68f
    val winH = ph * 0.54f
    drawMiniCard(winL, winT, winW, winH, primaryContainer.copy(alpha = 0.45f), muted.copy(alpha = 0.55f))
    // Highlighted curved bottom corner handles
    val arcR = winW * 0.25f
    val arcStroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
    drawArc(
        color = primary,
        startAngle = 90f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(winL, winT + winH - arcR * 2f),
        size = Size(arcR * 2f, arcR * 2f),
        style = arcStroke
    )
    drawArc(
        color = primary,
        startAngle = 0f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(winL + winW - arcR * 2f, winT + winH - arcR * 2f),
        size = Size(arcR * 2f, arcR * 2f),
        style = arcStroke
    )
    // Diagonal double-headed resize indicator from bottom-right corner
    drawArrow(
        start = Offset(winL + winW - 6.dp.toPx(), winT + winH - 6.dp.toPx()),
        end = Offset(px + pw * 0.92f, py + ph * 0.86f),
        color = primary,
        headSize = 3.5.dp.toPx(),
        strokeWidth = 1.6.dp.toPx()
    )
    drawArrow(
        start = Offset(winL + winW - 3.dp.toPx(), winT + winH - 3.dp.toPx()),
        end = Offset(winL + winW * 0.5f, winT + winH * 0.52f),
        color = primary,
        headSize = 3.5.dp.toPx(),
        strokeWidth = 1.6.dp.toPx()
    )
}

private fun DrawScope.drawMiniAndDock(
    px: Float, py: Float, pw: Float, ph: Float,
    primary: Color, primaryContainer: Color, muted: Color
) {
    // Two staggered mini windows near edge
    val mw = pw * 0.28f
    val mh = ph * 0.24f
    val mx = px + pw * 0.52f
    drawMiniCard(mx, py + ph * 0.16f, mw, mh, primaryContainer.copy(alpha = 0.88f), primary)
    drawMiniCard(mx, py + ph * 0.45f, mw, mh, primaryContainer.copy(alpha = 0.65f), muted.copy(alpha = 0.7f))
    // Right edge slim collapsed dock capsule
    val capW = 3.2.dp.toPx()
    val capH = ph * 0.26f
    drawRoundRect(
        color = primary,
        topLeft = Offset(px + pw - capW * 0.65f, py + ph * 0.7f),
        size = Size(capW, capH * 0.72f),
        cornerRadius = CornerRadius(capW)
    )
    // Arrow pushing mini window to right edge capsule
    drawArrow(
        start = Offset(px + pw * 0.16f, py + ph * 0.57f),
        end = Offset(mx - 2.dp.toPx(), py + ph * 0.57f),
        color = primary,
        headSize = 3.8.dp.toPx()
    )
}
