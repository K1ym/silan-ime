package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class SymbolsNumpadCapsScreenshotTest(
    private val case: Case,
) {
    enum class Case(
        val id: String,
        val formFactor: BoardFormFactor,
        val theme: BoardTheme,
        val splitSideMarginDp: Float = 0f,
    ) {
        PHONE_LIGHT_SYMBOLS_PAGE2_ZH(
            "phone_portrait_light_symbols_page2_zh",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.LIGHT,
        ),
        PHONE_DARK_SYMBOLS_PAGE2_ZH(
            "phone_portrait_dark_symbols_page2_zh",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.DARK,
        ),
        PHONE_LIGHT_SYMBOLS_PAGE2_EN(
            "phone_portrait_light_symbols_page2_en",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.LIGHT,
        ),
        PHONE_LIGHT_NUMPAD(
            "phone_portrait_light_numpad",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.LIGHT,
        ),
        PHONE_DARK_NUMPAD(
            "phone_portrait_dark_numpad",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.DARK,
        ),
        PHONE_LIGHT_NUMPAD_PHONE(
            "phone_portrait_light_numpad_phone",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.LIGHT,
        ),
        TABLET_LANDSCAPE_LIGHT_NUMPAD(
            "tablet_landscape_light_numpad",
            BoardFormFactor.TABLET_LANDSCAPE,
            BoardTheme.LIGHT,
        ),
        TABLET_LANDSCAPE_LIGHT_NUMPAD_MARGIN_120DP(
            "tablet_landscape_light_numpad_margin_120dp",
            BoardFormFactor.TABLET_LANDSCAPE,
            BoardTheme.LIGHT,
            splitSideMarginDp = 120f,
        ),
        PHONE_LIGHT_CAPS_LOCK(
            "phone_portrait_light_caps_lock",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.LIGHT,
        ),
        PHONE_DARK_CAPS_LOCK(
            "phone_portrait_dark_caps_lock",
            BoardFormFactor.PHONE_PORTRAIT,
            BoardTheme.DARK,
        ),
        ;

        override fun toString(): String = id
    }

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = case.formFactor.deviceConfig(case.theme),
        theme = case.theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = case.formFactor,
            state = BoardState.LETTERS,
            splitSideMarginDp = case.splitSideMarginDp,
        )
        when (case) {
            Case.PHONE_LIGHT_SYMBOLS_PAGE2_ZH,
            Case.PHONE_DARK_SYMBOLS_PAGE2_ZH,
            -> {
                rig.keyboard.zhMode = true
                rig.keyboard.numpadMode = false
                rig.keyboard.rows = Layouts.symbols(zh = true, returnLabel = "换行", page = 1)
            }
            Case.PHONE_LIGHT_SYMBOLS_PAGE2_EN -> {
                rig.keyboard.zhMode = false
                rig.keyboard.numpadMode = false
                rig.keyboard.rows = Layouts.symbols(zh = false, returnLabel = "换行", page = 1)
            }
            Case.PHONE_LIGHT_NUMPAD,
            Case.PHONE_DARK_NUMPAD,
            Case.TABLET_LANDSCAPE_LIGHT_NUMPAD,
            Case.TABLET_LANDSCAPE_LIGHT_NUMPAD_MARGIN_120DP,
            -> {
                rig.keyboard.zhMode = true
                rig.keyboard.numpadMode = true
                rig.keyboard.rows = Layouts.numpad(variant = NumpadVariant.NUMBER, zh = true, returnLabel = "完成")
            }
            Case.PHONE_LIGHT_NUMPAD_PHONE -> {
                rig.keyboard.zhMode = true
                rig.keyboard.numpadMode = true
                rig.keyboard.rows = Layouts.numpad(variant = NumpadVariant.PHONE, zh = true, returnLabel = "完成")
            }
            Case.PHONE_LIGHT_CAPS_LOCK,
            Case.PHONE_DARK_CAPS_LOCK,
            -> {
                rig.keyboard.zhMode = false
                rig.keyboard.numpadMode = false
                rig.keyboard.shiftState = ShiftState.CAPS_LOCK
                rig.keyboard.rows = Layouts.letters(zh = false, returnLabel = "换行")
            }
        }
        rig.keyboard.invalidate()
        paparazzi.snapshot(rig.root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun params(): List<Array<Any>> = Case.entries.map { arrayOf(it) }
    }
}
