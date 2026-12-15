package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class KeyboardScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val state: BoardState,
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
        val rig = buildKeyboardRig(paparazzi.context, formFactor, state)
        paparazzi.snapshot(rig.root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = buildList {
            for (formFactor in BoardFormFactor.entries) {
                for (theme in BoardTheme.entries) {
                    for (state in BoardState.entries) {
                        add(arrayOf(formFactor, theme, state))
                    }
                }
            }
        }
    }
}
