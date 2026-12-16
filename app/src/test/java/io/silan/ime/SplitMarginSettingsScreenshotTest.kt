package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class SplitMarginSettingsSnapshotCase(val id: String) {
    TABLET_ADJUSTED("tablet_adjusted"),
    TABLET_DEFAULT("tablet_default"),
    PHONE_DISABLED("phone_disabled"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class SplitMarginSettingsScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: SplitMarginSettingsSnapshotCase,
) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = formFactor.deviceConfig(theme),
        theme = theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        val root = buildSplitMarginSettingsRig(
            context = paparazzi.context,
            formFactor = formFactor,
            isDark = theme == BoardTheme.DARK,
            snapshotCase = snapshotCase,
        )
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = listOf(
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.LIGHT, SplitMarginSettingsSnapshotCase.TABLET_ADJUSTED),
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.DARK, SplitMarginSettingsSnapshotCase.TABLET_ADJUSTED),
            arrayOf(BoardFormFactor.TABLET_PORTRAIT, BoardTheme.LIGHT, SplitMarginSettingsSnapshotCase.TABLET_DEFAULT),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, SplitMarginSettingsSnapshotCase.PHONE_DISABLED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, SplitMarginSettingsSnapshotCase.PHONE_DISABLED),
        )
    }
}

private fun buildSplitMarginSettingsRig(
    context: Context,
    formFactor: BoardFormFactor,
    isDark: Boolean,
    snapshotCase: SplitMarginSettingsSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val dp = { v: Float -> (v * density).toInt() }
    val screenWidthPx = (formFactor.widthDp * density).toInt()

    val section = SplitMarginSettingsSectionView(
        context = context,
        palette = palette,
        isDark = isDark,
    ).apply {
        setPadding(dp(20f), dp(16f), dp(20f), dp(20f))
    }

    val maxTabletMarginDp = computeMaxSplitSideMarginDp(
        landscapeWidthDp = maxOf(formFactor.widthDp, formFactor.heightDp).toFloat(),
        smallestScreenWidthDp = formFactor.smallestWidthDp,
    )
    val state = when (snapshotCase) {
        SplitMarginSettingsSnapshotCase.TABLET_ADJUSTED -> SplitMarginSettingsUiState(
            isTablet = true,
            marginDp = 120f,
            maxMarginDp = maxTabletMarginDp,
        )
        SplitMarginSettingsSnapshotCase.TABLET_DEFAULT -> SplitMarginSettingsUiState(
            isTablet = true,
            marginDp = 0f,
            maxMarginDp = maxTabletMarginDp,
        )
        SplitMarginSettingsSnapshotCase.PHONE_DISABLED -> SplitMarginSettingsUiState(
            isTablet = false,
            marginDp = 0f,
            maxMarginDp = 0f,
        )
    }
    section.render(state)

    val maxContentWidthPx = dp(520f).coerceAtMost(screenWidthPx)
    return FrameLayout(context).apply {
        setBackgroundColor(palette.kb)
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            section,
            FrameLayout.LayoutParams(
                maxContentWidthPx,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
    }
}
