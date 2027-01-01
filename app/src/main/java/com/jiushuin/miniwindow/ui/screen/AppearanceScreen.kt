package com.jiushuin.miniwindow.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import blur.compose.BlurExpansion
import blur.compose.BlurLayout
import blur.compose.BlurPageList
import blur.compose.CompactSwitchRow
import blur.compose.ExpressiveModalRequest
import blur.compose.IntSliderInputRow
import blur.compose.LocalOverlayController
import blur.compose.RadioSettingRow
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import blur.compose.TriggerRow
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.platform.AppLanguage
import com.jiushuin.miniwindow.platform.AppThemeMode
import com.jiushuin.miniwindow.ui.MiniWindowState

@Composable
fun AppearanceScreen(
    state: MiniWindowState,
    onBack: () -> Unit
) {
    val overlay = LocalOverlayController.current
    val themeAnchor = "appearance.theme"
    val themeTitle = stringResource(R.string.appearance_theme)
    val currentThemeLabel = when (state.themeMode) {
        AppThemeMode.SYSTEM -> stringResource(R.string.appearance_theme_system)
        AppThemeMode.DARK -> stringResource(R.string.appearance_theme_dark)
        AppThemeMode.LIGHT -> stringResource(R.string.appearance_theme_light)
    }
    val languageAnchor = "appearance.language"
    val languageTitle = stringResource(R.string.appearance_language)
    val currentLanguageLabel = when (state.appLanguage) {
        AppLanguage.SYSTEM -> stringResource(R.string.appearance_language_system)
        AppLanguage.ZH_CN -> stringResource(R.string.appearance_language_zh)
        AppLanguage.EN -> stringResource(R.string.appearance_language_en)
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.appearance_title),
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("window_visual") {
                SettingsGroup(stringResource(R.string.appearance_group_window)) {
                    CompactSwitchRow(
                        title = stringResource(R.string.appearance_custom_dpi),
                        subtitle = if (state.customDpiEnabled) {
                            stringResource(R.string.appearance_custom_dpi_on, state.windowDpi)
                        } else {
                            stringResource(R.string.appearance_custom_dpi_off)
                        },
                        checked = state.customDpiEnabled,
                        onCheckedChange = state::updateCustomDpiEnabled
                    )
                    BlurExpansion(visible = state.customDpiEnabled) {
                        Column {
                            SettingsDivider(insetStart = BlurLayout.rowInset)
                            Column(modifier = Modifier.padding(horizontal = BlurLayout.rowInset, vertical = 16.dp)) {
                                IntSliderInputRow(
                                    label = stringResource(R.string.appearance_dpi_label),
                                    value = state.windowDpi.coerceIn(WindowOptions.DPI_RANGE),
                                    range = WindowOptions.DPI_RANGE,
                                    unit = "dpi",
                                    step = 10,
                                    helper = stringResource(R.string.appearance_dpi_helper),
                                    onValueChange = state::updateWindowDpi
                                )
                            }
                        }
                    }
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    Column(modifier = Modifier.padding(horizontal = BlurLayout.rowInset, vertical = 16.dp)) {
                        IntSliderInputRow(
                            label = stringResource(R.string.appearance_dim_label),
                            value = state.dimmingAmount,
                            range = WindowOptions.DIM_RANGE,
                            unit = "%",
                            step = 5,
                            helper = stringResource(R.string.appearance_dim_helper),
                            onValueChange = state::updateDimmingAmount
                        )
                    }
                }
            }

            item("app_visual") {
                SettingsGroup(stringResource(R.string.appearance_group_app)) {
                    CompactSwitchRow(
                        title = stringResource(R.string.appearance_live_blur),
                        subtitle = stringResource(R.string.appearance_live_blur_subtitle),
                        checked = state.liveBlur,
                        onCheckedChange = state::updateLiveBlur
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    TriggerRow(
                        title = themeTitle,
                        value = currentThemeLabel,
                        modifier = Modifier.padding(12.dp),
                        anchorId = themeAnchor,
                        overlayController = overlay
                    ) {
                        overlay.open(
                            ExpressiveModalRequest(
                                anchorId = themeAnchor,
                                title = themeTitle
                            ) { dismiss ->
                                Column {
                                    RadioSettingRow(
                                        title = stringResource(R.string.appearance_theme_system),
                                        summary = stringResource(R.string.appearance_theme_system_summary),
                                        selected = state.themeMode == AppThemeMode.SYSTEM,
                                        enabled = true
                                    ) {
                                        state.updateThemeMode(AppThemeMode.SYSTEM)
                                        dismiss()
                                    }
                                    RadioSettingRow(
                                        title = stringResource(R.string.appearance_theme_dark),
                                        summary = stringResource(R.string.appearance_theme_dark_summary),
                                        selected = state.themeMode == AppThemeMode.DARK,
                                        enabled = true
                                    ) {
                                        state.updateThemeMode(AppThemeMode.DARK)
                                        dismiss()
                                    }
                                    RadioSettingRow(
                                        title = stringResource(R.string.appearance_theme_light),
                                        summary = stringResource(R.string.appearance_theme_light_summary),
                                        selected = state.themeMode == AppThemeMode.LIGHT,
                                        enabled = true
                                    ) {
                                        state.updateThemeMode(AppThemeMode.LIGHT)
                                        dismiss()
                                    }
                                }
                            }
                        )
                    }
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    TriggerRow(
                        title = languageTitle,
                        value = currentLanguageLabel,
                        modifier = Modifier.padding(12.dp),
                        anchorId = languageAnchor,
                        overlayController = overlay
                    ) {
                        overlay.open(
                            ExpressiveModalRequest(
                                anchorId = languageAnchor,
                                title = languageTitle
                            ) { dismiss ->
                                Column {
                                    RadioSettingRow(
                                        title = stringResource(R.string.appearance_language_system),
                                        summary = stringResource(R.string.appearance_language_system_summary),
                                        selected = state.appLanguage == AppLanguage.SYSTEM,
                                        enabled = true
                                    ) {
                                        state.updateAppLanguage(AppLanguage.SYSTEM)
                                        dismiss()
                                    }
                                    RadioSettingRow(
                                        title = stringResource(R.string.appearance_language_zh),
                                        summary = stringResource(R.string.appearance_language_zh_summary),
                                        selected = state.appLanguage == AppLanguage.ZH_CN,
                                        enabled = true
                                    ) {
                                        state.updateAppLanguage(AppLanguage.ZH_CN)
                                        dismiss()
                                    }
                                    RadioSettingRow(
                                        title = stringResource(R.string.appearance_language_en),
                                        summary = stringResource(R.string.appearance_language_en_summary),
                                        selected = state.appLanguage == AppLanguage.EN,
                                        enabled = true
                                    ) {
                                        state.updateAppLanguage(AppLanguage.EN)
                                        dismiss()
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}
