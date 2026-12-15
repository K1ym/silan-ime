package io.silan.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardMetricsTest {
    @Test
    fun phonePortraitMatchesBaselineMetrics() {
        val spec = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = false)
        assertNull(spec.maxWidthDp)
        assertEquals(FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP, spec.rowHeightDp, 0f)
        assertEquals(FeelDimens.PHONE_PORTRAIT_GAP_X_DP, spec.gapXDp, 0f)
        assertEquals(FeelDimens.PHONE_PORTRAIT_GAP_Y_DP, spec.gapYDp, 0f)
        assertEquals(FeelDimens.PHONE_PORTRAIT_PAD_X_DP, spec.padXDp, 0f)
        assertEquals(FeelDimens.PHONE_PORTRAIT_PAD_Y_DP, spec.padYDp, 0f)
        assertEquals(FeelDimens.PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP, spec.candidateBarHeightDp, 0f)
        assertEquals(FeelDimens.PHONE_PORTRAIT_BOTTOM_PAD_DP, spec.bottomPadDp, 0f)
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
    fun tabletPortraitAndLandscapeCapWidthAt720dp() {
        val phonePortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = false)
        val tabletPortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = false)
        val tabletLandscape = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true)

        assertEquals(FeelDimens.TABLET_MAX_WIDTH_DP, tabletPortrait.maxWidthDp)
        assertEquals(FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP, tabletPortrait.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP, tabletPortrait.candidateBarHeightDp, 0f)
        assertTrue(tabletPortrait.rowHeightDp > phonePortrait.rowHeightDp)

        assertEquals(FeelDimens.TABLET_MAX_WIDTH_DP, tabletLandscape.maxWidthDp)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP, tabletLandscape.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP, tabletLandscape.candidateBarHeightDp, 0f)
        assertTrue(tabletLandscape.rowHeightDp < tabletPortrait.rowHeightDp)
    }

    @Test
    fun tabletThresholdBoundaryAt599And600dp() {
        val sw599Port = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 599, isLandscape = false)
        val sw600Port = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 600, isLandscape = false)
        assertNull(sw599Port.maxWidthDp)
        assertEquals(FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP, sw599Port.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_MAX_WIDTH_DP, sw600Port.maxWidthDp)
        assertEquals(FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP, sw600Port.rowHeightDp, 0f)

        val sw599Land = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 599, isLandscape = true)
        val sw600Land = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 600, isLandscape = true)
        assertEquals(FeelDimens.PHONE_LANDSCAPE_MAX_WIDTH_DP, sw599Land.maxWidthDp)
        assertEquals(FeelDimens.PHONE_LANDSCAPE_ROW_HEIGHT_DP, sw599Land.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_MAX_WIDTH_DP, sw600Land.maxWidthDp)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP, sw600Land.rowHeightDp, 0f)

        // Uninitialized smallestScreenWidthDp (0) falls back to phone spec.
        assertEquals(sw599Port, resolveKeyboardLayoutSpec(smallestScreenWidthDp = 0, isLandscape = false))
    }
}
