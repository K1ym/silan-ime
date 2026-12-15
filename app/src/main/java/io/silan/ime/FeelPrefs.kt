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
}
