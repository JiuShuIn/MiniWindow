package com.jiushuin.miniwindow.core

/** One publication per preferences transaction. Zero means system DPI or unlimited count. */
data class WindowOptions(
    val dpi: Int = 0,
    val portrait: Int = 75,
    val landscape: Int = 90,
    val miniature: Int = 20,
    val dim: Int = 0,
    val manualRotation: Boolean = false,
    val limit: Int = 4,
    val focusedFps: Int = 0,
    val unfocusedFps: Int = 0,
    val miniFps: Int = 0,
) {
    companion object {
        val DEFAULT = WindowOptions()
        val DPI_RANGE = 160..560
        val PORTRAIT_RANGE = 40..90
        val LANDSCAPE_RANGE = 40..95
        val MINIATURE_RANGE = 14..45
        val DIM_RANGE = 0..100
        // 0 is unlimited. Existing clients may send values above the settings slider.
        val LIMIT_RANGE = 0..32
        val EDITABLE_LIMIT_RANGE = 1..12
        val FPS_RANGE = 10..144
        const val DEFAULT_CUSTOM_FOCUSED_FPS = 60
        const val DEFAULT_CUSTOM_UNFOCUSED_FPS = 30
        const val DEFAULT_CUSTOM_MINI_FPS = 20
        fun normalizeDpi(value: Int) = if (value <= 100) 0 else value.coerceIn(DPI_RANGE)
        fun normalizeFps(value: Int) = if (value <= 0) 0 else value.coerceIn(FPS_RANGE)
    }

    fun normalized() = copy(
        dpi = normalizeDpi(dpi),
        portrait = portrait.coerceIn(PORTRAIT_RANGE),
        landscape = landscape.coerceIn(LANDSCAPE_RANGE),
        miniature = miniature.coerceIn(MINIATURE_RANGE),
        dim = dim.coerceIn(DIM_RANGE),
        limit = limit.coerceIn(LIMIT_RANGE),
        focusedFps = normalizeFps(focusedFps),
        unfocusedFps = normalizeFps(unfocusedFps),
        miniFps = normalizeFps(miniFps),
    )

    // The host receives layout and frame rates in separate Binder transactions.
    // The count limit applies to admission and does not change any existing view.
    fun sameLayoutAs(other: WindowOptions) =
        dpi == other.dpi && portrait == other.portrait && landscape == other.landscape &&
            miniature == other.miniature && dim == other.dim && manualRotation == other.manualRotation

    fun sameFrameRatesAs(other: WindowOptions) =
        focusedFps == other.focusedFps && unfocusedFps == other.unfocusedFps && miniFps == other.miniFps

    val portraitScale get() = portrait * 0.01f
    val landscapeScale get() = landscape * 0.01f
    val miniatureScale get() = miniature * 0.01f
    val dimScale get() = dim * 0.01f
}
