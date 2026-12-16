package io.silan.ime

import kotlin.math.ceil

/** Pure geometry cell for one candidate inside the expanded candidate grid. */
data class CandidateGridCell(
    val candidateIndex: Int,
    val text: String,
    val span: Int,
    val left: Float,
    val right: Float,
) {
    val width: Float get() = right - left
}

data class CandidateGridRow(
    val rowIndex: Int,
    val cells: List<CandidateGridCell>,
)

data class CandidateGridLayoutResult(
    val baseColumns: Int,
    val rows: List<CandidateGridRow>,
)

/** Determines the base column count from available grid width (dp). */
fun resolveCandidateGridColumns(availableWidthDp: Float): Int {
    if (availableWidthDp <= 0f) return FeelDimens.CANDIDATE_GRID_MIN_COLS
    return (availableWidthDp / FeelDimens.CANDIDATE_GRID_TARGET_COL_WIDTH_DP)
        .toInt()
        .coerceIn(FeelDimens.CANDIDATE_GRID_MIN_COLS, FeelDimens.CANDIDATE_GRID_MAX_COLS)
}

/** Chooses a comfortable touch row height (dp) matching the active responsive layout spec. */
fun resolveCandidateGridRowHeightDp(spec: KeyboardLayoutSpec): Float = when {
    spec.rowHeightDp <= FeelDimens.PHONE_LANDSCAPE_ROW_HEIGHT_DP -> FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_LANDSCAPE_DP
    spec.rowHeightDp >= FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP -> FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_TABLET_DP
    else -> FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_PHONE_DP
}

/**
 * Packs candidates into adaptive-width rows: short words share [baseColumns] columns, while
 * longer phrases span multiple columns. Wrapped rows stretch proportionally edge-to-edge so there
 * are no ragged right margins; an incomplete final row keeps natural column widths.
 */
fun layoutCandidateGrid(
    candidates: List<String>,
    textWidths: List<Float>,
    availableWidth: Float,
    baseColumns: Int,
    cellPadX: Float,
): CandidateGridLayoutResult {
    val cols = baseColumns.coerceAtLeast(1)
    if (candidates.isEmpty() || availableWidth <= 0f) {
        return CandidateGridLayoutResult(cols, emptyList())
    }

    val colWidth = availableWidth / cols
    val rows = ArrayList<CandidateGridRow>()

    data class Pending(val index: Int, val text: String, val span: Int)
    val pending = ArrayList<Pending>(cols)
    var pendingSpan = 0

    fun flushRow(stretchToWidth: Boolean) {
        if (pending.isEmpty()) return
        val cells = ArrayList<CandidateGridCell>(pending.size)
        var x = 0f
        val unitWidth = if (stretchToWidth) availableWidth / pendingSpan else colWidth
        for (i in pending.indices) {
            val item = pending[i]
            val right = if (stretchToWidth && i == pending.lastIndex) {
                availableWidth
            } else {
                x + unitWidth * item.span
            }
            cells.add(CandidateGridCell(item.index, item.text, item.span, x, right))
            x = right
        }
        rows.add(CandidateGridRow(rows.size, cells))
        pending.clear()
        pendingSpan = 0
    }

    for (i in candidates.indices) {
        val textW = textWidths.getOrElse(i) { 0f }.coerceAtLeast(0f)
        val needed = textW + cellPadX * 2f
        val span = ceil(needed / colWidth).toInt().coerceIn(1, cols)
        if (pending.isNotEmpty() && pendingSpan + span > cols) {
            flushRow(stretchToWidth = true)
        }
        pending.add(Pending(i, candidates[i], span))
        pendingSpan += span
    }
    if (pending.isNotEmpty()) {
        flushRow(stretchToWidth = pendingSpan >= cols)
    }

    return CandidateGridLayoutResult(cols, rows)
}

/** Maps a touch coordinate inside the grid content to its candidate index, or null if out of bounds. */
fun hitTestCandidateGrid(
    rows: List<CandidateGridRow>,
    x: Float,
    y: Float,
    rowHeight: Float,
): Int? {
    if (rows.isEmpty() || rowHeight <= 0f || y < 0f || x < 0f) return null
    val rowIdx = (y / rowHeight).toInt()
    val row = rows.getOrNull(rowIdx) ?: return null
    for (cell in row.cells) {
        if (x >= cell.left && x < cell.right) return cell.candidateIndex
    }
    return null
}

/** Narrow paging interface over Rime's page-oriented candidate API so paging logic stays JVM-testable. */
interface CandidatePageSource {
    fun currentCandidates(): Array<String>
    fun changePage(backward: Boolean): Boolean
    fun selectCandidateOnCurrentPage(index: Int): Boolean
}

/**
 * Tracks multi-page candidate batches fetched via [CandidatePageSource.changePage] and rewinds
 * back to the target page before calling [CandidatePageSource.selectCandidateOnCurrentPage] or
 * back to page 0 when collapsing the grid without a selection.
 */
class CandidateGridPager(
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val maxPages: Int = DEFAULT_MAX_PAGES,
) {
    private val pages = ArrayList<List<String>>()
    private val flat = ArrayList<String>()
    private val locations = ArrayList<Pair<Int, Int>>()
    private var currentPage = 0
    private var hasMore = false

    val candidates: List<String> get() = flat
    val canLoadMore: Boolean get() = hasMore && pages.size < maxPages
    val isActive: Boolean get() = pages.isNotEmpty()

    fun open(source: CandidatePageSource, initialPages: Int = INITIAL_PAGES): List<String> {
        clear()
        val first = source.currentCandidates().toList()
        if (first.isEmpty()) return flat
        appendPage(first)
        hasMore = first.size >= pageSize
        if (hasMore && initialPages > 1) {
            loadMore(source, initialPages - 1)
        }
        return flat
    }

    fun loadMore(source: CandidatePageSource, pagesToLoad: Int = LOAD_MORE_PAGES): Boolean {
        if (!canLoadMore || pagesToLoad <= 0) return false
        while (currentPage < pages.lastIndex) {
            if (!source.changePage(backward = false)) {
                hasMore = false
                return false
            }
            currentPage++
        }
        var added = false
        var remaining = pagesToLoad
        while (remaining > 0 && canLoadMore) {
            if (!source.changePage(backward = false)) {
                hasMore = false
                break
            }
            currentPage++
            val next = source.currentCandidates().toList()
            if (next.isEmpty()) {
                if (source.changePage(backward = true)) currentPage--
                hasMore = false
                break
            }
            appendPage(next)
            if (next.size < pageSize) hasMore = false
            added = true
            remaining--
        }
        return added
    }

    fun select(source: CandidatePageSource, globalIndex: Int): Boolean {
        val (targetPage, indexInPage) = locations.getOrNull(globalIndex) ?: return false
        while (currentPage > targetPage) {
            if (!source.changePage(backward = true)) return false
            currentPage--
        }
        while (currentPage < targetPage) {
            if (!source.changePage(backward = false)) return false
            currentPage++
        }
        val ok = source.selectCandidateOnCurrentPage(indexInPage)
        clear()
        return ok
    }

    fun close(source: CandidatePageSource) {
        while (currentPage > 0) {
            if (!source.changePage(backward = true)) break
            currentPage--
        }
        clear()
    }

    fun clear() {
        pages.clear()
        flat.clear()
        locations.clear()
        currentPage = 0
        hasMore = false
    }

    private fun appendPage(page: List<String>) {
        val pageIndex = pages.size
        pages.add(page)
        for (i in page.indices) {
            flat.add(page[i])
            locations.add(pageIndex to i)
        }
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 9
        const val DEFAULT_MAX_PAGES = 50
        const val INITIAL_PAGES = 4
        const val LOAD_MORE_PAGES = 3
    }
}
