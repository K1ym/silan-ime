package io.silan.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardMetricsTest {
    @Test
    fun phonePortraitMatchesDirectionAMetrics() {
        val spec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = false)
        assertNull(spec.maxWidthDp)
        assertEquals(44f, spec.rowHeightDp, 0f)
        assertEquals(5.5f, spec.gapXDp, 0f)
        assertEquals(9f, spec.gapYDp, 0f)
        assertEquals(6f, spec.padXDp, 0f)
        assertEquals(7f, spec.padTopDp, 0f)
        assertEquals(5f, spec.padBottomDp, 0f)
        assertEquals(44f, spec.candidateBarHeightDp, 0f)
        assertEquals(FeelDimens.PHONE_PORTRAIT_BOTTOM_PAD_DP, spec.bottomPadDp, 0f)

        // Verify 412dp phone portrait yields ~35x44dp keys and ~20dp row-2 horizontal inset.
        val placed = layoutKeyRows(
            rows = Layouts.letters(zh = true, returnLabel = "换行"),
            width = 412f,
            rowHeight = spec.rowHeightDp,
            gapX = spec.gapXDp,
            gapY = spec.gapYDp,
            padX = spec.padXDp,
            padTop = spec.padTopDp,
        )
        val q = placed.first { it.key.code == "q" }
        val a = placed.first { it.key.code == "a" }
        assertEquals(35.05f, q.rect.width, 0.1f)
        assertEquals(44f, q.rect.height, 0.01f)
        assertEquals(20.275f, a.rect.left - spec.padXDp, 0.5f)
    }

    @Test
    fun phoneLandscapeCompressesHeightAndCapsWidth() {
        val portrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = false)
        val landscape = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = true)
        assertEquals(FeelDimens.PHONE_LANDSCAPE_MAX_WIDTH_DP, landscape.maxWidthDp)
        assertEquals(FeelDimens.PHONE_LANDSCAPE_ROW_HEIGHT_DP, landscape.rowHeightDp, 0f)
        assertEquals(FeelDimens.PHONE_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP, landscape.candidateBarHeightDp, 0f)
        assertTrue(landscape.rowHeightDp < portrait.rowHeightDp)
        assertTrue(landscape.candidateBarHeightDp < portrait.candidateBarHeightDp)
    }

    @Test
    fun tabletPortraitStaysUnifiedAndTabletLandscapeSplitsFullWidth() {
        val phonePortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = false)
        val phoneLandscape = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = true)
        val tabletPortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = false)
        val tabletLandscape = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true)

        assertNull(phonePortrait.split)
        assertNull(phoneLandscape.split)
        assertNull(tabletPortrait.split)
        assertNull(tabletPortrait.maxWidthDp)
        assertEquals(FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP, tabletPortrait.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP, tabletPortrait.candidateBarHeightDp, 0f)
        assertTrue(tabletPortrait.rowHeightDp > phonePortrait.rowHeightDp)

        assertNull(tabletLandscape.maxWidthDp)
        assertEquals(52f, tabletLandscape.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_PAD_X_DP, tabletLandscape.padXDp, 0f)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP, tabletLandscape.candidateBarHeightDp, 0f)
        assertTrue(tabletLandscape.rowHeightDp > phonePortrait.rowHeightDp)
        assertTrue(tabletLandscape.rowHeightDp < tabletPortrait.rowHeightDp)

        val split = tabletLandscape.split!!
        assertEquals(FeelDimens.TABLET_LANDSCAPE_SPLIT_HALF_MAX_WIDTH_DP, split.maxHalfWidthDp, 0f)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_SPLIT_MIN_CENTER_GAP_DP, split.minCenterGapDp, 0f)
        assertEquals(FeelDimens.HIT_SPLIT_INNER_TOLERANCE_DP, split.innerEdgeToleranceDp, 0f)

        val splitParams = SplitLayoutParams(
            maxHalfWidth = split.maxHalfWidthDp,
            minCenterGap = split.minCenterGapDp,
            baseUnits = split.baseUnits,
        )
        val geom1280 = computeSplitGeometry(1280f, tabletLandscape.padXDp, splitParams)!!
        val geom960 = computeSplitGeometry(960f, tabletLandscape.padXDp, splitParams)!!
        val geom600 = computeSplitGeometry(600f, tabletLandscape.padXDp, splitParams)!!

        // Half width stays capped on wide tablets while center gap adapts to screen width.
        assertEquals(FeelDimens.TABLET_LANDSCAPE_SPLIT_HALF_MAX_WIDTH_DP, geom1280.halfWidth, 0.01f)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_SPLIT_HALF_MAX_WIDTH_DP, geom960.halfWidth, 0.01f)
        assertTrue(geom1280.centerGap > geom960.centerGap)
        // Narrow tablet landscape shrinks each half cleanly while preserving minCenterGap.
        assertTrue(geom600.halfWidth < geom960.halfWidth)
        assertEquals(split.minCenterGapDp, geom600.centerGap, 0.01f)

        // Thumb-friendly letter key width falls within the 40–46dp ergonomic range on 1280dp.
        val placed = layoutKeyRows(
            rows = Layouts.letters(zh = true, returnLabel = "换行"),
            width = 1280f,
            rowHeight = tabletLandscape.rowHeightDp,
            gapX = tabletLandscape.gapXDp,
            gapY = tabletLandscape.gapYDp,
            padX = tabletLandscape.padXDp,
            padTop = tabletLandscape.padTopDp,
            split = splitParams,
        )
        val q = placed.first { it.key.code == "q" }
        val p = placed.first { it.key.code == "p" }
        assertTrue("letter key width ${q.rect.width} should be in 40..46dp", q.rect.width in 40f..46f)
        assertEquals(q.rect.width, p.rect.width, 0.01f)
        assertEquals(52f, q.rect.height, 0.01f)
    }

    @Test
    fun tabletThresholdBoundaryAt599And600dp() {
        val sw599Port = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 599, isLandscape = false)
        val sw600Port = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 600, isLandscape = false)
        assertNull(sw599Port.maxWidthDp)
        assertNull(sw599Port.split)
        assertEquals(FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP, sw599Port.rowHeightDp, 0f)
        assertNull(sw600Port.maxWidthDp)
        assertNull(sw600Port.split)
        assertEquals(FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP, sw600Port.rowHeightDp, 0f)

        val sw599Land = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 599, isLandscape = true)
        val sw600Land = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 600, isLandscape = true)
        assertEquals(FeelDimens.PHONE_LANDSCAPE_MAX_WIDTH_DP, sw599Land.maxWidthDp)
        assertNull(sw599Land.split)
        assertEquals(FeelDimens.PHONE_LANDSCAPE_ROW_HEIGHT_DP, sw599Land.rowHeightDp, 0f)
        assertNull(sw600Land.maxWidthDp)
        assertTrue(sw600Land.split != null)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP, sw600Land.rowHeightDp, 0f)

        // Uninitialized smallestScreenWidthDp (0) falls back to phone spec.
        assertEquals(sw599Port, resolveKeyboardLayoutSpec(smallestScreenWidthDp = 0, isLandscape = false))
    }

    @Test
    fun defaultSkinResolvesLiquidGlassLightAndDarkPalettes() {
        val skin = KeyboardSkin.byId(KeyboardSkinId.LIQUID_GLASS)
        assertEquals(KeyboardSkin.DEFAULT, skin)
        assertEquals(KeyboardSkinId.LIQUID_GLASS, KeyboardSkinId.fromPrefId(null))
        assertEquals(KeyboardSkinId.LIQUID_GLASS, KeyboardSkinId.fromPrefId("liquid_glass"))
        assertEquals(KeyboardSkinId.PAPER_ELEVATED, KeyboardSkinId.fromPrefId("paper_elevated"))

        val light = skin.resolve(isDark = false)
        assertTrue(light.style.isLiquidGlass)
        assertEquals(FeelDimens.KEY_CORNER_RADIUS_DP, light.style.keyCornerRadiusDp, 0f)
        assertEquals(26f, light.style.sheetTopCornerRadiusDp, 0f)
        assertFalse(light.style.defaultShowKeyHints)
        assertEquals(36f, light.style.blurRadiusDp, 0f)
        assertEquals(0x00000000, light.panelBg)
        assertEquals(0x00000000, light.candBg)
        assertEquals(0xFF2F5FA8.toInt(), light.accent)
        assertEquals(0xFF2F5FA8.toInt(), light.btn)
        assertEquals(FirstCandidateStyle.UNDERLINE_BAR, light.style.firstCandidateStyle)

        val dark = skin.resolve(isDark = true)
        assertTrue(dark.style.isLiquidGlass)
        assertTrue(dark.isDark)
        assertEquals(0x00000000, dark.panelBg)
        assertEquals(0xFF95B9F1.toInt(), dark.accent)
        assertEquals(0xFF4D84D8.toInt(), dark.btn)
        assertEquals(0xFFFFFFFF.toInt(), dark.btnInk)
        assertEquals(0xF525252B.toInt(), dark.popupBg)
    }

    @Test
    fun paperElevatedSkinResolvesDirectionALightAndDarkPalettes() {
        val skin = KeyboardSkin.byId(KeyboardSkinId.PAPER_ELEVATED)

        val light = skin.resolve(isDark = false)
        assertFalse(light.style.isLiquidGlass)
        assertTrue(light.style.defaultShowKeyHints)
        assertEquals(0xFFF1F1F4.toInt(), light.kb)
        assertEquals(0xFFF1F1F4.toInt(), light.panelBg)
        assertEquals(0xFFFFFFFF.toInt(), light.key)
        assertEquals(0xFFE6E6EA.toInt(), light.fn)
        assertEquals(0xFF111113.toInt(), light.btn)
        assertEquals(0xFFE4E4E8.toInt(), light.keyPressed)
        assertEquals(0xFF2F5FA8.toInt(), light.accent)
        assertEquals(FirstCandidateStyle.UNDERLINE_BAR, light.style.firstCandidateStyle)
        assertEquals(8f, light.style.keyCornerRadiusDp, 0f)

        val dark = skin.resolve(isDark = true)
        assertFalse(dark.style.isLiquidGlass)
        assertEquals(0xFF121214.toInt(), dark.kb)
        assertEquals(0xFF121214.toInt(), dark.panelBg)
        assertEquals(0xFF222226.toInt(), dark.key)
        assertEquals(0xFF18181B.toInt(), dark.fn)
        assertEquals(0xFFD4D4D8.toInt(), dark.fnInk)
        assertEquals(0xFFF4F4F5.toInt(), dark.btn)
        assertEquals(0xFF0E0E0F.toInt(), dark.btnInk)
        assertEquals(0xFF2E2E34.toInt(), dark.keyPressed)
        assertEquals(0xFF95B9F1.toInt(), dark.accent)
    }

    @Test
    fun onboardingHintShowsOnlyForFirstThreeOpens() {
        assertFalse(FeelPrefs.shouldShowOnboardingHint(0))
        assertTrue(FeelPrefs.shouldShowOnboardingHint(1))
        assertTrue(FeelPrefs.shouldShowOnboardingHint(2))
        assertTrue(FeelPrefs.shouldShowOnboardingHint(3))
        assertFalse(FeelPrefs.shouldShowOnboardingHint(4))
        assertFalse(FeelPrefs.shouldShowOnboardingHint(10))
    }

    @Test
    fun splitMarginZeroMatchesDefaultLayoutAndIgnoresNonSplitModes() {
        val tabletSpec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true)
        val split = tabletSpec.split!!
        val baseParams = SplitLayoutParams(
            maxHalfWidth = split.maxHalfWidthDp,
            minCenterGap = split.minCenterGapDp,
            baseUnits = split.baseUnits,
        )

        for (width in listOf(1280f, 960f, 600f)) {
            val defaultGeom = computeSplitGeometry(width, tabletSpec.padXDp, baseParams)!!
            val zeroGeom = computeSplitGeometry(width, tabletSpec.padXDp, baseParams, sideMargin = 0f)!!
            assertEquals(defaultGeom, zeroGeom)
            assertEquals(0f, zeroGeom.sideMargin, 0f)
            assertEquals(tabletSpec.padXDp, zeroGeom.leftStart, 0f)
            assertEquals(width - tabletSpec.padXDp, zeroGeom.rightEnd, 0f)
        }

        // 1280dp tablet landscape: avail = 1248, two 264dp halves = 528, minGap = 72 -> max margin = (1248 - 528 - 72) / 2 = 324dp.
        assertEquals(324f, computeMaxSplitSideMarginDp(1280f, smallestScreenWidthDp = 800), 0.001f)
        assertEquals(324f, computeSplitGeometry(1280f, tabletSpec.padXDp, baseParams)!!.maxSideMargin, 0.001f)

        // Phone and tablet portrait remain unaffected by a non-zero split margin.
        val phonePortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = false, splitSideMarginDp = 120f)
        val phoneLandscape = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = true, splitSideMarginDp = 120f)
        val tabletPortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = false, splitSideMarginDp = 120f)
        assertNull(phonePortrait.split)
        assertNull(phoneLandscape.split)
        assertNull(tabletPortrait.split)
        assertEquals(0f, computeMaxSplitSideMarginDp(915f, smallestScreenWidthDp = 412), 0f)
    }

    @Test
    fun splitMarginMidValueMovesHalvesInwardSymmetrically() {
        val spec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true, splitSideMarginDp = 123.5f)
        val split = spec.split!!
        assertEquals(123.5f, split.sideMarginDp, 0f)

        val params = SplitLayoutParams(
            maxHalfWidth = split.maxHalfWidthDp,
            minCenterGap = split.minCenterGapDp,
            baseUnits = split.baseUnits,
            sideMargin = split.sideMarginDp,
        )
        val defaultGeom = computeSplitGeometry(1280f, spec.padXDp, params, sideMargin = 0f)!!
        val midGeom = computeSplitGeometry(1280f, spec.padXDp, params)!!

        assertEquals(123.5f, midGeom.sideMargin, 0.001f)
        assertEquals(324f, midGeom.maxSideMargin, 0.001f)
        assertEquals(defaultGeom.halfWidth, midGeom.halfWidth, 0.001f)
        assertEquals(spec.padXDp + 123.5f, midGeom.leftStart, 0.001f)
        assertEquals(midGeom.leftStart + midGeom.halfWidth, midGeom.leftEnd, 0.001f)
        assertEquals(1280f - spec.padXDp - 123.5f, midGeom.rightEnd, 0.001f)
        assertEquals(midGeom.rightEnd - midGeom.halfWidth, midGeom.rightStart, 0.001f)
        assertEquals(midGeom.leftStart, 1280f - midGeom.rightEnd, 0.001f)
        assertEquals(defaultGeom.centerGap - 2f * 123.5f, midGeom.centerGap, 0.001f)
        assertTrue(midGeom.centerGap >= split.minCenterGapDp)
    }

    @Test
    fun splitMarginClampsAtMaxAndSanitizesInvalidValues() {
        val spec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true)
        val split = spec.split!!
        val params = SplitLayoutParams(
            maxHalfWidth = split.maxHalfWidthDp,
            minCenterGap = split.minCenterGapDp,
            baseUnits = split.baseUnits,
        )

        val clampedMax = computeSplitGeometry(1280f, spec.padXDp, params, sideMargin = 500f)!!
        assertEquals(324f, clampedMax.sideMargin, 0.001f)
        assertEquals(324f, clampedMax.maxSideMargin, 0.001f)
        assertEquals(split.maxHalfWidthDp, clampedMax.halfWidth, 0.001f)
        assertEquals(split.minCenterGapDp, clampedMax.centerGap, 0.001f)
        assertEquals(340f, clampedMax.leftStart, 0.001f)
        assertEquals(940f, clampedMax.rightEnd, 0.001f)

        val clampedInf = computeSplitGeometry(1280f, spec.padXDp, params, sideMargin = Float.POSITIVE_INFINITY)!!
        assertEquals(clampedMax, clampedInf)

        val zeroGeom = computeSplitGeometry(1280f, spec.padXDp, params, sideMargin = 0f)!!
        assertEquals(zeroGeom, computeSplitGeometry(1280f, spec.padXDp, params, sideMargin = -25f))
        assertEquals(zeroGeom, computeSplitGeometry(1280f, spec.padXDp, params, sideMargin = Float.NaN))

        assertEquals(0f, FeelPrefs.sanitizeSplitSideMarginDp(0f), 0f)
        assertEquals(0f, FeelPrefs.sanitizeSplitSideMarginDp(-10f), 0f)
        assertEquals(0f, FeelPrefs.sanitizeSplitSideMarginDp(Float.NaN), 0f)
        assertEquals(0f, FeelPrefs.sanitizeSplitSideMarginDp(Float.POSITIVE_INFINITY), 0f)
        assertEquals(42.75f, FeelPrefs.sanitizeSplitSideMarginDp(42.75f), 0f)
    }

    @Test
    fun narrowScreenGivesMaxZeroAndNeverShrinksHalves() {
        val spec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 600, isLandscape = true)
        val split = spec.split!!
        val params = SplitLayoutParams(
            maxHalfWidth = split.maxHalfWidthDp,
            minCenterGap = split.minCenterGapDp,
            baseUnits = split.baseUnits,
        )

        // 600dp wide: avail = 568 < 2*264 + 72 = 600 -> halves already shrunk to 248dp, max margin = 0.
        assertEquals(0f, computeMaxSplitSideMargin(600f, spec.padXDp, params), 0.001f)
        assertEquals(0f, computeMaxSplitSideMarginDp(600f, smallestScreenWidthDp = 600), 0.001f)

        val narrowDefault = computeSplitGeometry(600f, spec.padXDp, params, sideMargin = 0f)!!
        val narrowWithMargin = computeSplitGeometry(600f, spec.padXDp, params, sideMargin = 100f)!!
        assertEquals(narrowDefault, narrowWithMargin)
        assertEquals(0f, narrowWithMargin.sideMargin, 0f)
        assertEquals(0f, narrowWithMargin.maxSideMargin, 0f)
        assertEquals(248f, narrowWithMargin.halfWidth, 0.001f)
        assertEquals(split.minCenterGapDp, narrowWithMargin.centerGap, 0.001f)

        // Exact threshold width = 2*16 + 2*264 + 72 = 632dp -> full halfWidth, 0 spare margin.
        val thresholdGeom = computeSplitGeometry(632f, spec.padXDp, params, sideMargin = 50f)!!
        assertEquals(0f, thresholdGeom.maxSideMargin, 0.001f)
        assertEquals(0f, thresholdGeom.sideMargin, 0.001f)
        assertEquals(split.maxHalfWidthDp, thresholdGeom.halfWidth, 0.001f)
        assertEquals(split.minCenterGapDp, thresholdGeom.centerGap, 0.001f)
    }
}
