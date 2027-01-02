package com.jiushuin.miniwindow.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import blur.compose.BlurColors
import blur.compose.BlurRoot
import blur.compose.ExpressiveModalRequest
import blur.compose.ExpressiveMotion
import blur.compose.LocalOverlayController
import blur.compose.PredictiveBackPageContainer
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.platform.AppThemeMode
import com.jiushuin.miniwindow.update.InstallLaunchResult
import com.jiushuin.miniwindow.update.ReleaseInfo
import com.jiushuin.miniwindow.update.UpdateUiState
import com.jiushuin.miniwindow.ui.screen.AboutScreen
import com.jiushuin.miniwindow.ui.screen.AppearanceScreen
import com.jiushuin.miniwindow.ui.screen.ChooseAppsScreen
import com.jiushuin.miniwindow.ui.screen.FrameRateSettingsScreen
import com.jiushuin.miniwindow.ui.screen.GestureGuideScreen
import com.jiushuin.miniwindow.ui.screen.HomeScreen
import com.jiushuin.miniwindow.ui.screen.PermissionsServiceScreen
import com.jiushuin.miniwindow.ui.screen.SidebarNotificationScreen
import com.jiushuin.miniwindow.ui.screen.SortAppsScreen
import com.jiushuin.miniwindow.ui.screen.WindowLayoutScreen
import kotlinx.coroutines.delay

sealed interface MiniWindowRoute {
    data object WindowLayout : MiniWindowRoute
    data object FrameRateSettings : MiniWindowRoute
    data object SidebarNotify : MiniWindowRoute
    data object Appearance : MiniWindowRoute
    data object GestureGuide : MiniWindowRoute
    data object PermissionsService : MiniWindowRoute
    data object About : MiniWindowRoute
    data class ChooseApps(val type: Int) : MiniWindowRoute
    data object SortApps : MiniWindowRoute
}

@Composable
fun MiniWindowApp(
    externalRoute: String? = null,
    onExternalRouteConsumed: () -> Unit = {},
    onHideFromRecentChanged: (Boolean) -> Unit = {},
    onDarkThemeChanged: (Boolean) -> Unit = {},
    onExitApp: () -> Unit = {}
) {
    val context = LocalContext.current
    val state = rememberMiniWindowState()
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (state.themeMode) {
        AppThemeMode.SYSTEM -> systemDark
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
    }
    DisposableEffect(darkTheme) {
        onDarkThemeChanged(darkTheme)
        onDispose {}
    }
    BlurRoot(darkTheme = darkTheme, liveBlur = state.liveBlur, fontFamily = GoogleSansFontFamily) {
        val overlay = LocalOverlayController.current
        val routeStack = remember { mutableStateListOf<MiniWindowRoute>() }
        var topReveal by remember { mutableFloatStateOf(0f) }
        var toastMessage by remember { mutableStateOf<String?>(null) }
        var toastToken by remember { mutableIntStateOf(0) }

        fun showToast(message: String) {
            toastMessage = message
            toastToken++
        }

        LaunchedEffect(toastToken) {
            if (toastMessage != null) {
                delay(2000L)
                toastMessage = null
            }
        }

        LaunchedEffect(externalRoute) {
            when (externalRoute) {
                MainActivity.ROUTE_CHOOSE_QUICK_APPS -> {
                    if (routeStack.lastOrNull() != MiniWindowRoute.ChooseApps(1)) {
                        routeStack.add(MiniWindowRoute.ChooseApps(1))
                    }
                    onExternalRouteConsumed()
                }
                MainActivity.ROUTE_SORT_APPS -> {
                    if (routeStack.lastOrNull() != MiniWindowRoute.SortApps) {
                        routeStack.add(MiniWindowRoute.SortApps)
                    }
                    onExternalRouteConsumed()
                }
            }
        }

        val privacyTitle = stringResource(R.string.privacy_title)
        LaunchedEffect(state.privacyAccepted) {
            if (!state.privacyAccepted && overlay.activeRequest == null) {
                overlay.open(
                    ExpressiveModalRequest(
                        anchorId = null,
                        title = privacyTitle,
                        dismissOnScrim = false
                    ) { dismiss ->
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(
                                text = stringResource(R.string.privacy_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                            ) {
                                TextButton(
                                    onClick = {
                                        dismiss()
                                        onExitApp()
                                    },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                                ) {
                                    Text(stringResource(R.string.common_exit), maxLines = 1, softWrap = false)
                                }
                                Button(
                                    onClick = {
                                        state.acceptPrivacy()
                                        dismiss()
                                    },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                                ) {
                                    Text(stringResource(R.string.common_agree), maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                )
            }
        }

        val readyRelease = (state.updateState as? UpdateUiState.ReadyToInstall)?.release
        var activeUpdatePrompt by remember(readyRelease?.cacheKey) { mutableStateOf<ReleaseInfo?>(null) }
        val installPromptRelease = state.installPromptRelease
        LaunchedEffect(state.privacyAccepted, installPromptRelease, readyRelease, overlay.activeRequest, activeUpdatePrompt) {
            if (state.privacyAccepted &&
                installPromptRelease != null &&
                installPromptRelease.cacheKey == readyRelease?.cacheKey &&
                overlay.activeRequest == null &&
                activeUpdatePrompt == null
            ) {
                activeUpdatePrompt = installPromptRelease
                state.dismissInstallPrompt()
            }
        }

        activeUpdatePrompt?.let { release ->
            var permissionHint by remember(release) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { if (!state.installingUpdate) activeUpdatePrompt = null },
                containerColor = BlurColors.surfaces.card,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                shape = RoundedCornerShape(26.dp),
                title = {
                    Text(
                        text = stringResource(R.string.about_update_prompt_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(R.string.about_update_prompt_body, release.displayTag),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (permissionHint) {
                            Text(
                                text = stringResource(R.string.about_update_install_permission),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { activeUpdatePrompt = null },
                        enabled = !state.installingUpdate,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Text(
                            stringResource(R.string.about_update_prompt_later),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = !state.installingUpdate,
                        onClick = {
                            state.installDownloadedUpdate(context) { result ->
                                when (result) {
                                    InstallLaunchResult.LAUNCHED -> activeUpdatePrompt = null
                                    InstallLaunchResult.PERMISSION_REQUIRED -> permissionHint = true
                                    InstallLaunchResult.FILE_MISSING -> {
                                        activeUpdatePrompt = null
                                        showToast(context.getString(R.string.about_update_file_missing))
                                    }
                                    InstallLaunchResult.FAILED -> {
                                        activeUpdatePrompt = null
                                        showToast(context.getString(R.string.about_update_install_failed))
                                    }
                                }
                            }
                        },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Text(
                            stringResource(R.string.about_update_prompt_install),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                },
            )
        }

        val hasSubPage = routeStack.isNotEmpty()
        Box(modifier = Modifier.fillMaxSize()) {
            HomeScreen(
                state = state,
                active = !hasSubPage,
                onNavigate = { route -> routeStack.add(route) },
                onRefresh = {
                    state.recheckService()
                    showToast(context.getString(R.string.common_status_refreshed))
                }
            )

            routeStack.forEachIndexed { index, route ->
                val isTop = index == routeStack.lastIndex
                if (isTop) {
                    val scrimAlpha = (0.18f * (1f - topReveal)).coerceIn(0f, 0.18f)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = scrimAlpha))
                    )
                }
                key(route) {
                    PredictiveBackPageContainer(
                        pageKey = route,
                        enabled = isTop && overlay.activeRequest == null,
                        onRevealProgress = { p ->
                            if (isTop) topReveal = p
                        },
                        onPopFinished = {
                            routeStack.remove(route)
                            topReveal = 0f
                        }
                    ) { requestExit ->
                        when (route) {
                            MiniWindowRoute.WindowLayout -> WindowLayoutScreen(
                                state = state,
                                onBack = requestExit,
                                onFeedback = ::showToast
                            )
                            MiniWindowRoute.FrameRateSettings -> FrameRateSettingsScreen(
                                state = state,
                                onBack = requestExit,
                                onFeedback = ::showToast
                            )
                            MiniWindowRoute.SidebarNotify -> SidebarNotificationScreen(
                                state = state,
                                onBack = requestExit,
                                onNavigate = { routeStack.add(it) },
                                onFeedback = ::showToast
                            )
                            MiniWindowRoute.Appearance -> AppearanceScreen(
                                state = state,
                                onBack = requestExit
                            )
                            MiniWindowRoute.GestureGuide -> GestureGuideScreen(
                                onBack = requestExit
                            )
                            MiniWindowRoute.PermissionsService -> PermissionsServiceScreen(
                                state = state,
                                onBack = requestExit,
                                onHideFromRecentChanged = onHideFromRecentChanged,
                                onFeedback = ::showToast
                            )
                            MiniWindowRoute.About -> AboutScreen(
                                state = state,
                                onBack = requestExit,
                                onFeedback = ::showToast
                            )
                            is MiniWindowRoute.ChooseApps -> ChooseAppsScreen(
                                state = state,
                                type = route.type,
                                onBack = requestExit,
                                onFeedback = ::showToast
                            )
                            MiniWindowRoute.SortApps -> SortAppsScreen(
                                state = state,
                                onBack = requestExit
                            )
                        }
                    }
                }
            }

            // Root-level transient pill toast avoiding navigation bar
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            AnimatedVisibility(
                visible = toastMessage != null,
                enter = fadeIn(ExpressiveMotion.EffectsFast) + scaleIn(
                    animationSpec = ExpressiveMotion.SpatialFast,
                    initialScale = 0.9f
                ),
                exit = fadeOut(ExpressiveMotion.EffectsFast) + scaleOut(
                    animationSpec = ExpressiveMotion.EffectsFast,
                    targetScale = 0.92f
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navBottom + 28.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    shape = CircleShape,
                    shadowElevation = 4.dp
                ) {
                    Text(
                        text = toastMessage.orEmpty(),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}
