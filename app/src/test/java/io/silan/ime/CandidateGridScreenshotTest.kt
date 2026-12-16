package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class CandidateGridScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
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
        val root = buildCandidateGridRig(
            context = paparazzi.context,
            formFactor = formFactor,
            candidates = SAMPLE_CANDIDATES,
            preedit = "ni hao",
        )
        paparazzi.snapshot(root)
    }

    companion object {
        private val SAMPLE_CANDIDATES = listOf(
            "你好", "拟好", "尼好", "泥好", "你",
            "你们好", "你好吗", "你好呀", "今天天气真好", "人工智能",
            "输入法", "拟", "尼", "泥", "逆",
            "周四下午开会", "大模型", "你好啊", "尼龙", "泥土",
            "拟定", "逆袭", "小红书", "构造函数", "一笔勾销",
            "匿", "腻", "溺", "睨", "旎",
        )

        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}")
        fun params(): List<Array<Any>> = listOf(
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK),
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.LIGHT),
        )
    }
}
