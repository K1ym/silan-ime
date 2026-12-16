package io.silan.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyHitTestTest {
    private val density = 2f
    private val width = 412f * density
    private val rowH = FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP * density
    private val gapX = FeelDimens.PHONE_PORTRAIT_GAP_X_DP * density
    private val gapY = FeelDimens.PHONE_PORTRAIT_GAP_Y_DP * density
    private val padX = FeelDimens.PHONE_PORTRAIT_PAD_X_DP * density
    private val padY = FeelDimens.PHONE_PORTRAIT_PAD_TOP_DP * density
    private val hysteresis = FeelDimens.HIT_MOVE_HYSTERESIS_DP * density

    private val config = HitTestConfig(
        keyboardLeft = padX,
        keyboardRight = width - padX,
        maxVerticalGapReach = gapY,
        bottomRowTopAllowance = FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP * density,
        topEdgeTolerance = FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP * density,
        bottomEdgeTolerance = FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP * density,
        outerHorizontalTolerance = FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP * density,
    )

    private val lettersPlaced: List<PlacedKey> = layoutKeyRows(
        rows = Layouts.letters(zh = true, returnLabel = "换行"),
        width = width,
        rowHeight = rowH,
        gapX = gapX,
        gapY = gapY,
        padX = padX,
        padTop = padY,
    )

    private val symbolsPlaced: List<PlacedKey> = layoutKeyRows(
        rows = Layouts.symbols(zh = true, returnLabel = "换行"),
        width = width,
        rowHeight = rowH,
        gapX = gapX,
        gapY = gapY,
        padX = padX,
        padTop = padY,
    )

    private fun List<PlacedKey>.byCode(code: String): PlacedKey =
        first { it.key.code == code }

    @Test
    fun layoutEdgeCasesAndRow2Centering() {
        assertTrue(layoutKeyRows(emptyList(), width, rowH, gapX, gapY, padX, padY).isEmpty())
        assertTrue(layoutKeyRows(Layouts.letters(true, "换行"), 0f, rowH, gapX, gapY, padX, padY).isEmpty())

        val q = lettersPlaced.byCode("q")
        val a = lettersPlaced.byCode("a")
        val l = lettersPlaced.byCode("l")
        assertEquals(q.rect.width, a.rect.width, 0.01f)
        assertEquals(a.rect.left, width - l.rect.right, 0.01f)
    }

    @Test
    fun keyCentersHitExactKeys() {
        for (p in lettersPlaced) {
            val hit = hitTestKey(lettersPlaced, p.rect.centerX, p.rect.centerY, config)
            assertEquals("center of ${p.key.code}", p.key.code, hit?.key?.code)
        }
    }

    @Test
    fun symbolLayoutHitsValidKeysAndSkipsSpacerNone() {
        for (p in symbolsPlaced) {
            val hit = hitTestKey(symbolsPlaced, p.rect.centerX, p.rect.centerY, config)
            if (p.key.code == "none") {
                assertNotEquals("none", hit?.key?.code)
            } else {
                assertEquals("symbol center of ${p.key.code}", p.key.code, hit?.key?.code)
            }
        }
    }

    @Test
    fun horizontalGapSnapsToNearestKey() {
        val q = lettersPlaced.byCode("q")
        val w = lettersPlaced.byCode("w")
        assertTrue("gap between q and w should be positive", w.rect.left > q.rect.right)

        val nearQ = hitTestKey(lettersPlaced, q.rect.right + 1f, q.rect.centerY, config)
        val nearW = hitTestKey(lettersPlaced, w.rect.left - 1f, w.rect.centerY, config)
        assertEquals("q", nearQ?.key?.code)
        assertEquals("w", nearW?.key?.code)
    }

    @Test
    fun verticalGapBetweenLetterRowsSnapsToCloserRow() {
        val t = lettersPlaced.byCode("t")
        val g = lettersPlaced.byCode("g")
        val x = (t.rect.centerX + g.rect.centerX) * 0.5f

        val nearTopRow = hitTestKey(lettersPlaced, x, t.rect.bottom + 2f, config)
        val nearSecondRow = hitTestKey(lettersPlaced, x, g.rect.top - 2f, config)
        assertEquals(0, nearTopRow?.rowIndex)
        assertEquals(1, nearSecondRow?.rowIndex)
    }

    @Test
    fun bottomRowAntiMistouchBiasesGapTowardRow3() {
        val b = lettersPlaced.byCode("b")
        val space = lettersPlaced.byCode("space")
        val gapTop = b.rect.bottom
        val gapBottom = space.rect.top
        assertEquals(gapY, gapBottom - gapTop, 0.01f)

        // Closer to space than to b, yet outside bottomRowTopAllowance -> still snaps to row 2 (b).
        val aboveAllowanceY = gapBottom - config.bottomRowTopAllowance - 1f
        val hitUpperGap = hitTestKey(lettersPlaced, b.rect.centerX, aboveAllowanceY, config)
        assertEquals("b", hitUpperGap?.key?.code)

        // Inside bottomRowTopAllowance just above space -> snaps to space.
        val insideAllowanceY = gapBottom - config.bottomRowTopAllowance * 0.5f
        val hitLowerGap = hitTestKey(lettersPlaced, b.rect.centerX, insideAllowanceY, config)
        assertEquals("space", hitLowerGap?.key?.code)
    }

    @Test
    fun topAndBottomEdgeTolerances() {
        val t = lettersPlaced.byCode("t")
        val space = lettersPlaced.byCode("space")

        val withinTop = hitTestKey(lettersPlaced, t.rect.centerX, t.rect.top - config.topEdgeTolerance + 0.5f, config)
        val beyondTop = hitTestKey(lettersPlaced, t.rect.centerX, t.rect.top - config.topEdgeTolerance - 0.5f, config)
        assertEquals("t", withinTop?.key?.code)
        assertNull(beyondTop)

        val withinBottom = hitTestKey(lettersPlaced, space.rect.centerX, space.rect.bottom + config.bottomEdgeTolerance - 0.5f, config)
        val beyondBottom = hitTestKey(lettersPlaced, space.rect.centerX, space.rect.bottom + config.bottomEdgeTolerance + 0.5f, config)
        assertEquals("space", withinBottom?.key?.code)
        assertNull(beyondBottom)
    }

    @Test
    fun outerHorizontalToleranceAndRow2InsetMargins() {
        val q = lettersPlaced.byCode("q")
        val p = lettersPlaced.byCode("p")
        val a = lettersPlaced.byCode("a")
        val l = lettersPlaced.byCode("l")
        val shift = lettersPlaced.byCode("shift")
        val del = lettersPlaced.byCode("del")

        val leftInside = config.keyboardLeft - config.outerHorizontalTolerance + 0.5f
        val leftOutside = config.keyboardLeft - config.outerHorizontalTolerance - 0.5f
        assertEquals("q", hitTestKey(lettersPlaced, leftInside, q.rect.centerY, config)?.key?.code)
        assertEquals("a", hitTestKey(lettersPlaced, leftInside, a.rect.centerY, config)?.key?.code)
        assertEquals("shift", hitTestKey(lettersPlaced, leftInside, shift.rect.centerY, config)?.key?.code)
        assertNull(hitTestKey(lettersPlaced, leftOutside, q.rect.centerY, config))

        val rightInside = config.keyboardRight + config.outerHorizontalTolerance - 0.5f
        val rightOutside = config.keyboardRight + config.outerHorizontalTolerance + 0.5f
        assertEquals("p", hitTestKey(lettersPlaced, rightInside, p.rect.centerY, config)?.key?.code)
        assertEquals("l", hitTestKey(lettersPlaced, rightInside, l.rect.centerY, config)?.key?.code)
        assertEquals("del", hitTestKey(lettersPlaced, rightInside, del.rect.centerY, config)?.key?.code)
        assertNull(hitTestKey(lettersPlaced, rightOutside, p.rect.centerY, config))

        // Row 2 inset margins inside the keyboard bounds snap to a / l.
        assertEquals("a", hitTestKey(lettersPlaced, config.keyboardLeft + 1f, a.rect.centerY, config)?.key?.code)
        assertEquals("l", hitTestKey(lettersPlaced, config.keyboardRight - 1f, l.rect.centerY, config)?.key?.code)
    }

    @Test
    fun wideKeyEdgesAndAdjacentGapsUseEdgeDistance() {
        val q = lettersPlaced.byCode("q")
        val shift = lettersPlaced.byCode("shift")
        val z = lettersPlaced.byCode("z")
        val m = lettersPlaced.byCode("m")
        val del = lettersPlaced.byCode("del")
        val comma = lettersPlaced.byCode("，")
        val space = lettersPlaced.byCode("space")
        val lang = lettersPlaced.byCode("lang")

        assertTrue(shift.rect.width > q.rect.width)
        assertTrue(del.rect.width > q.rect.width)
        assertTrue(space.rect.width > q.rect.width * 3f)

        // Edges just inside each wide key hit that wide key.
        for (wide in listOf(shift, del, space)) {
            assertEquals(wide.key.code, hitTestKey(lettersPlaced, wide.rect.left + 0.5f, wide.rect.centerY, config)?.key?.code)
            assertEquals(wide.key.code, hitTestKey(lettersPlaced, wide.rect.right - 0.5f, wide.rect.centerY, config)?.key?.code)
        }

        // Gap next to wide keys snaps by nearest edge (not center, which is far away for Space).
        assertEquals("space", hitTestKey(lettersPlaced, space.rect.left - 2f, space.rect.centerY, config)?.key?.code)
        assertEquals("，", hitTestKey(lettersPlaced, comma.rect.right + 2f, comma.rect.centerY, config)?.key?.code)
        assertEquals("space", hitTestKey(lettersPlaced, space.rect.right + 2f, space.rect.centerY, config)?.key?.code)
        assertEquals("lang", hitTestKey(lettersPlaced, lang.rect.left - 2f, lang.rect.centerY, config)?.key?.code)

        assertEquals("shift", hitTestKey(lettersPlaced, shift.rect.right + 2f, shift.rect.centerY, config)?.key?.code)
        assertEquals("z", hitTestKey(lettersPlaced, z.rect.left - 2f, z.rect.centerY, config)?.key?.code)
        assertEquals("m", hitTestKey(lettersPlaced, m.rect.right + 2f, m.rect.centerY, config)?.key?.code)
        assertEquals("del", hitTestKey(lettersPlaced, del.rect.left - 2f, del.rect.centerY, config)?.key?.code)
    }

    @Test
    fun moveHysteresisHoldsInGapAndSwitchesImmediatelyIntoNeighborRect() {
        val f = lettersPlaced.byCode("f")
        val g = lettersPlaced.byCode("g")

        // Point inside gap, closer to g than f, yet still inside f's hysteresis margin (gapX=12, hysteresis=8).
        val gapNearG = f.rect.right + hysteresis - 1f
        assertTrue(gapNearG < g.rect.left)
        assertEquals("g", hitTestKey(lettersPlaced, gapNearG, f.rect.centerY, config)?.key?.code)
        assertEquals("f", resolveMovedKey(lettersPlaced, f, gapNearG, f.rect.centerY, config, hysteresis)?.key?.code)

        // Deliberately entering g's visual rect switches immediately even if hysteresis reaches across the gap.
        val largeHysteresis = gapX + 4f
        val insideG = g.rect.left + 1f
        assertEquals("g", resolveMovedKey(lettersPlaced, f, insideG, g.rect.centerY, config, largeHysteresis)?.key?.code)

        // Moving past hysteresis in the gap falls back to hitTestKey and switches to g.
        val pastHysteresisInGap = f.rect.right + hysteresis + 1f
        assertTrue(pastHysteresisInGap < g.rect.left)
        assertEquals("g", resolveMovedKey(lettersPlaced, f, pastHysteresisInGap, f.rect.centerY, config, hysteresis)?.key?.code)

        // Moving outside all tolerances and hysteresis returns null.
        val farOut = resolveMovedKey(lettersPlaced, f, -500f, f.rect.centerY, config, hysteresis)
        assertNull(farOut)
    }

    @Test
    fun moveHysteresisDoesNotSwitchIntoSpacerNone() {
        val spacerRows = listOf(
            KeyRow(
                keys = listOf(
                    Key("none", "", 1.35f, fn = true),
                    Key("。"),
                    Key("，"),
                    Key("del", "", 1.35f, fn = true),
                ),
            ),
        )
        val placedWithSpacer = layoutKeyRows(
            rows = spacerRows,
            width = width,
            rowHeight = rowH,
            gapX = gapX,
            gapY = gapY,
            padX = padX,
            padTop = padY,
        )
        val period = placedWithSpacer.byCode("。")
        val none = placedWithSpacer.byCode("none")
        val insideNoneNearPeriod = none.rect.right - 1f
        val largeHysteresis = gapX + 10f

        val moved = resolveMovedKey(placedWithSpacer, period, insideNoneNearPeriod, period.rect.centerY, config, largeHysteresis)
        assertNotNull(moved)
        assertEquals("。", moved?.key?.code)
    }

    // --- Tablet landscape split keyboard tests ---

    private val splitSpec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true)
    private val splitWidth = 1280f * density
    private val splitRowH = splitSpec.rowHeightDp * density
    private val splitGapX = splitSpec.gapXDp * density
    private val splitGapY = splitSpec.gapYDp * density
    private val splitPadX = splitSpec.padXDp * density
    private val splitPadY = splitSpec.padTopDp * density
    private val splitParams = SplitLayoutParams(
        maxHalfWidth = splitSpec.split!!.maxHalfWidthDp * density,
        minCenterGap = splitSpec.split!!.minCenterGapDp * density,
        baseUnits = splitSpec.split!!.baseUnits,
    )
    private val splitGeom = computeSplitGeometry(splitWidth, splitPadX, splitParams)!!
    private val splitConfig = HitTestConfig(
        keyboardLeft = splitPadX,
        keyboardRight = splitWidth - splitPadX,
        maxVerticalGapReach = splitGapY,
        bottomRowTopAllowance = FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP * density,
        topEdgeTolerance = FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP * density,
        bottomEdgeTolerance = FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP * density,
        outerHorizontalTolerance = FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP * density,
        splitCenterGapLeft = splitGeom.leftEnd,
        splitCenterGapRight = splitGeom.rightStart,
        splitInnerTolerance = splitSpec.split!!.innerEdgeToleranceDp * density,
    )
    private val splitLettersPlaced: List<PlacedKey> = layoutKeyRows(
        rows = Layouts.letters(zh = true, returnLabel = "换行"),
        width = splitWidth,
        rowHeight = splitRowH,
        gapX = splitGapX,
        gapY = splitGapY,
        padX = splitPadX,
        padTop = splitPadY,
        split = splitParams,
    )
    private val splitSymbolsPlaced: List<PlacedKey> = layoutKeyRows(
        rows = Layouts.symbols(zh = true, returnLabel = "换行"),
        width = splitWidth,
        rowHeight = splitRowH,
        gapX = splitGapX,
        gapY = splitGapY,
        padX = splitPadX,
        padTop = splitPadY,
        split = splitParams,
    )

    @Test
    fun splitLayoutPlacesHalvesAtOuterEdgesWithUniformLettersAndTwoSpaces() {
        val q = splitLettersPlaced.byCode("q")
        val t = splitLettersPlaced.byCode("t")
        val a = splitLettersPlaced.byCode("a")
        val g = splitLettersPlaced.byCode("g")
        val shift = splitLettersPlaced.byCode("shift")
        val v = splitLettersPlaced.byCode("v")
        val y = splitLettersPlaced.byCode("y")
        val p = splitLettersPlaced.byCode("p")
        val h = splitLettersPlaced.byCode("h")
        val l = splitLettersPlaced.byCode("l")
        val b = splitLettersPlaced.byCode("b")
        val del = splitLettersPlaced.byCode("del")

        // Outer edges flush with padX / width - padX.
        assertEquals(splitPadX, q.rect.left, 0.01f)
        assertEquals(splitPadX, shift.rect.left, 0.01f)
        assertEquals(splitWidth - splitPadX, p.rect.right, 0.01f)
        assertEquals(splitWidth - splitPadX, del.rect.right, 0.01f)

        // All letter keys share the same width across both halves and all three rows.
        for (letter in listOf(t, a, g, v, y, p, h, l, b)) {
            assertEquals("uniform letter width for ${letter.key.code}", q.rect.width, letter.rect.width, 0.01f)
        }

        // Left half stays <= leftEnd, right half stays >= rightStart, with open center gap.
        assertTrue(t.rect.right <= splitGeom.leftEnd + 0.01f)
        assertEquals(splitGeom.leftEnd, g.rect.right, 0.01f)
        assertEquals(splitGeom.leftEnd, v.rect.right, 0.01f)
        assertTrue(y.rect.left >= splitGeom.rightStart - 0.01f)
        assertTrue(h.rect.left >= splitGeom.rightStart - 0.01f)
        assertTrue(b.rect.left >= splitGeom.rightStart - 0.01f)
        assertTrue(y.rect.left - t.rect.right > splitGeom.centerGap)

        // Row 2 right (h j k l) is centered under y u i o p.
        assertEquals(h.rect.left - y.rect.left, p.rect.right - l.rect.right, 0.01f)

        // Two distinct space keys: one on the left half, one on the right half.
        val spaces = splitLettersPlaced.filter { it.key.code == "space" }
        assertEquals(2, spaces.size)
        val leftSpace = spaces[0]
        val rightSpace = spaces[1]
        assertTrue(leftSpace.key !== rightSpace.key)
        assertEquals(splitGeom.leftEnd, leftSpace.rect.right, 0.01f)
        assertEquals(splitGeom.rightStart, rightSpace.rect.left, 0.01f)

        // Symbols page also splits cleanly with two space keys and left/right halves.
        val symSpaces = splitSymbolsPlaced.filter { it.key.code == "space" }
        assertEquals(2, symSpaces.size)
        assertEquals(splitPadX, splitSymbolsPlaced.byCode("1").rect.left, 0.01f)
        assertEquals(splitWidth - splitPadX, splitSymbolsPlaced.byCode("0").rect.right, 0.01f)
        assertTrue(splitSymbolsPlaced.byCode("6").rect.left > splitSymbolsPlaced.byCode("5").rect.right + splitGeom.centerGap)
    }

    @Test
    fun splitLayoutHitsEveryKeyOnBothHalvesIncludingBothSpaces() {
        for (p in splitLettersPlaced) {
            val hit = hitTestKey(splitLettersPlaced, p.rect.centerX, p.rect.centerY, splitConfig)
            assertEquals("split letter ${p.key.code}", p.key.code, hit?.key?.code)
            assertTrue("exact PlacedKey instance for ${p.key.code}", hit === p)
        }

        val spaces = splitLettersPlaced.filter { it.key.code == "space" }
        assertTrue(hitTestKey(splitLettersPlaced, spaces[0].rect.centerX, spaces[0].rect.centerY, splitConfig) === spaces[0])
        assertTrue(hitTestKey(splitLettersPlaced, spaces[1].rect.centerX, spaces[1].rect.centerY, splitConfig) === spaces[1])

        for (p in splitSymbolsPlaced) {
            val hit = hitTestKey(splitSymbolsPlaced, p.rect.centerX, p.rect.centerY, splitConfig)
            if (p.key.code == "none") {
                assertNotEquals("none", hit?.key?.code)
            } else {
                assertEquals("split symbol ${p.key.code}", p.key.code, hit?.key?.code)
            }
        }
    }

    @Test
    fun splitCenterGapRejectsMistouchAndAllowsNarrowInnerTolerance() {
        val g = splitLettersPlaced.byCode("g")
        val v = splitLettersPlaced.byCode("v")
        val t = splitLettersPlaced.byCode("t")
        val y = splitLettersPlaced.byCode("y")
        val h = splitLettersPlaced.byCode("h")
        val b = splitLettersPlaced.byCode("b")
        val spaces = splitLettersPlaced.filter { it.key.code == "space" }
        val leftSpace = spaces[0]
        val rightSpace = spaces[1]
        val innerTol = splitConfig.splitInnerTolerance

        // Dead center of the split gap never triggers any key on any row.
        val midX = splitWidth * 0.5f
        for (rowKey in listOf(t, g, v, leftSpace)) {
            assertNull("center gap dead zone on row ${rowKey.rowIndex}", hitTestKey(splitLettersPlaced, midX, rowKey.rect.centerY, splitConfig))
        }

        // Just inside inner tolerance next to inner-column keys snaps to those keys.
        assertEquals("t", hitTestKey(splitLettersPlaced, t.rect.right + innerTol - 1f, t.rect.centerY, splitConfig)?.key?.code)
        assertEquals("g", hitTestKey(splitLettersPlaced, g.rect.right + innerTol - 1f, g.rect.centerY, splitConfig)?.key?.code)
        assertEquals("v", hitTestKey(splitLettersPlaced, v.rect.right + innerTol - 1f, v.rect.centerY, splitConfig)?.key?.code)
        assertTrue(hitTestKey(splitLettersPlaced, leftSpace.rect.right + innerTol - 1f, leftSpace.rect.centerY, splitConfig) === leftSpace)

        assertEquals("y", hitTestKey(splitLettersPlaced, y.rect.left - innerTol + 1f, y.rect.centerY, splitConfig)?.key?.code)
        assertEquals("h", hitTestKey(splitLettersPlaced, h.rect.left - innerTol + 1f, h.rect.centerY, splitConfig)?.key?.code)
        assertEquals("b", hitTestKey(splitLettersPlaced, b.rect.left - innerTol + 1f, b.rect.centerY, splitConfig)?.key?.code)
        assertTrue(hitTestKey(splitLettersPlaced, rightSpace.rect.left - innerTol + 1f, rightSpace.rect.centerY, splitConfig) === rightSpace)

        // Beyond inner tolerance returns null (including empty pockets left of h/y and right of t).
        assertNull(hitTestKey(splitLettersPlaced, t.rect.right + innerTol + 1f, t.rect.centerY, splitConfig))
        assertNull(hitTestKey(splitLettersPlaced, g.rect.right + innerTol + 1f, g.rect.centerY, splitConfig))
        assertNull(hitTestKey(splitLettersPlaced, v.rect.right + innerTol + 1f, v.rect.centerY, splitConfig))
        assertNull(hitTestKey(splitLettersPlaced, leftSpace.rect.right + innerTol + 1f, leftSpace.rect.centerY, splitConfig))
        assertNull(hitTestKey(splitLettersPlaced, y.rect.left - innerTol - 1f, y.rect.centerY, splitConfig))
        assertNull(hitTestKey(splitLettersPlaced, h.rect.left - innerTol - 1f, h.rect.centerY, splitConfig))
        assertNull(hitTestKey(splitLettersPlaced, b.rect.left - innerTol - 1f, b.rect.centerY, splitConfig))
        assertNull(hitTestKey(splitLettersPlaced, rightSpace.rect.left - innerTol - 1f, rightSpace.rect.centerY, splitConfig))
    }

    @Test
    fun splitOuterEdgeTolerancesInterKeyGapsAndBottomRowAntiMistouch() {
        val q = splitLettersPlaced.byCode("q")
        val w = splitLettersPlaced.byCode("w")
        val a = splitLettersPlaced.byCode("a")
        val v = splitLettersPlaced.byCode("v")
        val y = splitLettersPlaced.byCode("y")
        val u = splitLettersPlaced.byCode("u")
        val p = splitLettersPlaced.byCode("p")
        val l = splitLettersPlaced.byCode("l")
        val b = splitLettersPlaced.byCode("b")
        val del = splitLettersPlaced.byCode("del")
        val spaces = splitLettersPlaced.filter { it.key.code == "space" }
        val leftSpace = spaces[0]
        val rightSpace = spaces[1]

        // Outer margins reach screen edge (padX == outerHorizontalTolerance == 16dp) and reject outside.
        assertEquals("q", hitTestKey(splitLettersPlaced, 0.5f, q.rect.centerY, splitConfig)?.key?.code)
        assertEquals("a", hitTestKey(splitLettersPlaced, 0.5f, a.rect.centerY, splitConfig)?.key?.code)
        assertNull(hitTestKey(splitLettersPlaced, -1f, q.rect.centerY, splitConfig))

        assertEquals("p", hitTestKey(splitLettersPlaced, splitWidth - 0.5f, p.rect.centerY, splitConfig)?.key?.code)
        assertEquals("l", hitTestKey(splitLettersPlaced, splitWidth - 0.5f, l.rect.centerY, splitConfig)?.key?.code)
        assertEquals("del", hitTestKey(splitLettersPlaced, splitWidth - 0.5f, del.rect.centerY, splitConfig)?.key?.code)
        assertNull(hitTestKey(splitLettersPlaced, splitWidth + 1f, p.rect.centerY, splitConfig))

        // Inter-key horizontal gaps snap cleanly on both halves.
        assertEquals("q", hitTestKey(splitLettersPlaced, q.rect.right + 1f, q.rect.centerY, splitConfig)?.key?.code)
        assertEquals("w", hitTestKey(splitLettersPlaced, w.rect.left - 1f, w.rect.centerY, splitConfig)?.key?.code)
        assertEquals("y", hitTestKey(splitLettersPlaced, y.rect.right + 1f, y.rect.centerY, splitConfig)?.key?.code)
        assertEquals("u", hitTestKey(splitLettersPlaced, u.rect.left - 1f, u.rect.centerY, splitConfig)?.key?.code)

        // Bottom-row anti-mistouch biases row-2/row-3 gap toward row 2 on both halves.
        val aboveLeftAllowanceY = leftSpace.rect.top - splitConfig.bottomRowTopAllowance - 1f
        assertEquals("v", hitTestKey(splitLettersPlaced, v.rect.centerX, aboveLeftAllowanceY, splitConfig)?.key?.code)
        assertTrue(hitTestKey(splitLettersPlaced, v.rect.centerX, leftSpace.rect.top - splitConfig.bottomRowTopAllowance * 0.5f, splitConfig) === leftSpace)

        val aboveRightAllowanceY = rightSpace.rect.top - splitConfig.bottomRowTopAllowance - 1f
        assertEquals("b", hitTestKey(splitLettersPlaced, b.rect.centerX, aboveRightAllowanceY, splitConfig)?.key?.code)
        assertTrue(hitTestKey(splitLettersPlaced, b.rect.centerX, rightSpace.rect.top - splitConfig.bottomRowTopAllowance * 0.5f, splitConfig) === rightSpace)
    }

    @Test
    fun splitLayoutWithNonZeroMarginMovesKeysAndPreservesHitTesting() {
        val marginPx = 120f * density
        val paramsWithMargin = splitParams.copy(sideMargin = marginPx)
        val geom = computeSplitGeometry(splitWidth, splitPadX, paramsWithMargin)!!
        assertEquals(marginPx, geom.sideMargin, 0.01f)
        assertEquals(splitPadX + marginPx, geom.leftStart, 0.01f)
        assertEquals(splitWidth - splitPadX - marginPx, geom.rightEnd, 0.01f)
        assertEquals(splitGeom.halfWidth, geom.halfWidth, 0.01f)

        val shiftedLetters = layoutKeyRows(
            rows = Layouts.letters(zh = true, returnLabel = "换行"),
            width = splitWidth,
            rowHeight = splitRowH,
            gapX = splitGapX,
            gapY = splitGapY,
            padX = splitPadX,
            padTop = splitPadY,
            split = paramsWithMargin,
        )
        val shiftedSymbols = layoutKeyRows(
            rows = Layouts.symbols(zh = true, returnLabel = "换行"),
            width = splitWidth,
            rowHeight = splitRowH,
            gapX = splitGapX,
            gapY = splitGapY,
            padX = splitPadX,
            padTop = splitPadY,
            split = paramsWithMargin,
        )
        val cfg = HitTestConfig(
            keyboardLeft = geom.leftStart,
            keyboardRight = geom.rightEnd,
            maxVerticalGapReach = splitGapY,
            bottomRowTopAllowance = FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP * density,
            topEdgeTolerance = FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP * density,
            bottomEdgeTolerance = FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP * density,
            outerHorizontalTolerance = FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP * density,
            splitCenterGapLeft = geom.leftEnd,
            splitCenterGapRight = geom.rightStart,
            splitInnerTolerance = splitSpec.split!!.innerEdgeToleranceDp * density,
        )

        val q = shiftedLetters.byCode("q")
        val p = shiftedLetters.byCode("p")
        val t = shiftedLetters.byCode("t")
        val g = shiftedLetters.byCode("g")
        val v = shiftedLetters.byCode("v")
        val y = shiftedLetters.byCode("y")
        val h = shiftedLetters.byCode("h")
        val b = shiftedLetters.byCode("b")
        val del = shiftedLetters.byCode("del")
        val spaces = shiftedLetters.filter { it.key.code == "space" }
        val leftSpace = spaces[0]
        val rightSpace = spaces[1]

        // Keys shifted inward symmetrically without shrinking key width.
        assertEquals(geom.leftStart, q.rect.left, 0.01f)
        assertEquals(geom.rightEnd, p.rect.right, 0.01f)
        assertEquals(splitLettersPlaced.byCode("q").rect.width, q.rect.width, 0.01f)
        assertEquals(geom.leftEnd, leftSpace.rect.right, 0.01f)
        assertEquals(geom.rightStart, rightSpace.rect.left, 0.01f)

        // Every key center hits its exact PlacedKey on both letters and symbols.
        for (placedKey in shiftedLetters) {
            val hit = hitTestKey(shiftedLetters, placedKey.rect.centerX, placedKey.rect.centerY, cfg)
            assertTrue("shifted letter ${placedKey.key.code}", hit === placedKey)
        }
        for (placedKey in shiftedSymbols) {
            val hit = hitTestKey(shiftedSymbols, placedKey.rect.centerX, placedKey.rect.centerY, cfg)
            if (placedKey.key.code == "none") {
                assertNotEquals("none", hit?.key?.code)
            } else {
                assertEquals("shifted symbol ${placedKey.key.code}", placedKey.key.code, hit?.key?.code)
            }
        }

        // Inner-edge tolerance tracks the shifted inner boundaries and center gap still rejects mistouch.
        val innerTol = cfg.splitInnerTolerance
        val midX = splitWidth * 0.5f
        for (rowKey in listOf(t, g, v, leftSpace)) {
            assertNull("center gap dead zone on row ${rowKey.rowIndex}", hitTestKey(shiftedLetters, midX, rowKey.rect.centerY, cfg))
        }
        assertEquals("t", hitTestKey(shiftedLetters, t.rect.right + innerTol - 1f, t.rect.centerY, cfg)?.key?.code)
        assertEquals("g", hitTestKey(shiftedLetters, g.rect.right + innerTol - 1f, g.rect.centerY, cfg)?.key?.code)
        assertEquals("v", hitTestKey(shiftedLetters, v.rect.right + innerTol - 1f, v.rect.centerY, cfg)?.key?.code)
        assertTrue(hitTestKey(shiftedLetters, leftSpace.rect.right + innerTol - 1f, leftSpace.rect.centerY, cfg) === leftSpace)
        assertEquals("y", hitTestKey(shiftedLetters, y.rect.left - innerTol + 1f, y.rect.centerY, cfg)?.key?.code)
        assertEquals("h", hitTestKey(shiftedLetters, h.rect.left - innerTol + 1f, h.rect.centerY, cfg)?.key?.code)
        assertEquals("b", hitTestKey(shiftedLetters, b.rect.left - innerTol + 1f, b.rect.centerY, cfg)?.key?.code)
        assertTrue(hitTestKey(shiftedLetters, rightSpace.rect.left - innerTol + 1f, rightSpace.rect.centerY, cfg) === rightSpace)

        assertNull(hitTestKey(shiftedLetters, t.rect.right + innerTol + 1f, t.rect.centerY, cfg))
        assertNull(hitTestKey(shiftedLetters, g.rect.right + innerTol + 1f, g.rect.centerY, cfg))
        assertNull(hitTestKey(shiftedLetters, y.rect.left - innerTol - 1f, y.rect.centerY, cfg))
        assertNull(hitTestKey(shiftedLetters, h.rect.left - innerTol - 1f, h.rect.centerY, cfg))

        // Outer-edge tolerance follows shifted outer bounds; far-outer empty margin rejects touches.
        val leftOuterInside = geom.leftStart - cfg.outerHorizontalTolerance + 1f
        val leftOuterOutside = geom.leftStart - cfg.outerHorizontalTolerance - 1f
        assertEquals("q", hitTestKey(shiftedLetters, leftOuterInside, q.rect.centerY, cfg)?.key?.code)
        assertNull(hitTestKey(shiftedLetters, leftOuterOutside, q.rect.centerY, cfg))
        assertNull(hitTestKey(shiftedLetters, 1f, q.rect.centerY, cfg))

        val rightOuterInside = geom.rightEnd + cfg.outerHorizontalTolerance - 1f
        val rightOuterOutside = geom.rightEnd + cfg.outerHorizontalTolerance + 1f
        assertEquals("p", hitTestKey(shiftedLetters, rightOuterInside, p.rect.centerY, cfg)?.key?.code)
        assertEquals("del", hitTestKey(shiftedLetters, rightOuterInside, del.rect.centerY, cfg)?.key?.code)
        assertNull(hitTestKey(shiftedLetters, rightOuterOutside, p.rect.centerY, cfg))
        assertNull(hitTestKey(shiftedLetters, splitWidth - 1f, p.rect.centerY, cfg))

        // At max clamped margin (centerGap == minCenterGap), center dead zone and inner tolerances stay clean.
        val maxParams = splitParams.copy(sideMargin = 500f * density)
        val maxGeom = computeSplitGeometry(splitWidth, splitPadX, maxParams)!!
        val maxPlaced = layoutKeyRows(
            rows = Layouts.letters(zh = true, returnLabel = "换行"),
            width = splitWidth,
            rowHeight = splitRowH,
            gapX = splitGapX,
            gapY = splitGapY,
            padX = splitPadX,
            padTop = splitPadY,
            split = maxParams,
        )
        val maxCfg = cfg.copy(
            keyboardLeft = maxGeom.leftStart,
            keyboardRight = maxGeom.rightEnd,
            splitCenterGapLeft = maxGeom.leftEnd,
            splitCenterGapRight = maxGeom.rightStart,
        )
        val maxG = maxPlaced.byCode("g")
        val maxH = maxPlaced.byCode("h")
        assertNull(hitTestKey(maxPlaced, midX, maxG.rect.centerY, maxCfg))
        assertEquals("g", hitTestKey(maxPlaced, maxG.rect.right + innerTol - 1f, maxG.rect.centerY, maxCfg)?.key?.code)
        assertEquals("h", hitTestKey(maxPlaced, maxH.rect.left - innerTol + 1f, maxH.rect.centerY, maxCfg)?.key?.code)
    }

    @Test
    fun symbolPage2HitsEveryKeyOnPhoneAndSplitTablet() {
        for (zh in listOf(true, false)) {
            val phonePlaced = layoutKeyRows(
                rows = Layouts.symbols(zh = zh, returnLabel = "换行", page = 1),
                width = width,
                rowHeight = rowH,
                gapX = gapX,
                gapY = gapY,
                padX = padX,
                padTop = padY,
            )
            for (p in phonePlaced) {
                val hit = hitTestKey(phonePlaced, p.rect.centerX, p.rect.centerY, config)
                assertTrue("phone symbol page 2 (zh=$zh) ${p.key.code}", hit === p)
            }

            val splitPage2 = layoutKeyRows(
                rows = Layouts.symbols(zh = zh, returnLabel = "换行", page = 1),
                width = splitWidth,
                rowHeight = splitRowH,
                gapX = splitGapX,
                gapY = splitGapY,
                padX = splitPadX,
                padTop = splitPadY,
                split = splitParams,
            )
            for (p in splitPage2) {
                val hit = hitTestKey(splitPage2, p.rect.centerX, p.rect.centerY, splitConfig)
                assertTrue("split symbol page 2 (zh=$zh) ${p.key.code}", hit === p)
            }
            assertNull(hitTestKey(splitPage2, splitWidth * 0.5f, splitPage2.first().rect.centerY, splitConfig))
        }
    }

    @Test
    fun numpadHitsEveryKeyOnPhoneAndRightSplitBlockOnTablet() {
        for (variant in NumpadVariant.entries) {
            val phoneNumpad = layoutKeyRows(
                rows = Layouts.numpad(variant = variant, zh = true, returnLabel = "完成"),
                width = width,
                rowHeight = rowH,
                gapX = gapX,
                gapY = gapY,
                padX = padX,
                padTop = padY,
            )
            for (p in phoneNumpad) {
                val hit = hitTestKey(phoneNumpad, p.rect.centerX, p.rect.centerY, config)
                assertTrue("phone numpad ($variant) ${p.key.code}", hit === p)
            }

            // Horizontal gap between 1 and 2 snaps cleanly to nearest digit.
            val k1 = phoneNumpad.byCode("1")
            val k2 = phoneNumpad.byCode("2")
            assertEquals("1", hitTestKey(phoneNumpad, k1.rect.right + 1f, k1.rect.centerY, config)?.key?.code)
            assertEquals("2", hitTestKey(phoneNumpad, k2.rect.left - 1f, k2.rect.centerY, config)?.key?.code)
        }

        // Tablet split landscape places numpad in the right split block and respects split side margin.
        val marginPx = 120f * density
        val paramsWithMargin = splitParams.copy(sideMargin = marginPx)
        val geom = computeSplitGeometry(splitWidth, splitPadX, paramsWithMargin)!!
        val cfg = HitTestConfig(
            keyboardLeft = geom.leftStart,
            keyboardRight = geom.rightEnd,
            maxVerticalGapReach = splitGapY,
            bottomRowTopAllowance = FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP * density,
            topEdgeTolerance = FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP * density,
            bottomEdgeTolerance = FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP * density,
            outerHorizontalTolerance = FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP * density,
            splitCenterGapLeft = geom.leftEnd,
            splitCenterGapRight = geom.rightStart,
            splitInnerTolerance = splitSpec.split!!.innerEdgeToleranceDp * density,
        )

        for (variant in listOf(NumpadVariant.NUMBER, NumpadVariant.PHONE)) {
            val splitNumpad = layoutKeyRows(
                rows = Layouts.numpad(variant = variant, zh = true, returnLabel = "完成"),
                width = splitWidth,
                rowHeight = splitRowH,
                gapX = splitGapX,
                gapY = splitGapY,
                padX = splitPadX,
                padTop = splitPadY,
                split = paramsWithMargin,
            )
            val minLeft = splitNumpad.minOf { it.rect.left }
            val maxRight = splitNumpad.maxOf { it.rect.right }
            assertEquals(geom.rightStart, minLeft, 0.01f)
            assertEquals(geom.rightEnd, maxRight, 0.01f)

            for (p in splitNumpad) {
                val hit = hitTestKey(splitNumpad, p.rect.centerX, p.rect.centerY, cfg)
                assertTrue("split numpad ($variant) ${p.key.code}", hit === p)
            }

            // Empty left split half and center gap reject touches.
            val row0Y = splitNumpad.byCode("1").rect.centerY
            assertNull(hitTestKey(splitNumpad, (geom.leftStart + geom.leftEnd) * 0.5f, row0Y, cfg))
            assertNull(hitTestKey(splitNumpad, splitWidth * 0.5f, row0Y, cfg))

            // Right outer edge tolerance snaps to right column (del), beyond rejects.
            val del = splitNumpad.byCode("del")
            assertEquals("del", hitTestKey(splitNumpad, geom.rightEnd + cfg.outerHorizontalTolerance - 1f, del.rect.centerY, cfg)?.key?.code)
            assertNull(hitTestKey(splitNumpad, geom.rightEnd + cfg.outerHorizontalTolerance + 1f, del.rect.centerY, cfg))
        }
    }
}
