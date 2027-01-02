package com.jiushuin.miniwindow.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.data.windowOptions
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.ipc.ModuleStatus
import com.jiushuin.miniwindow.ipc.DispatchResult
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.data.AppSelectionRepository
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService
import com.jiushuin.miniwindow.platform.AppLanguage
import com.jiushuin.miniwindow.platform.AppLocale
import com.jiushuin.miniwindow.platform.AppThemeMode
import com.jiushuin.miniwindow.platform.PermissionUtils
import com.jiushuin.miniwindow.update.AppUpdateManager
import com.jiushuin.miniwindow.update.InstallLaunchResult
import com.jiushuin.miniwindow.update.RemoteNotice
import com.jiushuin.miniwindow.update.RemoteNoticeManager
import com.jiushuin.miniwindow.update.UpdateUiState
import com.jiushuin.miniwindow.update.hasUpdate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Stable
class MiniWindowState(context: Context) {
    private val appContext = context.applicationContext
    private val sp: SharedPreferences =
        appContext.getSharedPreferences(PrefKeys.PREFS_NAME, Context.MODE_PRIVATE)
    val repository = AppSelectionRepository(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Display & behavior settings
    private var options by mutableStateOf(sp.windowOptions())
    val windowDpi get() = options.dpi
    val customDpiEnabled get() = windowDpi > 0
    private var lastCustomDpi = windowDpi.takeIf { it > 0 } ?: 320
    val portraitWidthPct get() = options.portrait
    val landscapeWidthPct get() = options.landscape
    val miniScalePct get() = options.miniature
    val dimmingAmount get() = options.dim
    val alwaysShowRotate get() = options.alwaysShowRotate
    val focusedFps get() = options.focusedFps
    val customFocusedFpsEnabled get() = focusedFps > 0
    val unfocusedFps get() = options.unfocusedFps
    val customUnfocusedFpsEnabled get() = unfocusedFps > 0
    val miniFps get() = options.miniFps
    val customMiniFpsEnabled get() = miniFps > 0
    val maxWindowCount get() = options.limit.coerceAtMost(WindowOptions.EDITABLE_LIMIT_RANGE.last)
    var lastLimitedMaxWindowCount by mutableIntStateOf(
        maxWindowCount.takeIf { it > 0 } ?: WindowOptions.DEFAULT.limit
    )
        private set
    var pendingForegroundSwitch by mutableStateOf(false)
        private set

    // Sidebar & notification settings
    var sidebarEnabled by mutableStateOf(sp.getBoolean(PrefKeys.SIDEBAR_ENABLED, false))
        private set
    var sidebarEdge by mutableIntStateOf(sp.getInt(PrefKeys.SIDEBAR_EDGE, -1))
        private set
    var sidebarOpacity by mutableIntStateOf(sp.getInt(PrefKeys.SIDEBAR_OPACITY, DEFAULT_SIDEBAR_OPACITY).coerceIn(1, 10))
        private set
    var notificationBridgeEnabled by mutableStateOf(sp.getBoolean(PrefKeys.NOTIFICATION_BRIDGE_ENABLED, false))
        private set

    // Service & UI settings
    var keepAliveMode by mutableIntStateOf(sp.getInt(PrefKeys.KEEPALIVE_MODE, SidebarAccessibilityService.MODE_ID))
        private set
    var hideFromRecent by mutableStateOf(sp.getBoolean(PrefKeys.EXCLUDE_FROM_RECENTS, false))
        private set
    var liveBlur by mutableStateOf(sp.getBoolean(PrefKeys.LIVE_BLUR, true))
        private set
    var themeMode by mutableStateOf(
        AppThemeMode.fromPref(sp.getInt(PrefKeys.THEME_MODE, AppThemeMode.SYSTEM.prefValue))
    )
        private set
    private var selectedLanguage by mutableStateOf<AppLanguage?>(null)
    val appLanguage get() = selectedLanguage ?: AppLanguage.SYSTEM
    var privacyAccepted by mutableStateOf(
        sp.getInt(PrefKeys.PRIVACY_ACCEPTED_REV, -1) >= PrefKeys.PRIVACY_NOTICE_REV
    )
        private set
    var autoCheckUpdate by mutableStateOf(sp.getBoolean(PrefKeys.AUTO_CHECK_UPDATE, true))
        private set
    var autoDownloadUpdate by mutableStateOf(sp.getBoolean(PrefKeys.AUTO_DOWNLOAD_UPDATE, false))
        private set
    var starBannerDismissed by mutableStateOf(sp.getBoolean(PrefKeys.STAR_BANNER_DISMISSED, false))
        private set
    internal var updateState by mutableStateOf(AppUpdateManager.state.value)
        private set
    internal var installPromptRelease by mutableStateOf(AppUpdateManager.installPromptRelease.value)
        private set
    internal var remoteNotice by mutableStateOf(RemoteNoticeManager.notice.value)
        private set
    internal var installingUpdate by mutableStateOf(false)
        private set
    val hasUpdateAvailable: Boolean
        get() = updateState.hasUpdate

    // Counts from Room
    var quickAppCount by mutableIntStateOf(0)
        private set
    var notifyAppCount by mutableIntStateOf(0)
        private set

    // Live system status
    var xposedActive by mutableStateOf(false)
        private set
    var runtimeBuild by mutableStateOf(WindowClient.runtimeBuild)
        private set
    var serviceConnected by mutableStateOf(MiniWindowApplication.instance.isRunning.value == true)
        private set
    var overlayGranted by mutableStateOf(false)
        private set
    var accessibilityEnabled by mutableStateOf(false)
        private set
    var notificationListenerGranted by mutableStateOf(false)
        private set
    var foregroundRunning by mutableStateOf(SidebarForegroundService.isRunning)
        private set

    val keepAliveHealthy: Boolean
        get() = if (keepAliveMode == SidebarAccessibilityService.MODE_ID) {
            accessibilityEnabled
        } else {
            foregroundRunning
        }

    private val spListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in PrefKeys.WINDOW_CONFIG_KEYS) applyOptions(sp.windowOptions())
        when (key) {
            PrefKeys.SIDEBAR_ENABLED -> sidebarEnabled = sp.getBoolean(PrefKeys.SIDEBAR_ENABLED, false)
            PrefKeys.SIDEBAR_EDGE -> sidebarEdge = sp.getInt(PrefKeys.SIDEBAR_EDGE, -1)
            PrefKeys.SIDEBAR_OPACITY -> sidebarOpacity = sp.getInt(PrefKeys.SIDEBAR_OPACITY, DEFAULT_SIDEBAR_OPACITY).coerceIn(1, 10)
            PrefKeys.NOTIFICATION_BRIDGE_ENABLED -> notificationBridgeEnabled = sp.getBoolean(PrefKeys.NOTIFICATION_BRIDGE_ENABLED, false)
            PrefKeys.KEEPALIVE_MODE -> keepAliveMode = sp.getInt(PrefKeys.KEEPALIVE_MODE, SidebarAccessibilityService.MODE_ID)
            PrefKeys.EXCLUDE_FROM_RECENTS -> hideFromRecent = sp.getBoolean(PrefKeys.EXCLUDE_FROM_RECENTS, false)
            PrefKeys.LIVE_BLUR -> liveBlur = sp.getBoolean(PrefKeys.LIVE_BLUR, true)
            PrefKeys.THEME_MODE -> themeMode =
                AppThemeMode.fromPref(sp.getInt(PrefKeys.THEME_MODE, AppThemeMode.SYSTEM.prefValue))
            PrefKeys.PRIVACY_ACCEPTED_REV -> privacyAccepted =
                sp.getInt(PrefKeys.PRIVACY_ACCEPTED_REV, -1) >= PrefKeys.PRIVACY_NOTICE_REV
            PrefKeys.AUTO_CHECK_UPDATE -> autoCheckUpdate = sp.getBoolean(PrefKeys.AUTO_CHECK_UPDATE, true)
            PrefKeys.AUTO_DOWNLOAD_UPDATE -> autoDownloadUpdate = sp.getBoolean(PrefKeys.AUTO_DOWNLOAD_UPDATE, false)
            PrefKeys.STAR_BANNER_DISMISSED -> starBannerDismissed = sp.getBoolean(PrefKeys.STAR_BANNER_DISMISSED, false)
        }
    }

    private val runningObserver = Observer<Boolean> { connected ->
        serviceConnected = connected
        runtimeBuild = WindowClient.runtimeBuild
    }

    fun start() {
        sp.registerOnSharedPreferenceChangeListener(spListener)
        applyOptions(sp.windowOptions())
        MiniWindowApplication.instance.isRunning.observeForever(runningObserver)
        scope.launch {
            SidebarForegroundService.running.collect { foregroundRunning = it }
        }
        scope.launch {
            repository.quickCount.collectLatest { quickAppCount = it }
        }
        scope.launch {
            repository.notificationCount.collectLatest { notifyAppCount = it }
        }
        scope.launch {
            AppUpdateManager.state.collectLatest { updateState = it }
        }
        scope.launch {
            AppUpdateManager.installPromptRelease.collectLatest { installPromptRelease = it }
        }
        scope.launch {
            RemoteNoticeManager.notice.collectLatest { remoteNotice = it }
        }
    }

    fun stop() {
        sp.unregisterOnSharedPreferenceChangeListener(spListener)
        MiniWindowApplication.instance.isRunning.removeObserver(runningObserver)
        scope.cancel()
    }

    fun refreshStatus() {
        runtimeBuild = WindowClient.runtimeBuild
        xposedActive = runCatching { ModuleStatus.active() }.getOrDefault(false)
        serviceConnected = MiniWindowApplication.instance.isRunning.value == true
        overlayGranted = PermissionUtils.checkOverlayPermission(appContext)
        accessibilityEnabled = PermissionUtils.isAccessibilitySettingsOn(appContext)
        notificationListenerGranted = PermissionUtils.checkNotificationListenerPermission(appContext)
        val previousLanguage = selectedLanguage
        selectedLanguage = AppLocale.current(appContext)
        if (previousLanguage != null && selectedLanguage != previousLanguage) {
            MiniWindowApplication.instance.syncConfigToService()
        }
        if (pendingForegroundSwitch && !accessibilityEnabled) {
            updateKeepAliveMode(SidebarForegroundService.MODE_ID)
            SidebarForegroundService.ensureStarted(appContext)
        }
    }

    fun requestPendingForegroundSwitch() {
        pendingForegroundSwitch = true
    }

    fun recheckService(): Boolean {
        refreshStatus()
        val connected = MiniWindowApplication.instance.recheckConnection()
        serviceConnected = connected
        return connected
    }

    fun acceptPrivacy() {
        privacyAccepted = true
        sp.edit { putInt(PrefKeys.PRIVACY_ACCEPTED_REV, PrefKeys.PRIVACY_NOTICE_REV) }
        checkForUpdatesOnOpen()
        refreshRemoteNoticeOnOpen()
    }

    private fun applyOptions(value: WindowOptions) {
        options = value
        if (customDpiEnabled) lastCustomDpi = windowDpi
        if (maxWindowCount > 0) lastLimitedMaxWindowCount = maxWindowCount
    }

    private fun updateOption(key: String, next: WindowOptions, read: (WindowOptions) -> Int) {
        val normalized = next.normalized()
        if (normalized == options) return
        applyOptions(normalized)
        sp.edit { putInt(key, read(normalized)) }
    }

    fun updateWindowDpi(value: Int) =
        updateOption(PrefKeys.WINDOW_DPI, options.copy(dpi = value), WindowOptions::dpi)

    fun updateCustomDpiEnabled(enabled: Boolean) =
        updateWindowDpi(if (enabled) lastCustomDpi else 0)

    fun updatePortraitWidthPct(value: Int) =
        updateOption(PrefKeys.PORTRAIT_WIDTH_PCT, options.copy(portrait = value), WindowOptions::portrait)

    fun updateLandscapeWidthPct(value: Int) =
        updateOption(PrefKeys.LANDSCAPE_WIDTH_PCT, options.copy(landscape = value), WindowOptions::landscape)

    fun updateMiniScalePct(value: Int) =
        updateOption(PrefKeys.MINI_SCALE_PCT, options.copy(miniature = value), WindowOptions::miniature)

    fun updateDimmingAmount(value: Int) =
        updateOption(PrefKeys.BACKDROP_DIM_PCT, options.copy(dim = value), WindowOptions::dim)

    fun updateFocusedFps(value: Int) =
        updateOption(PrefKeys.FOCUSED_WINDOW_FPS, options.copy(focusedFps = value), WindowOptions::focusedFps)

    fun updateUnfocusedFps(value: Int) =
        updateOption(PrefKeys.UNFOCUSED_WINDOW_FPS, options.copy(unfocusedFps = value), WindowOptions::unfocusedFps)

    fun updateMiniFps(value: Int) =
        updateOption(PrefKeys.MINI_WINDOW_FPS, options.copy(miniFps = value), WindowOptions::miniFps)

    fun updateAlwaysShowRotate(value: Boolean) {
        if (value == alwaysShowRotate) return
        options = options.copy(alwaysShowRotate = value)
        sp.edit { putBoolean(PrefKeys.ALWAYS_SHOW_ROTATE, value) }
    }

    fun updateMaxWindowCount(value: Int) = updateOption(
        PrefKeys.WINDOW_LIMIT,
        options.copy(limit = value.coerceAtMost(WindowOptions.EDITABLE_LIMIT_RANGE.last)),
        WindowOptions::limit,
    )

    fun setUnlimitedWindows(unlimited: Boolean) =
        updateMaxWindowCount(if (unlimited) 0 else lastLimitedMaxWindowCount)

    fun resetWindowLayoutDefaults(onSynced: (Boolean) -> Unit = {}) {
        val defaults = WindowOptions.DEFAULT
        applyOptions(
            options.copy(
                portrait = defaults.portrait,
                landscape = defaults.landscape,
                miniature = defaults.miniature,
                limit = defaults.limit,
                alwaysShowRotate = defaults.alwaysShowRotate,
            )
        )
        sp.edit {
            remove(PrefKeys.PORTRAIT_WIDTH_PCT)
            remove(PrefKeys.LANDSCAPE_WIDTH_PCT)
            remove(PrefKeys.MINI_SCALE_PCT)
            remove(PrefKeys.WINDOW_LIMIT)
            remove(PrefKeys.ALWAYS_SHOW_ROTATE)
            remove(PrefKeys.SIDEBAR_OFFSET_PORTRAIT)
            remove(PrefKeys.SIDEBAR_OFFSET_LANDSCAPE)
        }
        WindowClient.resetWindowPreferences { result ->
            scope.launch { onSynced(result == DispatchResult.SENT) }
        }
    }

    fun resetFrameRateDefaults() {
        applyOptions(options.copy(focusedFps = 0, unfocusedFps = 0, miniFps = 0))
        sp.edit {
            remove(PrefKeys.FOCUSED_WINDOW_FPS)
            remove(PrefKeys.UNFOCUSED_WINDOW_FPS)
            remove(PrefKeys.MINI_WINDOW_FPS)
        }
    }

    fun applyFrameRateProfile(focused: Int, unfocused: Int, mini: Int) {
        val normalized = options.copy(
            focusedFps = focused,
            unfocusedFps = unfocused,
            miniFps = mini,
        ).normalized()
        if (normalized == options) return
        applyOptions(normalized)
        sp.edit {
            putInt(PrefKeys.FOCUSED_WINDOW_FPS, normalized.focusedFps)
            putInt(PrefKeys.UNFOCUSED_WINDOW_FPS, normalized.unfocusedFps)
            putInt(PrefKeys.MINI_WINDOW_FPS, normalized.miniFps)
        }
    }

    fun updateSidebarEnabled(value: Boolean) {
        sidebarEnabled = value
        sp.edit { putBoolean(PrefKeys.SIDEBAR_ENABLED, value) }
    }

    fun updateSidebarEdge(value: Int) {
        val normalized = if (value >= 0) 1 else -1
        sidebarEdge = normalized
        sp.edit { putInt(PrefKeys.SIDEBAR_EDGE, normalized) }
    }

    fun updateSidebarOpacity(value: Int) {
        val clamped = value.coerceIn(1, 10)
        sidebarOpacity = clamped
        sp.edit { putInt(PrefKeys.SIDEBAR_OPACITY, clamped) }
    }

    fun updateNotificationBridgeEnabled(value: Boolean) {
        notificationBridgeEnabled = value
        sp.edit { putBoolean(PrefKeys.NOTIFICATION_BRIDGE_ENABLED, value) }
    }

    fun updateKeepAliveMode(mode: Int) {
        pendingForegroundSwitch = false
        keepAliveMode = mode
        sp.edit { putInt(PrefKeys.KEEPALIVE_MODE, mode) }
    }

    fun updateHideFromRecent(value: Boolean) {
        hideFromRecent = value
        sp.edit { putBoolean(PrefKeys.EXCLUDE_FROM_RECENTS, value) }
    }

    fun updateLiveBlur(value: Boolean) {
        liveBlur = value
        sp.edit { putBoolean(PrefKeys.LIVE_BLUR, value) }
    }

    fun updateThemeMode(mode: AppThemeMode) {
        if (mode == themeMode) return
        themeMode = mode
        sp.edit { putInt(PrefKeys.THEME_MODE, mode.prefValue) }
    }

    fun dismissStarBanner() {
        if (starBannerDismissed) return
        starBannerDismissed = true
        sp.edit { putBoolean(PrefKeys.STAR_BANNER_DISMISSED, true) }
    }

    fun updateAppLanguage(language: AppLanguage) {
        if (language == appLanguage) return
        selectedLanguage = language
        AppLocale.apply(appContext, language)
        MiniWindowApplication.instance.syncConfigToService()
    }

    fun updateAutoCheckUpdate(enabled: Boolean) {
        autoCheckUpdate = enabled
        sp.edit { putBoolean(PrefKeys.AUTO_CHECK_UPDATE, enabled) }
        if (enabled && privacyAccepted) {
            AppUpdateManager.checkForUpdates(manual = false, force = true)
        }
    }

    fun updateAutoDownloadUpdate(enabled: Boolean) {
        autoDownloadUpdate = enabled
        sp.edit { putBoolean(PrefKeys.AUTO_DOWNLOAD_UPDATE, enabled) }
        if (enabled && autoCheckUpdate) {
            AppUpdateManager.onAutoDownloadEnabled()
        }
    }

    fun checkForUpdatesOnOpen() {
        if (privacyAccepted && autoCheckUpdate) {
            AppUpdateManager.checkForUpdates(manual = false)
        }
    }

    fun checkForUpdatesManually() {
        AppUpdateManager.checkForUpdates(manual = true, force = true)
    }

    fun downloadAvailableUpdate() {
        val candidate = when (val current = updateState) {
            is UpdateUiState.Available -> current.release
            is UpdateUiState.Failed -> current.release
            else -> null
        } ?: return
        AppUpdateManager.startDownload(candidate)
    }

    fun cancelUpdateDownload() {
        AppUpdateManager.cancelDownload()
    }

    fun dismissInstallPrompt() {
        installPromptRelease = null
        AppUpdateManager.dismissInstallPrompt()
    }

    fun dismissRemoteNotice(id: String) {
        RemoteNoticeManager.dismiss(id)
    }

    fun refreshRemoteNoticeOnOpen() {
        if (privacyAccepted) {
            RemoteNoticeManager.refresh()
        }
    }

    internal fun installDownloadedUpdate(context: Context, onResult: (InstallLaunchResult) -> Unit) {
        if (installingUpdate) return
        scope.launch {
            installingUpdate = true
            try {
                onResult(AppUpdateManager.installUpdate(context))
            } finally {
                installingUpdate = false
            }
        }
    }

    companion object {
        const val DEFAULT_SIDEBAR_OPACITY = 10
    }
}

@Composable
fun rememberMiniWindowState(): MiniWindowState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember(context.applicationContext) { MiniWindowState(context) }

    DisposableEffect(state) {
        state.start()
        onDispose { state.stop() }
    }

    DisposableEffect(lifecycleOwner, state) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    state.checkForUpdatesOnOpen()
                    state.refreshRemoteNoticeOnOpen()
                }
                // Also delivered on first composition when the activity is already resumed.
                Lifecycle.Event.ON_RESUME -> state.refreshStatus()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return state
}
