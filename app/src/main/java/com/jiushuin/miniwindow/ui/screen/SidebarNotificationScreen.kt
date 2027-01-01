package com.jiushuin.miniwindow.ui.screen

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import blur.compose.BlurExpansion
import blur.compose.BlurLayout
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
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.feature.notification.NotificationBridgeService
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService
import com.jiushuin.miniwindow.platform.PermissionUtils
import com.jiushuin.miniwindow.ui.MiniWindowRoute
import com.jiushuin.miniwindow.ui.MiniWindowState

@Composable
fun SidebarNotificationScreen(
    state: MiniWindowState,
    onBack: () -> Unit,
    onNavigate: (MiniWindowRoute) -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val overlay = LocalOverlayController.current
    val edgeLeft = stringResource(R.string.sidebar_edge_left)
    val edgeRight = stringResource(R.string.sidebar_edge_right)

    fun enableBridge() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationBridgeService.CHANNEL_ID
        val blocked = manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE
        val allowed = manager.areNotificationsEnabled()
        if (allowed && !blocked && PermissionUtils.checkNotificationListenerPermission(context)) {
            state.updateNotificationBridgeEnabled(true)
            onFeedback(context.getString(R.string.notify_enabled_toast))
            return
        }
        val settings = when {
            !allowed -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            blocked -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_CHANNEL_ID, channel)
            else -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        overlay.open(
            ExpressiveModalRequest(anchorId = null, title = context.getString(R.string.notify_post_title)) { dismiss ->
                ModalConfirmContent(
                    message = stringResource(R.string.notify_post_message),
                    confirmText = stringResource(R.string.common_grant),
                    onCancel = dismiss,
                    onConfirm = {
                        dismiss()
                        runCatching { context.startActivity(settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                )
            }
        )
    }

    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        enableBridge()
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.sidebar_notify_title),
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("sidebar") {
                SettingsGroup(stringResource(R.string.sidebar_group_global)) {
                    CompactSwitchRow(
                        title = stringResource(R.string.sidebar_group_global),
                        subtitle = stringResource(R.string.sidebar_enable_subtitle),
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
                                        title = context.getString(R.string.sidebar_need_overlay_title)
                                    ) { dismiss ->
                                        ModalConfirmContent(
                                            message = stringResource(R.string.sidebar_need_overlay_message),
                                            confirmText = stringResource(R.string.common_grant),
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
                                            title = context.getString(R.string.sidebar_need_accessibility_title)
                                        ) { dismiss ->
                                            ModalConfirmContent(
                                                message = stringResource(R.string.sidebar_need_accessibility_message),
                                                confirmText = stringResource(R.string.sidebar_need_accessibility_action),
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
                            } else if (!SidebarForegroundService.ensureStarted(context)) {
                                onFeedback(context.getString(R.string.require_foreground))
                                return@CompactSwitchRow
                            }
                            state.updateSidebarEnabled(true)
                            onFeedback(context.getString(R.string.sidebar_enabled_toast))
                        }
                    )
                    BlurExpansion(visible = state.sidebarEnabled) {
                        Column {
                            SettingsDivider(insetStart = BlurLayout.rowInset)
                            ExpressiveSegmentedRow(
                                items = listOf(-1, 1),
                                selected = state.sidebarEdge,
                                labelOf = { if (it == -1) edgeLeft else edgeRight },
                                onSelect = state::updateSidebarEdge,
                                modifier = Modifier.padding(horizontal = BlurLayout.rowInset, vertical = 14.dp)
                            )
                            Column(modifier = Modifier.padding(horizontal = BlurLayout.rowInset, vertical = 10.dp)) {
                                IntSliderInputRow(
                                    label = stringResource(R.string.sidebar_opacity),
                                    value = state.sidebarOpacity.coerceIn(1, 10),
                                    range = 1..10,
                                    unit = "/10",
                                    step = 1,
                                    onValueChange = state::updateSidebarOpacity
                                )
                            }
                        }
                    }
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    SettingNavRow(
                        title = stringResource(R.string.sidebar_quick_apps),
                        icon = Icons.Rounded.Apps,
                        badgeText = stringResource(R.string.common_count_items, state.quickAppCount),
                        showChevron = true,
                        onClick = { onNavigate(MiniWindowRoute.ChooseApps(1)) }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = stringResource(R.string.sidebar_sort_apps),
                        icon = Icons.Rounded.SwapVert,
                        showChevron = true,
                        onClick = { onNavigate(MiniWindowRoute.SortApps) }
                    )
                }
            }

            item("notify") {
                SettingsGroup(stringResource(R.string.notify_group_bridge)) {
                    CompactSwitchRow(
                        title = stringResource(R.string.notify_enable),
                        subtitle = stringResource(R.string.notify_enable_subtitle),
                        checked = state.notificationBridgeEnabled,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                state.updateNotificationBridgeEnabled(false)
                                return@CompactSwitchRow
                            }
                            if (!PermissionUtils.checkNotificationListenerPermission(context)) {
                                overlay.open(
                                    ExpressiveModalRequest(
                                        anchorId = null,
                                        title = context.getString(R.string.notify_need_listener_title)
                                    ) { dismiss ->
                                        ModalConfirmContent(
                                            message = stringResource(R.string.notify_need_listener_message),
                                            confirmText = stringResource(R.string.common_grant),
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
                            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else enableBridge()
                        }
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    SettingNavRow(
                        title = stringResource(R.string.notify_target_apps),
                        icon = Icons.Rounded.NotificationsActive,
                        badgeText = stringResource(R.string.common_count_items, state.notifyAppCount),
                        showChevron = true,
                        onClick = { onNavigate(MiniWindowRoute.ChooseApps(2)) }
                    )
                }
            }
        }
    }
}
