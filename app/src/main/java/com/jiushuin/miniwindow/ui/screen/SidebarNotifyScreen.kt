package com.jiushuin.miniwindow.ui.screen

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import blur.compose.BlurExpansion
import blur.compose.BlurPageList
import blur.compose.CompactSwitchRow
import blur.compose.ExpressiveModalRequest
import blur.compose.ExpressiveSegmentedRow
import blur.compose.IntSliderInputRow
import blur.compose.LocalOverlayController
import blur.compose.ModalConfirmContent
import blur.compose.SettingNavRow
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService
import com.jiushuin.miniwindow.platform.PermissionUtils
import com.jiushuin.miniwindow.ui.MiniWindowRoute
import com.jiushuin.miniwindow.ui.MiniWindowState

@Composable
fun SidebarNotifyScreen(
    state: MiniWindowState,
    onBack: () -> Unit,
    onNavigate: (MiniWindowRoute) -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val overlay = LocalOverlayController.current

    SettingsSubPageScaffold(
        title = "快捷与通知",
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("sidebar") {
                SettingsGroup("全局侧边栏") {
                    CompactSwitchRow(
                        title = "全局侧边栏",
                        subtitle = "屏幕边缘呼出快捷应用",
                        checked = state.sidebarEnabled,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                state.updateSidebarEnabled(false)
                                return@CompactSwitchRow
                            }
                            if (!PermissionUtils.checkOverlayPermission(context)) {
                                overlay.open(
                                    ExpressiveModalRequest(
                                        anchorId = null,
                                        title = "需要悬浮窗权限"
                                    ) { dismiss ->
                                        ModalConfirmContent(
                                            message = "授予悬浮窗权限后，才能在屏幕边缘显示全局侧边栏。",
                                            confirmText = "去授权",
                                            onCancel = dismiss,
                                            onConfirm = {
                                                dismiss()
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(
                                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                            "package:${context.packageName}".toUri()
                                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    )
                                                }
                                            }
                                        )
                                    }
                                )
                                return@CompactSwitchRow
                            }
                            if (state.keepAliveMode == SidebarAccessibilityService.MODE_ID) {
                                if (!PermissionUtils.isAccessibilitySettingsOn(context)) {
                                    overlay.open(
                                        ExpressiveModalRequest(
                                            anchorId = null,
                                            title = "需要无障碍保活"
                                        ) { dismiss ->
                                            ModalConfirmContent(
                                                message = "当前为无障碍保活模式，开启无障碍服务后才能显示全局侧边栏。",
                                                confirmText = "前往设置",
                                                onCancel = dismiss,
                                                onConfirm = {
                                                    dismiss()
                                                    onNavigate(MiniWindowRoute.PermissionsService)
                                                }
                                            )
                                        }
                                    )
                                    return@CompactSwitchRow
                                }
                            } else {
                                runCatching {
                                    context.startForegroundService(
                                        Intent(context, SidebarForegroundService::class.java)
                                    )
                                }
                            }
                            state.updateSidebarEnabled(true)
                            onFeedback("侧边栏已开启")
                        }
                    )
                    BlurExpansion(visible = state.sidebarEnabled) {
                        Column {
                            SettingsDivider(insetStart = 16.dp)
                            ExpressiveSegmentedRow(
                                items = listOf(-1, 1),
                                selected = state.sidebarEdge,
                                labelOf = { if (it == -1) "左侧停靠" else "右侧停靠" },
                                onSelect = state::updateSidebarEdge,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                                IntSliderInputRow(
                                    label = "侧边栏不透明度",
                                    value = state.sidebarOpacity.coerceIn(1, 10),
                                    range = 1..10,
                                    unit = "/10",
                                    step = 1,
                                    onValueChange = state::updateSidebarOpacity
                                )
                            }
                        }
                    }
                    SettingsDivider(insetStart = 16.dp)
                    SettingNavRow(
                        title = "快捷应用",
                        icon = Icons.Rounded.Apps,
                        badgeText = "${state.quickAppCount} 个",
                        showChevron = true,
                        onClick = { onNavigate(MiniWindowRoute.ChooseApps(1)) }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = "快捷应用排序",
                        icon = Icons.Rounded.SwapVert,
                        showChevron = true,
                        onClick = { onNavigate(MiniWindowRoute.SortApps) }
                    )
                }
            }

            item("notify") {
                SettingsGroup("通知接管") {
                    CompactSwitchRow(
                        title = "通知小窗打开",
                        subtitle = "通知栏附带小窗回复入口",
                        checked = state.notificationBridgeEnabled,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                state.updateNotificationBridgeEnabled(false)
                                return@CompactSwitchRow
                            }
                            (context as? Activity)?.let {
                                PermissionUtils.checkPostNotificationPermission(it)
                            }
                            if (!PermissionUtils.checkNotificationListenerPermission(context)) {
                                overlay.open(
                                    ExpressiveModalRequest(
                                        anchorId = null,
                                        title = "需要通知使用权"
                                    ) { dismiss ->
                                        ModalConfirmContent(
                                            message = "授权通知使用权后，可为选定应用通知添加小窗打开按钮。",
                                            confirmText = "去授权",
                                            onCancel = dismiss,
                                            onConfirm = {
                                                dismiss()
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    )
                                                }
                                            }
                                        )
                                    }
                                )
                                return@CompactSwitchRow
                            }
                            state.updateNotificationBridgeEnabled(true)
                            onFeedback("通知接管已开启")
                        }
                    )
                    SettingsDivider(insetStart = 16.dp)
                    SettingNavRow(
                        title = "接管通知应用",
                        icon = Icons.Rounded.NotificationsActive,
                        badgeText = "${state.notifyAppCount} 个",
                        showChevron = true,
                        onClick = { onNavigate(MiniWindowRoute.ChooseApps(2)) }
                    )
                }
            }
        }
    }
}
