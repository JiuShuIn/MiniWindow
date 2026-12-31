package blur.compose

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Option descriptor for [BlurChoiceTileRow].
 */
@Immutable
data class BlurChoiceOption<T>(
    val value: T,
    val title: String,
    val subtitle: String? = null,
    val icon: ImageVector? = null
)

/**
 * Equal-width preset strategy tiles with spring press feedback and animated color states.
 */
@Composable
fun <T> BlurChoiceTileRow(
    options: List<BlurChoiceOption<T>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEach { option ->
            BlurChoiceTile(
                option = option,
                selected = option.value == selected,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(option.value) }
            )
        }
    }
}

@Composable
private fun <T> BlurChoiceTile(
    option: BlurChoiceOption<T>,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val contentAlpha = if (enabled) 1f else 0.42f
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            BlurColors.surfaces.control
        },
        animationSpec = ExpressiveMotion.ColorEffectsFast,
        label = "choiceTileBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        } else {
            BlurColors.surfaces.controlBorder
        },
        animationSpec = ExpressiveMotion.ColorEffectsFast,
        label = "choiceTileBorder"
    )
    val titleColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = ExpressiveMotion.ColorEffectsFast,
        label = "choiceTileTitle"
    )
    val subtitleColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = ExpressiveMotion.ColorEffectsFast,
        label = "choiceTileSub"
    )

    Surface(
        modifier = modifier.expressiveClickable(
            enabled = enabled,
            pressedScale = 0.96f,
            clipShape = BlurLayout.control,
            onClick = onClick
        ),
        color = containerColor,
        shape = BlurLayout.control,
        border = BorderStroke(if (selected) 1.dp else BlurLayout.hairline, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (option.icon != null) {
                Icon(
                    imageVector = option.icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = titleColor.copy(alpha = contentAlpha)
                )
            }
            Text(
                text = option.title,
                style = MaterialTheme.typography.titleSmall,
                color = titleColor.copy(alpha = contentAlpha),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (!option.subtitle.isNullOrBlank()) {
                Text(
                    text = option.subtitle,
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = subtitleColor.copy(alpha = contentAlpha),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Draw-phase GPU-animated segmented pill track supporting both tap spring-gliding and
 * horizontal drag scrubbing without recomposition during motion.
 */
@Composable
fun <T> BlurSlidingSegmentedTrack(
    items: List<T>,
    selected: T?,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentPredicate: (T) -> Boolean = { true }
) {
    val view = LocalView.current
    val isDark = BlurColors.surfaces.isDark
    val selectedIndex = if (selected != null) items.indexOf(selected) else -1
    val thumbIndex = remember(items) { Animatable(selectedIndex.coerceAtLeast(0).toFloat()) }
    val thumbAlpha = remember(items) { Animatable(if (selectedIndex >= 0) 1f else 0f) }
    var dragging by remember { mutableStateOf(false) }
    val latestSelected by rememberUpdatedState(selected)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val scope = rememberCoroutineScope()

    val thumbFill = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
        BlurColors.surfaces.card
    }
    val thumbBorder = if (isDark) {
        Color.White.copy(alpha = 0.08f)
    } else {
        Color.Black.copy(alpha = 0.06f)
    }
    val activePrimaryColor = MaterialTheme.colorScheme.primary
    val activeNeutralColor = MaterialTheme.colorScheme.onSurface
    val inactiveTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val labelStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium).tnum()

    LaunchedEffect(selectedIndex, dragging) {
        if (dragging) return@LaunchedEffect
        if (selectedIndex >= 0) {
            if (thumbAlpha.value < 0.05f) {
                thumbIndex.snapTo(selectedIndex.toFloat())
                thumbAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1400f)
                )
            } else {
                launch {
                    thumbAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1400f)
                    )
                }
                launch {
                    thumbIndex.animateTo(
                        targetValue = selectedIndex.toFloat(),
                        animationSpec = ExpressiveMotion.SpatialTrackThumb
                    )
                }
            }
        } else {
            thumbAlpha.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1200f)
            )
        }
    }

    val dragModifier = if (enabled && items.isNotEmpty()) {
        Modifier.pointerInput(items) {
            val padPx = 3.dp.toPx()
            var lastDragSlot = -1
            fun positionToSlotFloat(x: Float): Float {
                val innerW = (size.width - padPx * 2f).coerceAtLeast(1f)
                val slotW = innerW / items.size
                return ((x - padPx) / slotW - 0.5f).coerceIn(0f, items.lastIndex.toFloat())
            }
            detectHorizontalDragGestures(
                onDragStart = { offset ->
                    dragging = true
                    val pos = positionToSlotFloat(offset.x)
                    val slot = pos.roundToInt().coerceIn(0, items.lastIndex)
                    lastDragSlot = slot
                    scope.launch {
                        thumbAlpha.snapTo(1f)
                        thumbIndex.snapTo(pos)
                    }
                    if (items[slot] != latestSelected) {
                        view.performBlurTick()
                        latestOnSelect(items[slot])
                    }
                },
                onHorizontalDrag = { change, _ ->
                    change.consume()
                    val pos = positionToSlotFloat(change.position.x)
                    val slot = pos.roundToInt().coerceIn(0, items.lastIndex)
                    scope.launch {
                        thumbAlpha.snapTo(1f)
                        thumbIndex.snapTo(pos)
                    }
                    if (slot != lastDragSlot) {
                        lastDragSlot = slot
                        if (items[slot] != latestSelected) {
                            view.performBlurTick()
                            latestOnSelect(items[slot])
                        }
                    }
                },
                onDragEnd = {
                    dragging = false
                    lastDragSlot = -1
                },
                onDragCancel = {
                    dragging = false
                    lastDragSlot = -1
                }
            )
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(RoundedCornerShape(14.dp))
            .background(BlurColors.surfaces.control)
            .then(dragModifier)
            .drawBehind {
                val alpha = thumbAlpha.value.coerceIn(0f, 1f)
                if (alpha > 0.005f && items.isNotEmpty()) {
                    val pad = 3.dp.toPx()
                    val innerW = (size.width - pad * 2f).coerceAtLeast(0f)
                    val innerH = (size.height - pad * 2f).coerceAtLeast(0f)
                    val slotW = innerW / items.size
                    val left = pad + thumbIndex.value.coerceIn(0f, (items.size - 1).toFloat()) * slotW
                    val radius = CornerRadius(11.dp.toPx())
                    val thumbSize = Size(slotW, innerH)
                    if (!isDark) {
                        drawRoundRect(
                            color = Color.Black.copy(alpha = 0.05f * alpha),
                            topLeft = Offset(left, pad + 1.dp.toPx()),
                            size = thumbSize,
                            cornerRadius = radius
                        )
                    }
                    drawRoundRect(
                        color = thumbFill.copy(alpha = alpha),
                        topLeft = Offset(left, pad),
                        size = thumbSize,
                        cornerRadius = radius
                    )
                    drawRoundRect(
                        color = thumbBorder.copy(alpha = thumbBorder.alpha * alpha),
                        topLeft = Offset(left, pad),
                        size = thumbSize,
                        cornerRadius = radius,
                        style = Stroke(width = 0.5.dp.toPx())
                    )
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp)
        ) {
            items.forEachIndexed { index, item ->
                val isAccented = accentPredicate(item)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(11.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = enabled,
                            role = Role.Tab
                        ) {
                            if (item != latestSelected) {
                                view.performBlurTick()
                                latestOnSelect(item)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    BasicText(
                        text = labelOf(item),
                        style = labelStyle,
                        maxLines = 1,
                        softWrap = false,
                        color = ColorProducer {
                            val proximity = (1f - abs(thumbIndex.value - index)).coerceIn(0f, 1f) * thumbAlpha.value
                            val targetActive = if (isAccented) activePrimaryColor else activeNeutralColor
                            lerp(inactiveTextColor, targetActive, proximity)
                        }
                    )
                }
            }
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
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            BasicTextField(
                value = value,
                enabled = enabled,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.labelLarge.tnum().copy(
                    color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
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
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                    color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!helper.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = helper,
                        style = MaterialTheme.typography.bodySmall.tnum(),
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
        Spacer(Modifier.height(6.dp))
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
