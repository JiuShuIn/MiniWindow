package com.jiushuin.miniwindow.data

internal object PrefKeys {
    const val PREFS_NAME = "miniwindow_prefs"
    const val PRIVACY_NOTICE_REV = 1

    const val WINDOW_DPI = "window_dpi"
    const val PORTRAIT_WIDTH_PCT = "portrait_width_pct"
    const val LANDSCAPE_WIDTH_PCT = "landscape_width_pct"
    const val MINI_SCALE_PCT = "mini_scale_pct"
    const val BACKDROP_DIM_PCT = "backdrop_dim_pct"
    const val LOCK_ROTATION = "lock_rotation"
    const val WINDOW_LIMIT = "window_limit"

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
    const val PRIVACY_ACCEPTED_REV = "privacy_accepted_rev"

    val WINDOW_CONFIG_KEYS = setOf(
        WINDOW_DPI,
        PORTRAIT_WIDTH_PCT,
        LANDSCAPE_WIDTH_PCT,
        MINI_SCALE_PCT,
        BACKDROP_DIM_PCT,
        LOCK_ROTATION,
        WINDOW_LIMIT,
    )
}
