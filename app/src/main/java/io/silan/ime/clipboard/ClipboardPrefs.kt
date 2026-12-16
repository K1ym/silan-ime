package io.silan.ime.clipboard

import android.content.Context
import android.content.SharedPreferences

/** Pure key-value abstraction so [ClipboardPrefs] and [QuickPasteController] run in JVM tests. */
interface ClipboardKeyValueStore {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun getLong(key: String, defaultValue: Long): Long
    fun putLong(key: String, value: Long)
}

class InMemoryClipboardKeyValueStore : ClipboardKeyValueStore {
    private val booleans = HashMap<String, Boolean>()
    private val strings = HashMap<String, String>()
    private val longs = HashMap<String, Long>()

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        booleans[key] ?: defaultValue

    override fun putBoolean(key: String, value: Boolean) {
        booleans[key] = value
    }

    override fun getString(key: String): String? = strings[key]

    override fun putString(key: String, value: String) {
        strings[key] = value
    }

    override fun getLong(key: String, defaultValue: Long): Long =
        longs[key] ?: defaultValue

    override fun putLong(key: String, value: Long) {
        longs[key] = value
    }
}

private class SharedPrefsClipboardStore(
    private val sp: SharedPreferences,
) : ClipboardKeyValueStore {
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        sp.getBoolean(key, defaultValue)

    override fun putBoolean(key: String, value: Boolean) {
        sp.edit().putBoolean(key, value).apply()
    }

    override fun getString(key: String): String? = sp.getString(key, null)

    override fun putString(key: String, value: String) {
        sp.edit().putString(key, value).apply()
    }

    override fun getLong(key: String, defaultValue: Long): Long =
        sp.getLong(key, defaultValue)

    override fun putLong(key: String, value: Long) {
        sp.edit().putLong(key, value).apply()
    }
}

/**
 * Local-only clipboard preferences:
 * - `enabled`: on by default; disabling stops capture and wipes encrypted history.
 * - `consumedClipIds`: bounded ring of clip IDs already shown/dismissed/pasted as a quick-paste
 *   chip so a given clip appears as a chip at most once across keyboard opens and restarts.
 */
class ClipboardPrefs(
    private val store: ClipboardKeyValueStore,
) {
    private val lock = Any()
    private var cachedConsumed: LinkedHashSet<String>? = null

    fun isEnabled(): Boolean = store.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)

    fun setEnabled(enabled: Boolean) {
        store.putBoolean(KEY_ENABLED, enabled)
    }

    fun isQuickPasteClipConsumed(clipId: String): Boolean = synchronized(lock) {
        if (clipId.isEmpty()) return@synchronized true
        clipId in loadConsumedLocked()
    }

    fun markQuickPasteClipConsumed(clipId: String) = synchronized(lock) {
        if (clipId.isEmpty()) return@synchronized
        val set = loadConsumedLocked()
        if (clipId in set) return@synchronized
        set.add(clipId)
        while (set.size > MAX_CONSUMED_IDS) {
            val oldest = set.iterator().next()
            set.remove(oldest)
        }
        store.putString(KEY_CONSUMED_CLIP_IDS, set.joinToString("\n"))
    }

    fun clearConsumedClipIds() = synchronized(lock) {
        cachedConsumed = LinkedHashSet()
        store.putString(KEY_CONSUMED_CLIP_IDS, "")
    }

    fun bumpDataRevision(): Long {
        val next = store.getLong(KEY_DATA_REVISION, 0L) + 1L
        store.putLong(KEY_DATA_REVISION, next)
        return next
    }

    private fun loadConsumedLocked(): LinkedHashSet<String> {
        cachedConsumed?.let { return it }
        val raw = store.getString(KEY_CONSUMED_CLIP_IDS).orEmpty()
        val set = LinkedHashSet<String>()
        if (raw.isNotEmpty()) {
            for (line in raw.split('\n')) {
                val id = line.trim()
                if (id.isNotEmpty()) {
                    set.add(id)
                }
            }
        }
        while (set.size > MAX_CONSUMED_IDS) {
            val oldest = set.iterator().next()
            set.remove(oldest)
        }
        cachedConsumed = set
        return set
    }

    companion object {
        const val PREFS_NAME = "silan_ime_clipboard_prefs"
        const val KEY_ENABLED = "clipboard_history_enabled"
        const val KEY_CONSUMED_CLIP_IDS = "quick_paste_consumed_clip_ids"
        const val KEY_DATA_REVISION = "clipboard_data_revision"
        const val DEFAULT_ENABLED = true
        const val MAX_CONSUMED_IDS = 64

        fun sharedPreferences(context: Context): SharedPreferences =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun create(context: Context): ClipboardPrefs =
            ClipboardPrefs(SharedPrefsClipboardStore(sharedPreferences(context)))
    }
}
