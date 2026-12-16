package io.silan.ime.phrases

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight revision counter so edits in [io.silan.ime.SetupActivity] immediately refresh an
 * open [QuickPhrasePanel] in [io.silan.ime.SilanImeService]. Stores no phrase text.
 */
class QuickPhrasePrefs private constructor(
    private val sp: SharedPreferences,
) {
    fun bumpDataRevision(): Long {
        val next = sp.getLong(KEY_DATA_REVISION, 0L) + 1L
        sp.edit().putLong(KEY_DATA_REVISION, next).apply()
        return next
    }

    companion object {
        const val PREFS_NAME = "silan_ime_quick_phrases_prefs"
        const val KEY_DATA_REVISION = "quick_phrases_data_revision"

        fun sharedPreferences(context: Context): SharedPreferences =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun create(context: Context): QuickPhrasePrefs =
            QuickPhrasePrefs(sharedPreferences(context))
    }
}
