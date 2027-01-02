package com.jiushuin.miniwindow.ui.screen

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SwipeUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import blur.compose.BlurColors
import blur.compose.BlurHomeRow
import blur.compose.BlurHomeScaffold
import blur.compose.BlurIconBadge
import blur.compose.BlurLayout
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
import com.jiushuin.miniwindow.update.NoticeAction
import com.jiushuin.miniwindow.update.NoticeTone
import com.jiushuin.miniwindow.update.RemoteNotice

private const val REPO_URL = "https://github.com/JiuShuIn/MiniWindow"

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

        val activeNotice = state.remoteNotice
        if (activeNotice != null) {
            item("remote_notice") {
                RemoteNoticeBanner(
                    notice = activeNotice,
                    modifier = Modifier.animateItem(),
                    onAction = { target ->
                        when (target) {
                            is NoticeAction.Route -> when (target.key) {
                                "about" -> onNavigate(MiniWindowRoute.About)
                                "layout" -> onNavigate(MiniWindowRoute.WindowLayout)
                                "fps" -> onNavigate(MiniWindowRoute.FrameRateSettings)
                                "sidebar" -> onNavigate(MiniWindowRoute.SidebarNotify)
                                "appearance" -> onNavigate(MiniWindowRoute.Appearance)
                                "guide" -> onNavigate(MiniWindowRoute.GestureGuide)
                                "permissions" -> onNavigate(MiniWindowRoute.PermissionsService)
                            }
                            is NoticeAction.Url -> runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, target.url.toUri())
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    },
                    onDismiss = { state.dismissRemoteNotice(activeNotice.id) }
                )
            }
        } else if (!state.starBannerDismissed) {
            item("star_prompt") {
                StarPromptBanner(
                    modifier = Modifier.animateItem(),
                    onStar = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, REPO_URL.toUri())
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    onDismiss = state::dismissStarBanner
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteNoticeBanner(
    notice: RemoteNotice,
    modifier: Modifier = Modifier,
    onAction: (NoticeAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val isDark = BlurColors.surfaces.isDark
    val isChinese = LocalConfiguration.current.locales[0]?.language.equals("zh", ignoreCase = true)

    val containerColor: Color
    val borderColor: Color
    val iconColor: Color
    val pillBg: Color
    val pillFg: Color
    val buttonColor: Color
    val buttonBorderColor: Color
    val icon = when (notice.tone) {
        NoticeTone.RELEASE -> {
            containerColor = if (isDark) Color(0xFF182235) else Color(0xFFEEF4FF)
            borderColor = if (isDark) Color(0x4284ADFF) else Color(0x2E155EEF)
            iconColor = if (isDark) Color(0xFF84ADFF) else Color(0xFF155EEF)
            pillBg = if (isDark) Color(0x2E84ADFF) else Color(0x1F155EEF)
            pillFg = if (isDark) Color(0xFFB2CCFF) else Color(0xFF155EEF)
            buttonColor = if (isDark) Color(0xFF212E45) else Color.White
            buttonBorderColor = if (isDark) Color(0x4784ADFF) else Color(0x38155EEF)
            Icons.Rounded.AutoAwesome
        }
        NoticeTone.INFO -> {
            containerColor = if (isDark) Color(0xFF15242B) else Color(0xFFEFF8FF)
            borderColor = if (isDark) Color(0x3D8CD0E9) else Color(0x2E00677D)
            iconColor = if (isDark) Color(0xFF8CD0E9) else Color(0xFF00677D)
            pillBg = if (isDark) Color(0x298CD0E9) else Color(0x1C00677D)
            pillFg = if (isDark) Color(0xFFB6EBFF) else Color(0xFF00677D)
            buttonColor = if (isDark) Color(0xFF1D313A) else Color.White
            buttonBorderColor = if (isDark) Color(0x428CD0E9) else Color(0x3800677D)
            Icons.Rounded.Campaign
        }
        NoticeTone.WARNING -> {
            containerColor = if (isDark) Color(0xFF272018) else Color(0xFFFFF4E6)
            borderColor = if (isDark) Color(0x47FBBF24) else Color(0x3DF59E0B)
            iconColor = if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
            pillBg = if (isDark) Color(0x2EFBBF24) else Color(0x29F59E0B)
            pillFg = if (isDark) Color(0xFFFDE68A) else Color(0xFF93370D)
            buttonColor = if (isDark) Color(0xFF2E261C) else Color.White
            buttonBorderColor = if (isDark) Color(0x47FBBF24) else Color(0x3DD97706)
            Icons.Rounded.WarningAmber
        }
        NoticeTone.MINIMAL -> {
            containerColor = BlurColors.surfaces.card
            borderColor = if (isDark) Color(0x17FFFFFF) else Color(0x14101828)
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant
            pillBg = if (isDark) Color(0x1FC4CDD8) else Color(0x1A475467)
            pillFg = MaterialTheme.colorScheme.onSurfaceVariant
            buttonColor = if (isDark) BlurColors.surfaces.control else Color.White
            buttonBorderColor = BlurColors.surfaces.controlBorder
            Icons.AutoMirrored.Rounded.Article
        }
    }

    val titleText = notice.title.resolve(isChinese)
    val badgeText = notice.badge?.resolve(isChinese).orEmpty()
    val bodyText = notice.body?.resolve(isChinese).orEmpty()
    val action = notice.action

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = BlurLayout.card,
        color = containerColor,
        border = BorderStroke(0.75.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = BlurLayout.rowInset, end = 14.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                BlurIconBadge(icon = icon, tint = iconColor)
                Spacer(Modifier.width(16.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        if (badgeText.isNotBlank()) {
                            Surface(
                                color = pillBg,
                                shape = CircleShape,
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            ) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = pillFg,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    if (bodyText.isNotBlank()) {
                        Text(
                            text = bodyText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (notice.dismissible) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.home_notice_dismiss),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        )
                    }
                }
            }
            if (action != null) {
                val actionIcon = when (action.target) {
                    is NoticeAction.Route -> Icons.AutoMirrored.Rounded.ArrowForward
                    is NoticeAction.Url -> Icons.AutoMirrored.Rounded.OpenInNew
                }
                Surface(
                    onClick = { onAction(action.target) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 6.dp),
                    shape = CircleShape,
                    color = buttonColor,
                    border = BorderStroke(0.75.dp, buttonBorderColor),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 42.dp)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = actionIcon,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = action.label.resolve(isChinese),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StarPromptBanner(
    modifier: Modifier = Modifier,
    onStar: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isDark = BlurColors.surfaces.isDark
    val containerColor = if (isDark) Color(0xFF272018) else Color(0xFFFFF4E6)
    val borderColor = if (isDark) Color(0x38FBBF24) else Color(0x24F59E0B)
    val starColor = if (isDark) Color(0xFFFBBF24) else Color(0xFFF59E0B)
    val buttonColor = if (isDark) BlurColors.surfaces.control else Color.White
    val buttonBorderColor = if (isDark) BlurColors.surfaces.controlBorder else Color(0x22D97706)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = BlurLayout.card,
        color = containerColor,
        border = BorderStroke(0.75.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = BlurLayout.rowInset, end = 14.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                BlurIconBadge(icon = Icons.Rounded.Star, tint = starColor)
                Spacer(Modifier.width(16.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.home_star_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.home_star_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.home_star_dismiss),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                }
            }
            Surface(
                onClick = onStar,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 6.dp),
                shape = CircleShape,
                color = buttonColor,
                border = BorderStroke(0.75.dp, buttonBorderColor),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 42.dp)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.home_star_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
