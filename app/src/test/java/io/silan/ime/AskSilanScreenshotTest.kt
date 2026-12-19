package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.ai.AppScene
import io.silan.ime.ai.AskBackfillMode
import io.silan.ime.ai.AskChatMessage
import io.silan.ime.ai.AskChatRole
import io.silan.ime.ai.AskFieldMode
import io.silan.ime.ai.AskSilanBarState
import io.silan.ime.ai.AskSilanController
import io.silan.ime.ai.AskSilanPanel
import io.silan.ime.ai.AskSilanPanelState
import io.silan.ime.ai.AskVoiceGuidance
import io.silan.ime.ai.AskVoiceGuidanceAction
import io.silan.ime.voice.VoiceListeningMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class AskSilanSnapshotCase(val id: String) {
    MENU("menu"),
    HEARING("hearing"),
    HEARING_LATCHED("hearing_latched"),
    HEARING_CANCEL("hearing_cancel"),
    MENU_VOICE_GUIDANCE("menu_voice_guidance"),
    INSTRUCTION_TYPING("instruction_typing"),
    DRAFT_READY("draft_ready"),
    DRAFT_WITH_CITATIONS("draft_with_citations"),
    MULTI_TURN_CHAT("multi_turn_chat"),
    MENU_CLIPBOARD_QUOTED("menu_clipboard_quoted"),
    SETUP_PROMPT("setup_prompt"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class AskSilanScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: AskSilanSnapshotCase,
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
        val root = buildAskSilanRig(paparazzi.context, formFactor, snapshotCase)
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = buildList {
            val coreCases = listOf(
                AskSilanSnapshotCase.MENU,
                AskSilanSnapshotCase.HEARING,
                AskSilanSnapshotCase.HEARING_LATCHED,
                AskSilanSnapshotCase.INSTRUCTION_TYPING,
                AskSilanSnapshotCase.DRAFT_READY,
                AskSilanSnapshotCase.DRAFT_WITH_CITATIONS,
                AskSilanSnapshotCase.MULTI_TURN_CHAT,
            )
            for (formFactor in listOf(BoardFormFactor.PHONE_PORTRAIT, BoardFormFactor.TABLET_LANDSCAPE)) {
                for (theme in BoardTheme.entries) {
                    for (case in coreCases) {
                        add(arrayOf(formFactor, theme, case))
                    }
                }
            }
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, AskSilanSnapshotCase.HEARING_CANCEL))
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, AskSilanSnapshotCase.MENU_VOICE_GUIDANCE))
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, AskSilanSnapshotCase.MENU_CLIPBOARD_QUOTED))
            add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, AskSilanSnapshotCase.SETUP_PROMPT))
        }
    }
}

private fun buildAskSilanRig(
    context: Context,
    formFactor: BoardFormFactor,
    snapshotCase: AskSilanSnapshotCase,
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

    val panel = AskSilanPanel(
        context = context,
        palette = palette,
    ).apply {
        layoutSpec = spec
        visibility = View.GONE
    }

    when (snapshotCase) {
        AskSilanSnapshotCase.MENU -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.ASK_MENU,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.DRAFT,
                    contextPreview = "当前：聊天 · 草稿「下周发布延迟两天，因为 iOS 审核还没过」",
                    clipboardAvailable = true,
                    quotedClipboard = null,
                    quickCommands = AskSilanController.buildQuickCommands(AskFieldMode.DRAFT, hasClipboard = false),
                    backfillMode = AskBackfillMode.APPEND,
                    voiceMicVisible = true,
                ),
            )
        }
        AskSilanSnapshotCase.HEARING -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.HEARING,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = true,
                    quotedClipboard = "周四下午有空吗？想跟你过一下新版方案，大概一个小时",
                    quotedClipboardExcerpt = "周四下午有空吗？想跟你过一下新版…",
                    quickCommands = AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = true),
                    backfillMode = AskBackfillMode.INSERT,
                    voiceMicVisible = true,
                    hearingText = "帮我回他周四可以，四点半以后",
                    hearingRmsLevel = 0.65f,
                ),
            )
        }
        AskSilanSnapshotCase.HEARING_LATCHED -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.HEARING,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = true,
                    quotedClipboard = "周四下午有空吗？想跟你过一下新版方案，大概一个小时",
                    quotedClipboardExcerpt = "周四下午有空吗？想跟你过一下新版…",
                    quickCommands = AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = true),
                    backfillMode = AskBackfillMode.INSERT,
                    voiceMicVisible = true,
                    hearingText = "帮我回他周四可以，四点半以后",
                    hearingRmsLevel = 0.62f,
                    hearingMode = VoiceListeningMode.LATCHED,
                ),
            )
        }
        AskSilanSnapshotCase.HEARING_CANCEL -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.HEARING,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = true,
                    quotedClipboard = null,
                    quickCommands = AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = false),
                    backfillMode = AskBackfillMode.INSERT,
                    voiceMicVisible = true,
                    hearingText = "帮我回他周四可以",
                    hearingCancelPending = true,
                ),
            )
        }
        AskSilanSnapshotCase.MENU_VOICE_GUIDANCE -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.ASK_MENU,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = false,
                    quickCommands = AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = false),
                    backfillMode = AskBackfillMode.INSERT,
                    voiceMicVisible = true,
                    voiceGuidance = AskVoiceGuidance(
                        message = "语音需下载离线模型（161 MB）",
                        actionLabel = "去下载",
                        action = AskVoiceGuidanceAction.CONFIRM_DOWNLOAD,
                        showDismiss = true,
                    ),
                ),
            )
        }
        AskSilanSnapshotCase.MENU_CLIPBOARD_QUOTED -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.ASK_MENU,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = true,
                    quotedClipboard = "周四下午有空吗？想跟你过一下新版方案，大概一个小时",
                    quotedClipboardExcerpt = "周四下午有空吗？想跟你过一下新版…",
                    quickCommands = AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = true),
                    backfillMode = AskBackfillMode.INSERT,
                ),
            )
        }
        AskSilanSnapshotCase.INSTRUCTION_TYPING -> {
            bar.visibility = View.VISIBLE
            keyboard.visibility = View.VISIBLE
            panel.visibility = View.GONE
            bar.setAskSilanBarState(
                AskSilanBarState.InstructionTyping(
                    textBeforeCursor = "回他周四可以，但要",
                    composing = "wan yi dian",
                    textAfterCursor = "",
                    hasClipboard = true,
                ),
            )
            bar.show(
                candidates = arrayOf("晚一点", "玩一点", "万一点", "晚", "完", "万", "弯", "碗"),
                preedit = "wan yi dian",
            )
            keyboard.rows = Layouts.letters(zh = true, returnLabel = "生成")
            keyboard.returnActive = true
        }
        AskSilanSnapshotCase.DRAFT_READY -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.READY,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = true,
                    quotedClipboard = "周四下午有空吗？想跟你过一下新版方案",
                    quotedClipboardExcerpt = "周四下午有空吗？想跟你过一下新版…",
                    activeInstruction = "回他周四可以，但要晚一点，四点半以后",
                    drafts = listOf(
                        "周四可以的，不过我前面有个会，四点半以后方便过一下方案吗？",
                        "周四可以呀，不过我三点前有个会，四点半之后过方案行吗？一个小时没问题。",
                    ),
                    currentDraftIndex = 1,
                    citations = emptyList(),
                    backfillMode = AskBackfillMode.INSERT,
                ),
            )
        }
        AskSilanSnapshotCase.DRAFT_WITH_CITATIONS -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.READY,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = true,
                    quotedClipboard = "周四下午有空吗？想跟你过一下新版方案",
                    quotedClipboardExcerpt = "周四下午有空吗？想跟你过一下新版…",
                    activeInstruction = "回他周四可以，但要晚一点",
                    drafts = listOf(
                        "周四可以呀，我下午两点到三点半有个产品周会，四点半以后过方案方便吗？",
                    ),
                    currentDraftIndex = 0,
                    citations = listOf(
                        "日程：周四 14:00–15:30 产品周会",
                        "偏好：敲定时间时直接给出可用时段",
                    ),
                    backfillMode = AskBackfillMode.INSERT,
                ),
            )
        }
        AskSilanSnapshotCase.MULTI_TURN_CHAT -> {
            bar.visibility = View.GONE
            keyboard.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.render(
                AskSilanPanelState.Visible(
                    stage = AskSilanPanelState.Visible.Stage.READY,
                    scene = AppScene.CHAT,
                    fieldMode = AskFieldMode.EMPTY,
                    contextPreview = "当前：聊天 · 空白输入框",
                    clipboardAvailable = false,
                    activeInstruction = "口语一点，顺便带一句英文",
                    drafts = listOf("周四四点半之后我都有空，到时一起过方案！See you at 4:30 PM on Thursday."),
                    currentDraftIndex = 0,
                    backfillMode = AskBackfillMode.INSERT,
                    messages = listOf(
                        AskChatMessage(
                            id = 1L,
                            role = AskChatRole.USER,
                            text = "帮我回他周四四点半以后可以",
                        ),
                        AskChatMessage(
                            id = 2L,
                            role = AskChatRole.ASSISTANT,
                            text = "周四可以的，四点半之后我方便过方案。",
                            citations = listOf("日程：周四 14:00–15:30 产品周会"),
                        ),
                        AskChatMessage(
                            id = 3L,
                            role = AskChatRole.USER,
                            text = "口语一点，顺便带一句英文",
                        ),
                        AskChatMessage(
                            id = 4L,
                            role = AskChatRole.ASSISTANT,
                            text = "周四四点半之后我都有空，到时一起过方案！See you at 4:30 PM on Thursday.",
                        ),
                    ),
                ),
            )
        }
        AskSilanSnapshotCase.SETUP_PROMPT -> {
            bar.visibility = View.VISIBLE
            keyboard.visibility = View.VISIBLE
            panel.visibility = View.GONE
            bar.setAskSilanBarState(AskSilanBarState.SetupPrompt)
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
