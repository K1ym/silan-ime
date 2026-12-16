package io.silan.ime.clipboard

import android.content.Context

/** Process-wide shared clipboard store and prefs so [io.silan.ime.SetupActivity] and [io.silan.ime.SilanImeService] stay in sync. */
object ClipboardRuntime {
    @Volatile
    private var sharedPrefs: ClipboardPrefs? = null

    @Volatile
    private var sharedStore: EncryptedClipboardStore? = null

    fun prefs(context: Context): ClipboardPrefs =
        sharedPrefs ?: synchronized(this) {
            sharedPrefs ?: ClipboardPrefs.create(context.applicationContext).also { sharedPrefs = it }
        }

    fun store(context: Context): EncryptedClipboardStore =
        sharedStore ?: synchronized(this) {
            sharedStore ?: EncryptedClipboardStore.create(
                context = context.applicationContext,
                prefs = prefs(context),
            ).also { sharedStore = it }
        }

    fun setEnabled(context: Context, enabled: Boolean) {
        val p = prefs(context)
        p.setEnabled(enabled)
        if (!enabled) {
            store(context).onDisabledWipe()
            p.clearConsumedClipIds()
        }
        p.bumpDataRevision()
    }

    fun clearAll(context: Context): Int {
        val p = prefs(context)
        val removed = store(context).clearAll()
        p.clearConsumedClipIds()
        p.bumpDataRevision()
        return removed
    }
}
