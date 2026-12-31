package com.jiushuin.miniwindow.ui.screen

import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import blur.compose.BlurActionCardButton
import blur.compose.BlurChoiceOption
import blur.compose.BlurChoiceTileRow
import blur.compose.BlurExpandableTierCard
import blur.compose.BlurLayout
import blur.compose.BlurPageList
import blur.compose.BlurSlidingSegmentedTrack
import blur.compose.CompactNumericBox
import blur.compose.ExpressiveModalRequest
import blur.compose.FramelessMetric
import blur.compose.FramelessMetricStrip
import blur.compose.LocalOverlayController
import blur.compose.ModalConfirmContent
import blur.compose.SegmentPosition
import blur.compose.SegmentedSettingsGroup
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import blur.compose.performBlurTick
import blur.compose.tnum
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.ui.MiniWindowState
import kotlin.math.roundToInt

private enum class FrameRateTier {
    FOCUSED,
    UNFOCUSED,
    MINI
}

private data class FrameRateProfile(
    val focused: Int,
    val unfocused: Int,
    val mini: Int
)

@Composable
fun FrameRateSettingsScreen(
    state: MiniWindowState,
    onBack: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val overlay = LocalOverlayController.current
    val context = LocalContext.current
    val maxDisplayFps = remember(context) {
        val reported = runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
                ?.supportedModes
                ?.maxOfOrNull { it.refreshRate }
                ?.roundToInt()
        }.getOrNull()
        (reported ?: WindowOptions.FPS_RANGE.last).coerceIn(60, WindowOptions.FPS_RANGE.last)
    }
    var expandedTier by remember { mutableStateOf<FrameRateTier?>(null) }
    val resetAnchor = "framerate.resetDefaults"

    val smoothTitle = stringResource(R.string.fps_profile_smooth)
    val smoothSubtitle = stringResource(R.string.fps_profile_smooth_subtitle)
    val balancedTitle = stringResource(R.string.fps_profile_balanced)
    val balancedSubtitle = stringResource(R.string.fps_profile_balanced_subtitle)
    val batteryTitle = stringResource(R.string.fps_profile_battery)
    val batterySubtitle = stringResource(R.string.fps_profile_battery_subtitle)
    val resetTitle = stringResource(R.string.fps_reset_title)
    val followSystem = stringResource(R.string.fps_follow_system)

    val profileOptions = remember(
        smoothTitle, smoothSubtitle, balancedTitle, balancedSubtitle, batteryTitle, batterySubtitle
    ) {
        listOf(
            BlurChoiceOption(FrameRateProfile(0, 0, 0), smoothTitle, smoothSubtitle, Icons.Rounded.Bolt),
            BlurChoiceOption(FrameRateProfile(0, 30, 20), balancedTitle, balancedSubtitle, Icons.Rounded.Tune),
            BlurChoiceOption(FrameRateProfile(60, 30, 15), batteryTitle, batterySubtitle, Icons.Rounded.BatterySaver)
        )
    }
    val focusedPresets = remember(maxDisplayFps) {
        val base = when {
            maxDisplayFps >= 144 -> listOf(60, 90, 120, 144)
            maxDisplayFps >= 120 -> listOf(30, 60, 90, 120)
            maxDisplayFps >= 90 -> listOf(30, 60, 90)
            else -> listOf(30, 45, 60)
        }
        base.filter { it <= maxDisplayFps }.ifEmpty { listOf(30, 60) }
    }
    val unfocusedPresets = remember(maxDisplayFps) {
        listOf(15, 24, 30, 60).filter { it <= maxDisplayFps }.ifEmpty { listOf(30, 60) }
    }
    val miniPresets = remember(maxDisplayFps) {
        listOf(15, 20, 30, 60).filter { it <= maxDisplayFps }.ifEmpty { listOf(30, 60) }
    }

    val currentProfile = FrameRateProfile(state.focusedFps, state.unfocusedFps, state.miniFps)

    SettingsSubPageScaffold(
        title = stringResource(R.string.fps_title),
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("overview") {
                val primary = MaterialTheme.colorScheme.primary
                val onSurface = MaterialTheme.colorScheme.onSurface
                FramelessMetricStrip(
                    metrics = listOf(
                        FramelessMetric(
                            value = if (state.customFocusedFpsEnabled) "${state.focusedFps}" else followSystem,
                            label = stringResource(R.string.fps_tier_focused),
                            color = if (state.customFocusedFpsEnabled) primary else onSurface,
                            unit = if (state.customFocusedFpsEnabled) "fps" else null
                        ),
                        FramelessMetric(
                            value = if (state.customUnfocusedFpsEnabled) "${state.unfocusedFps}" else followSystem,
                            label = stringResource(R.string.fps_tier_unfocused),
                            color = if (state.customUnfocusedFpsEnabled) primary else onSurface,
                            unit = if (state.customUnfocusedFpsEnabled) "fps" else null
                        ),
                        FramelessMetric(
                            value = if (state.customMiniFpsEnabled) "${state.miniFps}" else followSystem,
                            label = stringResource(R.string.fps_tier_mini),
                            color = if (state.customMiniFpsEnabled) primary else onSurface,
                            unit = if (state.customMiniFpsEnabled) "fps" else null
                        )
                    )
                )
            }

            item("profiles") {
                SettingsGroup(stringResource(R.string.fps_group_profiles)) {
                    BlurChoiceTileRow(
                        options = profileOptions,
                        selected = currentProfile,
                        onSelect = { profile ->
                            state.applyFrameRateProfile(
                                focused = profile.focused,
                                unfocused = profile.unfocused,
                                mini = profile.mini
                            )
                            expandedTier = null
                        }
                    )
                }
            }

            item("tiers") {
                SegmentedSettingsGroup(stringResource(R.string.fps_group_tiers)) {
                    FrameRateTierItem(
                        title = stringResource(R.string.fps_tier_focused),
                        subtitle = stringResource(R.string.fps_tier_focused_subtitle),
                        icon = Icons.Rounded.CenterFocusStrong,
                        position = SegmentPosition.TOP,
                        value = state.focusedFps,
                        defaultCustom = WindowOptions.DEFAULT_CUSTOM_FOCUSED_FPS,
                        presets = focusedPresets,
                        maxDisplayFps = maxDisplayFps,
                        expanded = expandedTier == FrameRateTier.FOCUSED,
                        onToggleExpand = {
                            expandedTier = if (expandedTier == FrameRateTier.FOCUSED) null else FrameRateTier.FOCUSED
                        },
                        onValueChange = state::updateFocusedFps
                    )
                    FrameRateTierItem(
                        title = stringResource(R.string.fps_tier_unfocused),
                        subtitle = stringResource(R.string.fps_tier_unfocused_subtitle),
                        icon = Icons.Rounded.Layers,
                        position = SegmentPosition.MIDDLE,
                        value = state.unfocusedFps,
                        defaultCustom = WindowOptions.DEFAULT_CUSTOM_UNFOCUSED_FPS,
                        presets = unfocusedPresets,
                        maxDisplayFps = maxDisplayFps,
                        expanded = expandedTier == FrameRateTier.UNFOCUSED,
                        onToggleExpand = {
                            expandedTier = if (expandedTier == FrameRateTier.UNFOCUSED) null else FrameRateTier.UNFOCUSED
                        },
                        onValueChange = state::updateUnfocusedFps
                    )
                    FrameRateTierItem(
                        title = stringResource(R.string.fps_tier_mini),
                        subtitle = stringResource(R.string.fps_tier_mini_subtitle),
                        icon = Icons.Rounded.PictureInPicture,
                        position = SegmentPosition.BOTTOM,
                        value = state.miniFps,
                        defaultCustom = WindowOptions.DEFAULT_CUSTOM_MINI_FPS,
                        presets = miniPresets,
                        maxDisplayFps = maxDisplayFps,
                        expanded = expandedTier == FrameRateTier.MINI,
                        onToggleExpand = {
                            expandedTier = if (expandedTier == FrameRateTier.MINI) null else FrameRateTier.MINI
                        },
                        onValueChange = state::updateMiniFps
                    )
                }
            }

            item("reset") {
                BlurActionCardButton(
                    text = stringResource(R.string.common_restore_defaults),
                    icon = Icons.Rounded.RestartAlt,
                    anchorId = resetAnchor,
                    overlayController = overlay,
                    onClick = {
                        overlay.open(
                            ExpressiveModalRequest(
                                anchorId = resetAnchor,
                                sourceCornerRadius = 26.dp,
                                title = resetTitle
                            ) { dismiss ->
                                ModalConfirmContent(
                                    message = stringResource(R.string.fps_reset_message),
                                    confirmText = stringResource(R.string.common_restore_defaults),
                                    onCancel = dismiss,
                                    onConfirm = {
                                        state.resetFrameRateDefaults()
                                        expandedTier = null
                                        dismiss()
                                        onFeedback(context.getString(R.string.fps_reset_done))
                                    }
                                )
                            }
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun FrameRateTierItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    position: SegmentPosition,
    value: Int,
    defaultCustom: Int,
    presets: List<Int>,
    maxDisplayFps: Int,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onValueChange: (Int) -> Unit
) {
    val view = LocalView.current
    val sliderMax = maxOf(maxDisplayFps, value).coerceIn(60, WindowOptions.FPS_RANGE.last)
    val fpsRange = WindowOptions.FPS_RANGE.first..sliderMax
    val trackItems = remember(presets) { listOf(0) + presets }
    val autoLabel = stringResource(R.string.fps_track_auto)

    var numericText by remember { mutableStateOf(if (value > 0) value.toString() else "--") }
    LaunchedEffect(value) {
        val target = if (value > 0) value.toString() else "--"
        if (numericText != target && (value <= 0 || numericText.toIntOrNull() != value)) {
            numericText = target
        }
    }

    BlurExpandableTierCard(
        title = title,
        subtitle = subtitle,
        valueText = if (value > 0) {
            stringResource(R.string.fps_value_format, value)
        } else {
            stringResource(R.string.fps_follow_system)
        },
        icon = icon,
        position = position,
        active = value > 0,
        expanded = expanded,
        onToggleExpand = onToggleExpand,
        quickContent = {
            BlurSlidingSegmentedTrack(
                items = trackItems,
                selected = value,
                labelOf = { if (it == 0) autoLabel else "$it" },
                onSelect = onValueChange,
                accentPredicate = { it > 0 },
                modifier = Modifier.padding(start = BlurLayout.rowInset, end = BlurLayout.rowInset, bottom = 16.dp)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = BlurLayout.rowInset, end = BlurLayout.rowInset, top = 14.dp, bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.fps_custom_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
                CompactNumericBox(
                    value = numericText,
                    unit = "fps",
                    keyboardType = KeyboardType.Number,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() }
                        numericText = filtered
                        val parsed = filtered.toIntOrNull()
                        if (parsed != null && parsed in fpsRange) {
                            onValueChange(parsed)
                        }
                    },
                    onFocusLost = {
                        val parsed = numericText.toIntOrNull()
                        if (parsed == null || parsed !in fpsRange) {
                            numericText = if (value > 0) value.toString() else "--"
                        }
                    },
                    modifier = Modifier.widthIn(min = 104.dp, max = 128.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            val sliderValue = (if (value > 0) value else defaultCustom).coerceIn(fpsRange)
            Slider(
                value = sliderValue.toFloat(),
                onValueChange = { raw ->
                    val snapped = raw.roundToInt().coerceIn(fpsRange)
                    if (snapped != value) {
                        view.performBlurTick()
                        onValueChange(snapped)
                    }
                },
                valueRange = fpsRange.first.toFloat()..fpsRange.last.toFloat(),
                steps = 0
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.fps_value_format, fpsRange.first),
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                )
                Text(
                    text = stringResource(R.string.fps_value_format, fpsRange.last),
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                )
            }
        }
    }
}
