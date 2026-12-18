package io.silan.ime

import io.silan.ime.telemetry.TelemetryRuntime
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

data class Key(val code: String, val label: String = code, val weight: Float = 1f, val fn: Boolean = false)

enum class SplitHalfAlign {
    /** Flush to the outer edge of the half (left edge for left half, right edge for right half). */
    OUTER,

    /** Flush to the inner edge of the half (toward the center gap). */
    INNER,

    /** Centered under a 5-key outer-aligned top row (classic 0.5-key QWERTY stagger for h j k l). */
    QWERTY_ROW2_RIGHT,

    /** Stretches keys to fill the entire half width. */
    STRETCH,
}

data class SplitRowSpec(
    val leftKeys: List<Key>,
    val rightKeys: List<Key>,
    val leftAlign: SplitHalfAlign = SplitHalfAlign.OUTER,
    val rightAlign: SplitHalfAlign = SplitHalfAlign.OUTER,
)

/** A row either stretches edge to edge or is centered at the width of a ten-key row's keys. */
data class KeyRow(
    val keys: List<Key>,
    val stretch: Boolean = true,
    val split: SplitRowSpec? = null,
)

/** Pixel-space parameters for split thumb keyboard layout. */
data class SplitLayoutParams(
    val maxHalfWidth: Float,
    val minCenterGap: Float,
    val baseUnits: Float = FeelDimens.TABLET_LANDSCAPE_SPLIT_BASE_UNITS,
    val sideMargin: Float = 0f,
)

/** Resolved horizontal bounds (pixels) for a split keyboard's left and right halves. */
data class SplitGeometry(
    val leftStart: Float,
    val leftEnd: Float,
    val rightStart: Float,
    val rightEnd: Float,
    val halfWidth: Float,
    val centerGap: Float,
    val sideMargin: Float = 0f,
    val maxSideMargin: Float = 0f,
)

/** Pure geometry rectangle (pixels) so layout and hit-testing can run in plain JVM unit tests. */
data class KeyRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom

    fun containsExpanded(x: Float, y: Float, margin: Float): Boolean =
        x >= left - margin && x <= right + margin && y >= top - margin && y <= bottom + margin
}

data class PlacedKey(
    val rect: KeyRect,
    val key: Key,
    val rowIndex: Int,
)

data class HitTestConfig(
    val keyboardLeft: Float,
    val keyboardRight: Float,
    val maxVerticalGapReach: Float,
    val bottomRowTopAllowance: Float,
    val topEdgeTolerance: Float,
    val bottomEdgeTolerance: Float,
    val outerHorizontalTolerance: Float,
    val splitCenterGapLeft: Float? = null,
    val splitCenterGapRight: Float? = null,
    val splitInnerTolerance: Float = 0f,
)

enum class BottomRowVariant {
    DEFAULT,
    EMAIL,
    URI,
}

enum class NumpadVariant {
    NUMBER,
    PHONE,
    DATETIME,
}

enum class KeyboardBoard {
    LETTERS,
    SYMBOLS_PAGE_1,
    SYMBOLS_PAGE_2,
    NUMPAD,
}

/**
 * Standard Android [android.text.InputType] bitmasks mirrored in pure Kotlin so field-type
 * classification stays directly JVM-unit-testable.
 */
object InputTypeMasks {
    const val MASK_CLASS = 0x0000000f
    const val MASK_VARIATION = 0x00000ff0
    const val CLASS_TEXT = 0x00000001
    const val CLASS_NUMBER = 0x00000002
    const val CLASS_PHONE = 0x00000003
    const val CLASS_DATETIME = 0x00000004
    const val VARIATION_URI = 0x00000010
    const val VARIATION_EMAIL_ADDRESS = 0x00000020
    const val VARIATION_PASSWORD = 0x00000080
    const val VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0
    const val VARIATION_WEB_PASSWORD = 0x000000e0
    const val VARIATION_NUMBER_PASSWORD = 0x00000010
    const val TEXT_FLAG_CAP_CHARACTERS = 0x00001000
    const val TEXT_FLAG_CAP_WORDS = 0x00002000
    const val TEXT_FLAG_CAP_SENTENCES = 0x00004000
}

data class InputFieldProfile(
    val startInSymbols: Boolean,
    val startInZh: Boolean,
    val isPassword: Boolean,
    val bottomRowVariant: BottomRowVariant,
    val startInNumpad: Boolean = false,
    val numpadVariant: NumpadVariant? = null,
)

fun resolveInputFieldProfile(inputType: Int): InputFieldProfile {
    val cls = inputType and InputTypeMasks.MASK_CLASS
    val variation = inputType and InputTypeMasks.MASK_VARIATION
    val isText = cls == InputTypeMasks.CLASS_TEXT
    val isTextPassword = isText && (
        variation == InputTypeMasks.VARIATION_PASSWORD ||
            variation == InputTypeMasks.VARIATION_VISIBLE_PASSWORD ||
            variation == InputTypeMasks.VARIATION_WEB_PASSWORD
        )
    val isNumberPassword = cls == InputTypeMasks.CLASS_NUMBER && variation == InputTypeMasks.VARIATION_NUMBER_PASSWORD
    val isPassword = isTextPassword || isNumberPassword
    val bottomRowVariant = if (!isText) {
        BottomRowVariant.DEFAULT
    } else {
        when (variation) {
            InputTypeMasks.VARIATION_EMAIL_ADDRESS,
            InputTypeMasks.VARIATION_WEB_EMAIL_ADDRESS,
            -> BottomRowVariant.EMAIL
            InputTypeMasks.VARIATION_URI -> BottomRowVariant.URI
            else -> BottomRowVariant.DEFAULT
        }
    }
    val numpadVariant = when (cls) {
        InputTypeMasks.CLASS_NUMBER -> NumpadVariant.NUMBER
        InputTypeMasks.CLASS_PHONE -> NumpadVariant.PHONE
        InputTypeMasks.CLASS_DATETIME -> NumpadVariant.DATETIME
        else -> null
    }
    val startInNumpad = numpadVariant != null
    val startInZh = !(isPassword || bottomRowVariant != BottomRowVariant.DEFAULT)
    return InputFieldProfile(
        startInSymbols = false,
        startInZh = startInZh,
        isPassword = isPassword,
        bottomRowVariant = bottomRowVariant,
        startInNumpad = startInNumpad,
        numpadVariant = numpadVariant,
    )
}

object Layouts {
    const val SYMBOL_PAGE_COUNT = 2

    private const val FN_WEIGHT = 1.35f
    private const val RETURN_WEIGHT = 1.6f
    private const val AUX_SPACE_WEIGHT = 2.8f
    private const val COM_WEIGHT = 1.35f
    private const val SYM_NUMPAD_WEIGHT = 1.15f
    private const val SYM_SPACE_WEIGHT = 4.05f
    private const val SPLIT_DEL_WEIGHT = 1.65f
    private const val SPLIT_LEFT_SPACE_WEIGHT = 3.0f
    private const val SPLIT_SYM_LEFT_SPACE_WEIGHT = 2.85f
    private const val SPLIT_RIGHT_SPACE_WEIGHT = 2.75f
    private const val SPLIT_RIGHT_AUX_SPACE_WEIGHT = 1.45f
    private const val SPLIT_COM_WEIGHT = 1.3f

    private const val NUMPAD_DIGIT_WEIGHT = 1.15f
    private const val NUMPAD_ACTION_WEIGHT = 1.05f
    private const val NUMPAD_PHONE_SIDE_WEIGHT = 0.9f
    private const val NUMPAD_PHONE_DIGIT_WEIGHT = 1.12f
    private const val NUMPAD_PHONE_ACTION_WEIGHT = 1.05f

    private fun letters(s: String) = s.map { Key(it.toString()) }

    private fun symbolBottom(zh: Boolean, returnLabel: String): KeyRow {
        val symbolLabel = if (zh) "拼音" else "ABC"
        val langLabel = if (zh) "中" else "英"
        return KeyRow(
            keys = listOf(
                Key("sym", symbolLabel, FN_WEIGHT, fn = true),
                Key("numpad", "123", SYM_NUMPAD_WEIGHT, fn = true),
                Key("space", "", SYM_SPACE_WEIGHT),
                Key("lang", langLabel, fn = true),
                Key("ret", returnLabel, RETURN_WEIGHT, fn = true),
            ),
            split = SplitRowSpec(
                leftKeys = listOf(
                    Key("sym", symbolLabel, FN_WEIGHT, fn = true),
                    Key("numpad", "123", SYM_NUMPAD_WEIGHT, fn = true),
                    Key("space", "", SPLIT_SYM_LEFT_SPACE_WEIGHT),
                ),
                rightKeys = listOf(
                    Key("space", "", SPLIT_RIGHT_SPACE_WEIGHT),
                    Key("lang", langLabel, fn = true),
                    Key("ret", returnLabel, RETURN_WEIGHT, fn = true),
                ),
                leftAlign = SplitHalfAlign.STRETCH,
                rightAlign = SplitHalfAlign.STRETCH,
            ),
        )
    }

    private fun numpadRow(keys: List<Key>): KeyRow = KeyRow(
        keys = keys,
        stretch = true,
        split = SplitRowSpec(
            leftKeys = emptyList(),
            rightKeys = keys,
            rightAlign = SplitHalfAlign.STRETCH,
        ),
    )

    private fun bottom(
        symbolLabel: String,
        zh: Boolean,
        returnLabel: String,
        variant: BottomRowVariant = BottomRowVariant.DEFAULT,
    ): KeyRow {
        val langLabel = if (zh) "中" else "英"
        if (!zh && variant != BottomRowVariant.DEFAULT) {
            val auxCode = if (variant == BottomRowVariant.EMAIL) "@" else "/"
            return KeyRow(
                keys = listOf(
                    Key("sym", symbolLabel, FN_WEIGHT, fn = true),
                    Key(auxCode),
                    Key("space", "", AUX_SPACE_WEIGHT),
                    Key(".com", ".com", COM_WEIGHT),
                    Key("lang", langLabel, fn = true),
                    Key("ret", returnLabel, RETURN_WEIGHT, fn = true),
                ),
                split = SplitRowSpec(
                    leftKeys = listOf(
                        Key("sym", symbolLabel, FN_WEIGHT, fn = true),
                        Key(auxCode),
                        Key("space", "", SPLIT_LEFT_SPACE_WEIGHT),
                    ),
                    rightKeys = listOf(
                        Key("space", "", SPLIT_RIGHT_AUX_SPACE_WEIGHT),
                        Key(".com", ".com", SPLIT_COM_WEIGHT),
                        Key("lang", langLabel, fn = true),
                        Key("ret", returnLabel, RETURN_WEIGHT, fn = true),
                    ),
                    leftAlign = SplitHalfAlign.STRETCH,
                    rightAlign = SplitHalfAlign.STRETCH,
                ),
            )
        }
        val commaLabel = if (zh) "，" else ","
        return KeyRow(
            keys = listOf(
                Key("sym", symbolLabel, FN_WEIGHT, fn = true),
                Key("，", commaLabel),
                Key("space", "", 4.2f),
                Key("lang", langLabel, fn = true),
                Key("ret", returnLabel, RETURN_WEIGHT, fn = true),
            ),
            split = SplitRowSpec(
                leftKeys = listOf(
                    Key("sym", symbolLabel, FN_WEIGHT, fn = true),
                    Key("，", commaLabel),
                    Key("space", "", SPLIT_LEFT_SPACE_WEIGHT),
                ),
                rightKeys = listOf(
                    Key("space", "", SPLIT_RIGHT_SPACE_WEIGHT),
                    Key("lang", langLabel, fn = true),
                    Key("ret", returnLabel, RETURN_WEIGHT, fn = true),
                ),
                leftAlign = SplitHalfAlign.STRETCH,
                rightAlign = SplitHalfAlign.STRETCH,
            ),
        )
    }

    private data class LettersCacheKey(
        val zh: Boolean,
        val returnLabel: String,
        val bottomRowVariant: BottomRowVariant,
    )

    private data class SymbolsCacheKey(
        val zh: Boolean,
        val returnLabel: String,
        val page: Int,
    )

    private data class NumpadCacheKey(
        val variant: NumpadVariant,
        val zh: Boolean,
        val returnLabel: String,
    )

    private val lettersCache = ConcurrentHashMap<LettersCacheKey, List<KeyRow>>()
    private val symbolsCache = ConcurrentHashMap<SymbolsCacheKey, List<KeyRow>>()
    private val numpadCache = ConcurrentHashMap<NumpadCacheKey, List<KeyRow>>()

    internal fun clearCacheForTest() {
        lettersCache.clear()
        symbolsCache.clear()
        numpadCache.clear()
    }

    fun letters(
        zh: Boolean,
        returnLabel: String,
        bottomRowVariant: BottomRowVariant = BottomRowVariant.DEFAULT,
    ): List<KeyRow> {
        val key = LettersCacheKey(zh, returnLabel, bottomRowVariant)
        lettersCache[key]?.let {
            TelemetryRuntime.storeIfInitialized()?.recordLayoutCacheHit()
            return it
        }
        val built = buildLetters(zh, returnLabel, bottomRowVariant)
        return lettersCache.putIfAbsent(key, built) ?: built
    }

    private fun buildLetters(
        zh: Boolean,
        returnLabel: String,
        bottomRowVariant: BottomRowVariant,
    ): List<KeyRow> = listOf(
        KeyRow(
            keys = letters("qwertyuiop"),
            split = SplitRowSpec(
                leftKeys = letters("qwert"),
                rightKeys = letters("yuiop"),
                leftAlign = SplitHalfAlign.OUTER,
                rightAlign = SplitHalfAlign.OUTER,
            ),
        ),
        KeyRow(
            keys = letters("asdfghjkl"),
            stretch = false,
            split = SplitRowSpec(
                leftKeys = letters("asdfg"),
                rightKeys = letters("hjkl"),
                leftAlign = SplitHalfAlign.INNER,
                rightAlign = SplitHalfAlign.QWERTY_ROW2_RIGHT,
            ),
        ),
        KeyRow(
            keys = listOf(Key("shift", "", FN_WEIGHT, fn = true)) +
                letters("zxcvbnm") +
                Key("del", "", FN_WEIGHT, fn = true),
            split = SplitRowSpec(
                leftKeys = listOf(Key("shift", "", FN_WEIGHT, fn = true)) + letters("zxcv"),
                rightKeys = letters("bnm") + Key("del", "", SPLIT_DEL_WEIGHT, fn = true),
                leftAlign = SplitHalfAlign.OUTER,
                rightAlign = SplitHalfAlign.OUTER,
            ),
        ),
        bottom("123", zh, returnLabel, bottomRowVariant),
    )

    fun symbols(zh: Boolean, returnLabel: String, page: Int = 0): List<KeyRow> {
        val normalizedPage = if (page == 1) 1 else 0
        val key = SymbolsCacheKey(zh, returnLabel, normalizedPage)
        symbolsCache[key]?.let {
            TelemetryRuntime.storeIfInitialized()?.recordLayoutCacheHit()
            return it
        }
        val built = if (normalizedPage == 1) symbolsPage2(zh, returnLabel) else symbolsPage1(zh, returnLabel)
        return symbolsCache.putIfAbsent(key, built) ?: built
    }

    private fun symbolsPage1(zh: Boolean, returnLabel: String): List<KeyRow> {
        val row3Left = if (zh) "。，、" else ".,?"
        val row3Right = if (zh) "？！." else "!'\""
        return listOf(
            KeyRow(
                keys = letters("1234567890"),
                split = SplitRowSpec(
                    leftKeys = letters("12345"),
                    rightKeys = letters("67890"),
                    leftAlign = SplitHalfAlign.OUTER,
                    rightAlign = SplitHalfAlign.OUTER,
                ),
            ),
            KeyRow(
                keys = letters("-/:;()¥@“”"),
                split = SplitRowSpec(
                    leftKeys = letters("-/:;("),
                    rightKeys = letters(")¥@“”"),
                    leftAlign = SplitHalfAlign.OUTER,
                    rightAlign = SplitHalfAlign.OUTER,
                ),
            ),
            KeyRow(
                keys = listOf(Key("sym_page", "1/2", FN_WEIGHT, fn = true)) +
                    letters(row3Left + row3Right) +
                    Key("del", "", FN_WEIGHT, fn = true),
                split = SplitRowSpec(
                    leftKeys = listOf(Key("sym_page", "1/2", FN_WEIGHT, fn = true)) + letters(row3Left),
                    rightKeys = letters(row3Right) + Key("del", "", SPLIT_DEL_WEIGHT, fn = true),
                    leftAlign = SplitHalfAlign.OUTER,
                    rightAlign = SplitHalfAlign.OUTER,
                ),
            ),
            symbolBottom(zh, returnLabel),
        )
    }

    private fun symbolsPage2(zh: Boolean, returnLabel: String): List<KeyRow> {
        if (zh) {
            val row1 = "【】《》#%^*+="
            val row2 = "_\\|~「」『』&￥"
            val row3Left = listOf(Key("……"), Key("——"), Key("·"), Key("$"))
            val row3Right = listOf(Key("`"), Key("‘"), Key("’"))
            return listOf(
                KeyRow(
                    keys = letters(row1),
                    split = SplitRowSpec(
                        leftKeys = letters(row1.substring(0, 5)),
                        rightKeys = letters(row1.substring(5)),
                        leftAlign = SplitHalfAlign.OUTER,
                        rightAlign = SplitHalfAlign.OUTER,
                    ),
                ),
                KeyRow(
                    keys = letters(row2),
                    split = SplitRowSpec(
                        leftKeys = letters(row2.substring(0, 5)),
                        rightKeys = letters(row2.substring(5)),
                        leftAlign = SplitHalfAlign.OUTER,
                        rightAlign = SplitHalfAlign.OUTER,
                    ),
                ),
                KeyRow(
                    keys = listOf(Key("sym_page", "2/2", FN_WEIGHT, fn = true)) +
                        row3Left +
                        row3Right +
                        Key("del", "", FN_WEIGHT, fn = true),
                    split = SplitRowSpec(
                        leftKeys = listOf(Key("sym_page", "2/2", FN_WEIGHT, fn = true)) + row3Left,
                        rightKeys = row3Right + Key("del", "", SPLIT_DEL_WEIGHT, fn = true),
                        leftAlign = SplitHalfAlign.OUTER,
                        rightAlign = SplitHalfAlign.OUTER,
                    ),
                ),
                symbolBottom(zh = true, returnLabel = returnLabel),
            )
        }
        val row1 = "[]{}#%^*+="
        val row2 = "_\\|~<>&$@`"
        val row3Left = ".,?"
        val row3Right = "!'\""
        return listOf(
            KeyRow(
                keys = letters(row1),
                split = SplitRowSpec(
                    leftKeys = letters(row1.substring(0, 5)),
                    rightKeys = letters(row1.substring(5)),
                    leftAlign = SplitHalfAlign.OUTER,
                    rightAlign = SplitHalfAlign.OUTER,
                ),
            ),
            KeyRow(
                keys = letters(row2),
                split = SplitRowSpec(
                    leftKeys = letters(row2.substring(0, 5)),
                    rightKeys = letters(row2.substring(5)),
                    leftAlign = SplitHalfAlign.OUTER,
                    rightAlign = SplitHalfAlign.OUTER,
                ),
            ),
            KeyRow(
                keys = listOf(Key("sym_page", "2/2", FN_WEIGHT, fn = true)) +
                    letters(row3Left + row3Right) +
                    Key("del", "", FN_WEIGHT, fn = true),
                split = SplitRowSpec(
                    leftKeys = listOf(Key("sym_page", "2/2", FN_WEIGHT, fn = true)) + letters(row3Left),
                    rightKeys = letters(row3Right) + Key("del", "", SPLIT_DEL_WEIGHT, fn = true),
                    leftAlign = SplitHalfAlign.OUTER,
                    rightAlign = SplitHalfAlign.OUTER,
                ),
            ),
            symbolBottom(zh = false, returnLabel = returnLabel),
        )
    }

    fun numpad(
        variant: NumpadVariant = NumpadVariant.NUMBER,
        zh: Boolean = true,
        returnLabel: String = "完成",
    ): List<KeyRow> {
        val key = NumpadCacheKey(variant, zh, returnLabel)
        numpadCache[key]?.let {
            TelemetryRuntime.storeIfInitialized()?.recordLayoutCacheHit()
            return it
        }
        val built = buildNumpad(variant, zh, returnLabel)
        return numpadCache.putIfAbsent(key, built) ?: built
    }

    private fun buildNumpad(
        variant: NumpadVariant,
        zh: Boolean,
        returnLabel: String,
    ): List<KeyRow> {
        val backLabel = if (zh) "返回" else "ABC"
        if (variant == NumpadVariant.PHONE) {
            val s = NUMPAD_PHONE_SIDE_WEIGHT
            val d = NUMPAD_PHONE_DIGIT_WEIGHT
            val a = NUMPAD_PHONE_ACTION_WEIGHT
            return listOf(
                numpadRow(listOf(Key("+", "+", s, fn = true), Key("1", "1", d), Key("2", "2", d), Key("3", "3", d), Key("del", "", a, fn = true))),
                numpadRow(listOf(Key("*", "*", s, fn = true), Key("4", "4", d), Key("5", "5", d), Key("6", "6", d), Key("-", "-", a, fn = true))),
                numpadRow(listOf(Key("#", "#", s, fn = true), Key("7", "7", d), Key("8", "8", d), Key("9", "9", d), Key(",", ",", a, fn = true))),
                numpadRow(listOf(Key("numpad_back", backLabel, s, fn = true), Key("space", "", d), Key("0", "0", d), Key(".", ".", d), Key("ret", returnLabel, a, fn = true))),
            )
        }
        val d = NUMPAD_DIGIT_WEIGHT
        val a = NUMPAD_ACTION_WEIGHT
        return listOf(
            numpadRow(listOf(Key("1", "1", d), Key("2", "2", d), Key("3", "3", d), Key("del", "", a, fn = true))),
            numpadRow(listOf(Key("4", "4", d), Key("5", "5", d), Key("6", "6", d), Key("-", "-", a, fn = true))),
            numpadRow(listOf(Key("7", "7", d), Key("8", "8", d), Key("9", "9", d), Key(",", ",", a, fn = true))),
            numpadRow(listOf(Key("numpad_back", backLabel, d, fn = true), Key("0", "0", d), Key(".", ".", d), Key("ret", returnLabel, a, fn = true))),
        )
    }
}

/**
 * Maximum symmetric inward side margin (same units as [width] and [padX]) that preserves each
 * half's current width and keeps at least [SplitLayoutParams.minCenterGap] between halves.
 */
fun computeMaxSplitSideMargin(
    width: Float,
    padX: Float,
    split: SplitLayoutParams,
): Float {
    val avail = width - padX * 2f
    if (avail <= 0f) return 0f
    val maxFittingHalf = ((avail - split.minCenterGap).coerceAtLeast(0f)) * 0.5f
    val halfWidth = minOf(split.maxHalfWidth, maxFittingHalf)
    if (halfWidth <= 0f) return 0f
    return ((avail - halfWidth * 2f - split.minCenterGap) * 0.5f).coerceAtLeast(0f)
}

/** Pure split-geometry resolver computing left/right half bounds and adaptive center gap. */
fun computeSplitGeometry(
    width: Float,
    padX: Float,
    split: SplitLayoutParams,
    sideMargin: Float = split.sideMargin,
): SplitGeometry? {
    val avail = width - padX * 2f
    if (avail <= 0f) return null
    val maxFittingHalf = ((avail - split.minCenterGap).coerceAtLeast(0f)) * 0.5f
    val halfWidth = minOf(split.maxHalfWidth, maxFittingHalf)
    if (halfWidth <= 0f) return null
    val maxMargin = ((avail - halfWidth * 2f - split.minCenterGap) * 0.5f).coerceAtLeast(0f)
    val clampedMargin = if (sideMargin.isNaN()) 0f else sideMargin.coerceIn(0f, maxMargin)
    val leftStart = padX + clampedMargin
    val leftEnd = leftStart + halfWidth
    val rightEnd = width - padX - clampedMargin
    val rightStart = rightEnd - halfWidth
    return SplitGeometry(
        leftStart = leftStart,
        leftEnd = leftEnd,
        rightStart = rightStart,
        rightEnd = rightEnd,
        halfWidth = halfWidth,
        centerGap = (rightStart - leftEnd).coerceAtLeast(0f),
        sideMargin = clampedMargin,
        maxSideMargin = maxMargin,
    )
}

private fun layoutSplitHalf(
    keys: List<Key>,
    align: SplitHalfAlign,
    isLeft: Boolean,
    halfStart: Float,
    halfEnd: Float,
    unit: Float,
    gapX: Float,
    y: Float,
    rowHeight: Float,
    rowIndex: Int,
    out: MutableList<PlacedKey>,
) {
    if (keys.isEmpty()) return
    val halfWidth = halfEnd - halfStart
    val totalWeight = keys.sumOf { it.weight.toDouble() }.toFloat()
    val gaps = gapX * (keys.size - 1)
    val maxScale = ((halfWidth - gaps) / totalWeight).coerceAtLeast(0f)
    val scale = if (align == SplitHalfAlign.STRETCH) maxScale else minOf(unit, maxScale)
    val rowWidth = scale * totalWeight + gaps
    val startX = when (align) {
        SplitHalfAlign.STRETCH -> halfStart
        SplitHalfAlign.OUTER -> if (isLeft) halfStart else halfEnd - rowWidth
        SplitHalfAlign.INNER -> if (isLeft) halfEnd - rowWidth else halfStart
        SplitHalfAlign.QWERTY_ROW2_RIGHT -> {
            val inset = (scale + gapX) * 0.5f
            (halfEnd - inset - rowWidth).coerceAtLeast(halfStart)
        }
    }
    var x = startX
    for (k in keys) {
        val w = scale * k.weight
        out.add(PlacedKey(KeyRect(x, y, x + w, y + rowHeight), k, rowIndex))
        x += w + gapX
    }
}

/** Pure layout computation mapping [KeyRow] specs to pixel [PlacedKey] boxes. */
fun layoutKeyRows(
    rows: List<KeyRow>,
    width: Float,
    rowHeight: Float,
    gapX: Float,
    gapY: Float,
    padX: Float,
    padTop: Float,
    split: SplitLayoutParams? = null,
): List<PlacedKey> {
    if (width <= 0f || rows.isEmpty()) return emptyList()
    if (split != null) {
        val geom = computeSplitGeometry(width, padX, split) ?: return emptyList()
        val unit = ((geom.halfWidth - gapX * 4f) / split.baseUnits).coerceAtLeast(0f)
        val result = ArrayList<PlacedKey>(38)
        var y = padTop
        for ((rowIndex, row) in rows.withIndex()) {
            val rowSplit = row.split ?: run {
                val mid = (row.keys.size + 1) / 2
                SplitRowSpec(
                    leftKeys = row.keys.subList(0, mid),
                    rightKeys = row.keys.subList(mid, row.keys.size),
                )
            }
            layoutSplitHalf(
                keys = rowSplit.leftKeys,
                align = rowSplit.leftAlign,
                isLeft = true,
                halfStart = geom.leftStart,
                halfEnd = geom.leftEnd,
                unit = unit,
                gapX = gapX,
                y = y,
                rowHeight = rowHeight,
                rowIndex = rowIndex,
                out = result,
            )
            layoutSplitHalf(
                keys = rowSplit.rightKeys,
                align = rowSplit.rightAlign,
                isLeft = false,
                halfStart = geom.rightStart,
                halfEnd = geom.rightEnd,
                unit = unit,
                gapX = gapX,
                y = y,
                rowHeight = rowHeight,
                rowIndex = rowIndex,
                out = result,
            )
            y += rowHeight + gapY
        }
        return result
    }

    val avail = width - padX * 2f
    val unit = (avail - gapX * 9f) / 10f
    val result = ArrayList<PlacedKey>(36)
    var y = padTop
    for ((rowIndex, row) in rows.withIndex()) {
        if (row.keys.isEmpty()) {
            y += rowHeight + gapY
            continue
        }
        val total = row.keys.sumOf { it.weight.toDouble() }.toFloat()
        val gaps = gapX * (row.keys.size - 1)
        val scale = if (row.stretch) (avail - gaps) / total else unit
        var x = (width - (scale * total + gaps)) * 0.5f
        for (k in row.keys) {
            val w = scale * k.weight
            result.add(PlacedKey(KeyRect(x, y, x + w, y + rowHeight), k, rowIndex))
            x += w + gapX
        }
        y += rowHeight + gapY
    }
    return result
}

/**
 * Pure touch-to-key resolver:
 * 1. Exact containment always wins (excluding spacer `"none"`).
 * 2. Gaps snap to the key with the nearest rectangle edge (not center, so wide keys like Space stay accurate).
 * 3. Bottom-row anti-mistouch: rejects touches below bottom edge tolerance and biases the row-3/row-4 gap
 *    toward row 3 so fast typing on zxcvbnm doesn't accidentally hit Space or Lang.
 */
fun hitTestKey(
    placed: List<PlacedKey>,
    x: Float,
    y: Float,
    config: HitTestConfig,
): PlacedKey? {
    if (placed.isEmpty()) return null

    var minTop = Float.POSITIVE_INFINITY
    var maxBottom = Float.NEGATIVE_INFINITY
    var lastRowIndex = 0
    for (p in placed) {
        if (p.rect.top < minTop) minTop = p.rect.top
        if (p.rect.bottom > maxBottom) maxBottom = p.rect.bottom
        if (p.rowIndex > lastRowIndex) lastRowIndex = p.rowIndex
    }

    if (y < minTop - config.topEdgeTolerance) return null
    if (y > maxBottom + config.bottomEdgeTolerance) return null
    if (x < config.keyboardLeft - config.outerHorizontalTolerance ||
        x > config.keyboardRight + config.outerHorizontalTolerance
    ) return null

    val gapLeft = config.splitCenterGapLeft
    val gapRight = config.splitCenterGapRight
    val isSplit = gapLeft != null && gapRight != null && gapRight > gapLeft
    if (isSplit &&
        x > gapLeft!! + config.splitInnerTolerance &&
        x < gapRight!! - config.splitInnerTolerance
    ) {
        return null
    }
    val splitMidX = if (isSplit) (gapLeft!! + gapRight!!) * 0.5f else 0f

    // Pass 1: exact hit inside a valid key rect.
    for (p in placed) {
        if (p.key.code != "none" && p.rect.contains(x, y)) return p
    }

    // Pass 2: gap / margin snap to nearest valid key edge.
    var best: PlacedKey? = null
    var bestEdgeDistSq = Float.POSITIVE_INFINITY
    var bestCenterDistSq = Float.POSITIVE_INFINITY

    for (p in placed) {
        if (p.key.code == "none") continue
        val r = p.rect

        // Bottom-row anti-mistouch: only allow bottom row to claim a narrow strip of the gap above it.
        if (p.rowIndex == lastRowIndex && y < r.top && (r.top - y) > config.bottomRowTopAllowance) {
            continue
        }

        // Split center-gap anti-mistouch: cap inward reach past each half's inner key edge.
        if (isSplit) {
            val inLeftHalf = r.centerX < splitMidX
            if (inLeftHalf && x > r.right && (x - r.right) > config.splitInnerTolerance) {
                continue
            }
            if (!inLeftHalf && x < r.left && (r.left - x) > config.splitInnerTolerance) {
                continue
            }
        }

        val dx = max(0f, max(r.left - x, x - r.right))
        val dy = max(0f, max(r.top - y, y - r.bottom))
        if (dy > config.maxVerticalGapReach) continue

        val edgeDistSq = dx * dx + dy * dy
        val cdx = x - r.centerX
        val cdy = y - r.centerY
        val centerDistSq = cdx * cdx + cdy * cdy

        if (edgeDistSq < bestEdgeDistSq ||
            (edgeDistSq == bestEdgeDistSq && centerDistSq < bestCenterDistSq)
        ) {
            bestEdgeDistSq = edgeDistSq
            bestCenterDistSq = centerDistSq
            best = p
        }
    }
    return best
}

/**
 * Pure move resolver with small hysteresis around [current] so finger roll at lift-off doesn't drift
 * across a key seam, while deliberately entering another key's visual rect switches immediately.
 */
fun resolveMovedKey(
    placed: List<PlacedKey>,
    current: PlacedKey?,
    x: Float,
    y: Float,
    config: HitTestConfig,
    hysteresis: Float,
): PlacedKey? {
    if (current != null && current.rect.containsExpanded(x, y, hysteresis)) {
        for (p in placed) {
            if (p !== current && p.key.code != "none" && p.rect.contains(x, y)) {
                return p
            }
        }
        return current
    }
    return hitTestKey(placed, x, y, config)
}
