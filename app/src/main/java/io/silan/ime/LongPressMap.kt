package io.silan.ime

/**
 * Pure Kotlin long-press symbol table and popup-strip geometry/selection helpers
 * (zero Android imports so it is directly JVM-unit-testable).
 */
data class LongPressStripLayout(
    val options: List<String>,
    val stripRect: KeyRect,
    val cellRects: List<KeyRect>,
    val defaultIndex: Int,
)

object LongPressMap {
    private val ZH_OPTIONS: Map<String, List<String>> = mapOf(
        // Row 1: digits + frequent companions
        "q" to listOf("1", "～", "·"),
        "w" to listOf("2", "@"),
        "e" to listOf("3", "#"),
        "r" to listOf("4", "¥", "$"),
        "t" to listOf("5", "%"),
        "y" to listOf("6", "^", "……"),
        "u" to listOf("7", "&"),
        "i" to listOf("8", "*"),
        "o" to listOf("9", "（", "）"),
        "p" to listOf("0", "-", "_"),
        // Row 2: common symbols
        "a" to listOf("@", "#"),
        "s" to listOf("#", "¥", "$"),
        "d" to listOf("¥", "$", "€"),
        "f" to listOf("_", "-", "——"),
        "g" to listOf("&", "+", "="),
        "h" to listOf("-", "——", "+"),
        "j" to listOf("+", "=", "*"),
        "k" to listOf("（", "）", "【", "】"),
        "l" to listOf("）", "（", "》", "《"),
        // Row 3: quotes & punctuation
        "z" to listOf("*", "/", "\\"),
        "x" to listOf("“", "”", "「", "」"),
        "c" to listOf("'", "‘", "’"),
        "v" to listOf("：", "；", ":"),
        "b" to listOf("；", "、", "："),
        "n" to listOf("！", "？", "…"),
        "m" to listOf("？", "！", "。"),
    )

    private val EN_OPTIONS: Map<String, List<String>> = mapOf(
        // Row 1: digits + frequent companions
        "q" to listOf("1", "~"),
        "w" to listOf("2", "@"),
        "e" to listOf("3", "#"),
        "r" to listOf("4", "$", "¥"),
        "t" to listOf("5", "%"),
        "y" to listOf("6", "^"),
        "u" to listOf("7", "&"),
        "i" to listOf("8", "*"),
        "o" to listOf("9", "(", ")"),
        "p" to listOf("0", "-", "_"),
        // Row 2: common symbols
        "a" to listOf("@", "#"),
        "s" to listOf("#", "$", "¥"),
        "d" to listOf("$", "¥", "€"),
        "f" to listOf("_", "-"),
        "g" to listOf("&", "+", "="),
        "h" to listOf("-", "+"),
        "j" to listOf("+", "=", "*"),
        "k" to listOf("(", ")", "[", "]"),
        "l" to listOf(")", "(", "}", "{"),
        // Row 3: quotes & punctuation
        "z" to listOf("*", "/", "\\"),
        "x" to listOf("\"", "'"),
        "c" to listOf("'", "`"),
        "v" to listOf(":", ";"),
        "b" to listOf(";", ":"),
        "n" to listOf("!", "?"),
        "m" to listOf("?", "!", "."),
        // Email / URL bottom row domain key
        ".com" to listOf(".cn", ".net", ".org", ".io"),
    )

    fun optionsFor(keyCode: String, zh: Boolean): List<String> =
        (if (zh) ZH_OPTIONS else EN_OPTIONS)[keyCode].orEmpty()

    fun hintFor(keyCode: String, zh: Boolean): String? =
        optionsFor(keyCode, zh).firstOrNull()
}

/**
 * Places the long-press strip directly above [anchor]. Keys on the right portion of the keyboard
 * lay options out right-to-left so the primary hint sits directly above the finger and alternates
 * extend inward where the thumb has room to slide.
 */
fun computeLongPressStrip(
    options: List<String>,
    anchor: KeyRect,
    overlayWidth: Float,
    cellWidth: Float,
    cellHeight: Float,
    stripPad: Float,
    offsetY: Float,
    edgeMargin: Float,
): LongPressStripLayout? {
    if (options.isEmpty() || overlayWidth <= 0f) return null

    val rightAligned = anchor.centerX > overlayWidth * 0.6f
    val ordered = if (rightAligned) options.asReversed() else options
    val defaultIndex = if (rightAligned) ordered.lastIndex else 0

    val stripW = ordered.size * cellWidth + stripPad * 2f
    val stripH = cellHeight + stripPad * 2f

    val desiredDefaultCenterX = stripPad + (defaultIndex + 0.5f) * cellWidth
    val maxLeft = (overlayWidth - stripW - edgeMargin).coerceAtLeast(edgeMargin)
    val left = (anchor.centerX - desiredDefaultCenterX).coerceIn(edgeMargin, maxLeft)
    val bottom = (anchor.top - offsetY).coerceAtLeast(stripH + edgeMargin)
    val top = (bottom - stripH).coerceAtLeast(edgeMargin)
    val stripRect = KeyRect(left, top, left + stripW, top + stripH)

    val cells = ArrayList<KeyRect>(ordered.size)
    var cx = left + stripPad
    val cellTop = top + stripPad
    for (i in ordered.indices) {
        cells.add(KeyRect(cx, cellTop, cx + cellWidth, cellTop + cellHeight))
        cx += cellWidth
    }

    return LongPressStripLayout(
        options = ordered,
        stripRect = stripRect,
        cellRects = cells,
        defaultIndex = defaultIndex,
    )
}

/** Resolves horizontal finger position inside [layout] to a clamped option index. */
fun selectLongPressIndex(layout: LongPressStripLayout, xInOverlay: Float): Int {
    val cells = layout.cellRects
    if (cells.isEmpty()) return 0
    if (xInOverlay <= cells.first().left) return 0
    if (xInOverlay >= cells.last().right) return cells.lastIndex
    for (i in cells.indices) {
        if (xInOverlay <= cells[i].right) return i
    }
    return cells.lastIndex
}
