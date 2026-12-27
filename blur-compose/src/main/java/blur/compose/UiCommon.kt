package blur.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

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
        color = MaterialTheme.colorScheme.primary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 9.dp)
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
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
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
    val anchorModifier = if (anchorId != null && overlayController != null) {
        modifier.modalAnchor(anchorId, overlayController)
    } else {
        modifier
    }
    val triggerShape = BlurLayout.control
    Surface(
        modifier = anchorModifier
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
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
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
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.8f else 0.35f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ColumnScope.PreferenceLabel(title: String, summary: String?, enabled: Boolean) {
    val alpha = if (enabled) 1f else 0.42f
    Text(title, style = MaterialTheme.typography.bodyLarge.tnum(),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
    if (!summary.isNullOrBlank()) {
        Spacer(Modifier.height(2.dp))
        Text(summary, style = MaterialTheme.typography.bodySmall.tnum(),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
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
            .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 13.dp),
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
    summary: String,
    selected: Boolean,
    enabled: Boolean,
    preview: (@Composable () -> Unit)? = null,
    onSelect: () -> Unit
) {
    val view = LocalView.current
    Row(Modifier.fillMaxWidth().clip(BlurLayout.control)
        .selectable(selected, enabled, Role.RadioButton) {
            view.performBlurTick()
            onSelect()
        }
        .heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, enabled = enabled, onClick = null)
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) { PreferenceLabel(title, summary, enabled) }
        if (preview != null) {
            Spacer(Modifier.width(12.dp))
            preview()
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
        MaterialTheme.typography.titleMedium.tnum()
    } else {
        MaterialTheme.typography.titleLarge.tnum()
    }
    if (metrics.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 2.dp)) {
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
                                fontWeight = FontWeight.Medium,
                                color = m.color ?: MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = m.label,
                                style = MaterialTheme.typography.labelSmall,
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

// Top-level material tabs select pages. Segmented controls below only filter the current page.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> SettingsTabs(
    items: List<T>,
    selected: T,
    title: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    val view = LocalView.current
    PrimaryTabRow(selectedTabIndex = items.indexOf(selected), containerColor = Color.Transparent, divider = {}) {
        items.forEach { item ->
            Tab(
                selected = selected == item, enabled = enabled,
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = {
                    if (item != selected) {
                        view.performBlurTick()
                        onSelect(item)
                    }
                },
                text = { Text(title(item), style = MaterialTheme.typography.titleSmall) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> ExpressiveSegmentedRow(
    items: List<T>,
    selected: T?,
    labelOf: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        items.forEachIndexed { index, item ->
            val isSel = item == selected
            SegmentedButton(
                selected = isSel,
                enabled = enabled,
                onClick = {
                    view.performBlurTick()
                    onSelect(item)
                },
                icon = {
                    if (items.size < 3) {
                        SegmentedButtonDefaults.Icon(isSel)
                    }
                },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = items.size),
                border = SegmentedButtonDefaults.borderStroke(
                    color = BlurColors.surfaces.controlBorder,
                    width = BlurLayout.hairline
                ),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    activeContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    inactiveContainerColor = BlurColors.surfaces.control,
                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            ) {
                Text(
                    text = labelOf(item),
                    style = MaterialTheme.typography.labelMedium.tnum(),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun SliderHeader(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.tnum(),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun CompactNumericBox(
    value: String,
    unit: String,
    keyboardType: KeyboardType,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
    onFocusLost: () -> Unit = {}
) {
    Surface(
        modifier = modifier,
        color = BlurColors.surfaces.control,
        shape = BlurLayout.control,
        border = BorderStroke(BlurLayout.hairline, BlurColors.surfaces.controlBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            BasicTextField(
                value = value,
                enabled = enabled,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.tnum().copy(
                    color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = KeyboardActions(onDone = { onDone() }),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .widthIn(min = 48.dp)
                    .onFocusChanged { if (!it.isFocused) onFocusLost() }
            )
            if (unit.isNotEmpty()) {
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
fun IntSliderInputRow(
    label: String,
    value: Int,
    range: IntRange,
    unit: String,
    step: Int = 1,
    helper: String? = null,
    enabled: Boolean = true,
    onValueChange: (Int) -> Unit
) {
    val view = LocalView.current
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if (text.toIntOrNull() != value) {
            text = value.toString()
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!helper.isNullOrBlank()) {
                    Text(
                        text = helper,
                        style = MaterialTheme.typography.labelSmall.tnum(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            CompactNumericBox(
                value = text,
                unit = unit,
                enabled = enabled,
                keyboardType = if (range.first < 0) KeyboardType.Text else KeyboardType.Number,
                onValueChange = { raw ->
                    val filtered = raw.filter { it.isDigit() || (range.first < 0 && it == '-') }
                    text = filtered
                    val parsed = filtered.toIntOrNull()
                    if (parsed != null && parsed in range) {
                        onValueChange(parsed)
                    }
                },
                onFocusLost = {
                    val parsed = text.toIntOrNull()
                    if (parsed == null || parsed !in range) {
                        text = value.toString()
                    }
                },
                modifier = Modifier.widthIn(min = 104.dp, max = 128.dp)
            )
        }
        val span = (range.last - range.first).coerceAtLeast(1)
        val stepsCount = if (step > 1) {
            val rawSteps = (span / step - 1).coerceAtLeast(0)
            if (rawSteps in 1..20) rawSteps else 0
        } else {
            0
        }
        Slider(
            value = value.coerceIn(range).toFloat(),
            enabled = enabled,
            onValueChange = { raw ->
                val snapped = if (step > 1) {
                    val idx = ((raw - range.first) / step).roundToInt()
                    (range.first + idx * step).coerceIn(range)
                } else {
                    raw.roundToInt().coerceIn(range)
                }
                if (snapped != value) {
                    view.performBlurTick()
                    onValueChange(snapped)
                }
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = stepsCount
        )
    }
}

@Composable
fun FloatSliderInputRow(
    label: String,
    value: Float,
    minVal: Float,
    maxVal: Float,
    unit: String,
    decimals: Int = 1,
    helper: String? = null,
    onValueChange: (Float) -> Unit
) {
    val view = LocalView.current
    val fmt = remember(decimals) { "%.${decimals}f" }
    val tol = remember(decimals) {
        0.5f / Math.pow(10.0, decimals.coerceAtLeast(0).toDouble()).toFloat()
    }
    var text by remember { mutableStateOf(String.format(Locale.US, fmt, value)) }
    LaunchedEffect(value) {
        val parsed = text.toFloatOrNull()
        if (parsed == null || kotlin.math.abs(parsed - value) >= tol) {
            text = String.format(Locale.US, fmt, value)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!helper.isNullOrBlank()) {
                    Text(
                        text = helper,
                        style = MaterialTheme.typography.labelSmall.tnum(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            CompactNumericBox(
                value = text,
                unit = unit,
                keyboardType = KeyboardType.Decimal,
                onValueChange = { raw ->
                    val filtered = raw.filter { it.isDigit() || it == '.' }
                    text = filtered
                    val parsed = filtered.toFloatOrNull()
                    if (parsed != null && parsed in minVal..maxVal) {
                        onValueChange(parsed)
                    }
                },
                onFocusLost = {
                    val parsed = text.toFloatOrNull()
                    if (parsed == null || parsed !in minVal..maxVal) {
                        text = String.format(Locale.US, fmt, value)
                    }
                },
                modifier = Modifier.widthIn(min = 104.dp, max = 128.dp)
            )
        }
        Slider(
            value = value.coerceIn(minVal, maxVal),
            onValueChange = { raw ->
                val factor = if (decimals <= 0) 1f else Math.pow(10.0, decimals.toDouble()).toFloat()
                val rounded = ((raw * factor).roundToInt() / factor).coerceIn(minVal, maxVal)
                if (kotlin.math.abs(rounded - value) >= tol * 0.5f) {
                    view.performBlurTick()
                    onValueChange(rounded)
                }
            },
            valueRange = minVal..maxVal
        )
    }
}

@Composable
fun ModalConfirmContent(
    message: String,
    confirmText: String,
    isDanger: Boolean = false,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    acknowledgement: (@Composable () -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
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
                Text("取消", maxLines = 2, softWrap = false)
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
fun SettingsDivider(insetStart: Dp = 68.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = insetStart, end = 16.dp),
        thickness = 0.6.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    )
}

@Composable
private fun SettingRowInner(
    title: String,
    summary: String?,
    icon: ImageVector,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    badgeText: String?,
    badgeContainerColor: Color,
    badgeContentColor: Color,
    enabled: Boolean,
    showChevron: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = iconTint.copy(alpha = if (enabled) 1f else 0.4f))
        Spacer(Modifier.width(20.dp))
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
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.78f else 0.35f),
                modifier = Modifier.size(20.dp)
            )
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
    val anchorModifier = if (anchorId != null && overlayController != null) {
        modifier.modalAnchor(anchorId, overlayController)
    } else {
        modifier
    }
    SettingRowInner(
        title = title,
        summary = summary,
        icon = icon,
        iconTint = iconTint,
        badgeText = badgeText,
        badgeContainerColor = badgeContainerColor,
        badgeContentColor = badgeContentColor,
        enabled = enabled,
        showChevron = showChevron,
        modifier = anchorModifier
            .fillMaxWidth()
            .expressiveClickable(
                enabled = enabled,
                pressedScale = 0.985f,
                clipShape = clipShape,
                onClick = onClick
            )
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
        topStart = 24.dp,
        topEnd = 24.dp,
        bottomStart = 6.dp,
        bottomEnd = 6.dp
    )
    SegmentPosition.MIDDLE -> RoundedCornerShape(6.dp)
    SegmentPosition.BOTTOM -> RoundedCornerShape(
        topStart = 6.dp,
        topEnd = 6.dp,
        bottomStart = 24.dp,
        bottomEnd = 24.dp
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
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content
        )
    }
}

@Composable
fun SegmentedSettingRow(
    title: String,
    summary: String? = null,
    icon: ImageVector,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    position: SegmentPosition,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeContainerColor: Color = BlurColors.surfaces.control,
    badgeContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
    showChevron: Boolean = false,
    anchorId: String? = null,
    overlayController: ExpressiveOverlayController? = null,
    onClick: () -> Unit
) {
    val shape = segmentShape(position)
    val anchorModifier = if (anchorId != null && overlayController != null) {
        modifier.modalAnchor(anchorId, overlayController)
    } else {
        modifier
    }
    Surface(
        modifier = anchorModifier
            .fillMaxWidth()
            .expressiveClickable(
                enabled = enabled,
                pressedScale = 0.985f,
                clipShape = shape,
                onClick = onClick
            ),
        color = BlurColors.surfaces.card,
        shape = shape,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        SettingRowInner(
            title = title,
            summary = summary,
            icon = icon,
            iconTint = iconTint,
            badgeText = badgeText,
            badgeContainerColor = badgeContainerColor,
            badgeContentColor = badgeContentColor,
            enabled = enabled,
            showChevron = showChevron,
            modifier = Modifier.fillMaxWidth()
        )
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
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.tnum(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.35f, fill = false)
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
    val cardMod = if (cardAnchorId != null && overlayController != null) {
        modifier.modalAnchor(cardAnchorId, overlayController)
    } else {
        modifier
    }
    ExpressiveCard(color = containerColor, modifier = cardMod, onClick = onClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleSmall.tnum(),
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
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
            val btnMod = if (primaryAnchorId != null && overlayController != null) {
                Modifier.modalAnchor(primaryAnchorId, overlayController)
            } else {
                Modifier
            }
            Button(
                onClick = onPrimary,
                enabled = primaryEnabled,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = btnMod
            ) {
                Text(primaryText, maxLines = 1, softWrap = false)
            }
        }
    }
}

internal fun blurDockedBottomGap(inset: Dp) = maxOf(inset, BlurLayout.minGap)

@Composable
internal fun dockGap() = blurDockedBottomGap(
    WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
)

internal fun focusDistance(offset: Float, size: Float, height: Float, top: Float, bottom: Float): Float {
    val end = height - bottom
    return when {
        offset < top || size > end - top -> offset - top
        offset + size > end -> offset + size - end
        else -> 0f
    }
}

private val LocalPageList = staticCompositionLocalOf<LazyListState> { error("Missing page host") }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BlurPageList(
    insets: PaddingValues,
    state: LazyListState = LocalPageList.current,
    scrollEnabled: Boolean = true,
    topGap: Dp = 8.dp,
    bottomGap: Dp = 12.dp,
    itemGap: Dp = 12.dp,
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
    bottomBar: (@Composable () -> Unit)? = null,
    list: LazyListState = rememberLazyListState(),
    titleContent: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    val view = LocalView.current
    val layer = rememberBlurBackdropState()
    val topInset = WindowInsets.statusBars.union(WindowInsets.displayCutout)
        .asPaddingValues().calculateTopPadding()
    val barHeight = BlurLayout.detailTop
    val threshold = with(LocalDensity.current) { BlurLayout.reveal.toPx() }
    val progress = remember(list, threshold) {
        {
            if (list.firstVisibleItemIndex > 0) 1f
            else (list.firstVisibleItemScrollOffset / threshold).coerceIn(0f, 1f)
        }
    }
    val bottom = dockGap() + if (bottomBar != null) BlurLayout.dock + BlurLayout.bottomFeather else 0.dp
    val bg = BlurColors.surfaces.canvas
    CompositionLocalProvider(LocalBlurBackdropLayer provides layer, LocalPageList provides list) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().captureBlurBackdrop(layer, bg)) {
                content(PaddingValues(top = topInset + barHeight, bottom = bottom))
            }
            BlurGlassTopBackdrop(layer, progress,
                Modifier.fillMaxWidth().height(topInset + barHeight + BlurLayout.topFeather))
            Row(
                Modifier.fillMaxWidth().padding(top = topInset, start = 4.dp, end = 8.dp)
                    .height(barHeight),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { view.performBlurTick(); onNavigateBack() }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                }
                Spacer(Modifier.width(12.dp))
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
            if (isBusy) LinearProgressIndicator(
                Modifier.fillMaxWidth().padding(top = topInset + barHeight).height(2.dp)
            )
            if (bottomBar != null) Box(Modifier.align(Alignment.BottomCenter)) { bottomBar() }
        }
    }
}

@Composable
fun SubPageBottomBar(content: @Composable RowScope.() -> Unit) {
    Box(Modifier.fillMaxWidth()) {
        val list = LocalPageList.current
        BlurGlassBottomBackdrop(checkNotNull(LocalBlurBackdropLayer.current), Modifier.matchParentSize()) {
            if (list.canScrollForward) 1f else 0f
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(start = BlurLayout.gutter, end = BlurLayout.gutter,
                    top = BlurLayout.bottomFeather, bottom = dockGap())
                .heightIn(min = BlurLayout.dock),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

@Composable
fun ActionStatusPill(
    label: String?,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = !label.isNullOrBlank(),
        enter = fadeIn(ExpressiveMotion.EffectsFast) + scaleIn(
            animationSpec = ExpressiveMotion.SpatialFast,
            initialScale = 0.88f
        ),
        exit = fadeOut(ExpressiveMotion.EffectsFast) + scaleOut(
            animationSpec = ExpressiveMotion.EffectsFast,
            targetScale = 0.90f
        ),
        modifier = modifier
    ) {
        Surface(
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shape = CircleShape,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.inversePrimary
                )
                Text(
                    text = label.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun BusyPillButton(
    text: String,
    busyText: String,
    isBusy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled && !isBusy,
        shape = CircleShape,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = LocalContentColor.current
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(busyText, maxLines = 1, softWrap = false)
        } else {
            Text(text, maxLines = 1, softWrap = false)
        }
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
fun CollapsibleAdvancedCard(
    title: String = "高级选项",
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    ExpressiveCard(modifier = modifier) {
        val headerShape = if (expanded) {
            RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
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
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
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
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.6.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                content()
            }
        }
    }
}

internal const val MONITOR_VISIBLE_POINTS = 30

data class ChartSeries(
    val key: String,
    val label: String,
    val color: Color,
    val values: List<Float>,
    val currentText: String
)

@Composable
fun MonitorLineChart(
    series: List<ChartSeries>,
    minVal: Float,
    maxVal: Float,
    yLabelFormatter: (Float) -> String,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 140.dp,
    maxPoints: Int = 40,
    selectedKey: String? = null,
    showAreaForSingleOrSelected: Boolean = true
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
    val span = (maxVal - minVal).coerceAtLeast(1e-3f)
    val midVal = (minVal + maxVal) * 0.5f
    val effectiveMax = maxPoints.coerceAtMost(MONITOR_VISIBLE_POINTS)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .width(38.dp)
                .height(chartHeight),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            listOf(maxVal, midVal, minVal).forEach { tick ->
                Text(
                    text = yLabelFormatter(tick),
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(chartHeight)
        ) {
            val padH = 5.dp.toPx()
            val padV = 6.dp.toPx()
            val cw = (size.width - padH * 2f).coerceAtLeast(1f)
            val ch = (size.height - padV * 2f).coerceAtLeast(1f)

            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
            listOf(0f, 0.5f, 1f).forEach { f ->
                val gy = padV + f * ch
                drawLine(
                    color = gridColor,
                    start = Offset(padH, gy),
                    end = Offset(padH + cw, gy),
                    strokeWidth = 0.6.dp.toPx(),
                    pathEffect = dash
                )
            }

            val orderedSeries = if (selectedKey == null) {
                series
            } else {
                series.sortedBy { if (it.key == selectedKey) 1 else 0 }
            }
            val seriesMaxCount = orderedSeries.maxOfOrNull { it.values.takeLast(effectiveMax).size } ?: 0
            val effectiveSlots = maxOf(seriesMaxCount, 8).coerceAtMost(effectiveMax)
            val stepX = cw / (effectiveSlots - 1).coerceAtLeast(1)

            orderedSeries.forEach { s ->
                val vals = s.values.takeLast(effectiveMax)
                if (vals.isEmpty()) return@forEach
                val alpha = if (selectedKey != null && s.key != selectedKey) 0.22f else 1f
                val n = vals.size
                val pts = List(n) { idx ->
                    val x = if (n == 1) padH + cw else padH + cw - (n - 1 - idx) * stepX
                    val frac = ((vals[idx] - minVal) / span).coerceIn(0f, 1f)
                    val y = padV + (1f - frac) * ch
                    Offset(x, y)
                }

                if (pts.size >= 2) {
                    val strokePath = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1 until pts.size) {
                            val prev = pts[i - 1]
                            val cur = pts[i]
                            val midX = (prev.x + cur.x) * 0.5f
                            cubicTo(midX, prev.y, midX, cur.y, cur.x, cur.y)
                        }
                    }

                    if (showAreaForSingleOrSelected && (series.size == 1 || s.key == selectedKey)) {
                        val fillPath = Path().apply {
                            addPath(strokePath)
                            lineTo(pts.last().x, padV + ch)
                            lineTo(pts.first().x, padV + ch)
                            close()
                        }
                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    s.color.copy(alpha = 0.18f),
                                    Color.Transparent
                                ),
                                startY = padV,
                                endY = padV + ch
                            )
                        )
                    }

                    drawPath(
                        path = strokePath,
                        color = s.color.copy(alpha = alpha),
                        style = Stroke(
                            width = 2.0.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }

                val lastPt = pts.last()
                drawCircle(
                    color = s.color.copy(alpha = alpha * 0.22f),
                    radius = 4.5.dp.toPx(),
                    center = lastPt
                )
                drawCircle(
                    color = s.color.copy(alpha = alpha),
                    radius = 2.6.dp.toPx(),
                    center = lastPt
                )
            }
        }
    }
}
