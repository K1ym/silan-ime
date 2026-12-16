package io.silan.ime.emoji

import android.content.Context
import android.content.SharedPreferences

/** Pure key-value store abstraction so [EmojiRecentsStore] runs in JVM unit tests. */
interface EmojiKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

class InMemoryEmojiKeyValueStore : EmojiKeyValueStore {
    private val strings = HashMap<String, String>()
    override fun getString(key: String): String? = strings[key]
    override fun putString(key: String, value: String) {
        strings[key] = value
    }
}

private class SharedPrefsEmojiStore(
    private val sp: SharedPreferences,
) : EmojiKeyValueStore {
    override fun getString(key: String): String? = sp.getString(key, null)
    override fun putString(key: String, value: String) {
        sp.edit().putString(key, value).apply()
    }
}

/**
 * Stores up to [maxRecents] (32) recently picked emoji in plain preferences (non-sensitive),
 * ordered most-recent-first without duplicates. Never logs emoji content.
 */
class EmojiRecentsStore(
    private val store: EmojiKeyValueStore,
    private val maxRecents: Int = MAX_RECENTS,
) {
    private val lock = Any()
    private var cached: ArrayList<String>? = null

    fun recents(): List<String> = synchronized(lock) {
        loadLocked().toList()
    }

    fun record(emoji: String) = synchronized(lock) {
        val clean = emoji.trim()
        if (clean.isEmpty()) return@synchronized
        val list = loadLocked()
        list.remove(clean)
        list.add(0, clean)
        while (list.size > maxRecents) {
            list.removeAt(list.lastIndex)
        }
        persistLocked(list)
    }

    fun clear() = synchronized(lock) {
        val list = loadLocked()
        list.clear()
        persistLocked(list)
    }

    private fun loadLocked(): ArrayList<String> {
        cached?.let { return it }
        val raw = store.getString(KEY_RECENT_EMOJIS).orEmpty()
        val list = ArrayList<String>(maxRecents)
        val seen = HashSet<String>(maxRecents)
        if (raw.isNotEmpty()) {
            for (line in raw.split('\n')) {
                val item = line.trim()
                if (item.isNotEmpty() && seen.add(item)) {
                    list.add(item)
                    if (list.size >= maxRecents) break
                }
            }
        }
        cached = list
        return list
    }

    private fun persistLocked(list: List<String>) {
        store.putString(KEY_RECENT_EMOJIS, list.joinToString("\n"))
    }

    companion object {
        const val PREFS_NAME = "silan_ime_emoji_prefs"
        const val KEY_RECENT_EMOJIS = "recent_emojis"
        const val MAX_RECENTS = 32

        fun create(context: Context): EmojiRecentsStore {
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return EmojiRecentsStore(SharedPrefsEmojiStore(sp))
        }
    }
}
