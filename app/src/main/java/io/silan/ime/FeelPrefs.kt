package io.silan.ime

import android.content.Context
import android.content.SharedPreferences

enum class FeedbackLevel(val prefValue: Int, val label: String) {
    OFF(0, "关"),
    LIGHT(1, "轻"),
    MEDIUM(2, "中"),
    ;

    companion object {
        fun fromPref(value: Int): FeedbackLevel =
            entries.firstOrNull { it.prefValue == value } ?: LIGHT
    }
}

object FeelPrefs {
    private const val PREFS_NAME = "silan_ime_prefs"
    const val KEY_HAPTIC_LEVEL = "haptic_level"
    const val KEY_SOUND_LEVEL = "sound_level"
    const val KEY_OPEN_COUNT = "keyboard_open_count"
    const val KEY_SPLIT_SIDE_MARGIN_DP = "split_side_margin_dp"
    const val KEY_TOOLBAR_COLLAPSED = "idle_toolbar_collapsed"
    const val KEY_ENGLISH_AUTO_ASSIST = "english_auto_assist"
    const val KEY_SKIN_ID = "keyboard_skin_id"
    const val KEY_SHOW_KEY_HINTS = "show_key_hints"
    const val DEFAULT_SPLIT_SIDE_MARGIN_DP = 0f
    const val DEFAULT_ENGLISH_AUTO_ASSIST = true

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hapticLevel(context: Context): FeedbackLevel =
        FeedbackLevel.fromPref(prefs(context).getInt(KEY_HAPTIC_LEVEL, FeedbackLevel.LIGHT.prefValue))

    fun soundLevel(context: Context): FeedbackLevel =
        FeedbackLevel.fromPref(prefs(context).getInt(KEY_SOUND_LEVEL, FeedbackLevel.LIGHT.prefValue))

    fun setHapticLevel(context: Context, level: FeedbackLevel) {
        prefs(context).edit().putInt(KEY_HAPTIC_LEVEL, level.prefValue).apply()
    }

    fun setSoundLevel(context: Context, level: FeedbackLevel) {
        prefs(context).edit().putInt(KEY_SOUND_LEVEL, level.prefValue).apply()
    }

    fun sanitizeSplitSideMarginDp(marginDp: Float): Float =
        if (marginDp.isFinite() && marginDp > 0f) marginDp else DEFAULT_SPLIT_SIDE_MARGIN_DP

    fun splitSideMarginDp(context: Context): Float =
        sanitizeSplitSideMarginDp(prefs(context).getFloat(KEY_SPLIT_SIDE_MARGIN_DP, DEFAULT_SPLIT_SIDE_MARGIN_DP))

    fun setSplitSideMarginDp(context: Context, marginDp: Float) {
        val clean = sanitizeSplitSideMarginDp(marginDp)
        val sp = prefs(context)
        if (sp.contains(KEY_SPLIT_SIDE_MARGIN_DP) &&
            sp.getFloat(KEY_SPLIT_SIDE_MARGIN_DP, DEFAULT_SPLIT_SIDE_MARGIN_DP) == clean
        ) {
            return
        }
        sp.edit().putFloat(KEY_SPLIT_SIDE_MARGIN_DP, clean).apply()
    }

    fun resetSplitSideMarginDp(context: Context) {
        setSplitSideMarginDp(context, DEFAULT_SPLIT_SIDE_MARGIN_DP)
    }

    /** True only for the first [FeelDimens.ONBOARDING_HINT_MAX_OPENS] keyboard opens after install. */
    fun shouldShowOnboardingHint(openCount: Int): Boolean =
        openCount in 1..FeelDimens.ONBOARDING_HINT_MAX_OPENS

    /** Records one keyboard presentation and reports whether the idle onboarding hint should show. */
    fun recordKeyboardOpen(context: Context): Boolean {
        val sp = prefs(context)
        val current = sp.getInt(KEY_OPEN_COUNT, 0)
        if (current > FeelDimens.ONBOARDING_HINT_MAX_OPENS) return false
        val next = current + 1
        sp.edit().putInt(KEY_OPEN_COUNT, next).apply()
        return shouldShowOnboardingHint(next)
    }

    fun isOnboardingHintActive(context: Context): Boolean =
        shouldShowOnboardingHint(prefs(context).getInt(KEY_OPEN_COUNT, 0))

    fun dismissOnboardingHint(context: Context) {
        prefs(context).edit().putInt(KEY_OPEN_COUNT, FeelDimens.ONBOARDING_HINT_MAX_OPENS + 1).apply()
    }

    /** Idle toolbar starts expanded by default; collapse preference persists across sessions. */
    fun isToolbarCollapsed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TOOLBAR_COLLAPSED, false)

    fun setToolbarCollapsed(context: Context, collapsed: Boolean) {
        val sp = prefs(context)
        if (sp.contains(KEY_TOOLBAR_COLLAPSED) && sp.getBoolean(KEY_TOOLBAR_COLLAPSED, false) == collapsed) {
            return
        }
        sp.edit().putBoolean(KEY_TOOLBAR_COLLAPSED, collapsed).apply()
    }

    /** English direct-entry auto-capitalization and double-space period, enabled by default. */
    fun isEnglishAutoAssistEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENGLISH_AUTO_ASSIST, DEFAULT_ENGLISH_AUTO_ASSIST)

    fun setEnglishAutoAssistEnabled(context: Context, enabled: Boolean) {
        val sp = prefs(context)
        if (sp.contains(KEY_ENGLISH_AUTO_ASSIST) &&
            sp.getBoolean(KEY_ENGLISH_AUTO_ASSIST, DEFAULT_ENGLISH_AUTO_ASSIST) == enabled
        ) {
            return
        }
        sp.edit().putBoolean(KEY_ENGLISH_AUTO_ASSIST, enabled).apply()
    }

    fun skinId(context: Context): KeyboardSkinId =
        KeyboardSkinId.fromPrefId(prefs(context).getString(KEY_SKIN_ID, KeyboardSkinId.LIQUID_GLASS.prefId))

    fun setSkinId(context: Context, id: KeyboardSkinId) {
        val sp = prefs(context)
        if (sp.contains(KEY_SKIN_ID) && sp.getString(KEY_SKIN_ID, null) == id.prefId) return
        sp.edit().putString(KEY_SKIN_ID, id.prefId).apply()
    }

    /**
     * Controls whether long-press corner hints (`1–0`, `@#¥...`) are drawn on letter keys.
     * Defaults to the active skin's preference (`false` on Liquid Glass, `true` on Paper Elevated)
     * until explicitly overridden by the user.
     */
    fun showKeyHints(context: Context, skinId: KeyboardSkinId = skinId(context)): Boolean {
        val sp = prefs(context)
        val fallback = KeyboardSkin.byId(skinId).style.defaultShowKeyHints
        return if (sp.contains(KEY_SHOW_KEY_HINTS)) {
            sp.getBoolean(KEY_SHOW_KEY_HINTS, fallback)
        } else {
            fallback
        }
    }

    fun setShowKeyHints(context: Context, show: Boolean) {
        val sp = prefs(context)
        if (sp.contains(KEY_SHOW_KEY_HINTS) && sp.getBoolean(KEY_SHOW_KEY_HINTS, show) == show) return
        sp.edit().putBoolean(KEY_SHOW_KEY_HINTS, show).apply()
    }
}
