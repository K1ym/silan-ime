package io.silan.ime.emoji

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiRecentsStoreTest {

    @Test
    fun recentsMaintainMruOrderDeduplicateAndBoundAt32() {
        val kv = InMemoryEmojiKeyValueStore()
        val store = EmojiRecentsStore(kv)

        assertTrue(store.recents().isEmpty())

        store.record("😀")
        store.record("😂")
        store.record("❤️")
        assertEquals(listOf("❤️", "😂", "😀"), store.recents())

        // Re-picking an existing emoji moves it to front without duplicating.
        store.record("😀")
        assertEquals(listOf("😀", "❤️", "😂"), store.recents())

        // Blank entries are ignored.
        store.record("   ")
        assertEquals(listOf("😀", "❤️", "😂"), store.recents())

        // Push 40 distinct items; only the 32 most recent remain, newest first.
        for (i in 1..40) {
            store.record("E$i")
        }
        val recents = store.recents()
        assertEquals(EmojiRecentsStore.MAX_RECENTS, recents.size)
        assertEquals("E40", recents.first())
        assertEquals("E9", recents.last())
        assertFalse(recents.contains("E8"))
        assertFalse(recents.contains("😀"))

        // Reloading from backing prefs preserves exact order and bound.
        val reloaded = EmojiRecentsStore(kv)
        assertEquals(recents, reloaded.recents())

        // Clear wipes recents cleanly.
        reloaded.clear()
        assertTrue(reloaded.recents().isEmpty())
        assertTrue(EmojiRecentsStore(kv).recents().isEmpty())
    }
}
