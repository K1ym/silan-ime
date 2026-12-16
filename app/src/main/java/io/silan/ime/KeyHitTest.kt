package io.silan.ime

import kotlin.math.max

data class Key(val code: String, val label: String = code, val weight: Float = 1f, val fn: Boolean = false)

/** A row either stretches edge to edge or is centered at the width of a ten-key row's keys. */
data class KeyRow(val keys: List<Key>, val stretch: Boolean = true)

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
)

object Layouts {
    private fun letters(s: String) = s.map { Key(it.toString()) }

    private fun bottom(symbolLabel: String, zh: Boolean, returnLabel: String) = KeyRow(
        listOf(
            Key("sym", symbolLabel, 1.35f, fn = true),
            Key("，", if (zh) "，" else ","),
            Key("space", "", 4.2f),
            Key("lang", if (zh) "中" else "英", fn = true),
            Key("ret", returnLabel, 1.6f, fn = true),
        ),
    )

    fun letters(zh: Boolean, returnLabel: String) = listOf(
        KeyRow(letters("qwertyuiop")),
        KeyRow(letters("asdfghjkl"), stretch = false),
        KeyRow(listOf(Key("shift", "", 1.35f, fn = true)) + letters("zxcvbnm") + Key("del", "", 1.35f, fn = true)),
        bottom("123", zh, returnLabel),
    )

    fun symbols(zh: Boolean, returnLabel: String) = listOf(
        KeyRow(letters("1234567890")),
        KeyRow("-/:;()¥@“”".map { Key(it.toString()) }),
        KeyRow(
            listOf(Key("none", "", 1.35f, fn = true)) +
                (if (zh) "。，、？！." else ".,?!'\"").map { Key(it.toString()) } +
                Key("del", "", 1.35f, fn = true),
        ),
        bottom(if (zh) "拼音" else "ABC", zh, returnLabel),
    )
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
): List<PlacedKey> {
    if (width <= 0f || rows.isEmpty()) return emptyList()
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
