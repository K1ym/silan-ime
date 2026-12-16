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
}
