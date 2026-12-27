package com.jiushuin.miniwindow.ui.screen

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import blur.compose.BlurColors
import blur.compose.BlurPageList
import blur.compose.CompactSwitchRow
import blur.compose.ExpressiveModalRequest
import blur.compose.LocalOverlayController
import blur.compose.RadioSettingRow
import blur.compose.SettingNavRow
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import blur.compose.TriggerRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService
import com.jiushuin.miniwindow.platform.PermissionUtils
import com.jiushuin.miniwindow.ui.MiniWindowState

@Composable
fun PermissionsServiceScreen(
    state: MiniWindowState,
    onBack: () -> Unit,
    onHideFromRecentChanged: (Boolean) -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val overlay = LocalOverlayController.current
    val semantic = BlurColors.semantic
    val xposedAnchor = "perm.xposed"
    val serviceTypeAnchor = "perm.serviceType"

    SettingsSubPageScaffold(
        title = "保活与权限",
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("status") {
                SettingsGroup("模块运行状态") {
                    SettingNavRow(
                        title = "Xposed 模块",
                        icon = Icons.Rounded.Extension,
                        iconTint = if (state.xposedActive) semantic.success else semantic.danger,
                        badgeText = if (state.xposedActive) "已激活" else "未激活",
                        badgeContainerColor = if (state.xposedActive) semantic.successContainer else semantic.dangerContainer,
                        badgeContentColor = if (state.xposedActive) semantic.onSuccessContainer else semantic.onDangerContainer,
                        anchorId = xposedAnchor,
                        overlayController = overlay,
                        onClick = {
                            overlay.open(
                                ExpressiveModalRequest(
                                    anchorId = xposedAnchor,
                                    title = "Xposed 作用域"
                                ) { dismiss ->
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(
                                            text = "在 LSPosed / Vector 管理器中启用 MiniWindow，勾选以下作用域并重启设备：\n\n• android（系统框架）\n• com.android.systemui（系统界面）\n• MiniWindow（模块自身）\n• 系统桌面（NexusLauncher / Launcher3）",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Button(
                                            onClick = dismiss,
                                            shape = CircleShape,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("知道了", maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            )
                        }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = "系统小窗服务",
                        summary = "点击重新检测连接",
                        icon = Icons.Rounded.Hub,
                        iconTint = if (state.serviceConnected) semantic.success else semantic.warning,
                        badgeText = if (state.serviceConnected) "已连接" else "未连接",
                        badgeContainerColor = if (state.serviceConnected) semantic.successContainer else semantic.warningContainer,
                        badgeContentColor = if (state.serviceConnected) semantic.onSuccessContainer else semantic.onWarningContainer,
                        onClick = {
                            val connected = state.recheckService()
                            onFeedback(if (connected) "服务已连接" else "服务未连接，正在重试")
                        }
                    )
                }
            }

            item("keepalive") {
                SettingsGroup("保活模式") {
                    TriggerRow(
                        title = "保活服务类型",
                        value = if (state.keepAliveMode == SidebarAccessibilityService.MODE_ID) "无障碍服务" else "前台通知服务",
                        modifier = Modifier.padding(12.dp),
                        anchorId = serviceTypeAnchor,
                        overlayController = overlay
                    ) {
                        overlay.open(
                            ExpressiveModalRequest(
                                anchorId = serviceTypeAnchor,
                                title = "保活服务类型"
                            ) { dismiss ->
                                Column {
                                    RadioSettingRow(
                                        title = "无障碍服务",
                                        summary = "推荐，后台存活稳定性更高",
                                        selected = state.keepAliveMode == SidebarAccessibilityService.MODE_ID,
                                        enabled = true
                                    ) {
                                        if (PermissionUtils.isAccessibilitySettingsOn(context)) {
                                            context.stopService(Intent(context, SidebarForegroundService::class.java))
                                            state.updateKeepAliveMode(SidebarAccessibilityService.MODE_ID)
                                            onFeedback("已切换为无障碍模式")
                                        } else {
                                            onFeedback("请先开启无障碍服务")
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }
                                        }
                                        dismiss()
                                    }
                                    RadioSettingRow(
                                        title = "前台通知服务",
                                        summary = "无需无障碍，通过常驻通知保活",
                                        selected = state.keepAliveMode == SidebarForegroundService.MODE_ID,
                                        enabled = true
                                    ) {
                                        (context as? Activity)?.let {
                                            PermissionUtils.checkPostNotificationPermission(it)
                                        }
                                        if (PermissionUtils.isAccessibilitySettingsOn(context)) {
                                            state.requestPendingForegroundSwitch()
                                            onFeedback("关闭无障碍后将自动切换为前台通知模式")
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }
                                        } else {
                                            state.updateKeepAliveMode(SidebarForegroundService.MODE_ID)
                                            runCatching {
                                                context.startForegroundService(
                                                    Intent(context, SidebarForegroundService::class.java)
                                                )
                                            }
                                            onFeedback("已切换为前台通知模式")
                                        }
                                        dismiss()
                                    }
                                }
                            }
                        )
                    }
                    SettingsDivider(insetStart = 16.dp)
                    CompactSwitchRow(
                        title = "从最近任务隐藏",
                        subtitle = "在多任务视图中隐藏 MiniWindow 卡片",
                        checked = state.hideFromRecent,
                        onCheckedChange = { hidden ->
                            state.updateHideFromRecent(hidden)
                            onHideFromRecentChanged(hidden)
                        }
                    )
                }
            }

            item("perms") {
                SettingsGroup("系统权限") {
                    SettingNavRow(
                        title = "悬浮窗权限",
                        icon = Icons.Rounded.Layers,
                        badgeText = if (state.overlayGranted) "已授权" else "未授权",
                        badgeContainerColor = if (state.overlayGranted) semantic.successContainer else semantic.warningContainer,
                        badgeContentColor = if (state.overlayGranted) semantic.onSuccessContainer else semantic.onWarningContainer,
                        showChevron = true,
                        onClick = {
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
                    SettingsDivider()
                    SettingNavRow(
                        title = "无障碍服务",
                        icon = Icons.Rounded.AccessibilityNew,
                        badgeText = if (state.accessibilityEnabled) "运行中" else "未开启",
                        badgeContainerColor = if (state.accessibilityEnabled) semantic.successContainer else BlurColors.surfaces.control,
                        badgeContentColor = if (state.accessibilityEnabled) semantic.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        showChevron = true,
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = "通知使用权",
                        icon = Icons.Rounded.Notifications,
                        badgeText = if (state.notificationListenerGranted) "已授权" else "可选",
                        badgeContainerColor = if (state.notificationListenerGranted) semantic.successContainer else BlurColors.surfaces.control,
                        badgeContentColor = if (state.notificationListenerGranted) semantic.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        showChevron = true,
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    )
                }
            }
        }
    }
}
