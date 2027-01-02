package blur.compose

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Tier-1 borderless container card separated purely by luminance & generous corner radius.
 */
@Composable
fun ExpressiveCard(
    modifier: Modifier = Modifier,
    color: Color = BlurColors.surfaces.card,
    onClick: (() -> Unit)? = null,
    cardShape: Shape = BlurLayout.card,
    content: @Composable ColumnScope.() -> Unit
) {
    val baseModifier = if (onClick != null) {
        modifier.expressiveClickable(clipShape = cardShape, onClick = onClick)
    } else {
        modifier
    }
    Surface(
        modifier = baseModifier.fillMaxWidth(),
        color = color,
        shape = cardShape,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(content = content)
    }
}

/**
 * Soft tinted 36dp rounded-square icon badge used across home rows, nav rows, and tier cards.
 */
@Composable
fun BlurIconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true
) {
    val isDark = BlurColors.surfaces.isDark
    val containerAlpha = when {
        !enabled -> if (isDark) 0.08f else 0.05f
        isDark -> 0.14f
        else -> 0.09f
    }
    Surface(
        modifier = modifier.size(36.dp),
        color = tint.copy(alpha = containerAlpha),
        shape = BlurLayout.iconContainer,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = tint.copy(alpha = if (enabled) 1f else 0.4f)
            )
        }
    }
}

/**
 * Minimal section heading rendered directly on page canvas.
 */
@Composable
fun ExpressiveSectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall.tnum(),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = BlurLayout.rowInset, end = 16.dp, top = 4.dp, bottom = 12.dp)
            .semantics { heading() }
    )
}

@Composable
fun CompactBadge(
    text: String,
    containerColor: Color = BlurColors.surfaces.control,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        shape = CircleShape
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.tnum(),
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
        )
    }
}

@Composable
fun SettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            ExpressiveSectionLabel(title)
        }
        ExpressiveCard(modifier = modifier, content = content)
    }
}

@Composable
fun SettingsDivider(
    insetStart: Dp = BlurLayout.iconRowInset,
    insetEnd: Dp = BlurLayout.rowInset
) {
    HorizontalDivider(
        modifier = Modifier.padding(start = insetStart, end = insetEnd),
        thickness = 0.5.dp,
        color = BlurColors.surfaces.divider
    )
}

enum class SegmentPosition {
    SINGLE,
    TOP,
    MIDDLE,
    BOTTOM
}

fun segmentShape(position: SegmentPosition): RoundedCornerShape = when (position) {
    SegmentPosition.SINGLE -> BlurLayout.card
    SegmentPosition.TOP -> RoundedCornerShape(
        topStart = 26.dp,
        topEnd = 26.dp,
        bottomStart = 8.dp,
        bottomEnd = 8.dp
    )
    SegmentPosition.MIDDLE -> RoundedCornerShape(8.dp)
    SegmentPosition.BOTTOM -> RoundedCornerShape(
        topStart = 8.dp,
        topEnd = 8.dp,
        bottomStart = 26.dp,
        bottomEnd = 26.dp
    )
}

@Composable
fun SegmentedSettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            ExpressiveSectionLabel(title)
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            content = content
        )
    }
}

@Composable
fun InlineBannerCard(
    text: String,
    containerColor: Color,
    contentColor: Color,
    primaryText: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    primaryEnabled: Boolean = true,
    primaryAnchorId: String? = null,
    cardAnchorId: String? = null,
    overlayController: ExpressiveOverlayController? = null,
    secondaryText: String? = null,
    secondaryEnabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onSecondary: (() -> Unit)? = null
) {
    ExpressiveCard(
        color = containerColor,
        modifier = modifier.optionalModalAnchor(cardAnchorId, overlayController),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleMedium.tnum(),
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.tnum(),
                        color = contentColor.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (secondaryText != null && onSecondary != null) {
                TextButton(
                    onClick = onSecondary,
                    enabled = secondaryEnabled,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = secondaryText,
                        maxLines = 1,
                        softWrap = false,
                        color = contentColor.copy(alpha = if (secondaryEnabled) 1f else 0.45f)
                    )
                }
            }
            Spacer(modifier = Modifier.width(4.dp))
            Button(
                onClick = onPrimary,
                enabled = primaryEnabled,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.optionalModalAnchor(primaryAnchorId, overlayController)
            ) {
                Text(primaryText, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
fun CollapsibleAdvancedCard(
    title: String = stringResource(R.string.blur_advanced_options),
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    ExpressiveCard(modifier = modifier) {
        val headerShape = if (expanded) {
            RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 8.dp, bottomEnd = 8.dp)
        } else {
            BlurLayout.card
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .expressiveClickable(
                    pressedScale = 0.99f,
                    clipShape = headerShape,
                    onClick = onToggle
                )
                .padding(horizontal = BlurLayout.rowInset, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            BlurExpansionChevron(expanded, tint = MaterialTheme.colorScheme.primary)
        }
        BlurExpansion(expanded) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = BlurLayout.rowInset),
                    thickness = 0.5.dp,
                    color = BlurColors.surfaces.divider
                )
                content()
            }
        }
    }
}

/**
 * Full-width inline card-level action button used at the bottom of scrollable settings lists
 * for low-frequency reset/restore or secondary destructive actions instead of a sticky bar.
 */
@Composable
fun BlurActionCardButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    isDanger: Boolean = false,
    anchorId: String? = null,
    overlayController: ExpressiveOverlayController? = null
) {
    val isDark = BlurColors.surfaces.isDark
    val shape = BlurLayout.card
    val accent = if (isDanger) BlurColors.semantic.danger else MaterialTheme.colorScheme.primary
    val container = (if (isDanger) BlurColors.semantic.dangerContainer else MaterialTheme.colorScheme.secondaryContainer)
        .copy(alpha = if (isDark) 0.45f else 0.62f)
    val border = accent.copy(alpha = if (isDark) 0.24f else 0.14f)
    val contentAlpha = if (enabled) 1f else 0.42f

    Surface(
        modifier = modifier
            .optionalModalAnchor(anchorId, overlayController)
            .fillMaxWidth()
            .expressiveClickable(
                enabled = enabled,
                pressedScale = 0.98f,
                clipShape = shape,
                onClick = onClick
            ),
        color = container,
        shape = shape,
        border = BorderStroke(BlurLayout.hairline, border),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = BlurLayout.rowInset, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                    tint = accent.copy(alpha = contentAlpha)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                color = accent.copy(alpha = contentAlpha),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun BlurTierCardHeader(
    title: String,
    subtitle: String?,
    valueText: String,
    icon: ImageVector,
    active: Boolean,
    expanded: Boolean,
    headerShape: RoundedCornerShape,
    onToggleExpand: () -> Unit
) {
    val highlightPill = active || expanded
    val badgeTint by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = ExpressiveMotion.ColorEffectsFast,
        label = "tierBadgeTint"
    )
    val pillBg by animateColorAsState(
        targetValue = if (highlightPill) MaterialTheme.colorScheme.secondaryContainer else BlurColors.surfaces.control,
        animationSpec = ExpressiveMotion.ColorEffectsFast,
        label = "tierPillBg"
    )
    val pillFg by animateColorAsState(
        targetValue = if (highlightPill) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = ExpressiveMotion.ColorEffectsFast,
        label = "tierPillFg"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .expressiveClickable(
                pressedScale = 0.99f,
                clipShape = headerShape,
                onClick = onToggleExpand
            )
            .padding(horizontal = BlurLayout.rowInset, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BlurIconBadge(icon = icon, tint = badgeTint)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Surface(
            color = pillBg,
            shape = CircleShape,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Row(
                modifier = Modifier.padding(start = 11.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMedium.tnum(),
                    color = pillFg,
                    maxLines = 1,
                    softWrap = false
                )
                BlurExpansionChevron(
                    open = expanded,
                    modifier = Modifier.size(16.dp),
                    tint = pillFg
                )
            }
        }
    }
}

/**
 * Segmented card with an isolated expandable header, optional quick-action content slot,
 * and an animated fine-tuning drawer powered by [BlurExpansion].
 */
@Composable
fun BlurExpandableTierCard(
    title: String,
    valueText: String,
    icon: ImageVector,
    position: SegmentPosition = SegmentPosition.SINGLE,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    active: Boolean = false,
    expanded: Boolean = false,
    onToggleExpand: () -> Unit,
    quickContent: (@Composable ColumnScope.() -> Unit)? = null,
    expandedContent: @Composable ColumnScope.() -> Unit
) {
    val cardShape = segmentShape(position)
    val headerShape = RoundedCornerShape(
        topStart = cardShape.topStart,
        topEnd = cardShape.topEnd,
        bottomStart = CornerSize(8.dp),
        bottomEnd = CornerSize(8.dp)
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = BlurColors.surfaces.card,
        shape = cardShape,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            BlurTierCardHeader(
                title = title,
                subtitle = subtitle,
                valueText = valueText,
                icon = icon,
                active = active,
                expanded = expanded,
                headerShape = headerShape,
                onToggleExpand = onToggleExpand
            )
            quickContent?.invoke(this)
            BlurExpansion(visible = expanded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    expandedContent()
                }
            }
        }
    }
}

data class FramelessMetric(
    val value: String,
    val label: String,
    val color: Color? = null,
    val unit: String? = null
)

@Composable
fun FramelessMetricStrip(
    metrics: List<FramelessMetric>,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 6.dp
) {
    val valueStyle = if (metrics.size >= 4) {
        MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Medium).tnum()
    } else {
        MaterialTheme.typography.titleLarge.tnum()
    }
    if (metrics.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 6.dp)) {
        val compact = metrics.size >= 4 && maxWidth < 300.dp * LocalDensity.current.fontScale
        val columns = if (compact) 2 else metrics.size
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            metrics.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (columns >= 4) 6.dp else 12.dp)) {
                    group.forEach { m ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = buildAnnotatedString {
                                    append(if (m.value == "--") "—" else m.value)
                                    val unitText = m.unit.takeUnless { m.value == "--" }
                                    if (!unitText.isNullOrBlank()) {
                                        if (unitText != "%" && unitText != "°C") {
                                            append(" ")
                                        }
                                        withStyle(
                                            SpanStyle(
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        ) {
                                            append(unitText)
                                        }
                                    }
                                },
                                style = valueStyle,
                                color = m.color ?: MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = m.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.PreferenceLabel(title: String, summary: String?, enabled: Boolean) {
    val alpha = if (enabled) 1f else 0.42f
    Text(
        title,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal).tnum(),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
    )
    if (!summary.isNullOrBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(
            summary,
            style = MaterialTheme.typography.bodySmall.tnum(),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
        )
    }
}

/**
 * Tier-2 bordered interactive trigger row living inside a borderless ExpressiveCard.
 * Register [anchorId] so tapping smoothly morphs this box into a centered modal.
 */
@Composable
fun TriggerRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    anchorId: String? = null,
    overlayController: ExpressiveOverlayController? = null,
    onClick: () -> Unit
) {
    val triggerShape = BlurLayout.control
    Surface(
        modifier = modifier
            .optionalModalAnchor(anchorId, overlayController)
            .fillMaxWidth()
            .expressiveClickable(
                enabled = enabled,
                clipShape = triggerShape,
                onClick = onClick
            ),
        color = BlurColors.surfaces.control,
        shape = triggerShape,
        border = BorderStroke(BlurLayout.hairline, BlurColors.surfaces.controlBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.42f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge.tnum(),
                color = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.42f),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.6f else 0.3f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun CompactSwitchRow(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    subtitle: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    val view = LocalView.current
    // One switch target and one accessibility action across the entire preference.
    Row(
        Modifier.fillMaxWidth().clip(BlurLayout.control)
            .toggleable(checked, enabled, Role.Switch) {
                view.performBlurTick()
                onCheckedChange(it)
            }
            .heightIn(min = 66.dp).padding(horizontal = BlurLayout.rowInset, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) { PreferenceLabel(title, subtitle, enabled) }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
fun RadioSettingRow(
    title: String,
    summary: String? = null,
    selected: Boolean,
    enabled: Boolean,
    preview: (@Composable () -> Unit)? = null,
    onSelect: () -> Unit
) {
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth().clip(BlurLayout.control)
            .selectable(selected, enabled, Role.RadioButton) {
                view.performBlurTick()
                onSelect()
            }
            .heightIn(min = 62.dp).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, enabled = enabled, onClick = null)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) { PreferenceLabel(title, summary, enabled) }
        if (preview != null) {
            Spacer(Modifier.width(12.dp))
            preview()
        }
    }
}

@Composable
fun SettingNavRow(
    title: String,
    summary: String? = null,
    icon: ImageVector,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeContainerColor: Color = BlurColors.surfaces.control,
    badgeContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
    showChevron: Boolean = false,
    clipShape: Shape = BlurLayout.control,
    anchorId: String? = null,
    overlayController: ExpressiveOverlayController? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .optionalModalAnchor(anchorId, overlayController)
            .fillMaxWidth()
            .expressiveClickable(
                enabled = enabled,
                pressedScale = 0.985f,
                clipShape = clipShape,
                onClick = onClick
            )
            .heightIn(min = 68.dp)
            .padding(start = BlurLayout.rowInset, end = 16.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BlurIconBadge(icon = icon, tint = iconTint, enabled = enabled)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) { PreferenceLabel(title, summary, enabled) }
        if (!badgeText.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            CompactBadge(
                text = badgeText,
                containerColor = badgeContainerColor,
                contentColor = badgeContentColor
            )
        }
        if (showChevron) {
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.55f else 0.3f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun SettingInfoRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = BlurLayout.rowInset, vertical = 15.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.tnum(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.35f, fill = false)
        )
    }
}
