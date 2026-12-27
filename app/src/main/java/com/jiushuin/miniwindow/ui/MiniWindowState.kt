package com.jiushuin.miniwindow.ui

import android.content.Context
import android.content.Intent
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.ipc.ModuleStatus
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.data.WindowPreferences
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService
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
    val repository = WindowPreferences(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Display & behavior settings
    var windowDpi by mutableIntStateOf(sp.getInt(PrefKeys.WINDOW_DPI, DEFAULT_DPI))
        private set
    var customDpiEnabled by mutableStateOf(windowDpi > 100)
        private set
    private var lastCustomDpi = if (windowDpi > 100) windowDpi.coerceIn(160, 560) else 320
    var portraitWidthPct by mutableIntStateOf(sp.getInt(PrefKeys.PORTRAIT_WIDTH_PCT, DEFAULT_PORTRAIT_PCT).coerceIn(40, 90))
        private set
    var landscapeWidthPct by mutableIntStateOf(sp.getInt(PrefKeys.LANDSCAPE_WIDTH_PCT, DEFAULT_LANDSCAPE_PCT).coerceIn(40, 95))
        private set
    var miniScalePct by mutableIntStateOf(sp.getInt(PrefKeys.MINI_SCALE_PCT, DEFAULT_MINI_PCT).coerceIn(14, 45))
        private set
    var dimmingAmount by mutableIntStateOf(sp.getInt(PrefKeys.BACKDROP_DIM_PCT, DEFAULT_DIMMING).coerceIn(0, 100))
        private set
    var lockRotation by mutableStateOf(sp.getBoolean(PrefKeys.LOCK_ROTATION, false))
        private set
    var maxWindowCount by mutableIntStateOf(
        sp.getInt(PrefKeys.WINDOW_LIMIT, DEFAULT_MAX_WINDOWS).let { if (it <= 0) 0 else it.coerceIn(1, 12) }
    )
        private set
    var lastLimitedMaxWindowCount by mutableIntStateOf(
        maxWindowCount.takeIf { it > 0 } ?: DEFAULT_MAX_WINDOWS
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

    val allHealthy: Boolean
        get() = xposedActive && serviceConnected && overlayGranted && keepAliveHealthy

    private val spListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            PrefKeys.WINDOW_DPI -> {
                windowDpi = sp.getInt(PrefKeys.WINDOW_DPI, DEFAULT_DPI)
                customDpiEnabled = windowDpi > 100
                if (windowDpi > 100) lastCustomDpi = windowDpi.coerceIn(160, 560)
            }
            PrefKeys.PORTRAIT_WIDTH_PCT -> portraitWidthPct = sp.getInt(PrefKeys.PORTRAIT_WIDTH_PCT, DEFAULT_PORTRAIT_PCT).coerceIn(40, 90)
            PrefKeys.LANDSCAPE_WIDTH_PCT -> landscapeWidthPct = sp.getInt(PrefKeys.LANDSCAPE_WIDTH_PCT, DEFAULT_LANDSCAPE_PCT).coerceIn(40, 95)
            PrefKeys.MINI_SCALE_PCT -> miniScalePct = sp.getInt(PrefKeys.MINI_SCALE_PCT, DEFAULT_MINI_PCT).coerceIn(14, 45)
            PrefKeys.BACKDROP_DIM_PCT -> dimmingAmount = sp.getInt(PrefKeys.BACKDROP_DIM_PCT, DEFAULT_DIMMING).coerceIn(0, 100)
            PrefKeys.LOCK_ROTATION -> lockRotation = sp.getBoolean(PrefKeys.LOCK_ROTATION, false)
            PrefKeys.WINDOW_LIMIT -> {
                val raw = sp.getInt(PrefKeys.WINDOW_LIMIT, DEFAULT_MAX_WINDOWS)
                maxWindowCount = if (raw <= 0) 0 else raw.coerceIn(1, 12)
                if (maxWindowCount > 0) lastLimitedMaxWindowCount = maxWindowCount
            }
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

    private val runningObserver: (Boolean) -> Unit = { connected ->
        serviceConnected = connected
        runtimeBuild = WindowClient.runtimeBuild
    }

    fun start() {
        sp.registerOnSharedPreferenceChangeListener(spListener)
        MiniWindowApplication.instance.isRunning.observeForever(runningObserver)
        refreshStatus()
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
        foregroundRunning = SidebarForegroundService.isRunning
        if (pendingForegroundSwitch && !accessibilityEnabled) {
            pendingForegroundSwitch = false
            updateKeepAliveMode(SidebarForegroundService.MODE_ID)
            runCatching {
                appContext.startForegroundService(
                    Intent(appContext, SidebarForegroundService::class.java)
                )
            }
            foregroundRunning = true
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

    fun updateWindowDpi(value: Int) {
        val clamped = if (value > 100) value.coerceIn(160, 560) else 0
        windowDpi = clamped
        customDpiEnabled = clamped > 100
        if (clamped > 100) lastCustomDpi = clamped
        sp.edit { putInt(PrefKeys.WINDOW_DPI, clamped) }
    }

    fun updateCustomDpiEnabled(enabled: Boolean) {
        updateWindowDpi(if (enabled) lastCustomDpi.coerceIn(160, 560) else 0)
    }

    fun updatePortraitWidthPct(value: Int) {
        val clamped = value.coerceIn(40, 90)
        portraitWidthPct = clamped
        sp.edit { putInt(PrefKeys.PORTRAIT_WIDTH_PCT, clamped) }
    }

    fun updateLandscapeWidthPct(value: Int) {
        val clamped = value.coerceIn(40, 95)
        landscapeWidthPct = clamped
        sp.edit { putInt(PrefKeys.LANDSCAPE_WIDTH_PCT, clamped) }
    }

    fun updateMiniScalePct(value: Int) {
        val clamped = value.coerceIn(14, 45)
        miniScalePct = clamped
        sp.edit { putInt(PrefKeys.MINI_SCALE_PCT, clamped) }
    }

    fun updateDimmingAmount(value: Int) {
        val clamped = value.coerceIn(0, 100)
        dimmingAmount = clamped
        sp.edit { putInt(PrefKeys.BACKDROP_DIM_PCT, clamped) }
    }

    fun updateLockRotation(value: Boolean) {
        lockRotation = value
        sp.edit { putBoolean(PrefKeys.LOCK_ROTATION, value) }
    }

    fun updateMaxWindowCount(value: Int) {
        val clamped = if (value <= 0) 0 else value.coerceIn(1, 12)
        maxWindowCount = clamped
        if (clamped > 0) lastLimitedMaxWindowCount = clamped
        sp.edit { putInt(PrefKeys.WINDOW_LIMIT, clamped) }
    }

    fun setUnlimitedWindows(unlimited: Boolean) {
        updateMaxWindowCount(if (unlimited) 0 else lastLimitedMaxWindowCount.coerceIn(1, 12))
    }

    fun resetDisplayDefaults() {
        windowDpi = DEFAULT_DPI
        customDpiEnabled = false
        portraitWidthPct = DEFAULT_PORTRAIT_PCT
        landscapeWidthPct = DEFAULT_LANDSCAPE_PCT
        miniScalePct = DEFAULT_MINI_PCT
        dimmingAmount = DEFAULT_DIMMING
        lockRotation = false
        maxWindowCount = DEFAULT_MAX_WINDOWS
        lastLimitedMaxWindowCount = DEFAULT_MAX_WINDOWS
        sp.edit {
            putInt(PrefKeys.WINDOW_DPI, DEFAULT_DPI)
            putInt(PrefKeys.PORTRAIT_WIDTH_PCT, DEFAULT_PORTRAIT_PCT)
            putInt(PrefKeys.LANDSCAPE_WIDTH_PCT, DEFAULT_LANDSCAPE_PCT)
            putInt(PrefKeys.MINI_SCALE_PCT, DEFAULT_MINI_PCT)
            putInt(PrefKeys.BACKDROP_DIM_PCT, DEFAULT_DIMMING)
            putBoolean(PrefKeys.LOCK_ROTATION, false)
            putInt(PrefKeys.WINDOW_LIMIT, DEFAULT_MAX_WINDOWS)
        }
        MiniWindowApplication.instance.syncConfigToService()
        WindowClient.resetWindowPreferences()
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

    companion object {
        const val DEFAULT_DPI = 0
        const val DEFAULT_PORTRAIT_PCT = 75
        const val DEFAULT_LANDSCAPE_PCT = 90
        const val DEFAULT_MINI_PCT = 20
        const val DEFAULT_DIMMING = 0
        const val DEFAULT_MAX_WINDOWS = 4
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
