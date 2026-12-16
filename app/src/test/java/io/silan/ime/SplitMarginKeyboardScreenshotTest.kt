package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class SplitMarginKeyboardScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val marginDp: Int,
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
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = formFactor,
            state = BoardState.LETTERS,
            splitSideMarginDp = marginDp.toFloat(),
        )
        paparazzi.snapshot(rig.root)
    }

    companion object {
        private const val SAMPLE_MARGIN_DP = 120

        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_margin_{2}dp")
        fun params(): List<Array<Any>> = listOf(
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.LIGHT, SAMPLE_MARGIN_DP),
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.DARK, SAMPLE_MARGIN_DP),
        )
    }
}
