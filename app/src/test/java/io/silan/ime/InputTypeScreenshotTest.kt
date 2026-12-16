package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class InputTypeScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = BoardFormFactor.PHONE_PORTRAIT.deviceConfig(BoardTheme.LIGHT),
        theme = BoardTheme.LIGHT.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun emailBottomRow() {
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = BoardFormFactor.PHONE_PORTRAIT,
            state = BoardState.LETTERS,
            zh = false,
            bottomRowVariant = BottomRowVariant.EMAIL,
            returnLabelOverride = "完成",
        )
        paparazzi.snapshot(rig.root)
    }

    @Test
    fun uriBottomRow() {
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = BoardFormFactor.PHONE_PORTRAIT,
            state = BoardState.LETTERS,
            zh = false,
            bottomRowVariant = BottomRowVariant.URI,
            returnLabelOverride = "前往",
        )
        paparazzi.snapshot(rig.root)
    }

    @Test
    fun comLongPressStrip() {
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = BoardFormFactor.PHONE_PORTRAIT,
            state = BoardState.LETTERS,
            zh = false,
            bottomRowVariant = BottomRowVariant.EMAIL,
            returnLabelOverride = "完成",
        )
        rig.afterLayout {
            it.keyboard.setPressedKeyForTest(".com")
            val shown = it.overlay.showLongPressStrip(
                options = LongPressMap.optionsFor(".com", zh = false),
                anchorInOverlay = it.anchorInOverlay(".com"),
            )
            assertTrue("Expected .com long-press strip to be shown", shown)
        }
        paparazzi.snapshot(rig.root)
    }
}
