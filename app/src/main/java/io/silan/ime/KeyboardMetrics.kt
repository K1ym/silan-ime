package io.silan.ime

/**
 * Pure Kotlin responsive layout sizing for phone/tablet and portrait/landscape.
 * Phone portrait preserves the original baseline proportions verbatim; tablets cap width
 * centered at 720dp with taller keys; landscape compresses height so the host input stays visible.
 */
data class KeyboardLayoutSpec(
    val maxWidthDp: Float?,
    val rowHeightDp: Float,
    val gapXDp: Float,
    val gapYDp: Float,
    val padXDp: Float,
    val padYDp: Float,
    val candidateBarHeightDp: Float,
    val bottomPadDp: Float,
)

fun resolveKeyboardLayoutSpec(
    smallestScreenWidthDp: Int,
    isLandscape: Boolean,
): KeyboardLayoutSpec {
    val isTablet = smallestScreenWidthDp >= FeelDimens.TABLET_MIN_SMALLEST_WIDTH_DP
    return when {
        isTablet && isLandscape -> KeyboardLayoutSpec(
            maxWidthDp = FeelDimens.TABLET_MAX_WIDTH_DP,
            rowHeightDp = FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP,
            gapXDp = FeelDimens.TABLET_LANDSCAPE_GAP_X_DP,
            gapYDp = FeelDimens.TABLET_LANDSCAPE_GAP_Y_DP,
            padXDp = FeelDimens.TABLET_LANDSCAPE_PAD_X_DP,
            padYDp = FeelDimens.TABLET_LANDSCAPE_PAD_Y_DP,
            candidateBarHeightDp = FeelDimens.TABLET_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.TABLET_LANDSCAPE_BOTTOM_PAD_DP,
        )
        isTablet -> KeyboardLayoutSpec(
            maxWidthDp = FeelDimens.TABLET_MAX_WIDTH_DP,
            rowHeightDp = FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP,
            gapXDp = FeelDimens.TABLET_PORTRAIT_GAP_X_DP,
            gapYDp = FeelDimens.TABLET_PORTRAIT_GAP_Y_DP,
            padXDp = FeelDimens.TABLET_PORTRAIT_PAD_X_DP,
            padYDp = FeelDimens.TABLET_PORTRAIT_PAD_Y_DP,
            candidateBarHeightDp = FeelDimens.TABLET_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.TABLET_PORTRAIT_BOTTOM_PAD_DP,
        )
        isLandscape -> KeyboardLayoutSpec(
            maxWidthDp = FeelDimens.PHONE_LANDSCAPE_MAX_WIDTH_DP,
            rowHeightDp = FeelDimens.PHONE_LANDSCAPE_ROW_HEIGHT_DP,
            gapXDp = FeelDimens.PHONE_LANDSCAPE_GAP_X_DP,
            gapYDp = FeelDimens.PHONE_LANDSCAPE_GAP_Y_DP,
            padXDp = FeelDimens.PHONE_LANDSCAPE_PAD_X_DP,
            padYDp = FeelDimens.PHONE_LANDSCAPE_PAD_Y_DP,
            candidateBarHeightDp = FeelDimens.PHONE_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.PHONE_LANDSCAPE_BOTTOM_PAD_DP,
        )
        else -> KeyboardLayoutSpec(
            maxWidthDp = null,
            rowHeightDp = FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP,
            gapXDp = FeelDimens.PHONE_PORTRAIT_GAP_X_DP,
            gapYDp = FeelDimens.PHONE_PORTRAIT_GAP_Y_DP,
            padXDp = FeelDimens.PHONE_PORTRAIT_PAD_X_DP,
            padYDp = FeelDimens.PHONE_PORTRAIT_PAD_Y_DP,
            candidateBarHeightDp = FeelDimens.PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.PHONE_PORTRAIT_BOTTOM_PAD_DP,
        )
    }
}
