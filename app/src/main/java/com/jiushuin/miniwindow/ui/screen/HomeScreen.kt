package com.jiushuin.miniwindow.ui.screen

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SwipeUp
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import blur.compose.BlurColors
import blur.compose.BlurHomeRow
import blur.compose.BlurHomeScaffold
import blur.compose.FramelessMetric
import blur.compose.FramelessMetricStrip
import blur.compose.InlineBannerCard
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.performBlurTick
import androidx.compose.ui.platform.LocalView
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.ui.MiniWindowRoute
import com.jiushuin.miniwindow.ui.MiniWindowState

@Composable
fun HomeScreen(
    state: MiniWindowState,
    active: Boolean,
    onNavigate: (MiniWindowRoute) -> Unit,
    onRefresh: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val semantic = BlurColors.semantic

    BlurHomeScaffold(
        title = "MiniWindow",
        active = active,
        actions = {
            IconButton(onClick = {
                view.performBlurTick()
                onRefresh()
            }) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新状态")
            }
        }
    ) {
        item("metrics") {
            FramelessMetricStrip(
                metrics = listOf(
                    FramelessMetric(
                        value = if (state.xposedActive) "已激活" else "未激活",
                        label = "Xposed",
                        color = if (state.xposedActive) semantic.success else semantic.danger
                    ),
                    FramelessMetric(
                        value = if (state.serviceConnected) "已连接" else "未连接",
                        label = "小窗服务",
                        color = if (state.serviceConnected) semantic.success else semantic.warning
                    ),
                    FramelessMetric(
                        value = if (state.keepAliveMode == SidebarAccessibilityService.MODE_ID) "无障碍" else "前台通知",
                        label = "保活模式",
                        color = if (state.keepAliveHealthy) semantic.success else semantic.warning
                    )
                )
            )
            Spacer(Modifier.height(4.dp))
        }

        if (!state.overlayGranted) {
            item("alert_overlay") {
                InlineBannerCard(
                    text = "缺少悬浮窗权限",
                    subtitle = "用于展示小窗与侧边栏",
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = "去授权",
                    onPrimary = {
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
        } else if (!state.serviceConnected) {
            item("alert_service") {
                InlineBannerCard(
                    text = "小窗服务未连接",
                    subtitle = "确认已在管理器勾选系统框架",
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = "重连",
                    onPrimary = onRefresh,
                    secondaryText = "详情",
                    onSecondary = { onNavigate(MiniWindowRoute.PermissionsService) }
                )
            }
        } else if (state.runtimeBuild?.let { it != BuildConfig.VERSION_CODE } == true) {
            item("alert_runtime") {
                InlineBannerCard(
                    text = "重启后启用新版内核",
                    subtitle = "系统仍在运行构建 ${state.runtimeBuild}。请保存当前工作后重启手机，再查看连接状态。",
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = "刷新状态",
                    onPrimary = onRefresh
                )
            }
        } else if (!state.keepAliveHealthy) {
            item("alert_keepalive") {
                InlineBannerCard(
                    text = if (state.keepAliveMode == SidebarAccessibilityService.MODE_ID) {
                        "无障碍保活未开启"
                    } else {
                        "前台保活未运行"
                    },
                    subtitle = "侧边栏需要保活通道",
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = "去配置",
                    onPrimary = { onNavigate(MiniWindowRoute.PermissionsService) }
                )
            }
        }

        item("core") {
            SettingsGroup("小窗配置") {
                BlurHomeRow(
                    title = "窗口与显示",
                    icon = Icons.Rounded.PictureInPictureAlt,
                    value = "${if (state.maxWindowCount == 0) "无限窗" else "最多${state.maxWindowCount}窗"} · ${state.portraitWidthPct}%",
                    onClick = { onNavigate(MiniWindowRoute.DisplaySettings) }
                )
                SettingsDivider(insetStart = 59.dp)
                BlurHomeRow(
                    title = "快捷与通知",
                    icon = Icons.Rounded.Widgets,
                    value = when {
                        state.sidebarEnabled && state.notificationBridgeEnabled -> "全部开启"
                        state.sidebarEnabled -> "侧边栏"
                        state.notificationBridgeEnabled -> "通知接管"
                        else -> "已关闭"
                    },
                    onClick = { onNavigate(MiniWindowRoute.SidebarNotify) }
                )
                SettingsDivider(insetStart = 59.dp)
                BlurHomeRow(
                    title = "保活与权限",
                    icon = Icons.Rounded.Shield,
                    value = if (state.allHealthy) "正常" else "待配置",
                    warning = !state.allHealthy,
                    onClick = { onNavigate(MiniWindowRoute.PermissionsService) }
                )
            }
        }

        item("more") {
            SettingsGroup("更多") {
                BlurHomeRow(
                    title = "手势说明",
                    icon = Icons.Rounded.SwipeUp,
                    value = "操作一览",
                    onClick = { onNavigate(MiniWindowRoute.GestureGuide) }
                )
                SettingsDivider(insetStart = 59.dp)
                BlurHomeRow(
                    title = "外观与关于",
                    icon = Icons.Rounded.AutoAwesome,
                    value = "v${BuildConfig.VERSION_NAME}",
                    onClick = { onNavigate(MiniWindowRoute.AboutAppearance) }
                )
            }
        }
    }
}
