package com.jiushuin.miniwindow.ui.screen

import android.content.Intent
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwipeUp
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import blur.compose.BlurColors
import blur.compose.BlurHomeRow
import blur.compose.BlurHomeScaffold
import blur.compose.FramelessMetric
import blur.compose.FramelessMetricStrip
import blur.compose.InlineBannerCard
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.ipc.KernelVersionStatus
import com.jiushuin.miniwindow.ipc.evaluateKernelVersion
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
    val semantic = BlurColors.semantic
    val runningKernel = state.runtimeBuild
    val expectedKernel = BuildConfig.KERNEL_VERSION_CODE
    val kernelStatus = evaluateKernelVersion(state.serviceConnected, runningKernel, expectedKernel)

    BlurHomeScaffold(
        title = stringResource(R.string.app_name),
        active = active
    ) {
        item("metrics") {
            FramelessMetricStrip(
                metrics = listOf(
                    FramelessMetric(
                        value = stringResource(
                            if (state.xposedActive) R.string.home_status_active else R.string.home_status_inactive
                        ),
                        label = stringResource(R.string.home_metric_xposed),
                        color = if (state.xposedActive) semantic.success else semantic.danger
                    ),
                    FramelessMetric(
                        value = stringResource(
                            if (state.serviceConnected) R.string.home_status_connected else R.string.home_status_disconnected
                        ),
                        label = stringResource(R.string.home_metric_service),
                        color = if (state.serviceConnected) semantic.success else semantic.warning
                    ),
                    FramelessMetric(
                        value = stringResource(
                            if (state.keepAliveMode == SidebarAccessibilityService.MODE_ID) {
                                R.string.home_mode_accessibility
                            } else {
                                R.string.home_mode_foreground
                            }
                        ),
                        label = stringResource(R.string.home_metric_keepalive),
                        color = if (state.keepAliveHealthy) semantic.success else semantic.warning
                    )
                )
            )
        }

        if (!state.overlayGranted) {
            item("alert_overlay") {
                InlineBannerCard(
                    text = stringResource(R.string.home_alert_overlay_title),
                    subtitle = stringResource(R.string.home_alert_overlay_subtitle),
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = stringResource(R.string.common_grant),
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
                    text = stringResource(R.string.home_alert_service_title),
                    subtitle = stringResource(R.string.home_alert_service_subtitle),
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = stringResource(R.string.home_alert_service_retry),
                    onPrimary = onRefresh,
                    secondaryText = stringResource(R.string.home_alert_service_details),
                    onSecondary = { onNavigate(MiniWindowRoute.PermissionsService) }
                )
            }
        } else if (kernelStatus == KernelVersionStatus.OUTDATED || kernelStatus == KernelVersionStatus.MISMATCHED) {
            item("alert_runtime") {
                InlineBannerCard(
                    text = stringResource(
                        if (kernelStatus == KernelVersionStatus.OUTDATED) {
                            R.string.home_alert_kernel_outdated
                        } else {
                            R.string.home_alert_kernel_mismatched
                        }
                    ),
                    subtitle = stringResource(
                        R.string.home_alert_kernel_subtitle,
                        runningKernel ?: 0,
                        expectedKernel
                    ),
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = stringResource(R.string.common_refresh_status),
                    onPrimary = onRefresh
                )
            }
        } else if (!state.keepAliveHealthy) {
            item("alert_keepalive") {
                InlineBannerCard(
                    text = stringResource(
                        if (state.keepAliveMode == SidebarAccessibilityService.MODE_ID) {
                            R.string.home_alert_accessibility_off
                        } else {
                            R.string.home_alert_foreground_off
                        }
                    ),
                    subtitle = stringResource(R.string.home_alert_keepalive_subtitle),
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.onWarningContainer,
                    primaryText = stringResource(R.string.home_alert_keepalive_action),
                    onPrimary = { onNavigate(MiniWindowRoute.PermissionsService) }
                )
            }
        }

        item("window") {
            SettingsGroup(stringResource(R.string.home_group_window)) {
                BlurHomeRow(
                    title = stringResource(R.string.layout_title),
                    icon = Icons.Rounded.PictureInPictureAlt,
                    onClick = { onNavigate(MiniWindowRoute.WindowLayout) }
                )
                SettingsDivider()
                BlurHomeRow(
                    title = stringResource(R.string.fps_title),
                    icon = Icons.Rounded.Speed,
                    onClick = { onNavigate(MiniWindowRoute.FrameRateSettings) }
                )
                SettingsDivider()
                BlurHomeRow(
                    title = stringResource(R.string.sidebar_notify_title),
                    icon = Icons.Rounded.Widgets,
                    onClick = { onNavigate(MiniWindowRoute.SidebarNotify) }
                )
            }
        }

        item("experience") {
            SettingsGroup(stringResource(R.string.home_group_experience)) {
                BlurHomeRow(
                    title = stringResource(R.string.appearance_title),
                    icon = Icons.Rounded.Palette,
                    onClick = { onNavigate(MiniWindowRoute.Appearance) }
                )
                SettingsDivider()
                BlurHomeRow(
                    title = stringResource(R.string.guide_title),
                    icon = Icons.Rounded.SwipeUp,
                    onClick = { onNavigate(MiniWindowRoute.GestureGuide) }
                )
            }
        }

        item("system") {
            SettingsGroup(stringResource(R.string.home_group_system)) {
                BlurHomeRow(
                    title = stringResource(R.string.perm_title),
                    icon = Icons.Rounded.Shield,
                    onClick = { onNavigate(MiniWindowRoute.PermissionsService) }
                )
                SettingsDivider()
                BlurHomeRow(
                    title = stringResource(R.string.about_title),
                    icon = Icons.Rounded.Info,
                    showBadgeDot = state.hasUpdateAvailable,
                    onClick = { onNavigate(MiniWindowRoute.About) }
                )
            }
        }
    }
}
