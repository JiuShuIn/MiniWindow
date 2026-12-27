package com.jiushuin.miniwindow.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import blur.compose.BlurExpansion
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
import blur.compose.SubPageBottomBar
import blur.compose.modalAnchor
import com.jiushuin.miniwindow.ui.MiniWindowState

@Composable
fun DisplaySettingsScreen(
    state: MiniWindowState,
    onBack: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val overlay = LocalOverlayController.current
    val resetAnchor = "display.resetOverlay"
    val defaultAnchor = "display.resetDefaults"

    SettingsSubPageScaffold(
        title = "窗口与显示",
        onNavigateBack = onBack,
        bottomBar = {
            SubPageBottomBar {
                Button(
                    onClick = {
                        overlay.open(
                            ExpressiveModalRequest(
                                anchorId = defaultAnchor,
                                title = "恢复默认参数"
                            ) { dismiss ->
                                ModalConfirmContent(
                                    message = "将窗口数量上限、缩放、比例、压暗强度与方向锁定恢复为默认值。",
                                    confirmText = "恢复默认",
                                    onCancel = dismiss,
                                    onConfirm = {
                                        state.resetDisplayDefaults()
                                        dismiss()
                                        onFeedback("已恢复默认参数")
                                    }
                                )
                            }
                        )
                    },
                    modifier = Modifier
                        .modalAnchor(defaultAnchor, overlay)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("恢复默认", maxLines = 1, softWrap = false)
                }
            }
        }
    ) { insets ->
        BlurPageList(insets) {
            item("limits") {
                SettingsGroup("多窗数量") {
                    CompactSwitchRow(
                        title = "不限制最高窗口数",
                        subtitle = "关闭后超过上限时将最早小窗退回后台",
                        checked = state.maxWindowCount == 0,
                        onCheckedChange = state::setUnlimitedWindows
                    )
                    BlurExpansion(visible = state.maxWindowCount > 0) {
                        Column {
                            SettingsDivider(insetStart = 16.dp)
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                                IntSliderInputRow(
                                    label = "最高同时窗口数",
                                    value = state.maxWindowCount.coerceIn(1, 12),
                                    range = 1..12,
                                    unit = "个",
                                    step = 1,
                                    onValueChange = state::updateMaxWindowCount
                                )
                            }
                        }
                    }
                }
            }

            item("sizes") {
                SettingsGroup("窗口尺寸") {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        IntSliderInputRow(
                            label = "竖屏窗口比例",
                            value = state.portraitWidthPct,
                            range = 40..90,
                            unit = "%",
                            step = 5,
                            onValueChange = state::updatePortraitWidthPct
                        )
                        Spacer(Modifier.height(10.dp))
                        IntSliderInputRow(
                            label = "横屏窗口比例",
                            value = state.landscapeWidthPct,
                            range = 40..95,
                            unit = "%",
                            step = 5,
                            onValueChange = state::updateLandscapeWidthPct
                        )
                        Spacer(Modifier.height(10.dp))
                        IntSliderInputRow(
                            label = "迷你窗比例",
                            value = state.miniScalePct,
                            range = 14..45,
                            unit = "%",
                            step = 1,
                            onValueChange = state::updateMiniScalePct
                        )
                    }
                }
            }

            item("render") {
                SettingsGroup("画面与渲染") {
                    CompactSwitchRow(
                        title = "自定义小窗 DPI",
                        subtitle = if (state.customDpiEnabled) "当前 ${state.windowDpi} dpi" else "跟随系统默认 DPI",
                        checked = state.customDpiEnabled,
                        onCheckedChange = state::updateCustomDpiEnabled
                    )
                    BlurExpansion(visible = state.customDpiEnabled) {
                        Column {
                            SettingsDivider(insetStart = 16.dp)
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                                IntSliderInputRow(
                                    label = "界面缩放 DPI",
                                    value = state.windowDpi.coerceIn(160, 560),
                                    range = 160..560,
                                    unit = "dpi",
                                    step = 10,
                                    helper = "数值越小内容越多，越大元素越大",
                                    onValueChange = state::updateWindowDpi
                                )
                            }
                        }
                    }
                    SettingsDivider(insetStart = 16.dp)
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        IntSliderInputRow(
                            label = "背景压暗强度",
                            value = state.dimmingAmount,
                            range = 0..100,
                            unit = "%",
                            step = 5,
                            helper = "聚焦小窗时压暗后方画面",
                            onValueChange = state::updateDimmingAmount
                        )
                    }
                }
            }

            item("behavior") {
                SettingsGroup("窗口行为") {
                    CompactSwitchRow(
                        title = "锁定小窗方向",
                        subtitle = "忽略应用自动横竖屏请求，仍可点菜单旋转",
                        checked = state.lockRotation,
                        onCheckedChange = state::updateLockRotation
                    )
                    SettingsDivider(insetStart = 16.dp)
                    SettingNavRow(
                        title = "重置位置与大小",
                        icon = Icons.Rounded.RestartAlt,
                        summary = "清除记住的窗口宽度、层叠顺序与侧边栏位置",
                        anchorId = resetAnchor,
                        overlayController = overlay,
                        onClick = {
                            overlay.open(
                                ExpressiveModalRequest(
                                    anchorId = resetAnchor,
                                    title = "重置位置与大小"
                                ) { dismiss ->
                                    ModalConfirmContent(
                                        message = "清除已保存的小窗默认宽度记忆、层叠序号与侧边栏纵坐标。",
                                        confirmText = "重置",
                                        onCancel = dismiss,
                                        onConfirm = {
                                            state.resetOverlayPositions()
                                            dismiss()
                                            onFeedback("已重置位置与大小")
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
}
