package io.silan.ime.phrases

import android.content.Context
import io.silan.ime.clipboard.ClipboardEntry

/**
 * Process-wide shared quick-phrase store and prefs so [io.silan.ime.SetupActivity] and
 * [io.silan.ime.SilanImeService] stay in sync.
 */
object QuickPhraseRuntime {
    @Volatile
    private var sharedPrefs: QuickPhrasePrefs? = null

    @Volatile
    private var sharedStore: EncryptedQuickPhraseStore? = null

    fun prefs(context: Context): QuickPhrasePrefs =
        sharedPrefs ?: synchronized(this) {
            sharedPrefs ?: QuickPhrasePrefs.create(context.applicationContext).also { sharedPrefs = it }
        }

    fun store(context: Context): EncryptedQuickPhraseStore =
        sharedStore ?: synchronized(this) {
            sharedStore ?: EncryptedQuickPhraseStore.create(context.applicationContext).also { sharedStore = it }
        }

    fun add(context: Context, text: String): QuickPhraseAddResult {
        val result = store(context).add(text)
        if (result is QuickPhraseAddResult.Added) {
            prefs(context).bumpDataRevision()
        }
        return result
    }

    fun saveFromClipboard(context: Context, entry: ClipboardEntry): QuickPhraseAddResult {
        val result = store(context).saveFromClipboardEntry(entry)
        if (result is QuickPhraseAddResult.Added) {
            prefs(context).bumpDataRevision()
        }
        return result
    }

    fun update(context: Context, id: String, text: String): QuickPhraseUpdateResult {
        val result = store(context).update(id, text)
        if (result is QuickPhraseUpdateResult.Updated) {
            prefs(context).bumpDataRevision()
        }
        return result
    }

    fun delete(context: Context, id: String): Boolean {
        val removed = store(context).delete(id)
        if (removed) {
            prefs(context).bumpDataRevision()
        }
        return removed
    }

    fun moveUp(context: Context, id: String): Boolean {
        val moved = store(context).moveUp(id)
        if (moved) {
            prefs(context).bumpDataRevision()
        }
        return moved
    }

    fun moveDown(context: Context, id: String): Boolean {
        val moved = store(context).moveDown(id)
        if (moved) {
            prefs(context).bumpDataRevision()
        }
        return moved
    }

    fun clearAll(context: Context): Int {
        val removed = store(context).clearAll()
        prefs(context).bumpDataRevision()
        return removed
    }
}
