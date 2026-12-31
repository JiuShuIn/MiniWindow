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
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.data.AppSelectionRepository
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService
import com.jiushuin.miniwindow.platform.AppLanguage
import com.jiushuin.miniwindow.platform.AppLocale
import com.jiushuin.miniwindow.platform.PermissionUtils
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
    val lockRotation get() = options.manualRotation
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
    var appLanguage by mutableStateOf(AppLocale.current(appContext))
        private set
    var privacyAccepted by mutableStateOf(
        sp.getInt(PrefKeys.PRIVACY_ACCEPTED_REV, -1) >= PrefKeys.PRIVACY_NOTICE_REV
    )
        private set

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
            PrefKeys.PRIVACY_ACCEPTED_REV -> privacyAccepted =
                sp.getInt(PrefKeys.PRIVACY_ACCEPTED_REV, -1) >= PrefKeys.PRIVACY_NOTICE_REV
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
        refreshStatus()
        scope.launch {
            SidebarForegroundService.running.collect { foregroundRunning = it }
        }
        scope.launch {
            repository.quickCount.collectLatest { quickAppCount = it }
        }
        scope.launch {
            repository.notificationCount.collectLatest { notifyAppCount = it }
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
        val currentLanguage = AppLocale.current(appContext)
        if (currentLanguage != appLanguage) {
            appLanguage = currentLanguage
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

    fun updateLockRotation(value: Boolean) {
        if (value == lockRotation) return
        options = options.copy(manualRotation = value)
        sp.edit { putBoolean(PrefKeys.LOCK_ROTATION, value) }
    }

    fun updateMaxWindowCount(value: Int) = updateOption(
        PrefKeys.WINDOW_LIMIT,
        options.copy(limit = value.coerceAtMost(WindowOptions.EDITABLE_LIMIT_RANGE.last)),
        WindowOptions::limit,
    )

    fun setUnlimitedWindows(unlimited: Boolean) =
        updateMaxWindowCount(if (unlimited) 0 else lastLimitedMaxWindowCount)

    fun resetWindowLayoutDefaults() {
        val defaults = WindowOptions.DEFAULT
        applyOptions(
            options.copy(
                portrait = defaults.portrait,
                landscape = defaults.landscape,
                miniature = defaults.miniature,
                manualRotation = defaults.manualRotation,
                limit = defaults.limit,
            )
        )
        sp.edit {
            remove(PrefKeys.PORTRAIT_WIDTH_PCT)
            remove(PrefKeys.LANDSCAPE_WIDTH_PCT)
            remove(PrefKeys.MINI_SCALE_PCT)
            remove(PrefKeys.LOCK_ROTATION)
            remove(PrefKeys.WINDOW_LIMIT)
        }
        WindowClient.resetWindowPreferences()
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

    fun resetOverlayPositions() {
        sp.edit {
            putInt(PrefKeys.SIDEBAR_OFFSET_PORTRAIT, 0)
            putInt(PrefKeys.SIDEBAR_OFFSET_LANDSCAPE, 0)
        }
        WindowClient.resetWindowPreferences()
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

    fun updateAppLanguage(language: AppLanguage) {
        if (language == appLanguage) return
        appLanguage = language
        AppLocale.apply(appContext, language)
        MiniWindowApplication.instance.syncConfigToService()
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
            if (event == Lifecycle.Event.ON_RESUME) {
                state.refreshStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return state
}
