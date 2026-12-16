package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.ai.CompletionBarState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class CompletionSnapshotCase(val id: String) {
    CAPSULE("capsule"),
    CAPSULE_ELLIPSIZED("capsule_ellipsized"),
    QUICK_DISABLE("quick_disable"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class CompletionScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: CompletionSnapshotCase,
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
            zh = true,
            returnLabelOverride = "发送",
        )
        when (snapshotCase) {
            CompletionSnapshotCase.CAPSULE -> {
                rig.bar.setCompletionBarState(
                    CompletionBarState.Suggestion("三楼会议室过一下方案"),
                )
            }
            CompletionSnapshotCase.CAPSULE_ELLIPSIZED -> {
                rig.bar.setCompletionBarState(
                    CompletionBarState.Suggestion("三楼会议室过一下这个季度的产品规划和上线节奏安排吧"),
                )
            }
            CompletionSnapshotCase.QUICK_DISABLE -> {
                rig.bar.setCompletionBarState(
                    CompletionBarState.QuickDisable(
                        previousSuggestion = CompletionBarState.Suggestion("三楼会议室过一下方案"),
                    ),
                )
            }
        }
        paparazzi.snapshot(rig.root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = buildList {
            for (formFactor in listOf(BoardFormFactor.PHONE_PORTRAIT, BoardFormFactor.TABLET_LANDSCAPE)) {
                for (theme in BoardTheme.entries) {
                    add(arrayOf(formFactor, theme, CompletionSnapshotCase.CAPSULE))
                }
            }
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, CompletionSnapshotCase.CAPSULE_ELLIPSIZED))
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, CompletionSnapshotCase.QUICK_DISABLE))
        }
    }
}
