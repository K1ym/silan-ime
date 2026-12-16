package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.prediction.CandidateDeleteController
import io.silan.ime.prediction.CandidateDeleteSource
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class PredictionSnapshotCase(val id: String) {
    SUGGESTIONS("suggestions"),
    DELETE_POP("delete_pop"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class PredictionScreenshotTest(
    private val theme: BoardTheme,
    private val snapshotCase: PredictionSnapshotCase,
) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = BoardFormFactor.PHONE_PORTRAIT.deviceConfig(theme),
        theme = theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        when (snapshotCase) {
            PredictionSnapshotCase.SUGGESTIONS -> {
                val rig = buildKeyboardRig(
                    context = paparazzi.context,
                    formFactor = BoardFormFactor.PHONE_PORTRAIT,
                    state = BoardState.LETTERS,
                    zh = true,
                    returnLabelOverride = "发送",
                )
                rig.bar.setNextWordSuggestions(listOf("大家", "你", "邀请", "你们", "各位", "我", "您", "老板"))
                paparazzi.snapshot(rig.root)
            }
            PredictionSnapshotCase.DELETE_POP -> {
                val rig = buildKeyboardRig(
                    context = paparazzi.context,
                    formFactor = BoardFormFactor.PHONE_PORTRAIT,
                    state = BoardState.ZH_COMPOSING,
                    zh = true,
                    returnLabelOverride = "确定",
                )
                rig.afterLayout {
                    val target = it.bar.candidateItemViewFor(CandidateDeleteSource.RIME_COMPOSING, 1)
                    assertNotNull("Expected candidate item 1 to be laid out", target)
                    val anchor = CandidateDeletePopupOverlay.anchorRelativeTo(target!!, it.root)
                    it.bar.setHighlightedCandidate(CandidateDeleteSource.RIME_COMPOSING, 1)
                    it.deletePopupOverlay.show(
                        anchorInOverlay = anchor,
                        label = CandidateDeleteController.ACTION_LABEL,
                        onConfirm = {},
                        onDismiss = {},
                    )
                }
                paparazzi.snapshot(rig.root)
            }
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "phone_portrait_{0}_{1}")
        fun params(): List<Array<Any>> = listOf(
            arrayOf(BoardTheme.LIGHT, PredictionSnapshotCase.SUGGESTIONS),
            arrayOf(BoardTheme.DARK, PredictionSnapshotCase.SUGGESTIONS),
            arrayOf(BoardTheme.LIGHT, PredictionSnapshotCase.DELETE_POP),
            arrayOf(BoardTheme.DARK, PredictionSnapshotCase.DELETE_POP),
        )
    }
}
