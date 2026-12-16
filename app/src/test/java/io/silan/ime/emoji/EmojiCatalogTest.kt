package io.silan.ime.emoji

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.StringReader

class EmojiCatalogTest {

    @Test
    fun parsesAllNineUnicodeGroupsInOrderAndDeduplicates() {
        val tsv = """
            # comment line
            # another comment
            Smileys & Emotion	😀 😃 😀 😂
            People & Body	👋 👍
            Component	🏻 🏼
            Animals & Nature	🐶 🐱
            Food & Drink	🍎 🍜
            Travel & Places	🚗 ✈️
            Activities	⚽ 🏀
            Objects	💡 📱
            Symbols	❤️ ✨
            Flags	🇨🇳 🇺🇸
            Unknown Group	🧪
        """.trimIndent()

        val catalog = EmojiCatalog.parse(BufferedReader(StringReader(tsv)))

        assertEquals(9, EmojiCategory.UNICODE_GROUPS.size)
        assertEquals(EmojiCategory.RECENT, EmojiCategory.entries.first())
        assertEquals(listOf("😀", "😃", "😂"), catalog.emojisFor(EmojiCategory.SMILEYS))
        assertEquals(listOf("👋", "👍"), catalog.emojisFor(EmojiCategory.PEOPLE))
        assertEquals(listOf("🐶", "🐱"), catalog.emojisFor(EmojiCategory.ANIMALS))
        assertEquals(listOf("🍎", "🍜"), catalog.emojisFor(EmojiCategory.FOOD))
        assertEquals(listOf("🚗", "✈️"), catalog.emojisFor(EmojiCategory.TRAVEL))
        assertEquals(listOf("⚽", "🏀"), catalog.emojisFor(EmojiCategory.ACTIVITIES))
        assertEquals(listOf("💡", "📱"), catalog.emojisFor(EmojiCategory.OBJECTS))
        assertEquals(listOf("❤️", "✨"), catalog.emojisFor(EmojiCategory.SYMBOLS))
        assertEquals(listOf("🇨🇳", "🇺🇸"), catalog.emojisFor(EmojiCategory.FLAGS))
        assertEquals(19, catalog.totalCount)
    }

    @Test
    fun filterRenderableHidesUnsupportedGlyphsAndSupportsFallback() {
        val catalog = EmojiCatalog.fromGroups(
            mapOf(
                EmojiCategory.SMILEYS to listOf("😀", "🫠", "😂"),
                EmojiCategory.OBJECTS to listOf("💡", "🪫"),
            ),
        )

        val filtered = catalog.filterRenderable(hasGlyph = { it != "🫠" && it != "🪫" })
        assertEquals(listOf("😀", "😂"), filtered.emojisFor(EmojiCategory.SMILEYS))
        assertEquals(listOf("💡"), filtered.emojisFor(EmojiCategory.OBJECTS))
        assertEquals(3, filtered.totalCount)

        // When fallback is requested and every glyph is rejected, preserve unfiltered catalog.
        val fallback = catalog.filterRenderable(
            hasGlyph = { false },
            fallbackToUnfilteredIfAllRejected = true,
        )
        assertEquals(5, fallback.totalCount)
    }

    @Test
    fun bundledGeneratedEmojiAssetHasAllNineGroupsAndNoSkinTones() {
        val asset = File("src/main/assets/rime/silan_emoji.tsv")
        assertTrue("Expected generated silan_emoji.tsv at ${asset.absolutePath}", asset.isFile)
        val catalog = asset.inputStream().use { EmojiCatalog.parse(it) }
        assertTrue("Expected at least 1500 emojis, got ${catalog.totalCount}", catalog.totalCount >= 1500)
        for (group in EmojiCategory.UNICODE_GROUPS) {
            val items = catalog.emojisFor(group)
            assertTrue("Group ${group.unicodeGroupKey} must be non-empty", items.isNotEmpty())
            for (emoji in items) {
                var i = 0
                while (i < emoji.length) {
                    val cp = emoji.codePointAt(i)
                    assertFalse("Skin-tone modifier should be excluded", cp in 0x1F3FB..0x1F3FF)
                    i += Character.charCount(cp)
                }
            }
        }
    }

    @Test
    fun splitGridHitTestMapsLeftAndRightBlocksAndIgnoresCenterGap() {
        val metrics = EmojiGridMetrics(
            columnsPerRow = 10,
            leftHalfCols = 5,
            leftStartPx = 32f,
            rightStartPx = 700f,
            cellWidthPx = 50f,
            cellHeightPx = 46f,
            padTopPx = 8f,
            isSplit = true,
        )

        assertEquals(2, metrics.rowCount(15))
        // Row 0, col 0 (left block)
        assertEquals(0, metrics.hitTest(40f, 20f, 15))
        // Row 0, col 4 (right edge of left block: 32 + 4*50 = 232..282)
        assertEquals(4, metrics.hitTest(250f, 20f, 15))
        // Center gap (between 282 and 700) must return null
        assertNull(metrics.hitTest(500f, 20f, 15))
        // Row 0, col 5 (first column of right block: 700..750)
        assertEquals(5, metrics.hitTest(710f, 20f, 15))
        // Row 1, col 4 -> index 14 (last item)
        assertEquals(14, metrics.hitTest(250f, 8f + 46f + 10f, 15))
        // Row 1, col 5 -> index 15 (out of bounds for 15 items)
        assertNull(metrics.hitTest(710f, 8f + 46f + 10f, 15))
    }
}
