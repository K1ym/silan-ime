package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.ai.RewriteAction
import io.silan.ime.clipboard.ClipboardEntry
import io.silan.ime.clipboard.ClipboardPanel
import io.silan.ime.clipboard.ClipboardPanelUiState
import io.silan.ime.clipboard.QuickPasteAiChip
import io.silan.ime.clipboard.QuickPasteBarState
import io.silan.ime.voice.VoicePhase
import io.silan.ime.voice.VoiceUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class ToolbarClipboardSnapshotCase(val id: String) {
    IDLE_TOOLBAR("idle_toolbar"),
    TOOLBAR_COLLAPSED("toolbar_collapsed"),
    QUICK_PASTE_AI("quick_paste_ai"),
    CLIPBOARD_PANEL("clipboard_panel"),
    CLIPBOARD_EMPTY("clipboard_empty"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class ToolbarClipboardScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: ToolbarClipboardSnapshotCase,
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
        val root = when (snapshotCase) {
            ToolbarClipboardSnapshotCase.IDLE_TOOLBAR,
            ToolbarClipboardSnapshotCase.TOOLBAR_COLLAPSED,
            ToolbarClipboardSnapshotCase.QUICK_PASTE_AI,
            -> buildToolbarRig(paparazzi.context, formFactor, snapshotCase)

            ToolbarClipboardSnapshotCase.CLIPBOARD_PANEL,
            ToolbarClipboardSnapshotCase.CLIPBOARD_EMPTY,
            -> buildClipboardPanelRig(paparazzi.context, formFactor, snapshotCase)
        }
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = listOf(
            // Idle toolbar, phone, light + dark
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, ToolbarClipboardSnapshotCase.IDLE_TOOLBAR),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, ToolbarClipboardSnapshotCase.IDLE_TOOLBAR),
            // Collapsed toolbar
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, ToolbarClipboardSnapshotCase.TOOLBAR_COLLAPSED),
            // Quick-paste chip with AI chips, light + dark
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, ToolbarClipboardSnapshotCase.QUICK_PASTE_AI),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, ToolbarClipboardSnapshotCase.QUICK_PASTE_AI),
            // Clipboard panel with pinned and recent items (light + dark)
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, ToolbarClipboardSnapshotCase.CLIPBOARD_PANEL),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, ToolbarClipboardSnapshotCase.CLIPBOARD_PANEL),
            // Empty clipboard
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, ToolbarClipboardSnapshotCase.CLIPBOARD_EMPTY),
            // Tablet split landscape idle toolbar
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.LIGHT, ToolbarClipboardSnapshotCase.IDLE_TOOLBAR),
            // Tablet split clipboard panel
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.LIGHT, ToolbarClipboardSnapshotCase.CLIPBOARD_PANEL),
        )
    }
}

private fun buildToolbarRig(
    context: Context,
    formFactor: BoardFormFactor,
    snapshotCase: ToolbarClipboardSnapshotCase,
): FrameLayout {
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = formFactor.smallestWidthDp,
        isLandscape = formFactor.isLandscape,
    )
    val rig = buildKeyboardRig(
        context = context,
        formFactor = formFactor,
        state = BoardState.LETTERS,
        zh = true,
        returnLabelOverride = "发送",
    )
    rig.bar.isSplitLayout = spec.split != null
    rig.bar.setVoiceUiState(VoiceUiState(micVisible = true, willPolish = true, phase = VoicePhase.Idle))

    when (snapshotCase) {
        ToolbarClipboardSnapshotCase.IDLE_TOOLBAR -> {
            rig.bar.setIdleToolbarState(
                IdleToolbarState.Visible(
                    items = IdleToolbarItem.DEFAULT_ITEMS,
                    expanded = true,
                ),
            )
        }
        ToolbarClipboardSnapshotCase.TOOLBAR_COLLAPSED -> {
            rig.bar.setIdleToolbarState(
                IdleToolbarState.Visible(
                    items = IdleToolbarItem.DEFAULT_ITEMS,
                    expanded = false,
                ),
            )
        }
        ToolbarClipboardSnapshotCase.QUICK_PASTE_AI -> {
            val clipText = "Let's move the design sync to Thursday afternoon so everyone has time to review the updated keyboard toolbar specification before we ship."
            rig.bar.setIdleToolbarState(
                IdleToolbarState.Visible(
                    items = IdleToolbarItem.DEFAULT_ITEMS,
                    expanded = true,
                ),
            )
            rig.bar.setQuickPasteBarState(
                QuickPasteBarState.Visible(
                    clipId = "sample-clip-1",
                    fullText = clipText,
                    previewText = clipText,
                    aiChips = listOf(
                        QuickPasteAiChip(
                            label = RewriteAction.CLIPBOARD_TRANSLATE.label,
                            rewriteAction = RewriteAction.CLIPBOARD_TRANSLATE,
                            targetLanguage = "zh",
                        ),
                        QuickPasteAiChip(
                            label = RewriteAction.CLIPBOARD_SUMMARIZE.label,
                            rewriteAction = RewriteAction.CLIPBOARD_SUMMARIZE,
                            targetLanguage = "zh",
                        ),
                    ),
                ),
            )
        }
        else -> Unit
    }
    return rig.root
}

private fun buildClipboardPanelRig(
    context: Context,
    formFactor: BoardFormFactor,
    snapshotCase: ToolbarClipboardSnapshotCase,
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

    val uiState = when (snapshotCase) {
        ToolbarClipboardSnapshotCase.CLIPBOARD_EMPTY -> ClipboardPanelUiState()
        else -> ClipboardPanelUiState(
            pinned = listOf(
                ClipboardEntry(
                    id = "p1",
                    text = "北京市朝阳区建国路 89 号院 12 号楼 1402，林舟，138-0013-8000",
                    copiedAtMs = 1_000_000L,
                    pinned = true,
                ),
            ),
            recent = listOf(
                ClipboardEntry(
                    id = "r1",
                    text = "Let's move the design sync to Thursday 3pm if that works for everyone.",
                    copiedAtMs = 1_003_000L,
                    pinned = false,
                ),
                ClipboardEntry(
                    id = "r2",
                    text = "https://github.com/silan-app/silan-ime/pull/142",
                    copiedAtMs = 1_002_000L,
                    pinned = false,
                ),
                ClipboardEntry(
                    id = "r3",
                    text = "周四下午四点半之后都可以，我们一起过一下工具栏和剪贴板的验收清单。",
                    copiedAtMs = 1_001_000L,
                    pinned = false,
                ),
            ),
        )
    }

    val panel = ClipboardPanel(
        context = context,
        palette = palette,
    ).apply {
        layoutSpec = spec
        render(uiState, resetScroll = true)
    }

    val topBorder = View(context).apply {
        setBackgroundColor(palette.topBorder)
    }

    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        applyScreenshotSheetChrome(this, topBorder, palette, density, bottomPadPx)
        addView(topBorder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, topBorderPx))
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
