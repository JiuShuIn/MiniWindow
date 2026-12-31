package com.jiushuin.miniwindow.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import blur.compose.BlurActionCardButton
import blur.compose.BlurExpansion
import blur.compose.BlurLayout
import blur.compose.BlurPageList
import blur.compose.CompactSwitchRow
import blur.compose.ExpressiveModalRequest
import blur.compose.IntSliderInputRow
import blur.compose.LocalOverlayController
import blur.compose.ModalConfirmContent
import blur.compose.SettingNavRow
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.ui.MiniWindowState

@Composable
fun WindowLayoutScreen(
    state: MiniWindowState,
    onBack: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val overlay = LocalOverlayController.current
    val resetAnchor = "layout.resetOverlay"
    val defaultAnchor = "layout.resetDefaults"
    val resetOverlayTitle = stringResource(R.string.layout_reset_overlay)
    val resetDefaultsTitle = stringResource(R.string.layout_reset_defaults_title)

    SettingsSubPageScaffold(
        title = stringResource(R.string.layout_title),
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("limits") {
                SettingsGroup(stringResource(R.string.layout_group_limits)) {
                    CompactSwitchRow(
                        title = stringResource(R.string.layout_unlimited),
                        subtitle = stringResource(R.string.layout_unlimited_subtitle),
                        checked = state.maxWindowCount == 0,
                        onCheckedChange = state::setUnlimitedWindows
                    )
                    BlurExpansion(visible = state.maxWindowCount > 0) {
                        Column {
                            SettingsDivider(insetStart = BlurLayout.rowInset)
                            Column(modifier = Modifier.padding(horizontal = BlurLayout.rowInset, vertical = 16.dp)) {
                                IntSliderInputRow(
                                    label = stringResource(R.string.layout_max_windows),
                                    value = state.maxWindowCount.coerceIn(WindowOptions.EDITABLE_LIMIT_RANGE),
                                    range = WindowOptions.EDITABLE_LIMIT_RANGE,
                                    unit = stringResource(R.string.layout_max_windows_unit),
                                    step = 1,
                                    onValueChange = state::updateMaxWindowCount
                                )
                            }
                        }
                    }
                }
            }

            item("sizes") {
                SettingsGroup(stringResource(R.string.layout_group_sizes)) {
                    Column(modifier = Modifier.padding(horizontal = BlurLayout.rowInset, vertical = 16.dp)) {
                        IntSliderInputRow(
                            label = stringResource(R.string.layout_portrait_ratio),
                            value = state.portraitWidthPct,
                            range = WindowOptions.PORTRAIT_RANGE,
                            unit = "%",
                            step = 5,
                            onValueChange = state::updatePortraitWidthPct
                        )
                        Spacer(Modifier.height(14.dp))
                        IntSliderInputRow(
                            label = stringResource(R.string.layout_landscape_ratio),
                            value = state.landscapeWidthPct,
                            range = WindowOptions.LANDSCAPE_RANGE,
                            unit = "%",
                            step = 5,
                            onValueChange = state::updateLandscapeWidthPct
                        )
                        Spacer(Modifier.height(14.dp))
                        IntSliderInputRow(
                            label = stringResource(R.string.layout_mini_ratio),
                            value = state.miniScalePct,
                            range = WindowOptions.MINIATURE_RANGE,
                            unit = "%",
                            step = 1,
                            onValueChange = state::updateMiniScalePct
                        )
                    }
                }
            }

            item("behavior") {
                SettingsGroup(stringResource(R.string.layout_group_behavior)) {
                    CompactSwitchRow(
                        title = stringResource(R.string.layout_lock_rotation),
                        subtitle = stringResource(R.string.layout_lock_rotation_subtitle),
                        checked = state.lockRotation,
                        onCheckedChange = state::updateLockRotation
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    SettingNavRow(
                        title = resetOverlayTitle,
                        icon = Icons.Rounded.RestartAlt,
                        summary = stringResource(R.string.layout_reset_overlay_summary),
                        anchorId = resetAnchor,
                        overlayController = overlay,
                        onClick = {
                            overlay.open(
                                ExpressiveModalRequest(
                                    anchorId = resetAnchor,
                                    title = resetOverlayTitle
                                ) { dismiss ->
                                    ModalConfirmContent(
                                        message = stringResource(R.string.layout_reset_overlay_message),
                                        confirmText = stringResource(R.string.layout_reset_overlay_confirm),
                                        onCancel = dismiss,
                                        onConfirm = {
                                            state.resetOverlayPositions()
                                            dismiss()
                                            onFeedback(context.getString(R.string.layout_reset_overlay_done))
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            }

            item("reset") {
                BlurActionCardButton(
                    text = stringResource(R.string.common_restore_defaults),
                    icon = Icons.Rounded.RestartAlt,
                    anchorId = defaultAnchor,
                    overlayController = overlay,
                    onClick = {
                        overlay.open(
                            ExpressiveModalRequest(
                                anchorId = defaultAnchor,
                                sourceCornerRadius = 26.dp,
                                title = resetDefaultsTitle
                            ) { dismiss ->
                                ModalConfirmContent(
                                    message = stringResource(R.string.layout_reset_defaults_message),
                                    confirmText = stringResource(R.string.common_restore_defaults),
                                    onCancel = dismiss,
                                    onConfirm = {
                                        state.resetWindowLayoutDefaults()
                                        dismiss()
                                        onFeedback(context.getString(R.string.layout_reset_defaults_done))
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
