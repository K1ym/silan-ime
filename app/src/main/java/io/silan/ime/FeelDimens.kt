package io.silan.ime

/**
 * Centralized dimension, timing, and threshold constants for keyboard feel and new overlay elements.
 * Existing visual tokens (colors in Palette.kt, key corner radius, key text sizes, phone portrait
 * base key sizes) remain untouched so visual reskinning stays cleanly separated.
 */
object FeelDimens {
    // Hit-testing & bottom-row anti-mistouch (dp)
    const val HIT_TOP_EDGE_TOLERANCE_DP = 6f
    const val HIT_BOTTOM_EDGE_TOLERANCE_DP = 2f
    const val HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP = 2f
    const val HIT_OUTER_HORIZONTAL_TOLERANCE_DP = 16f
    const val HIT_MOVE_HYSTERESIS_DP = 4f
}
