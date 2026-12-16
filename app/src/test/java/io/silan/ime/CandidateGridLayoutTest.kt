package io.silan.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateGridLayoutTest {
    @Test
    fun columnCountAdaptsAcrossFormFactorsAndClampsBounds() {
        assertEquals(4, resolveCandidateGridColumns(0f))
        assertEquals(4, resolveCandidateGridColumns(360f))
        assertEquals(5, resolveCandidateGridColumns(412f))
        assertEquals(8, resolveCandidateGridColumns(680f))
        assertEquals(9, resolveCandidateGridColumns(800f))
        assertEquals(12, resolveCandidateGridColumns(1280f))
        assertEquals(12, resolveCandidateGridColumns(2000f))
    }

    @Test
    fun rowHeightAdaptsToFormFactorSpec() {
        val phonePort = resolveKeyboardLayoutSpec(412, isLandscape = false)
        val phoneLand = resolveKeyboardLayoutSpec(412, isLandscape = true)
        val tabletPort = resolveKeyboardLayoutSpec(800, isLandscape = false)
        val tabletLand = resolveKeyboardLayoutSpec(800, isLandscape = true)

        assertEquals(FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_PHONE_DP, resolveCandidateGridRowHeightDp(phonePort), 0f)
        assertEquals(FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_LANDSCAPE_DP, resolveCandidateGridRowHeightDp(phoneLand), 0f)
        assertEquals(FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_TABLET_DP, resolveCandidateGridRowHeightDp(tabletPort), 0f)
        assertEquals(FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_TABLET_DP, resolveCandidateGridRowHeightDp(tabletLand), 0f)
    }

    @Test
    fun shortWordsPackFullColumnsAndLongWordsSpanProportionally() {
        // 412dp phone -> 5 columns (~82.4dp per col), 11dp pad on each side -> 60.4dp text fits 1 col.
        val candidates = listOf(
            "你好", // 35dp -> span 1
            "拟好", // 35dp -> span 1
            "尼好", // 35dp -> span 1
            "泥好", // 35dp -> span 1
            "你", // 17.5dp -> span 1  (row 0 complete: 5 cols)
            "人工智能", // 70dp -> needed 92dp -> span 2
            "拟", // 17.5dp -> span 1
            "今天天气真好", // 105dp -> needed 127dp -> span 2 (row 1 complete: 2+1+2 = 5)
            "周四下午开会讨论方案", // 175dp -> needed 197dp -> span 3
            "尼", // 17.5dp -> span 1 (row 2 tail: 3+1 = 4 < 5 -> natural widths)
        )
        val widths = listOf(35f, 35f, 35f, 35f, 17.5f, 70f, 17.5f, 105f, 175f, 17.5f)
        val result = layoutCandidateGrid(
            candidates = candidates,
            textWidths = widths,
            availableWidth = 412f,
            baseColumns = 5,
            cellPadX = 11f,
        )

        assertEquals(5, result.baseColumns)
        assertEquals(3, result.rows.size)

        // Row 0: 5 equal single-column cells spanning 0..412
        val row0 = result.rows[0]
        assertEquals(5, row0.cells.size)
        assertEquals(0f, row0.cells.first().left, 0.01f)
        assertEquals(412f, row0.cells.last().right, 0.01f)
        for (cell in row0.cells) {
            assertEquals(1, cell.span)
            assertEquals(82.4f, cell.width, 0.01f)
        }

        // Row 1: spans [2, 1, 2] fill 0..412 seamlessly
        val row1 = result.rows[1]
        assertEquals(listOf(2, 1, 2), row1.cells.map { it.span })
        assertEquals(0f, row1.cells.first().left, 0.01f)
        assertEquals(412f, row1.cells.last().right, 0.01f)
        assertEquals(row1.cells[0].right, row1.cells[1].left, 0.001f)
        assertEquals(row1.cells[1].right, row1.cells[2].left, 0.001f)

        // Row 2 (incomplete tail): spans [3, 1] keep natural widths without stretching to 412
        val row2 = result.rows[2]
        assertEquals(listOf(3, 1), row2.cells.map { it.span })
        assertEquals(82.4f * 3f, row2.cells[0].width, 0.01f)
        assertEquals(82.4f, row2.cells[1].width, 0.01f)
        assertTrue(row2.cells.last().right < 412f)
    }

    @Test
    fun wrappedIncompleteRowStretchesEdgeToEdgeAndHugeWordClampsToFullRow() {
        // Row 0 has spans [2, 2] = 4, next word needs span 2 (4+2 > 5) -> row 0 wraps & stretches!
        // Next word is ultra-wide -> clamps to span 5 (full row).
        val candidates = listOf("人工智能", "机器学习", "这是一句非常非常长的候选文本超过整行宽度")
        val widths = listOf(70f, 70f, 500f)
        val result = layoutCandidateGrid(
            candidates = candidates,
            textWidths = widths,
            availableWidth = 412f,
            baseColumns = 5,
            cellPadX = 11f,
        )

        assertEquals(2, result.rows.size)
        val row0 = result.rows[0]
        assertEquals(2, row0.cells.size)
        assertEquals(0f, row0.cells[0].left, 0.01f)
        assertEquals(206f, row0.cells[0].right, 0.01f)
        assertEquals(206f, row0.cells[1].left, 0.01f)
        assertEquals(412f, row0.cells[1].right, 0.01f)

        val row1 = result.rows[1]
        assertEquals(1, row1.cells.size)
        assertEquals(5, row1.cells[0].span)
        assertEquals(0f, row1.cells[0].left, 0.01f)
        assertEquals(412f, row1.cells[0].right, 0.01f)
    }

    @Test
    fun hitTestMapsCoordinatesToCandidateIndicesAndRejectsOutOfBounds() {
        val result = layoutCandidateGrid(
            candidates = listOf("你好", "拟好", "尼好", "泥好", "你", "人工智能"),
            textWidths = listOf(35f, 35f, 35f, 35f, 17.5f, 70f),
            availableWidth = 412f,
            baseColumns = 5,
            cellPadX = 11f,
        )
        val rowH = 46f

        for (row in result.rows) {
            val cy = row.rowIndex * rowH + rowH * 0.5f
            for (cell in row.cells) {
                val cx = (cell.left + cell.right) * 0.5f
                assertEquals(cell.candidateIndex, hitTestCandidateGrid(result.rows, cx, cy, rowH))
            }
        }
        // Empty space to the right of tail row returns null.
        assertNull(hitTestCandidateGrid(result.rows, 400f, rowH * 1.5f, rowH))
        assertNull(hitTestCandidateGrid(result.rows, 10f, -1f, rowH))
        assertNull(hitTestCandidateGrid(result.rows, -1f, 10f, rowH))
        assertNull(hitTestCandidateGrid(result.rows, 10f, rowH * 5f, rowH))
    }

    @Test
    fun emptyOrZeroWidthLayoutReturnsNoRows() {
        assertTrue(layoutCandidateGrid(emptyList(), emptyList(), 412f, 5, 11f).rows.isEmpty())
        assertTrue(layoutCandidateGrid(listOf("你好"), listOf(35f), 0f, 5, 11f).rows.isEmpty())
    }

    private class FakePageSource(
        private val pages: List<List<String>>,
    ) : CandidatePageSource {
        var pageIndex = 0
            private set
        var selectedPage: Int? = null
            private set
        var selectedIndexInPage: Int? = null
            private set

        override fun currentCandidates(): Array<String> =
            pages.getOrNull(pageIndex)?.toTypedArray() ?: emptyArray()

        override fun changePage(backward: Boolean): Boolean {
            val next = if (backward) pageIndex - 1 else pageIndex + 1
            if (next !in pages.indices) return false
            pageIndex = next
            return true
        }

        override fun selectCandidateOnCurrentPage(index: Int): Boolean {
            val page = pages.getOrNull(pageIndex) ?: return false
            if (index !in page.indices) return false
            selectedPage = pageIndex
            selectedIndexInPage = index
            return true
        }
    }

    @Test
    fun pagerLoadsMultiplePagesAndRewindsToExactPageOnSelect() {
        val pages = (0 until 5).map { p ->
            val size = if (p == 4) 4 else 9
            (0 until size).map { i -> "w_${p}_$i" }
        }
        val source = FakePageSource(pages)
        val pager = CandidateGridPager(pageSize = 9)

        val initial = pager.open(source, initialPages = 3)
        assertEquals(27, initial.size)
        assertEquals("w_0_0", initial.first())
        assertEquals("w_2_8", initial.last())
        assertEquals(2, source.pageIndex)
        assertTrue(pager.canLoadMore)

        // Load remaining 2 pages (last page has 4 < 9 items -> reaches end).
        assertTrue(pager.loadMore(source, pagesToLoad = 3))
        assertEquals(40, pager.candidates.size)
        assertEquals(4, source.pageIndex)
        assertFalse(pager.canLoadMore)
        assertFalse(pager.loadMore(source, pagesToLoad = 2))

        // Select item from page 1, index 5 (global index 9 + 5 = 14) -> rewinds from page 4 to page 1.
        assertTrue(pager.select(source, globalIndex = 14))
        assertEquals(1, source.selectedPage)
        assertEquals(5, source.selectedIndexInPage)
        assertFalse(pager.isActive)
    }

    @Test
    fun pagerCloseRewindsRimeBackToFirstPage() {
        val pages = (0 until 4).map { p -> (0 until 9).map { i -> "p${p}_$i" } }
        val source = FakePageSource(pages)
        val pager = CandidateGridPager(pageSize = 9)

        pager.open(source, initialPages = 4)
        assertEquals(3, source.pageIndex)

        pager.close(source)
        assertEquals(0, source.pageIndex)
        assertFalse(pager.isActive)
        assertTrue(pager.candidates.isEmpty())
    }

    @Test
    fun pagerStopsWhenMaxPagesReached() {
        val pages = (0 until 10).map { p -> (0 until 9).map { i -> "c_${p}_$i" } }
        val source = FakePageSource(pages)
        val pager = CandidateGridPager(pageSize = 9, maxPages = 3)

        pager.open(source, initialPages = 5)
        assertEquals(27, pager.candidates.size)
        assertFalse(pager.canLoadMore)
        assertFalse(pager.loadMore(source, pagesToLoad = 2))
    }
}
