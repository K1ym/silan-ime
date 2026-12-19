package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.ai.AiError
import io.silan.ime.ai.RewriteAction
import io.silan.ime.ai.RewriteBarState
import io.silan.ime.ai.RewritePanelState
import io.silan.ime.ai.RewritePreviewPanel
import io.silan.ime.ai.TonePreset
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class RewriteSnapshotCase(val id: String) {
    BAR_ACTIONS("bar_actions"),
    BAR_TONES("bar_tones"),
    BAR_UNDO("bar_undo"),
    PANEL_LOADING("panel_loading"),
    PANEL_STREAMING("panel_streaming"),
    PANEL_READY("panel_ready"),
    PANEL_SELECTION_CHANGED("panel_selection_changed"),
    PANEL_ERROR("panel_error"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class RewriteScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: RewriteSnapshotCase,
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
        val root = buildRewriteRig(paparazzi.context, formFactor, snapshotCase)
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = buildList {
            val coreCases = listOf(
                RewriteSnapshotCase.BAR_ACTIONS,
                RewriteSnapshotCase.BAR_UNDO,
                RewriteSnapshotCase.PANEL_STREAMING,
                RewriteSnapshotCase.PANEL_READY,
                RewriteSnapshotCase.PANEL_ERROR,
            )
            for (formFactor in listOf(BoardFormFactor.PHONE_PORTRAIT, BoardFormFactor.TABLET_LANDSCAPE)) {
                for (theme in BoardTheme.entries) {
                    for (case in coreCases) {
                        add(arrayOf(formFactor, theme, case))
                    }
                }
            }
            // Extra coverage on phone portrait light for tone sub-chips, skeleton loading, and selection-changed fallback.
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, RewriteSnapshotCase.BAR_TONES))
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, RewriteSnapshotCase.PANEL_LOADING))
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, RewriteSnapshotCase.PANEL_SELECTION_CHANGED))
        }
    }
}

private fun buildRewriteRig(
    context: Context,
    formFactor: BoardFormFactor,
    snapshotCase: RewriteSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = formFactor.smallestWidthDp,
        isLandscape = formFactor.isLandscape,
    )
    val screenWidthPx = (formFactor.widthDp * density).toInt()
    val topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
    val topBorderPx = (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1)
    val bottomPadPx = (spec.bottomPadDp * density).toInt()

    val bar = CandidateBar(
        context = context,
        palette = palette,
        onPick = {},
        onExpand = {},
        onMark = {},
    ).apply {
        maxWidthDp = spec.maxWidthDp
        candidateRowHeightDp = spec.candidateBarHeightDp
        show(emptyArray())
        setStatus("")
    }

    val keyboard = KeyboardView(
        context = context,
        palette = palette,
        feedback = null,
        perf = PerfTracker(enabled = false),
        onKey = {},
    ).apply {
        layoutSpec = spec
        zhMode = true
        rows = Layouts.letters(zh = true, returnLabel = "发送")
    }

    val panel = RewritePreviewPanel(
        context = context,
        palette = palette,
    ).apply {
        layoutSpec = spec
        visibility = View.GONE
    }

    val sampleOriginal = "那个我觉得这个方案其实还可以但是感觉有点太复杂了要不咱再简化一下"
    val sampleExcerpt = "那个我觉得这个方案其实还可以但是感觉有点…"

    when (snapshotCase) {
        RewriteSnapshotCase.BAR_ACTIONS -> {
            bar.setRewriteBarState(RewriteBarState.Actions())
        }
        RewriteSnapshotCase.BAR_TONES -> {
            bar.setRewriteBarState(RewriteBarState.Actions(toneExpanded = true))
        }
        RewriteSnapshotCase.BAR_UNDO -> {
            bar.setRewriteBarState(RewriteBarState.UndoAvailable(actionLabel = "润色"))
        }
        RewriteSnapshotCase.PANEL_LOADING -> {
            bar.setRewriteBarState(RewriteBarState.Actions(activeAction = RewriteAction.POLISH))
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                RewritePanelState.Visible(
                    action = RewriteAction.POLISH,
                    tonePreset = null,
                    actionTitle = "润色",
                    originalText = sampleOriginal,
                    originalExcerpt = sampleExcerpt,
                    originalCharCount = sampleOriginal.length,
                    phase = RewritePanelState.Visible.Phase.LOADING,
                ),
            )
        }
        RewriteSnapshotCase.PANEL_STREAMING -> {
            bar.setRewriteBarState(RewriteBarState.Actions(activeAction = RewriteAction.POLISH))
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                RewritePanelState.Visible(
                    action = RewriteAction.POLISH,
                    tonePreset = null,
                    actionTitle = "润色",
                    originalText = sampleOriginal,
                    originalExcerpt = sampleExcerpt,
                    originalCharCount = sampleOriginal.length,
                    phase = RewritePanelState.Visible.Phase.STREAMING,
                    streamingText = "我觉得这个方案整体不错，就是稍微复杂了点，要不咱们再",
                ),
            )
        }
        RewriteSnapshotCase.PANEL_READY -> {
            bar.setRewriteBarState(
                RewriteBarState.Actions(
                    toneExpanded = true,
                    activeAction = RewriteAction.TONE,
                    activeTone = TonePreset.POLITE,
                ),
            )
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                RewritePanelState.Visible(
                    action = RewriteAction.TONE,
                    tonePreset = TonePreset.POLITE,
                    actionTitle = "换语气 · 更委婉",
                    originalText = sampleOriginal,
                    originalExcerpt = sampleExcerpt,
                    originalCharCount = sampleOriginal.length,
                    phase = RewritePanelState.Visible.Phase.READY,
                    drafts = listOf(
                        "这个方案方向挺好的，就是细节上稍显复杂，咱们要不要一起看看能不能再精简一下？",
                        "我觉得这个方案整体很不错，不过目前稍微有点复杂，方便的话咱们可以再简化一下。",
                    ),
                    currentDraftIndex = 1,
                ),
            )
        }
        RewriteSnapshotCase.PANEL_SELECTION_CHANGED -> {
            bar.setRewriteBarState(RewriteBarState.Actions(activeAction = RewriteAction.TRANSLATE))
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                RewritePanelState.Visible(
                    action = RewriteAction.TRANSLATE,
                    tonePreset = null,
                    actionTitle = "翻译",
                    originalText = "不好意思，PR 里的单元测试我今晚会补齐。",
                    originalExcerpt = "不好意思，PR 里的单元测试我今晚会补齐。",
                    originalCharCount = 21,
                    phase = RewritePanelState.Visible.Phase.READY,
                    drafts = listOf("Sorry about that — I'll finish adding the unit tests in the PR tonight."),
                    currentDraftIndex = 0,
                    selectionChanged = true,
                ),
            )
        }
        RewriteSnapshotCase.PANEL_ERROR -> {
            bar.setRewriteBarState(RewriteBarState.Actions(activeAction = RewriteAction.POLISH))
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                RewritePanelState.Visible(
                    action = RewriteAction.POLISH,
                    tonePreset = null,
                    actionTitle = "润色",
                    originalText = sampleOriginal,
                    originalExcerpt = sampleExcerpt,
                    originalCharCount = sampleOriginal.length,
                    phase = RewritePanelState.Visible.Phase.ERROR,
                    error = AiError.QuotaExceeded(),
                ),
            )
        }
    }

    val topBorder = View(context).apply {
        setBackgroundColor(palette.topBorder)
    }

    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        applyScreenshotSheetChrome(this, topBorder, palette, density, bottomPadPx)
        addView(topBorder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, topBorderPx))
        addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(keyboard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(panel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    return FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            column,
            FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = topOverflowPx
            },
        )
    }
}
