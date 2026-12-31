package com.jiushuin.miniwindow.ui.screen

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import blur.compose.BlurColors
import blur.compose.BlurLayout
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
import blur.compose.performBlurTick
import com.jiushuin.miniwindow.R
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
    val view = LocalView.current
    val overlay = LocalOverlayController.current
    val semantic = BlurColors.semantic
    val xposedAnchor = "perm.xposed"
    val serviceTypeAnchor = "perm.serviceType"
    val xposedScopeTitle = stringResource(R.string.perm_xposed_scope_title)
    val keepAliveTypeTitle = stringResource(R.string.perm_keepalive_type)

    SettingsSubPageScaffold(
        title = stringResource(R.string.perm_title),
        onNavigateBack = onBack,
        actions = {
            IconButton(onClick = {
                view.performBlurTick()
                state.recheckService()
                onFeedback(context.getString(R.string.common_status_refreshed))
            }) {
                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.common_refresh_status))
            }
        }
    ) { insets ->
        BlurPageList(insets) {
            item("status") {
                SettingsGroup(stringResource(R.string.perm_group_status)) {
                    SettingNavRow(
                        title = stringResource(R.string.perm_xposed_title),
                        icon = Icons.Rounded.Extension,
                        iconTint = if (state.xposedActive) semantic.success else semantic.danger,
                        badgeText = stringResource(
                            if (state.xposedActive) R.string.home_status_active else R.string.home_status_inactive
                        ),
                        badgeContainerColor = if (state.xposedActive) semantic.successContainer else semantic.dangerContainer,
                        badgeContentColor = if (state.xposedActive) semantic.onSuccessContainer else semantic.onDangerContainer,
                        anchorId = xposedAnchor,
                        overlayController = overlay,
                        onClick = {
                            overlay.open(
                                ExpressiveModalRequest(
                                    anchorId = xposedAnchor,
                                    title = xposedScopeTitle
                                ) { dismiss ->
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(
                                            text = stringResource(R.string.perm_xposed_scope_body),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Button(
                                            onClick = dismiss,
                                            shape = CircleShape,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(stringResource(R.string.perm_got_it), maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            )
                        }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = stringResource(R.string.perm_service_title),
                        summary = stringResource(R.string.perm_service_summary),
                        icon = Icons.Rounded.Hub,
                        iconTint = if (state.serviceConnected) semantic.success else semantic.warning,
                        badgeText = stringResource(
                            if (state.serviceConnected) R.string.home_status_connected else R.string.home_status_disconnected
                        ),
                        badgeContainerColor = if (state.serviceConnected) semantic.successContainer else semantic.warningContainer,
                        badgeContentColor = if (state.serviceConnected) semantic.onSuccessContainer else semantic.onWarningContainer,
                        onClick = {
                            val connected = state.recheckService()
                            onFeedback(
                                context.getString(
                                    if (connected) R.string.perm_service_connected_toast
                                    else R.string.perm_service_disconnected_toast
                                )
                            )
                        }
                    )
                }
            }

            item("keepalive") {
                SettingsGroup(stringResource(R.string.perm_group_keepalive)) {
                    TriggerRow(
                        title = keepAliveTypeTitle,
                        value = stringResource(
                            if (state.keepAliveMode == SidebarAccessibilityService.MODE_ID) {
                                R.string.perm_keepalive_accessibility
                            } else {
                                R.string.perm_keepalive_foreground
                            }
                        ),
                        modifier = Modifier.padding(12.dp),
                        anchorId = serviceTypeAnchor,
                        overlayController = overlay
                    ) {
                        overlay.open(
                            ExpressiveModalRequest(
                                anchorId = serviceTypeAnchor,
                                title = keepAliveTypeTitle
                            ) { dismiss ->
                                Column {
                                    RadioSettingRow(
                                        title = stringResource(R.string.perm_keepalive_accessibility),
                                        summary = stringResource(R.string.perm_keepalive_accessibility_summary),
                                        selected = state.keepAliveMode == SidebarAccessibilityService.MODE_ID,
                                        enabled = true
                                    ) {
                                        if (PermissionUtils.isAccessibilitySettingsOn(context)) {
                                            context.stopService(Intent(context, SidebarForegroundService::class.java))
                                            state.updateKeepAliveMode(SidebarAccessibilityService.MODE_ID)
                                            onFeedback(context.getString(R.string.perm_switched_accessibility))
                                        } else {
                                            onFeedback(context.getString(R.string.perm_enable_accessibility_first))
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
                                        title = stringResource(R.string.perm_keepalive_foreground),
                                        summary = stringResource(R.string.perm_keepalive_foreground_summary),
                                        selected = state.keepAliveMode == SidebarForegroundService.MODE_ID,
                                        enabled = true
                                    ) {
                                        (context as? Activity)?.let {
                                            PermissionUtils.checkPostNotificationPermission(it)
                                        }
                                        if (PermissionUtils.isAccessibilitySettingsOn(context)) {
                                            state.requestPendingForegroundSwitch()
                                            onFeedback(context.getString(R.string.perm_pending_foreground_switch))
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }
                                        } else {
                                            state.updateKeepAliveMode(SidebarForegroundService.MODE_ID)
                                            val accepted = SidebarForegroundService.ensureStarted(context)
                                            onFeedback(context.getString(
                                                if (accepted) R.string.perm_switched_foreground else R.string.require_foreground
                                            ))
                                        }
                                        dismiss()
                                    }
                                }
                            }
                        )
                    }
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    CompactSwitchRow(
                        title = stringResource(R.string.perm_hide_recents),
                        subtitle = stringResource(R.string.perm_hide_recents_subtitle),
                        checked = state.hideFromRecent,
                        onCheckedChange = { hidden ->
                            state.updateHideFromRecent(hidden)
                            onHideFromRecentChanged(hidden)
                        }
                    )
                }
            }

            item("perms") {
                SettingsGroup(stringResource(R.string.perm_group_permissions)) {
                    SettingNavRow(
                        title = stringResource(R.string.perm_overlay),
                        icon = Icons.Rounded.Layers,
                        badgeText = stringResource(
                            if (state.overlayGranted) R.string.perm_granted else R.string.perm_not_granted
                        ),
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
                        title = stringResource(R.string.perm_accessibility),
                        icon = Icons.Rounded.AccessibilityNew,
                        badgeText = stringResource(
                            if (state.accessibilityEnabled) R.string.perm_running else R.string.perm_off
                        ),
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
                        title = stringResource(R.string.perm_notification_listener),
                        icon = Icons.Rounded.Notifications,
                        badgeText = stringResource(
                            if (state.notificationListenerGranted) R.string.perm_granted else R.string.perm_optional
                        ),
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
