package io.silan.ime.emoji

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Canonical emoji panel tabs: 「最近」 first, followed by the 9 standard Unicode emoji groups.
 */
enum class EmojiCategory(
    val unicodeGroupKey: String?,
    val label: String,
) {
    RECENT(null, "最近"),
    SMILEYS("Smileys & Emotion", "表情与情感"),
    PEOPLE("People & Body", "人物与身体"),
    ANIMALS("Animals & Nature", "动物与自然"),
    FOOD("Food & Drink", "食物与饮品"),
    TRAVEL("Travel & Places", "旅行与地点"),
    ACTIVITIES("Activities", "活动"),
    OBJECTS("Objects", "物品"),
    SYMBOLS("Symbols", "符号"),
    FLAGS("Flags", "旗帜"),
    ;

    companion object {
        val UNICODE_GROUPS: List<EmojiCategory> = entries.filter { it.unicodeGroupKey != null }

        private val byGroupKey: Map<String, EmojiCategory> =
            UNICODE_GROUPS.associateBy { it.unicodeGroupKey!! }

        fun fromUnicodeGroupKey(key: String): EmojiCategory? = byGroupKey[key.trim()]
    }
}

/**
 * Read-only grouped emoji catalog loaded from `assets/rime/silan_emoji.tsv`
 * (Unicode Emoji 16.0 `emoji-test.txt`, Unicode License v3).
 */
class EmojiCatalog private constructor(
    private val groups: Map<EmojiCategory, List<String>>,
) {
    fun emojisFor(category: EmojiCategory): List<String> = groups[category].orEmpty()

    val totalCount: Int
        get() = EmojiCategory.UNICODE_GROUPS.sumOf { groups[it]?.size ?: 0 }

    val isEmpty: Boolean
        get() = totalCount == 0

    /**
     * Filters out emoji that the device font cannot render (typically `Paint.hasGlyph` on API 23+).
     * If [fallbackToUnfilteredIfAllRejected] is true and every single emoji is rejected (e.g. a
     * headless host without an emoji font), returns `this` so the panel never renders blank.
     */
    fun filterRenderable(
        hasGlyph: (String) -> Boolean,
        fallbackToUnfilteredIfAllRejected: Boolean = false,
    ): EmojiCatalog {
        if (isEmpty) return this
        val filtered = LinkedHashMap<EmojiCategory, List<String>>(EmojiCategory.UNICODE_GROUPS.size)
        var kept = 0
        for (cat in EmojiCategory.UNICODE_GROUPS) {
            val list = groups[cat].orEmpty().filter(hasGlyph)
            filtered[cat] = list
            kept += list.size
        }
        if (kept == 0 && fallbackToUnfilteredIfAllRejected) {
            return this
        }
        return EmojiCatalog(filtered)
    }

    override fun toString(): String = "EmojiCatalog(total=$totalCount)"

    companion object {
        val EMPTY = EmojiCatalog(emptyMap())

        fun parse(input: InputStream): EmojiCatalog =
            parse(BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)))

        fun parse(reader: BufferedReader): EmojiCatalog {
            val map = LinkedHashMap<EmojiCategory, MutableList<String>>(EmojiCategory.UNICODE_GROUPS.size)
            val seen = LinkedHashMap<EmojiCategory, HashSet<String>>(EmojiCategory.UNICODE_GROUPS.size)
            for (cat in EmojiCategory.UNICODE_GROUPS) {
                map[cat] = ArrayList()
                seen[cat] = HashSet()
            }
            reader.useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0 || tab >= line.lastIndex) continue
                    val category = EmojiCategory.fromUnicodeGroupKey(line.substring(0, tab)) ?: continue
                    val target = map[category] ?: continue
                    val targetSeen = seen[category] ?: continue
                    val payload = line.substring(tab + 1).trim()
                    if (payload.isEmpty()) continue
                    var start = 0
                    val len = payload.length
                    while (start < len) {
                        while (start < len && payload[start] == ' ') start++
                        if (start >= len) break
                        var end = start
                        while (end < len && payload[end] != ' ') end++
                        val token = payload.substring(start, end)
                        if (token.isNotEmpty() && targetSeen.add(token)) {
                            target.add(token)
                        }
                        start = end + 1
                    }
                }
            }
            return EmojiCatalog(map)
        }

        fun fromGroups(groups: Map<EmojiCategory, List<String>>): EmojiCatalog {
            val clean = LinkedHashMap<EmojiCategory, List<String>>(EmojiCategory.UNICODE_GROUPS.size)
            for (cat in EmojiCategory.UNICODE_GROUPS) {
                clean[cat] = groups[cat].orEmpty().filter { it.isNotBlank() }.distinct()
            }
            return EmojiCatalog(clean)
        }
    }
}

/** Pure geometry helpers for the virtualized emoji grid (standard single block or tablet split). */
internal data class EmojiGridMetrics(
    val columnsPerRow: Int,
    val leftHalfCols: Int,
    val leftStartPx: Float,
    val rightStartPx: Float,
    val cellWidthPx: Float,
    val cellHeightPx: Float,
    val padTopPx: Float,
    val isSplit: Boolean,
) {
    fun rowCount(itemCount: Int): Int =
        if (itemCount <= 0 || columnsPerRow <= 0) 0 else (itemCount + columnsPerRow - 1) / columnsPerRow

    fun cellLeft(col: Int): Float =
        if (isSplit && col >= leftHalfCols) {
            rightStartPx + (col - leftHalfCols) * cellWidthPx
        } else {
            leftStartPx + col * cellWidthPx
        }

    fun cellTop(row: Int): Float = padTopPx + row * cellHeightPx

    fun hitTest(x: Float, y: Float, itemCount: Int): Int? {
        if (itemCount <= 0 || columnsPerRow <= 0 || cellWidthPx <= 0f || cellHeightPx <= 0f) return null
        val relY = y - padTopPx
        if (relY < 0f) return null
        val row = (relY / cellHeightPx).toInt()
        val col = if (isSplit) {
            val leftEnd = leftStartPx + leftHalfCols * cellWidthPx
            val rightEnd = rightStartPx + (columnsPerRow - leftHalfCols) * cellWidthPx
            when {
                x in leftStartPx..leftEnd -> ((x - leftStartPx) / cellWidthPx).toInt().coerceIn(0, leftHalfCols - 1)
                x in rightStartPx..rightEnd -> {
                    val rightCols = columnsPerRow - leftHalfCols
                    leftHalfCols + ((x - rightStartPx) / cellWidthPx).toInt().coerceIn(0, rightCols - 1)
                }
                else -> return null
            }
        } else {
            val end = leftStartPx + columnsPerRow * cellWidthPx
            if (x < leftStartPx || x > end) return null
            ((x - leftStartPx) / cellWidthPx).toInt().coerceIn(0, columnsPerRow - 1)
        }
        val index = row * columnsPerRow + col
        return if (index in 0 until itemCount) index else null
    }
}
