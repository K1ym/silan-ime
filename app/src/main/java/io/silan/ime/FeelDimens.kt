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

    // Key preview bubble & unclipped top overflow (dp / ms)
    const val PREVIEW_TOP_OVERFLOW_DP = 28f
    const val PREVIEW_WIDTH_SCALE = 1.35f
    const val PREVIEW_MIN_WIDTH_DP = 44f
    const val PREVIEW_MAX_WIDTH_DP = 68f
    const val PREVIEW_HEIGHT_DP = 52f
    const val PREVIEW_OFFSET_Y_DP = 6f
    const val PREVIEW_CORNER_RADIUS_DP = 8f
    const val PREVIEW_TEXT_SIZE_DP = 30f
    const val PREVIEW_EDGE_MARGIN_DP = 4f
    const val PREVIEW_SHADOW_OFFSET_DP = 1.5f
    const val PREVIEW_BORDER_WIDTH_DP = 1f
    const val PREVIEW_DISMISS_DELAY_MS = 50L

    // Long-press hints & candidate strip (dp / ms)
    const val LONG_PRESS_TIMEOUT_MS = 300L
    const val HINT_TEXT_SIZE_DP = 9.5f
    const val HINT_MARGIN_TOP_DP = 3f
    const val HINT_MARGIN_END_DP = 4f
    const val LONG_PRESS_ITEM_WIDTH_DP = 42f
    const val LONG_PRESS_ITEM_HEIGHT_DP = 48f
    const val LONG_PRESS_STRIP_PAD_DP = 4f
    const val LONG_PRESS_STRIP_OFFSET_Y_DP = 6f
    const val LONG_PRESS_STRIP_CORNER_RADIUS_DP = 8f
    const val LONG_PRESS_ITEM_CORNER_RADIUS_DP = 6f
    const val LONG_PRESS_TEXT_SIZE_DP = 20f
    const val LONG_PRESS_SHADOW_OFFSET_DP = 1.5f
    const val LONG_PRESS_BORDER_WIDTH_DP = 1f

    // Spacebar cursor scrub gesture (dp)
    const val SPACE_SWIPE_SLOP_DP = 14f
    const val SPACE_CURSOR_TIER2_DIST_DP = 60f
    const val SPACE_CURSOR_TIER3_DIST_DP = 140f
    const val SPACE_CURSOR_STEP_NEAR_DP = 14f
    const val SPACE_CURSOR_STEP_MID_DP = 9f
    const val SPACE_CURSOR_STEP_FAR_DP = 5f

    // Delete repeat & swipe left-up clear gesture (dp / ms)
    const val DEL_REPEAT_INITIAL_DELAY_MS = 350L
    const val DEL_REPEAT_INTERVAL_MS = 50L
    const val DEL_SWIPE_MIN_LEFT_DP = 16f
    const val DEL_SWIPE_MIN_UP_DP = 12f
    const val DEL_SWIPE_THRESHOLD_DP = 36f

    // Keypress audio volumes (0f..1f)
    const val SOUND_VOLUME_LIGHT = 0.35f
    const val SOUND_VOLUME_MEDIUM = 0.70f

    // Responsive tablet & landscape layout metrics (dp)
    const val TABLET_MIN_SMALLEST_WIDTH_DP = 600
    const val TABLET_MAX_WIDTH_DP = 720f
    const val PHONE_LANDSCAPE_MAX_WIDTH_DP = 680f

    const val PHONE_PORTRAIT_ROW_HEIGHT_DP = 44f
    const val PHONE_PORTRAIT_GAP_X_DP = 6f
    const val PHONE_PORTRAIT_GAP_Y_DP = 10f
    const val PHONE_PORTRAIT_PAD_X_DP = 4f
    const val PHONE_PORTRAIT_PAD_Y_DP = 4f
    const val PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP = 46f
    const val PHONE_PORTRAIT_BOTTOM_PAD_DP = 8f

    const val PHONE_LANDSCAPE_ROW_HEIGHT_DP = 32f
    const val PHONE_LANDSCAPE_GAP_X_DP = 5f
    const val PHONE_LANDSCAPE_GAP_Y_DP = 6f
    const val PHONE_LANDSCAPE_PAD_X_DP = 4f
    const val PHONE_LANDSCAPE_PAD_Y_DP = 3f
    const val PHONE_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP = 36f
    const val PHONE_LANDSCAPE_BOTTOM_PAD_DP = 4f

    const val TABLET_PORTRAIT_ROW_HEIGHT_DP = 54f
    const val TABLET_PORTRAIT_GAP_X_DP = 7f
    const val TABLET_PORTRAIT_GAP_Y_DP = 10f
    const val TABLET_PORTRAIT_PAD_X_DP = 6f
    const val TABLET_PORTRAIT_PAD_Y_DP = 6f
    const val TABLET_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP = 48f
    const val TABLET_PORTRAIT_BOTTOM_PAD_DP = 8f

    const val TABLET_LANDSCAPE_ROW_HEIGHT_DP = 44f
    const val TABLET_LANDSCAPE_GAP_X_DP = 7f
    const val TABLET_LANDSCAPE_GAP_Y_DP = 8f
    const val TABLET_LANDSCAPE_PAD_X_DP = 6f
    const val TABLET_LANDSCAPE_PAD_Y_DP = 4f
    const val TABLET_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP = 40f
    const val TABLET_LANDSCAPE_BOTTOM_PAD_DP = 6f
}
