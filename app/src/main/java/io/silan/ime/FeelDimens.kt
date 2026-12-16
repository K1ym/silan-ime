package io.silan.ime

/**
 * Centralized dimension, typography, timing, and threshold constants for keyboard feel and
 * Direction A ("素笺浮键") visual tokens.
 */
object FeelDimens {
    // Hit-testing & bottom-row anti-mistouch (dp)
    const val HIT_TOP_EDGE_TOLERANCE_DP = 6f
    const val HIT_BOTTOM_EDGE_TOLERANCE_DP = 2f
    const val HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP = 2f
    const val HIT_OUTER_HORIZONTAL_TOLERANCE_DP = 16f
    const val HIT_SPLIT_INNER_TOLERANCE_DP = 8f
    const val HIT_MOVE_HYSTERESIS_DP = 4f

    // Keycap surface, typography, icons & spacebar dash (dp / sp)
    const val KEY_CORNER_RADIUS_DP = 8f
    const val KEY_BORDER_WIDTH_DP = 1f
    const val KEY_SHADOW_RADIUS_DP = 1.5f
    const val KEY_SHADOW_OFFSET_Y_DP = 0.5f
    const val KEY_LETTER_TEXT_SIZE_SP = 20f
    const val KEY_NUMPAD_DIGIT_TEXT_SIZE_SP = 23f
    const val KEY_FN_TEXT_SIZE_SP = 13.5f
    const val KEY_RETURN_TEXT_SIZE_SP = 14f
    const val KEY_ICON_SIZE_DP = 19f
    const val KEY_ICON_STROKE_WIDTH = 1.7f
    const val SPACE_DASH_WIDTH_DP = 28f
    const val SPACE_DASH_HEIGHT_DP = 2f
    const val SPACE_DASH_RADIUS_DP = 2f
    const val KEYBOARD_TOP_BORDER_DP = 1f

    // Candidate bar & preedit strip (dp / sp)
    const val CANDIDATE_BAR_DIVIDER_DP = 1f
    const val CANDIDATE_BAR_PAD_X_DP = 12f
    const val CANDIDATE_MARK_SIZE_DP = 22f
    const val CANDIDATE_MARK_TOUCH_DP = 34f
    const val CANDIDATE_HINT_TEXT_SIZE_SP = 13f
    const val CANDIDATE_HINT_GAP_DP = 9f
    const val CANDIDATE_TEXT_SIZE_SP = 17.5f
    const val CANDIDATE_ITEM_PAD_X_DP = 11f
    const val CANDIDATE_ITEM_MIN_WIDTH_DP = 36f
    const val CANDIDATE_LIST_PAD_X_DP = 4f
    const val CANDIDATE_FIRST_BAR_WIDTH_DP = 16f
    const val CANDIDATE_FIRST_BAR_HEIGHT_DP = 2f
    const val CANDIDATE_FIRST_BAR_RADIUS_DP = 2f
    const val CANDIDATE_FIRST_BAR_BOTTOM_MARGIN_DP = 6f
    const val CANDIDATE_FIRST_BAR_MIN_BOTTOM_MARGIN_DP = 2.5f
    const val CANDIDATE_SEP_WIDTH_DP = 1f
    const val CANDIDATE_SEP_HEIGHT_DP = 14f
    const val PREEDIT_BAR_HEIGHT_DP = 22f
    const val PREEDIT_TEXT_SIZE_SP = 12.5f
    const val PREEDIT_PAD_X_DP = 14f
    const val CANDIDATE_EXPAND_BTN_WIDTH_DP = 44f
    const val CANDIDATE_CHEVRON_SIZE_DP = 18f
    const val CANDIDATE_GRID_TARGET_COL_WIDTH_DP = 82f
    const val CANDIDATE_GRID_MIN_COLS = 4
    const val CANDIDATE_GRID_MAX_COLS = 12
    const val CANDIDATE_GRID_ROW_HEIGHT_PHONE_DP = 46f
    const val CANDIDATE_GRID_ROW_HEIGHT_LANDSCAPE_DP = 38f
    const val CANDIDATE_GRID_ROW_HEIGHT_TABLET_DP = 48f
    const val CANDIDATE_GRID_CELL_PAD_X_DP = 11f
    const val ONBOARDING_HINT_MAX_OPENS = 3

    // Inline long-press candidate delete popup (dp / sp)
    const val CANDIDATE_DELETE_POP_HEIGHT_DP = 36f
    const val CANDIDATE_DELETE_POP_RADIUS_DP = 10f
    const val CANDIDATE_DELETE_POP_PAD_X_DP = 12f
    const val CANDIDATE_DELETE_POP_OFFSET_Y_DP = 4f
    const val CANDIDATE_DELETE_POP_EDGE_MARGIN_DP = 8f
    const val CANDIDATE_DELETE_POP_TEXT_SIZE_SP = 13f
    const val CANDIDATE_DELETE_POP_ICON_DP = 14f
    const val CANDIDATE_DELETE_POP_ICON_GAP_DP = 5f
    const val CANDIDATE_DELETE_POP_ELEVATION_DP = 4f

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
    const val PREVIEW_SHADOW_RADIUS_DP = 6f
    const val PREVIEW_SHADOW_OFFSET_Y_DP = 2f
    const val PREVIEW_BORDER_WIDTH_DP = 1f
    const val PREVIEW_DISMISS_DELAY_MS = 50L

    // Long-press hints & candidate strip (dp / ms)
    const val LONG_PRESS_TIMEOUT_MS = 300L
    const val HINT_TEXT_SIZE_DP = 9.5f
    const val HINT_MARGIN_TOP_DP = 3f
    const val HINT_MARGIN_END_DP = 4f
    const val LONG_PRESS_ITEM_WIDTH_DP = 42f
    const val LONG_PRESS_MULTI_CHAR_ITEM_WIDTH_DP = 52f
    const val LONG_PRESS_ITEM_HEIGHT_DP = 44f
    const val LONG_PRESS_STRIP_PAD_DP = 5f
    const val LONG_PRESS_STRIP_OFFSET_Y_DP = 6f
    const val LONG_PRESS_STRIP_CORNER_RADIUS_DP = 8f
    const val LONG_PRESS_ITEM_CORNER_RADIUS_DP = 5f
    const val LONG_PRESS_TEXT_SIZE_DP = 20f
    const val LONG_PRESS_MULTI_CHAR_TEXT_SIZE_DP = 15f
    const val LONG_PRESS_SHADOW_RADIUS_DP = 6f
    const val LONG_PRESS_SHADOW_OFFSET_Y_DP = 2f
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
    const val TABLET_MAX_WIDTH_DP = 580f
    const val PHONE_LANDSCAPE_MAX_WIDTH_DP = 680f

    const val PHONE_PORTRAIT_ROW_HEIGHT_DP = 44f
    const val PHONE_PORTRAIT_GAP_X_DP = 5.5f
    const val PHONE_PORTRAIT_GAP_Y_DP = 9f
    const val PHONE_PORTRAIT_PAD_X_DP = 6f
    const val PHONE_PORTRAIT_PAD_TOP_DP = 7f
    const val PHONE_PORTRAIT_PAD_BOTTOM_DP = 5f
    const val PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP = 44f
    const val PHONE_PORTRAIT_BOTTOM_PAD_DP = 8f

    const val PHONE_LANDSCAPE_ROW_HEIGHT_DP = 32f
    const val PHONE_LANDSCAPE_GAP_X_DP = 5f
    const val PHONE_LANDSCAPE_GAP_Y_DP = 6f
    const val PHONE_LANDSCAPE_PAD_X_DP = 5f
    const val PHONE_LANDSCAPE_PAD_TOP_DP = 4f
    const val PHONE_LANDSCAPE_PAD_BOTTOM_DP = 3f
    const val PHONE_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP = 36f
    const val PHONE_LANDSCAPE_BOTTOM_PAD_DP = 4f

    const val TABLET_PORTRAIT_ROW_HEIGHT_DP = 54f
    const val TABLET_PORTRAIT_GAP_X_DP = 6.5f
    const val TABLET_PORTRAIT_GAP_Y_DP = 9f
    const val TABLET_PORTRAIT_PAD_X_DP = 6f
    const val TABLET_PORTRAIT_PAD_TOP_DP = 7f
    const val TABLET_PORTRAIT_PAD_BOTTOM_DP = 5f
    const val TABLET_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP = 44f
    const val TABLET_PORTRAIT_BOTTOM_PAD_DP = 8f

    // Split thumb keyboard on tablet landscape (~44.5x52dp letter keys per 264dp half,
    // anchored 16dp from screen edges with an adaptive center gap).
    const val TABLET_LANDSCAPE_ROW_HEIGHT_DP = 52f
    const val TABLET_LANDSCAPE_GAP_X_DP = 6.5f
    const val TABLET_LANDSCAPE_GAP_Y_DP = 9f
    const val TABLET_LANDSCAPE_PAD_X_DP = 16f
    const val TABLET_LANDSCAPE_PAD_TOP_DP = 7f
    const val TABLET_LANDSCAPE_PAD_BOTTOM_DP = 5f
    const val TABLET_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP = 44f
    const val TABLET_LANDSCAPE_BOTTOM_PAD_DP = 6f
    const val TABLET_LANDSCAPE_SPLIT_HALF_MAX_WIDTH_DP = 264f
    const val TABLET_LANDSCAPE_SPLIT_MIN_CENTER_GAP_DP = 72f
    const val TABLET_LANDSCAPE_SPLIT_BASE_UNITS = 5.35f

    // AI Rewrite quick bar chips & undo strip (dp / sp)
    const val REWRITE_CHIP_HEIGHT_DP = 30f
    const val REWRITE_CHIP_HEIGHT_COMPACT_DP = 26f
    const val REWRITE_CHIP_CORNER_RADIUS_DP = 15f
    const val REWRITE_CHIP_PAD_X_DP = 12f
    const val REWRITE_CHIP_BACK_PAD_X_DP = 10f
    const val REWRITE_CHIP_GAP_DP = 6f
    const val REWRITE_CHIP_BORDER_DP = 1f
    const val REWRITE_CHIP_TEXT_SIZE_SP = 13f
    const val REWRITE_UNDO_TEXT_SIZE_SP = 13.5f
    const val REWRITE_UNDO_GAP_DP = 10f

    // AI Sentence completion capsule (dp / sp)
    const val COMPLETION_TEXT_SIZE_SP = 13.5f
    const val COMPLETION_CAPSULE_PAD_START_DP = 10f
    const val COMPLETION_CAPSULE_PAD_END_DP = 12f
    const val COMPLETION_SPARKLE_SIZE_DP = 12f
    const val COMPLETION_SPARKLE_GAP_DP = 6f
    const val COMPLETION_DISMISS_GAP_DP = 6f
    const val COMPLETION_DISMISS_TOUCH_DP = 30f
    const val COMPLETION_DISMISS_CIRCLE_DP = 24f
    const val COMPLETION_DISMISS_ICON_DP = 13f
    const val COMPLETION_CAPSULE_MAX_WIDTH_DP = 440f

    // AI Rewrite preview panel (dp / sp)
    const val REWRITE_PANEL_PAD_X_DP = 12f
    const val REWRITE_PANEL_PAD_X_WIDE_DP = 16f
    const val REWRITE_PANEL_PAD_Y_DP = 8f
    const val REWRITE_PANEL_PAD_Y_COMPACT_DP = 5f
    const val REWRITE_PANEL_HEADER_HEIGHT_DP = 30f
    const val REWRITE_PANEL_HEADER_HEIGHT_COMPACT_DP = 24f
    const val REWRITE_PANEL_CLOSE_SIZE_DP = 28f
    const val REWRITE_PANEL_CLOSE_SIZE_COMPACT_DP = 24f
    const val REWRITE_PANEL_CLOSE_ICON_DP = 14f
    const val REWRITE_PANEL_TITLE_TEXT_SIZE_SP = 13.5f
    const val REWRITE_PANEL_META_TEXT_SIZE_SP = 12f
    const val REWRITE_PANEL_CARD_RADIUS_DP = 12f
    const val REWRITE_PANEL_CARD_PAD_X_DP = 12f
    const val REWRITE_PANEL_CARD_PAD_Y_DP = 10f
    const val REWRITE_PANEL_CARD_GAP_Y_DP = 7f
    const val REWRITE_PANEL_CARD_GAP_Y_COMPACT_DP = 4f
    const val REWRITE_PANEL_EXCERPT_TEXT_SIZE_SP = 12f
    const val REWRITE_PANEL_BODY_TEXT_SIZE_SP = 15.5f
    const val REWRITE_PANEL_ERROR_TEXT_SIZE_SP = 13.5f
    const val REWRITE_PANEL_WARN_RADIUS_DP = 8f
    const val REWRITE_PANEL_WARN_PAD_X_DP = 10f
    const val REWRITE_PANEL_WARN_PAD_Y_DP = 6f
    const val REWRITE_PANEL_SKELETON_HEIGHT_DP = 10f
    const val REWRITE_PANEL_SKELETON_RADIUS_DP = 5f
    const val REWRITE_PANEL_SKELETON_GAP_DP = 9f
    const val REWRITE_PANEL_ACTION_HEIGHT_DP = 38f
    const val REWRITE_PANEL_ACTION_HEIGHT_COMPACT_DP = 32f
    const val REWRITE_PANEL_ACTION_RADIUS_DP = 19f
    const val REWRITE_PANEL_ACTION_GAP_DP = 8f
    const val REWRITE_PANEL_ACTION_PAD_X_DP = 14f
    const val REWRITE_PANEL_ACTION_TEXT_SIZE_SP = 13.5f
    const val REWRITE_PANEL_PRIMARY_WIDE_WIDTH_DP = 200f
    const val REWRITE_PANEL_WIDE_BREAKPOINT_DP = 600f

    // Ask Silan panel & custom instruction typing bar (dp / sp)
    const val ASK_PANEL_LOGO_SIZE_DP = 20f
    const val ASK_PANEL_HEADER_HEIGHT_DP = 30f
    const val ASK_PANEL_HEADER_HEIGHT_COMPACT_DP = 26f
    const val ASK_PANEL_TITLE_TEXT_SIZE_SP = 14.5f
    const val ASK_PANEL_CTX_TEXT_SIZE_SP = 12.5f
    const val ASK_PANEL_CLIP_CHIP_HEIGHT_DP = 28f
    const val ASK_PANEL_CLIP_CHIP_RADIUS_DP = 14f
    const val ASK_PANEL_CLIP_CHIP_PAD_X_DP = 10f
    const val ASK_PANEL_CLIP_CHIP_TEXT_SIZE_SP = 12f
    const val ASK_PANEL_INPUT_HEIGHT_DP = 36f
    const val ASK_PANEL_INPUT_HEIGHT_COMPACT_DP = 32f
    const val ASK_PANEL_INPUT_RADIUS_DP = 10f
    const val ASK_PANEL_INPUT_PAD_X_DP = 12f
    const val ASK_PANEL_INPUT_TEXT_SIZE_SP = 14f
    const val ASK_PANEL_QUICK_ITEM_HEIGHT_DP = 31f
    const val ASK_PANEL_QUICK_ITEM_HEIGHT_WIDE_DP = 36f
    const val ASK_PANEL_QUICK_ITEM_HEIGHT_COMPACT_DP = 28f
    const val ASK_PANEL_QUICK_ITEM_RADIUS_DP = 9f
    const val ASK_PANEL_QUICK_ITEM_GAP_DP = 4f
    const val ASK_PANEL_QUICK_ITEM_GAP_WIDE_DP = 6f
    const val ASK_PANEL_QUICK_ITEM_PAD_X_DP = 12f
    const val ASK_PANEL_QUICK_ITEM_TEXT_SIZE_SP = 13.5f
    const val ASK_PANEL_QUOTE_TEXT_SIZE_SP = 12.5f
    const val ASK_PANEL_CITATION_LABEL_TEXT_SIZE_SP = 11f
    const val ASK_PANEL_CITATION_DOT_SIZE_DP = 5f
    const val ASK_PANEL_CITATION_TEXT_SIZE_SP = 12f
    const val ASK_PANEL_ICON_BTN_SIZE_DP = 28f
    const val ASK_PANEL_ICON_BTN_SIZE_COMPACT_DP = 24f
    const val ASK_INSTRUCTION_BAR_HEIGHT_DP = 40f
    const val ASK_INSTRUCTION_BAR_HEIGHT_COMPACT_DP = 34f
    const val ASK_INSTRUCTION_FIELD_HEIGHT_DP = 32f
    const val ASK_INSTRUCTION_FIELD_HEIGHT_COMPACT_DP = 28f
    const val ASK_INSTRUCTION_TEXT_SIZE_SP = 14f
    const val ASK_PANEL_MIC_TOUCH_DP = 36f
    const val ASK_PANEL_MIC_TOUCH_COMPACT_DP = 32f
    const val ASK_PANEL_MIC_ACTIVE_CIRCLE_DP = 30f
    const val ASK_PANEL_MIC_ACTIVE_CIRCLE_COMPACT_DP = 26f
    const val ASK_PANEL_MIC_ICON_SIZE_DP = 20f
    const val ASK_PANEL_MIC_ICON_SIZE_COMPACT_DP = 18f
    const val ASK_PANEL_HEARING_BORDER_DP = 1.5f
    const val ASK_PANEL_VOICE_GUIDANCE_CHIP_HEIGHT_DP = 24f
    const val ASK_PANEL_VOICE_GUIDANCE_CHIP_PAD_X_DP = 10f

    // Voice candidate-bar mic, slide-up cancel, level meter & inline strips (dp / sp)
    const val VOICE_MIC_TOUCH_DP = 34f
    const val VOICE_MIC_ICON_SIZE_DP = 22f
    const val VOICE_MIC_ACTIVE_CIRCLE_DP = 32f
    const val VOICE_RIGHT_ACTION_GAP_DP = 2f
    const val VOICE_CANCEL_SLIDE_UP_DP = 48f
    const val VOICE_CANCEL_SLIDE_BACK_DP = 42f
    const val VOICE_LEVEL_BAR_COUNT = 3
    const val VOICE_LEVEL_BAR_WIDTH_DP = 2.5f
    const val VOICE_LEVEL_BAR_GAP_DP = 2.5f
    const val VOICE_LEVEL_BAR_MIN_HEIGHT_DP = 4f
    const val VOICE_LEVEL_BAR_MAX_HEIGHT_DP = 14f
    const val VOICE_LEVEL_VIEW_WIDTH_DP = 14f
    const val VOICE_LEVEL_VIEW_HEIGHT_DP = 16f
    const val VOICE_HALO_MAX_WIDTH_DP = 168f
    const val VOICE_STATUS_TEXT_SIZE_SP = 13f
    const val VOICE_HINT_TEXT_SIZE_SP = 12f
    const val VOICE_INLINE_GAP_DP = 8f
    const val VOICE_INLINE_CHIP_GAP_DP = 6f
    const val VOICE_INLINE_CHIP_PAD_X_DP = 11f
    const val VOICE_INLINE_DISMISS_GAP_DP = 4f
    const val VOICE_PROGRESS_BAR_HEIGHT_DP = 3f
    const val VOICE_PROGRESS_BAR_RADIUS_DP = 1.5f
    const val VOICE_PROGRESS_BAR_TOP_GAP_DP = 3f
    const val VOICE_PROGRESS_BAR_MIN_WIDTH_DP = 96f

    // Idle toolbar (Direction A1 "静默线标") (dp)
    const val TOOLBAR_ICON_SIZE_DP = 19f
    const val TOOLBAR_ICON_TOUCH_WIDTH_DP = 38f
    const val TOOLBAR_ICON_TOUCH_HEIGHT_DP = 44f
    const val TOOLBAR_ICON_GAP_DP = 2f
    const val TOOLBAR_COLLAPSE_ICON_SIZE_DP = 15f
    const val TOOLBAR_COLLAPSE_TOUCH_WIDTH_DP = 32f
    const val TOOLBAR_DIVIDER_MARGIN_START_DP = 6f
    const val TOOLBAR_DIVIDER_MARGIN_END_DP = 4f

    // Quick-paste chip & AI action pills (dp / sp)
    const val QUICK_PASTE_GAP_DP = 6f
    const val QUICK_PASTE_PILL_HEIGHT_DP = 30f
    const val QUICK_PASTE_PILL_HEIGHT_COMPACT_DP = 26f
    const val QUICK_PASTE_PILL_RADIUS_DP = 15f
    const val QUICK_PASTE_PILL_PAD_X_DP = 10f
    const val QUICK_PASTE_PILL_ICON_SIZE_DP = 14f
    const val QUICK_PASTE_PILL_ICON_GAP_DP = 5f
    const val QUICK_PASTE_PILL_TEXT_SIZE_SP = 12.5f
    const val QUICK_PASTE_PILL_MAX_WIDTH_DP = 240f
    const val QUICK_PASTE_AI_CHIP_HEIGHT_DP = 28f
    const val QUICK_PASTE_AI_CHIP_HEIGHT_COMPACT_DP = 24f
    const val QUICK_PASTE_AI_CHIP_RADIUS_DP = 14f
    const val QUICK_PASTE_AI_CHIP_PAD_X_DP = 9f
    const val QUICK_PASTE_AI_CHIP_TEXT_SIZE_SP = 12.5f

    // Clipboard panel (board A1 frame 3) (dp / sp)
    const val CLIPBOARD_HEADER_PAD_X_DP = 12f
    const val CLIPBOARD_HEADER_BACK_TOUCH_DP = 36f
    const val CLIPBOARD_HEADER_BACK_ICON_DP = 18f
    const val CLIPBOARD_HEADER_TITLE_TEXT_SIZE_SP = 14f
    const val CLIPBOARD_HEADER_SUB_TEXT_SIZE_SP = 12f
    const val CLIPBOARD_HEADER_ACTION_TEXT_SIZE_SP = 13f
    const val CLIPBOARD_BODY_PAD_X_DP = 10f
    const val CLIPBOARD_BODY_PAD_TOP_DP = 8f
    const val CLIPBOARD_BODY_PAD_BOTTOM_DP = 6f
    const val CLIPBOARD_SECTION_TEXT_SIZE_SP = 11f
    const val CLIPBOARD_ITEM_GAP_DP = 6f
    const val CLIPBOARD_ITEM_PAD_X_DP = 11f
    const val CLIPBOARD_ITEM_PAD_Y_DP = 8f
    const val CLIPBOARD_ITEM_TEXT_SIZE_SP = 13.5f
    const val CLIPBOARD_ITEM_PIN_ICON_DP = 14f
    const val CLIPBOARD_ACTION_POP_HEIGHT_DP = 34f
    const val CLIPBOARD_ACTION_POP_RADIUS_DP = 10f
    const val CLIPBOARD_ACTION_POP_TEXT_SIZE_SP = 12.5f
    const val CLIPBOARD_ACTION_POP_ICON_DP = 14f
    const val CLIPBOARD_EMPTY_TEXT_SIZE_SP = 13f

    // Edit panel (board A1 frame 4) (dp / sp)
    const val EDIT_BODY_PAD_X_DP = 8f
    const val EDIT_BODY_PAD_TOP_DP = 8f
    const val EDIT_BODY_PAD_BOTTOM_DP = 6f
    const val EDIT_SECTION_GAP_DP = 8f
    const val EDIT_KEY_GAP_DP = 6f
    const val EDIT_PAD_WEIGHT = 1.55f
    const val EDIT_ACTIONS_WEIGHT = 1f
    const val EDIT_DPAD_SIDE_COL_WEIGHT = 1f
    const val EDIT_DPAD_CENTER_COL_WEIGHT = 1.15f
    const val EDIT_DPAD_BOTTOM_ROW_WEIGHT = 0.84f
    const val EDIT_KEY_TEXT_SIZE_SP = 13.5f
    const val EDIT_ARROW_SIDE_ICON_DP = 20f
    const val EDIT_ARROW_VERT_ICON_DP = 18f
    const val EDIT_UNDO_ICON_DP = 16f
    const val EDIT_UNDO_ICON_GAP_DP = 4f
    const val EDIT_BACKSPACE_ICON_DP = 18f
    const val EDIT_AI_CHIP_SPARKLE_DP = 12f
    const val EDIT_AI_CHIP_SPARKLE_GAP_DP = 4f

    // Emoji panel (dp / sp)
    const val EMOJI_TAB_BAR_HEIGHT_DP = 34f
    const val EMOJI_TAB_BAR_HEIGHT_COMPACT_DP = 28f
    const val EMOJI_TAB_ICON_SIZE_DP = 17f
    const val EMOJI_TAB_INDICATOR_WIDTH_DP = 16f
    const val EMOJI_TAB_INDICATOR_HEIGHT_DP = 2f
    const val EMOJI_TAB_INDICATOR_RADIUS_DP = 2f
    const val EMOJI_GRID_PAD_X_DP = 6f
    const val EMOJI_GRID_PAD_TOP_DP = 4f
    const val EMOJI_GRID_PAD_BOTTOM_DP = 4f
    const val EMOJI_CELL_MIN_WIDTH_DP = 42f
    const val EMOJI_CELL_HEIGHT_PHONE_DP = 42f
    const val EMOJI_CELL_HEIGHT_COMPACT_DP = 34f
    const val EMOJI_CELL_HEIGHT_TABLET_DP = 46f
    const val EMOJI_SPLIT_HALF_COLS = 5
    const val EMOJI_GLYPH_TEXT_SIZE_SP = 24f
    const val EMOJI_GLYPH_TEXT_SIZE_COMPACT_SP = 20f
    const val EMOJI_GLYPH_TEXT_SIZE_TABLET_SP = 26f
    const val EMOJI_FOOTER_HEIGHT_DP = 40f
    const val EMOJI_FOOTER_HEIGHT_COMPACT_DP = 32f
    const val EMOJI_FOOTER_HEIGHT_TABLET_DP = 44f
    const val EMOJI_FOOTER_PAD_X_DP = 8f
    const val EMOJI_FOOTER_PAD_Y_DP = 4f
    const val EMOJI_FOOTER_LABEL_TEXT_SIZE_SP = 11.5f
    const val EMOJI_BACKSPACE_WIDTH_DP = 54f
    const val EMOJI_BACKSPACE_ICON_DP = 18f

    // Quick phrases panel (dp / sp)
    const val PHRASE_EMPTY_GAP_DP = 12f
    const val PHRASE_EMPTY_BTN_HEIGHT_DP = 34f
    const val PHRASE_EMPTY_BTN_PAD_X_DP = 18f
    const val PHRASE_EMPTY_BTN_RADIUS_DP = 17f
    const val PHRASE_EMPTY_BTN_TEXT_SIZE_SP = 13.5f
}
