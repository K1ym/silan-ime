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
    fun tabletPortraitAndLandscapeCapWidthAt580dp() {
        val phonePortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 412, isLandscape = false)
        val tabletPortrait = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = false)
        val tabletLandscape = resolveKeyboardLayoutSpec(smallestScreenWidthDp = 800, isLandscape = true)

        assertEquals(580f, tabletPortrait.maxWidthDp)
        assertEquals(FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP, tabletPortrait.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP, tabletPortrait.candidateBarHeightDp, 0f)
        assertTrue(tabletPortrait.rowHeightDp > phonePortrait.rowHeightDp)

        assertEquals(580f, tabletLandscape.maxWidthDp)
        assertEquals(52f, tabletLandscape.rowHeightDp, 0f)
        assertEquals(FeelDimens.TABLET_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP, tabletLandscape.candidateBarHeightDp, 0f)
        assertTrue(tabletLandscape.rowHeightDp > phonePortrait.rowHeightDp)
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

    @Test
    fun defaultSkinResolvesDirectionALightAndDarkPalettes() {
        val skin = KeyboardSkin.byId(KeyboardSkinId.PAPER_ELEVATED)
        assertEquals(KeyboardSkin.DEFAULT, skin)

        val light = skin.resolve(isDark = false)
        assertEquals(0xFFF1F1F4.toInt(), light.kb)
        assertEquals(0xFFFFFFFF.toInt(), light.key)
        assertEquals(0xFFE6E6EA.toInt(), light.fn)
        assertEquals(0xFF18181B.toInt(), light.btn)
        assertEquals(0xFFE4E4E8.toInt(), light.keyPressed)
        assertEquals(0xFF2F5FA8.toInt(), light.accent)
        assertEquals(FirstCandidateStyle.UNDERLINE_BAR, light.style.firstCandidateStyle)
        assertEquals(8f, light.style.keyCornerRadiusDp, 0f)

        val dark = skin.resolve(isDark = true)
        assertEquals(0xFF161618.toInt(), dark.kb)
        assertEquals(0xFF242428.toInt(), dark.key)
        assertEquals(0xFF1D1D21.toInt(), dark.fn)
        assertEquals(0xFFC8C8CE.toInt(), dark.fnInk)
        assertEquals(0xFFF4F4F5.toInt(), dark.btn)
        assertEquals(0xFF161618.toInt(), dark.btnInk)
        assertEquals(0xFF313138.toInt(), dark.keyPressed)
        assertEquals(0xFF7AA7EB.toInt(), dark.accent)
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
}
