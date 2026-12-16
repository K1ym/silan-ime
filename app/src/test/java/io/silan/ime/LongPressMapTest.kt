package io.silan.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LongPressMapTest {
    @Test
    fun allLettersHaveOptionsAndConsistentHintsInZhAndEn() {
        for (ch in 'a'..'z') {
            val code = ch.toString()
            val zhOpts = LongPressMap.optionsFor(code, zh = true)
            val enOpts = LongPressMap.optionsFor(code, zh = false)
            assertTrue("zh options missing for $code", zhOpts.isNotEmpty())
            assertTrue("en options missing for $code", enOpts.isNotEmpty())
            assertEquals(zhOpts.first(), LongPressMap.hintFor(code, zh = true))
            assertEquals(enOpts.first(), LongPressMap.hintFor(code, zh = false))
        }
    }

    @Test
    fun nonLetterKeysHaveNoLongPressOptions() {
        for (code in listOf("shift", "del", "space", "sym", "lang", "ret", "none", "，", "")) {
            assertTrue(LongPressMap.optionsFor(code, zh = true).isEmpty())
            assertTrue(LongPressMap.optionsFor(code, zh = false).isEmpty())
            assertNull(LongPressMap.hintFor(code, zh = true))
            assertNull(LongPressMap.hintFor(code, zh = false))
        }
    }

    @Test
    fun zhAndEnModesDifferForLocalizedSymbolsAndCurrency() {
        // Digits remain the primary hint on top row in both modes.
        val topRow = "qwertyuiop"
        val digits = "1234567890"
        topRow.forEachIndexed { idx, ch ->
            assertEquals(digits[idx].toString(), LongPressMap.hintFor(ch.toString(), zh = true))
            assertEquals(digits[idx].toString(), LongPressMap.hintFor(ch.toString(), zh = false))
        }

        // Currency prioritizes ¥ in zh and $ in en.
        assertEquals("¥", LongPressMap.hintFor("d", zh = true))
        assertEquals("$", LongPressMap.hintFor("d", zh = false))
        assertEquals(listOf("4", "¥", "$"), LongPressMap.optionsFor("r", zh = true))
        assertEquals(listOf("4", "$", "¥"), LongPressMap.optionsFor("r", zh = false))

        // Fullwidth vs halfwidth punctuation & brackets.
        assertEquals(listOf("（", "）", "【", "】"), LongPressMap.optionsFor("k", zh = true))
        assertEquals(listOf("(", ")", "[", "]"), LongPressMap.optionsFor("k", zh = false))
        assertEquals(listOf("“", "”", "「", "」"), LongPressMap.optionsFor("x", zh = true))
        assertEquals(listOf("\"", "'"), LongPressMap.optionsFor("x", zh = false))
        assertEquals(listOf("：", "；", ":"), LongPressMap.optionsFor("v", zh = true))
        assertEquals(listOf(":", ";"), LongPressMap.optionsFor("v", zh = false))
        assertEquals(listOf("？", "！", "。"), LongPressMap.optionsFor("m", zh = true))
        assertEquals(listOf("?", "!", "."), LongPressMap.optionsFor("m", zh = false))
    }

    @Test
    fun leftEdgeKeyExpandsRightwardAndStaysWithinOverlay() {
        val overlayW = 824f
        val edgeMargin = 8f
        val leftAnchor = KeyRect(left = 8f, top = 200f, right = 78f, bottom = 288f)
        val options = LongPressMap.optionsFor("q", zh = true) // ["1", "～", "·"]

        val strip = computeLongPressStrip(
            options = options,
            anchor = leftAnchor,
            overlayWidth = overlayW,
            cellWidth = 84f,
            cellHeight = 96f,
            stripPad = 8f,
            offsetY = 12f,
            edgeMargin = edgeMargin,
        )
        assertNotNull(strip)
        strip!!

        assertEquals(options, strip.options)
        assertEquals(0, strip.defaultIndex)
        assertEquals("1", strip.options[strip.defaultIndex])
        assertTrue(strip.stripRect.left >= edgeMargin)
        assertTrue(strip.stripRect.right <= overlayW - edgeMargin)
        // Alternates extend to the right of the default cell.
        assertTrue(strip.cellRects[1].centerX > strip.cellRects[0].centerX)
        assertTrue(strip.cellRects[2].centerX > strip.cellRects[1].centerX)
    }

    @Test
    fun rightEdgeKeyExpandsLeftwardAndStaysWithinOverlay() {
        val overlayW = 824f
        val edgeMargin = 8f
        val rightAnchor = KeyRect(left = 746f, top = 200f, right = 816f, bottom = 288f)
        val options = LongPressMap.optionsFor("p", zh = true) // ["0", "-", "_"]

        val strip = computeLongPressStrip(
            options = options,
            anchor = rightAnchor,
            overlayWidth = overlayW,
            cellWidth = 84f,
            cellHeight = 96f,
            stripPad = 8f,
            offsetY = 12f,
            edgeMargin = edgeMargin,
        )
        assertNotNull(strip)
        strip!!

        assertEquals(options.reversed(), strip.options)
        assertEquals(options.lastIndex, strip.defaultIndex)
        assertEquals("0", strip.options[strip.defaultIndex])
        assertTrue(strip.stripRect.left >= edgeMargin)
        assertTrue(strip.stripRect.right <= overlayW - edgeMargin)
        // Primary option is the rightmost cell; alternates extend leftward inward.
        assertTrue(strip.cellRects[strip.defaultIndex].centerX > strip.cellRects[0].centerX)
        // First and last cells sit symmetrically inside the strip padding.
        assertEquals(8f, strip.cellRects.first().left - strip.stripRect.left, 0.01f)
        assertEquals(8f, strip.stripRect.right - strip.cellRects.last().right, 0.01f)
        assertEquals(8f, strip.cellRects.first().top - strip.stripRect.top, 0.01f)
        assertEquals(8f, strip.stripRect.bottom - strip.cellRects.first().bottom, 0.01f)
    }

    @Test
    fun stripDirectionThresholdAtSixtyPercentOverlayWidth() {
        val overlayW = 1000f
        val options = listOf("a", "b", "c")

        val atBoundary = KeyRect(560f, 200f, 640f, 280f) // centerX = 600 == 0.6 * 1000 -> left-to-right
        val justRight = KeyRect(562f, 200f, 642f, 280f) // centerX = 602 > 0.6 * 1000 -> right-to-left

        val leftLayout = computeLongPressStrip(options, atBoundary, overlayW, 80f, 90f, 8f, 12f, 8f)!!
        val rightLayout = computeLongPressStrip(options, justRight, overlayW, 80f, 90f, 8f, 12f, 8f)!!

        assertEquals(0, leftLayout.defaultIndex)
        assertEquals(listOf("a", "b", "c"), leftLayout.options)

        assertEquals(2, rightLayout.defaultIndex)
        assertEquals(listOf("c", "b", "a"), rightLayout.options)
    }

    @Test
    fun stripRejectsEmptyInputsAndSelectsClampedIndices() {
        val anchor = KeyRect(300f, 200f, 380f, 280f)
        assertNull(computeLongPressStrip(emptyList(), anchor, 800f, 80f, 90f, 8f, 12f, 8f))
        assertNull(computeLongPressStrip(listOf("1"), anchor, 0f, 80f, 90f, 8f, 12f, 8f))

        val layout = computeLongPressStrip(listOf("（", "）", "【", "】"), anchor, 800f, 80f, 90f, 8f, 12f, 8f)!!
        assertEquals(0, selectLongPressIndex(layout, layout.stripRect.left - 100f))
        assertEquals(3, selectLongPressIndex(layout, layout.stripRect.right + 100f))
        layout.cellRects.forEachIndexed { idx, cell ->
            assertEquals(idx, selectLongPressIndex(layout, cell.centerX))
        }
    }

    @Test
    fun splitTabletLongPressStripsExpandInwardWithoutClippingOnBothHalves() {
        val density = 2f
        val overlayW = 1280f * density
        val spec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true)
        val split = spec.split!!
        val placed = layoutKeyRows(
            rows = Layouts.letters(zh = true, returnLabel = "换行"),
            width = overlayW,
            rowHeight = spec.rowHeightDp * density,
            gapX = spec.gapXDp * density,
            gapY = spec.gapYDp * density,
            padX = spec.padXDp * density,
            padTop = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP + spec.candidateBarHeightDp + spec.padTopDp) * density,
            split = SplitLayoutParams(
                maxHalfWidth = split.maxHalfWidthDp * density,
                minCenterGap = split.minCenterGapDp * density,
                baseUnits = split.baseUnits,
            ),
        )
        val cellW = FeelDimens.LONG_PRESS_ITEM_WIDTH_DP * density
        val cellH = FeelDimens.LONG_PRESS_ITEM_HEIGHT_DP * density
        val stripPad = FeelDimens.LONG_PRESS_STRIP_PAD_DP * density
        val offsetY = FeelDimens.LONG_PRESS_STRIP_OFFSET_Y_DP * density
        val edgeMargin = FeelDimens.PREVIEW_EDGE_MARGIN_DP * density

        // Left half keys expand rightward into the board/center gap and stay in bounds.
        for (code in listOf("q", "g", "z")) {
            val anchor = placed.first { it.key.code == code }.rect
            val opts = LongPressMap.optionsFor(code, zh = true)
            val strip = computeLongPressStrip(opts, anchor, overlayW, cellW, cellH, stripPad, offsetY, edgeMargin)!!
            assertEquals(0, strip.defaultIndex)
            assertTrue("$code left edge", strip.stripRect.left >= edgeMargin)
            assertTrue("$code right edge", strip.stripRect.right <= overlayW - edgeMargin)
            assertTrue("$code top edge", strip.stripRect.top >= edgeMargin)
        }

        // Right half keys expand leftward into the center gap and stay in bounds.
        for (code in listOf("y", "k", "p")) {
            val anchor = placed.first { it.key.code == code }.rect
            val opts = LongPressMap.optionsFor(code, zh = true)
            val strip = computeLongPressStrip(opts, anchor, overlayW, cellW, cellH, stripPad, offsetY, edgeMargin)!!
            assertEquals(opts.lastIndex, strip.defaultIndex)
            assertTrue("$code left edge", strip.stripRect.left >= edgeMargin)
            assertTrue("$code right edge", strip.stripRect.right <= overlayW - edgeMargin)
            assertTrue("$code top edge", strip.stripRect.top >= edgeMargin)
        }
    }
}
