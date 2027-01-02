package com.jiushuin.miniwindow.data

import android.content.SharedPreferences
import com.jiushuin.miniwindow.core.WindowOptions

/** Shared by the settings screen and the IPC worker. */
internal fun SharedPreferences.windowOptions(): WindowOptions {
    val defaults = WindowOptions.DEFAULT
    return WindowOptions(
        dpi = getInt(PrefKeys.WINDOW_DPI, defaults.dpi),
        portrait = getInt(PrefKeys.PORTRAIT_WIDTH_PCT, defaults.portrait),
        landscape = getInt(PrefKeys.LANDSCAPE_WIDTH_PCT, defaults.landscape),
        miniature = getInt(PrefKeys.MINI_SCALE_PCT, defaults.miniature),
        dim = getInt(PrefKeys.BACKDROP_DIM_PCT, defaults.dim),
        limit = getInt(PrefKeys.WINDOW_LIMIT, defaults.limit),
        focusedFps = getInt(PrefKeys.FOCUSED_WINDOW_FPS, defaults.focusedFps),
        unfocusedFps = getInt(PrefKeys.UNFOCUSED_WINDOW_FPS, defaults.unfocusedFps),
        miniFps = getInt(PrefKeys.MINI_WINDOW_FPS, defaults.miniFps),
        alwaysShowRotate = getBoolean(PrefKeys.ALWAYS_SHOW_ROTATE, defaults.alwaysShowRotate),
    ).normalized()
}

internal object PrefKeys {
    const val PREFS_NAME = "miniwindow_prefs"
    const val PRIVACY_NOTICE_REV = 1

    const val WINDOW_DPI = "window_dpi"
    const val PORTRAIT_WIDTH_PCT = "portrait_width_pct"
    const val LANDSCAPE_WIDTH_PCT = "landscape_width_pct"
    const val MINI_SCALE_PCT = "mini_scale_pct"
    const val BACKDROP_DIM_PCT = "backdrop_dim_pct"
    const val ALWAYS_SHOW_ROTATE = "always_show_rotate"
    const val WINDOW_LIMIT = "window_limit"
    const val FOCUSED_WINDOW_FPS = "focused_window_fps"
    const val UNFOCUSED_WINDOW_FPS = "unfocused_window_fps"
    const val MINI_WINDOW_FPS = "mini_window_fps"

    const val SIDEBAR_ENABLED = "sidebar_enabled"
    const val SIDEBAR_PICKER_TOGGLE = "sidebar_picker_toggle"
    const val SIDEBAR_EDGE = "sidebar_edge"
    const val SIDEBAR_OFFSET_PORTRAIT = "sidebar_offset_portrait"
    const val SIDEBAR_OFFSET_LANDSCAPE = "sidebar_offset_landscape"
    const val SIDEBAR_OPACITY = "sidebar_opacity"

    const val NOTIFICATION_BRIDGE_ENABLED = "notification_bridge_enabled"
    const val KEEPALIVE_MODE = "keepalive_mode"
    const val EXCLUDE_FROM_RECENTS = "exclude_from_recents"
    const val LIVE_BLUR = "live_blur"
    const val THEME_MODE = "theme_mode"
    const val PRIVACY_ACCEPTED_REV = "privacy_accepted_rev"
    const val AUTO_CHECK_UPDATE = "auto_check_update"
    const val AUTO_DOWNLOAD_UPDATE = "auto_download_update"
    const val STAR_BANNER_DISMISSED = "star_banner_dismissed"
    const val REMOTE_NOTICE_CACHE_JSON = "remote_notice_cache_json"
    const val REMOTE_NOTICE_ETAG = "remote_notice_etag"
    const val REMOTE_NOTICE_DISMISSED_IDS = "remote_notice_dismissed_ids"

    val WINDOW_CONFIG_KEYS = setOf(
        WINDOW_DPI,
        PORTRAIT_WIDTH_PCT,
        LANDSCAPE_WIDTH_PCT,
        MINI_SCALE_PCT,
        BACKDROP_DIM_PCT,
        ALWAYS_SHOW_ROTATE,
        WINDOW_LIMIT,
        FOCUSED_WINDOW_FPS,
        UNFOCUSED_WINDOW_FPS,
        MINI_WINDOW_FPS,
    )
}
