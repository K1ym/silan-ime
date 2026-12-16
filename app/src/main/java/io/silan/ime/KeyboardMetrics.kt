package io.silan.ime

/**
 * Pure Kotlin responsive layout sizing for phone/tablet and portrait/landscape.
 * Phone portrait matches Direction A's 412dp reference geometry (35x44dp keys, 5.5/9dp gaps,
 * 7/6/5dp padding); tablets lock the key area centered at 580dp across full-width chrome.
 */
data class KeyboardLayoutSpec(
    val maxWidthDp: Float?,
    val rowHeightDp: Float,
    val gapXDp: Float,
    val gapYDp: Float,
    val padXDp: Float,
    val padTopDp: Float,
    val padBottomDp: Float,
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
            padTopDp = FeelDimens.TABLET_LANDSCAPE_PAD_TOP_DP,
            padBottomDp = FeelDimens.TABLET_LANDSCAPE_PAD_BOTTOM_DP,
            candidateBarHeightDp = FeelDimens.TABLET_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.TABLET_LANDSCAPE_BOTTOM_PAD_DP,
        )
        isTablet -> KeyboardLayoutSpec(
            maxWidthDp = FeelDimens.TABLET_MAX_WIDTH_DP,
            rowHeightDp = FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP,
            gapXDp = FeelDimens.TABLET_PORTRAIT_GAP_X_DP,
            gapYDp = FeelDimens.TABLET_PORTRAIT_GAP_Y_DP,
            padXDp = FeelDimens.TABLET_PORTRAIT_PAD_X_DP,
            padTopDp = FeelDimens.TABLET_PORTRAIT_PAD_TOP_DP,
            padBottomDp = FeelDimens.TABLET_PORTRAIT_PAD_BOTTOM_DP,
            candidateBarHeightDp = FeelDimens.TABLET_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.TABLET_PORTRAIT_BOTTOM_PAD_DP,
        )
        isLandscape -> KeyboardLayoutSpec(
            maxWidthDp = FeelDimens.PHONE_LANDSCAPE_MAX_WIDTH_DP,
            rowHeightDp = FeelDimens.PHONE_LANDSCAPE_ROW_HEIGHT_DP,
            gapXDp = FeelDimens.PHONE_LANDSCAPE_GAP_X_DP,
            gapYDp = FeelDimens.PHONE_LANDSCAPE_GAP_Y_DP,
            padXDp = FeelDimens.PHONE_LANDSCAPE_PAD_X_DP,
            padTopDp = FeelDimens.PHONE_LANDSCAPE_PAD_TOP_DP,
            padBottomDp = FeelDimens.PHONE_LANDSCAPE_PAD_BOTTOM_DP,
            candidateBarHeightDp = FeelDimens.PHONE_LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.PHONE_LANDSCAPE_BOTTOM_PAD_DP,
        )
        else -> KeyboardLayoutSpec(
            maxWidthDp = null,
            rowHeightDp = FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP,
            gapXDp = FeelDimens.PHONE_PORTRAIT_GAP_X_DP,
            gapYDp = FeelDimens.PHONE_PORTRAIT_GAP_Y_DP,
            padXDp = FeelDimens.PHONE_PORTRAIT_PAD_X_DP,
            padTopDp = FeelDimens.PHONE_PORTRAIT_PAD_TOP_DP,
            padBottomDp = FeelDimens.PHONE_PORTRAIT_PAD_BOTTOM_DP,
            candidateBarHeightDp = FeelDimens.PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP,
            bottomPadDp = FeelDimens.PHONE_PORTRAIT_BOTTOM_PAD_DP,
        )
    }
}
