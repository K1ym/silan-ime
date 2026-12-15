package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class KeyboardOverlayScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = BoardFormFactor.PHONE_PORTRAIT.deviceConfig(BoardTheme.LIGHT),
        theme = BoardTheme.LIGHT.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun keyPreviewBubble() {
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = BoardFormFactor.PHONE_PORTRAIT,
            state = BoardState.LETTERS,
        )
        rig.afterLayout {
            it.keyboard.setPressedKeyForTest("e")
            it.overlay.showKeyPreview("E", it.anchorInOverlay("e"))
        }
        paparazzi.snapshot(rig.root)
    }

    @Test
    fun longPressStrip() {
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = BoardFormFactor.PHONE_PORTRAIT,
            state = BoardState.LETTERS,
        )
        rig.afterLayout {
            it.keyboard.setPressedKeyForTest("k")
            val shown = it.overlay.showLongPressStrip(
                options = LongPressMap.optionsFor("k", zh = true),
                anchorInOverlay = it.anchorInOverlay("k"),
            )
            assertTrue("Expected long-press strip to be shown", shown)
        }
        paparazzi.snapshot(rig.root)
    }
}
