package io.silan.ime.ai

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.silan.ime.CappedWidthFrameLayout
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.KeyboardLayoutSpec
import io.silan.ime.Palette
import io.silan.ime.R
import io.silan.ime.resolveKeyboardLayoutSpec
import io.silan.ime.voice.VoiceBarPresentation
import io.silan.ime.voice.VoiceInlineProgressBar
import io.silan.ime.voice.VoiceLevelView
import io.silan.ime.voice.VoiceListeningMode
import io.silan.ime.voice.VoiceMicButton
import io.silan.ime.voice.VoiceMicVisualState

/**
 * Equal-height replacement for [io.silan.ime.CandidateBar] + [io.silan.ime.KeyboardView] displaying
 * Silan's multi-turn chat assistant panel ("叫 Silan").
 *
 * Follows Silan's Canon C-B brand architecture:
 * - 95% pure achromatic neutral surfaces + 5% Forget-Me-Not Cobalt accent on primary actions & mark
 * - Persistent bottom follow-up composer bar with integrated voice mic across empty & active threads
 * - Dual-side scrollable chat bubbles with inline memory citations and per-reply quick actions
 * - Calm brand state copy (`在想` / `没做成`) and font weights limited to 400/500 via [ImeTypefaces]
 * - Preserves exact IME height across phone portrait, phone landscape, tablet portrait, and split landscape
 */
@SuppressLint("ViewConstructor")
class AskSilanPanel(
    context: Context,
    private val palette: Palette,
    private val onClose: () -> Unit = {},
    private val onOpenSettings: () -> Unit = {},
    private val onReturnToMenu: () -> Unit = {},
    private val onToggleClipboard: () -> Unit = {},
    private val onEnterInstructionTyping: () -> Unit = {},
    private val onSelectQuickCommand: (String) -> Unit = {},
    private val onBackfill: () -> Unit = {},
    private val onAlternative: () -> Unit = {},
    private val onShorter: () -> Unit = {},
    private val onRetry: () -> Unit = {},
    private val onSwitchDraft: (Int) -> Unit = {},
    private val onVoiceMicPressDown: () -> Boolean = { false },
    private val onVoiceMicDrag: (Float) -> Unit = {},
    private val onVoiceMicRelease: () -> Unit = {},
    private val onVoiceMicCancel: () -> Unit = {},
    private val onVoiceRequestPermission: () -> Unit = {},
    private val onVoiceConfirmModelDownload: () -> Unit = {},
    private val onVoiceCancelModelDownload: () -> Unit = {},
    private val onVoiceDismissPrompt: () -> Unit = {},
    private val onNewConversation: () -> Unit = {},
    private val onBackfillMessage: (Long) -> Unit = { _ -> onBackfill() },
    private val onCopyMessage: (Long) -> Unit = {},
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private val framelessMarkRes: Int
        get() = if (palette.isDark) R.drawable.silan_quarter_glass_dark else R.drawable.silan_quarter_glass

    private val cobaltCtaInk: Int
        get() = if (palette.isDark) 0xFF0E0E0F.toInt() else 0xFFFFFFFF.toInt()

    var layoutSpec: KeyboardLayoutSpec = resolveKeyboardLayoutSpec(0, isLandscape = false)
        set(value) {
            if (field == value) return
            field = value
            applyLayoutSpec(value)
        }

    var zhMode: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            val rendered = lastRenderedState
            if (rendered != null && rendered.stage == AskSilanPanelState.Visible.Stage.HEARING) {
                render(rendered)
            }
        }

    private var lastRenderedState: AskSilanPanelState.Visible? = null
    private var activeVoiceGuidanceAction: AskVoiceGuidanceAction? = null
    private var isWideLayout: Boolean = false
    private var isCompactLayout: Boolean = false
    private var liveStreamingBodyView: TextView? = null
    private var liveStreamingMessageId: Long? = null

    // --- Header Bar ---

    private val logoView = ImageView(context).apply {
        setImageResource(R.drawable.silan_mark)
        contentDescription = "Silan"
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private val titleText = TextView(context).apply {
        text = "Silan"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink)
        isSingleLine = true
    }

    private val sceneMetaText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val statusBadge = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.accent)
        gravity = Gravity.CENTER
        isSingleLine = true
        visibility = View.GONE
        setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        background = roundedBg(
            fill = palette.accentSoft,
            border = palette.accentBorder,
            radiusDp = 10f,
        )
    }

    private val prevDraftBtn = TextView(context).apply {
        text = "‹"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        setPadding(dp(8f), 0, dp(5f), 0)
        setOnClickListener { onSwitchDraft(-1) }
    }
    private val draftCounterText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        isSingleLine = true
    }
    private val nextDraftBtn = TextView(context).apply {
        text = "›"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        setPadding(dp(5f), 0, dp(8f), 0)
        setOnClickListener { onSwitchDraft(+1) }
    }
    private val versionSwitcher = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        background = roundedBg(
            fill = palette.fn,
            border = palette.fnBorder,
            radiusDp = 12f,
        )
        addView(prevDraftBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        addView(draftCounterText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(nextDraftBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    private val headerClipChip = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = ImeTypefaces.medium
        gravity = Gravity.CENTER
        isSingleLine = true
        visibility = View.GONE
        setPadding(dp(9f), 0, dp(9f), 0)
        setOnClickListener { onToggleClipboard() }
    }

    private val newChatButton = TextView(context).apply {
        text = "新对话"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        isSingleLine = true
        visibility = View.GONE
        contentDescription = "开启新对话"
        setPadding(dp(10f), 0, dp(10f), 0)
        background = stateRoundedBg(
            normalFill = palette.fn,
            pressedFill = palette.fnPressed,
            borderColor = palette.fnBorder,
            radiusDp = 13f,
        )
        setOnClickListener { onNewConversation() }
    }

    private val settingsButton = SettingsIconButton(context, palette).apply {
        contentDescription = "打开设置"
        setOnClickListener { onOpenSettings() }
    }

    private val closeButton = CloseIconButton(context, palette).apply {
        contentDescription = "关闭 Silan"
        setOnClickListener { onClose() }
    }

    private val headerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val logoPx = dp(FeelDimens.ASK_PANEL_LOGO_SIZE_DP)
        val iconBtnSize = dp(FeelDimens.ASK_PANEL_ICON_BTN_SIZE_DP)
        addView(
            logoView,
            LayoutParams(logoPx, logoPx).apply {
                marginEnd = dp(7f)
            },
        )
        addView(
            titleText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            sceneMetaText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            statusBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(
            versionSwitcher,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(24f)).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            headerClipChip,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(26f)).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            newChatButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(26f)).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            settingsButton,
            LayoutParams(iconBtnSize, iconBtnSize).apply {
                marginEnd = dp(6f)
            },
        )
        addView(closeButton, LayoutParams(iconBtnSize, iconBtnSize))
    }

    private val headerDivider = View(context).apply {
        setBackgroundColor(palette.candDivider)
    }

    // --- Context, Clipboard, Voice Guidance & Notices ---

    private val contextText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val clipboardChip = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_CLIP_CHIP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        gravity = Gravity.CENTER_VERTICAL
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
        val padX = dp(FeelDimens.ASK_PANEL_CLIP_CHIP_PAD_X_DP)
        setPadding(padX, 0, padX, 0)
        setOnClickListener { onToggleClipboard() }
    }

    private val contextRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            contextText,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            },
        )
        addView(
            clipboardChip,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(26f)),
        )
    }

    private val selectionWarnBanner = TextView(context).apply {
        text = "选区已变动，未自动覆盖原文；点「插入光标处」写入"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = ImeTypefaces.regular
        setTextColor(palette.warnInk)
        visibility = View.GONE
        background = roundedBg(
            fill = palette.warnSoft,
            border = 0,
            radiusDp = FeelDimens.REWRITE_PANEL_WARN_RADIUS_DP,
        )
        setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
    }

    private val clipboardNoticeText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.warnInk)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
        background = roundedBg(
            fill = palette.warnSoft,
            border = 0,
            radiusDp = FeelDimens.REWRITE_PANEL_WARN_RADIUS_DP,
        )
        setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
    }

    private val voiceGuidanceText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val voiceGuidanceProgress = VoiceInlineProgressBar(context, palette).apply {
        visibility = View.GONE
    }

    private val voiceGuidanceTextColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        addView(voiceGuidanceText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(
            voiceGuidanceProgress,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                dp(FeelDimens.VOICE_PROGRESS_BAR_HEIGHT_DP).coerceAtLeast(2),
            ).apply {
                topMargin = dp(FeelDimens.VOICE_PROGRESS_BAR_TOP_GAP_DP)
            },
        )
    }

    private val voiceGuidanceActionChip = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        gravity = Gravity.CENTER
        isSingleLine = true
        visibility = View.GONE
        val padX = dp(FeelDimens.ASK_PANEL_VOICE_GUIDANCE_CHIP_PAD_X_DP)
        setPadding(padX, 0, padX, 0)
        setOnClickListener {
            when (activeVoiceGuidanceAction) {
                AskVoiceGuidanceAction.REQUEST_PERMISSION -> onVoiceRequestPermission()
                AskVoiceGuidanceAction.CONFIRM_DOWNLOAD -> onVoiceConfirmModelDownload()
                AskVoiceGuidanceAction.CANCEL_DOWNLOAD -> onVoiceCancelModelDownload()
                null -> Unit
            }
        }
    }

    private val voiceGuidanceDismissBtn = TextView(context).apply {
        text = "×"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        contentDescription = "关闭提示"
        visibility = View.GONE
        setOnClickListener { onVoiceDismissPrompt() }
    }

    private val voiceGuidanceRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setPadding(dp(10f), dp(5f), dp(6f), dp(5f))
        addView(
            voiceGuidanceTextColumn,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            },
        )
        addView(
            voiceGuidanceActionChip,
            LayoutParams(
                LayoutParams.WRAP_CONTENT,
                dp(FeelDimens.ASK_PANEL_VOICE_GUIDANCE_CHIP_HEIGHT_DP),
            ),
        )
        addView(
            voiceGuidanceDismissBtn,
            LayoutParams(
                dp(FeelDimens.ASK_PANEL_VOICE_GUIDANCE_CHIP_HEIGHT_DP),
                dp(FeelDimens.ASK_PANEL_VOICE_GUIDANCE_CHIP_HEIGHT_DP),
            ).apply {
                marginStart = dp(4f)
            },
        )
    }

    // --- Center Area A: Empty Chat Welcome + Quick Prompt Grid ---

    private val heroMarkView = ImageView(context).apply {
        setImageResource(framelessMarkRes)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private val heroPromptText = TextView(context).apply {
        text = "告诉我你想写什么，或直接聊聊"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val heroRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val markW = dp(20f)
        val markH = dp(19f)
        addView(
            heroMarkView,
            LayoutParams(markW, markH).apply {
                marginEnd = dp(8f)
            },
        )
        addView(heroPromptText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private val quickCommandsList = LinearLayout(context).apply {
        orientation = VERTICAL
    }

    private val quickCommandsScroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(
            quickCommandsList,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private val emptyStateContainer = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(
            heroRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
                bottomMargin = dp(8f)
            },
        )
        addView(quickCommandsScroller, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    // --- Center Area B: Multi-Turn Scrollable Chat Thread ---

    private val chatList = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, dp(2f), 0, dp(6f))
    }

    private val chatScroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        visibility = View.GONE
        addView(
            chatList,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    // --- Center Area C: Full-Height Hearing Feedback (when empty) & Docked Hearing Strip (in chat) ---

    private val hearingFeedbackText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        gravity = Gravity.CENTER
        isSingleLine = true
    }

    private val hearingCancelButton = TextView(context).apply {
        text = "取消"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        isSingleLine = true
        contentDescription = "取消语音"
        visibility = View.GONE
        setPadding(dp(16f), 0, dp(16f), 0)
        background = stateRoundedBg(
            normalFill = palette.fn,
            pressedFill = palette.fnPressed,
            borderColor = palette.fnBorder,
            radiusDp = 14f,
        )
        setOnClickListener { onVoiceMicCancel() }
    }

    private val hearingStatusArea = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        addView(hearingFeedbackText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(
            hearingCancelButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(28f)).apply {
                topMargin = dp(6f)
            },
        )
    }

    private val hearingInlineBar = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
    }

    private val centerStageFrame = FrameLayout(context).apply {
        addView(
            emptyStateContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            chatScroller,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            hearingStatusArea,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    // --- Persistent Bottom Composer Bar (Text Follow-Up + Voice Mic) ---

    private val hearingLevelView = VoiceLevelView(context, palette).apply {
        visibility = View.GONE
    }

    private val instructionEntryText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_INPUT_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val instructionEntryHint = TextView(context).apply {
        text = "输入"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.hintInk)
        isSingleLine = true
    }

    private val instructionTapZone = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = false
        contentDescription = "输入消息或追问"
        setPadding(dp(14f), 0, dp(6f), 0)
        addView(
            hearingLevelView,
            LayoutParams(
                dp(FeelDimens.VOICE_LEVEL_VIEW_WIDTH_DP),
                dp(FeelDimens.VOICE_LEVEL_VIEW_HEIGHT_DP),
            ).apply {
                marginEnd = dp(FeelDimens.VOICE_INLINE_GAP_DP)
            },
        )
        addView(
            instructionEntryText,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            },
        )
        addView(instructionEntryHint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        setOnClickListener { onEnterInstructionTyping() }
    }

    private val voiceMicButton = VoiceMicButton(
        context = context,
        pal = palette,
        onPressDown = { onVoiceMicPressDown() },
        onDrag = { dyDp -> onVoiceMicDrag(dyDp) },
        onRelease = { onVoiceMicRelease() },
        onCancel = { onVoiceMicCancel() },
    ).apply {
        contentDescription = "点按或按住说话"
        activeCircleDp = FeelDimens.ASK_PANEL_MIC_ACTIVE_CIRCLE_DP
        iconSizeDp = FeelDimens.ASK_PANEL_MIC_ICON_SIZE_DP
    }

    private val instructionEntryRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg(
            fill = palette.key,
            border = palette.keyBorder,
            radiusDp = 20f,
        )
        addView(instructionTapZone, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(
            voiceMicButton,
            LayoutParams(dp(FeelDimens.ASK_PANEL_MIC_TOUCH_DP), LayoutParams.MATCH_PARENT),
        )
    }

    // --- Root Column ---

    private val innerColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(
            headerRow,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(32f)),
        )
        addView(
            headerDivider,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)).apply {
                topMargin = dp(4f)
                bottomMargin = dp(5f)
            },
        )
        addView(
            contextRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5f)
            },
        )
        addView(
            selectionWarnBanner,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5f)
            },
        )
        addView(
            clipboardNoticeText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5f)
            },
        )
        addView(
            voiceGuidanceRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5f)
            },
        )
        addView(
            centerStageFrame,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f),
        )
        addView(
            hearingInlineBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3f)
            },
        )
        addView(
            instructionEntryRow,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(38f)).apply {
                topMargin = dp(6f)
            },
        )
    }

    private val innerFrame = CappedWidthFrameLayout(context).apply {
        addView(
            innerColumn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(palette.kb)
        addView(innerFrame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyLayoutSpec(layoutSpec)
    }

    fun render(state: AskSilanPanelState.Visible) {
        val prev = lastRenderedState
        lastRenderedState = state

        val messages = effectiveMessages(state)
        val hasConversation = messages.isNotEmpty()
        val isHearing = state.stage == AskSilanPanelState.Visible.Stage.HEARING
        val isBusy = state.stage == AskSilanPanelState.Visible.Stage.LOADING ||
            state.stage == AskSilanPanelState.Visible.Stage.STREAMING

        renderHeader(state, messages, hasConversation, isHearing, isBusy)
        renderContextAndBanners(state, hasConversation, isHearing, isBusy)
        renderCenterStage(state, prev, messages, hasConversation, isHearing)
        renderComposer(state, hasConversation, isHearing, isBusy)
    }

    private fun renderHeader(
        state: AskSilanPanelState.Visible,
        messages: List<AskChatMessage>,
        hasConversation: Boolean,
        isHearing: Boolean,
        isBusy: Boolean,
    ) {
        val turnCount = messages.count { it.role == AskChatRole.USER }
        sceneMetaText.text = when {
            hasConversation && turnCount > 1 -> "· ${turnCount} 轮"
            else -> "· ${state.scene.label}"
        }

        when {
            isHearing && !state.hearingCancelPending -> {
                statusBadge.text = if (state.hearingFlushing) "识别中" else "正在听"
                statusBadge.setTextColor(palette.accent)
                statusBadge.background = roundedBg(palette.accentSoft, palette.accentBorder, 10f)
                statusBadge.visibility = View.VISIBLE
            }
            isBusy -> {
                statusBadge.text = if (state.isMakingShorter) "精简中" else "在想"
                statusBadge.setTextColor(palette.accent)
                statusBadge.background = roundedBg(palette.accentSoft, palette.accentBorder, 10f)
                statusBadge.visibility = View.VISIBLE
            }
            else -> {
                statusBadge.visibility = View.GONE
            }
        }

        if (state.canSwitchVersion) {
            versionSwitcher.visibility = View.VISIBLE
            draftCounterText.text = "${state.currentDraftIndex + 1}/${state.drafts.size}"
            prevDraftBtn.alpha = if (state.currentDraftIndex > 0) 1f else 0.35f
            prevDraftBtn.isEnabled = state.currentDraftIndex > 0
            nextDraftBtn.alpha = if (state.currentDraftIndex < state.drafts.lastIndex) 1f else 0.35f
            nextDraftBtn.isEnabled = state.currentDraftIndex < state.drafts.lastIndex
        } else {
            versionSwitcher.visibility = View.GONE
        }

        val showHeaderClip = hasConversation && (state.clipboardAvailable || state.quotedClipboard != null)
        headerClipChip.visibility = if (showHeaderClip) View.VISIBLE else View.GONE
        if (showHeaderClip) {
            val clipInteractive = !isHearing && !isBusy
            headerClipChip.isEnabled = clipInteractive
            headerClipChip.alpha = if (clipInteractive) 1f else 0.55f
            if (state.quotedClipboard != null) {
                headerClipChip.text = "✓ 剪贴板"
                headerClipChip.setTextColor(palette.accent)
                headerClipChip.background = stateRoundedBg(
                    normalFill = palette.accentSoft,
                    pressedFill = palette.keyPressed,
                    borderColor = palette.accentBorder,
                    radiusDp = 13f,
                )
            } else {
                headerClipChip.text = "+ 剪贴板"
                headerClipChip.setTextColor(palette.ink2)
                headerClipChip.background = stateRoundedBg(
                    normalFill = palette.fn,
                    pressedFill = palette.fnPressed,
                    borderColor = palette.fnBorder,
                    radiusDp = 13f,
                )
            }
        }

        newChatButton.visibility = if (hasConversation) View.VISIBLE else View.GONE
    }

    private fun renderContextAndBanners(
        state: AskSilanPanelState.Visible,
        hasConversation: Boolean,
        isHearing: Boolean,
        isBusy: Boolean,
    ) {
        val showClipChip = state.clipboardAvailable || state.quotedClipboard != null
        val showContextRow = !hasConversation
        contextRow.visibility = if (showContextRow) View.VISIBLE else View.GONE
        if (showContextRow) {
            contextText.text = state.contextPreview
            clipboardChip.visibility = if (showClipChip) View.VISIBLE else View.GONE
            if (showClipChip) {
                val clipInteractive = !isHearing && !isBusy
                clipboardChip.isEnabled = clipInteractive
                clipboardChip.alpha = if (clipInteractive) 1f else 0.55f
                clipboardChip.maxWidth = dp(if (isWideLayout) 300f else 172f)
                if (state.quotedClipboard != null) {
                    clipboardChip.text = "✓ 剪贴板：${state.quotedClipboardExcerpt.orEmpty()}"
                    clipboardChip.setTextColor(palette.accent)
                    clipboardChip.background = stateRoundedBg(
                        normalFill = palette.accentSoft,
                        pressedFill = palette.keyPressed,
                        borderColor = palette.accentBorder,
                        radiusDp = 13f,
                    )
                } else {
                    clipboardChip.text = "+ 引用剪贴板"
                    clipboardChip.setTextColor(palette.ink)
                    clipboardChip.background = stateRoundedBg(
                        normalFill = palette.key,
                        pressedFill = palette.keyPressed,
                        borderColor = palette.keyBorder,
                        radiusDp = 13f,
                    )
                }
            }
        }

        selectionWarnBanner.visibility =
            if (state.selectionChanged && hasConversation && state.stage != AskSilanPanelState.Visible.Stage.ERROR) {
                View.VISIBLE
            } else {
                View.GONE
            }

        renderNoticeOrVoiceGuidance(state, isHearing)
    }

    private fun renderNoticeOrVoiceGuidance(
        state: AskSilanPanelState.Visible,
        isHearing: Boolean,
    ) {
        val guidance = if (isHearing) null else state.voiceGuidance
        if (guidance != null) {
            clipboardNoticeText.visibility = View.GONE
            voiceGuidanceRow.visibility = View.VISIBLE
            activeVoiceGuidanceAction = guidance.action
            voiceGuidanceRow.background = roundedBg(
                fill = if (guidance.isError) palette.errorSoft else palette.fn,
                border = if (guidance.isError) 0 else palette.fnBorder,
                radiusDp = FeelDimens.REWRITE_PANEL_WARN_RADIUS_DP,
            )
            voiceGuidanceText.text = guidance.message
            voiceGuidanceText.setTextColor(if (guidance.isError) palette.errorInk else palette.ink2)

            val progress = guidance.downloadProgressFraction
            if (progress != null) {
                voiceGuidanceProgress.visibility = View.VISIBLE
                voiceGuidanceProgress.progress = progress
            } else {
                voiceGuidanceProgress.visibility = View.GONE
            }

            if (guidance.actionLabel != null && guidance.action != null) {
                voiceGuidanceActionChip.visibility = View.VISIBLE
                voiceGuidanceActionChip.text = guidance.actionLabel
                val isCancel = guidance.action == AskVoiceGuidanceAction.CANCEL_DOWNLOAD
                voiceGuidanceActionChip.setTextColor(if (isCancel) palette.ink2 else palette.accent)
                voiceGuidanceActionChip.background = stateRoundedBg(
                    normalFill = if (isCancel) palette.key else palette.accentSoft,
                    pressedFill = palette.keyPressed,
                    borderColor = if (isCancel) palette.keyBorder else palette.accentBorder,
                    radiusDp = 12f,
                )
            } else {
                voiceGuidanceActionChip.visibility = View.GONE
            }
            voiceGuidanceDismissBtn.visibility = if (guidance.showDismiss) View.VISIBLE else View.GONE
            return
        }

        activeVoiceGuidanceAction = null
        voiceGuidanceRow.visibility = View.GONE
        val notice = if (isHearing) null else state.clipboardNotice
        if (notice.isNullOrBlank()) {
            clipboardNoticeText.visibility = View.GONE
        } else {
            clipboardNoticeText.visibility = View.VISIBLE
            clipboardNoticeText.text = notice
        }
    }

    private fun renderCenterStage(
        state: AskSilanPanelState.Visible,
        prev: AskSilanPanelState.Visible?,
        messages: List<AskChatMessage>,
        hasConversation: Boolean,
        isHearing: Boolean,
    ) {
        if (!hasConversation) {
            chatScroller.visibility = View.GONE
            hearingInlineBar.visibility = View.GONE
            liveStreamingBodyView = null
            liveStreamingMessageId = null
            if (isHearing) {
                emptyStateContainer.visibility = View.GONE
                hearingStatusArea.visibility = View.VISIBLE
                renderHearingFeedback(state)
            } else {
                hearingStatusArea.visibility = View.GONE
                emptyStateContainer.visibility = View.VISIBLE
                heroRow.visibility = if (isCompactLayout) View.GONE else View.VISIBLE
                if (prev?.quickCommands != state.quickCommands || quickCommandsList.childCount == 0) {
                    rebuildQuickCommands(state.quickCommands)
                }
            }
            return
        }

        // Active multi-turn conversation thread
        emptyStateContainer.visibility = View.GONE
        hearingStatusArea.visibility = View.GONE
        chatScroller.visibility = View.VISIBLE

        if (isHearing) {
            renderHearingInlineStrip(state)
        } else {
            hearingInlineBar.visibility = View.GONE
        }

        // Fast-path O(1) update during SSE streaming deltas without rebuilding the chat list.
        val lastMsg = messages.lastOrNull()
        val prevMessages = prev?.let(::effectiveMessages)
        val canFastPatchStreaming = prev != null &&
            state.stage == AskSilanPanelState.Visible.Stage.STREAMING &&
            prev.stage == AskSilanPanelState.Visible.Stage.STREAMING &&
            prevMessages?.size == messages.size &&
            lastMsg != null &&
            lastMsg.isStreaming &&
            liveStreamingMessageId == lastMsg.id &&
            liveStreamingBodyView != null

        if (canFastPatchStreaming) {
            liveStreamingBodyView?.text = buildStreamingSpannable(lastMsg!!.text)
            chatScroller.post { chatScroller.fullScroll(View.FOCUS_DOWN) }
            return
        }

        rebuildChatMessages(state, messages)
        if (prevMessages == null ||
            prevMessages.size != messages.size ||
            prev?.stage != state.stage ||
            prev.currentDraftIndex != state.currentDraftIndex
        ) {
            chatScroller.post { chatScroller.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun rebuildChatMessages(
        state: AskSilanPanelState.Visible,
        messages: List<AskChatMessage>,
    ) {
        chatList.removeAllViews()
        liveStreamingBodyView = null
        liveStreamingMessageId = null

        val lastAssistantIndex = messages.indexOfLast { it.role == AskChatRole.ASSISTANT }
        val isHearing = state.stage == AskSilanPanelState.Visible.Stage.HEARING
        val itemGap = dp(if (isCompactLayout) 6f else 8f)

        messages.forEachIndexed { idx, msg ->
            val rowView = when (msg.role) {
                AskChatRole.USER -> buildUserBubbleRow(msg)
                AskChatRole.ASSISTANT -> buildAssistantBubbleRow(
                    state = state,
                    msg = msg,
                    isLatestAssistant = idx == lastAssistantIndex,
                    isHearing = isHearing,
                )
            }
            chatList.addView(
                rowView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = itemGap
                },
            )
        }
    }

    private fun buildUserBubbleRow(msg: AskChatMessage): LinearLayout {
        val bubble = LinearLayout(context).apply {
            orientation = VERTICAL
            background = asymmetricRoundedBg(
                fill = palette.chatUserBubble,
                border = palette.chatUserBorder,
                tlDp = 14f,
                trDp = 14f,
                brDp = 4f,
                blDp = 14f,
            )
            setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
        }

        val clipExcerpt = msg.quotedClipboardExcerpt?.trim().orEmpty()
        if (clipExcerpt.isNotEmpty()) {
            bubble.addView(
                TextView(context).apply {
                    text = "引用剪贴板 · $clipExcerpt"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.accent)
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(3f)
                },
            )
        }

        bubble.addView(
            TextView(context).apply {
                text = msg.text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = ImeTypefaces.regular
                setTextColor(palette.ink)
                setLineSpacing(0f, 1.3f)
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )

        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
            setPadding(dp(if (isWideLayout) 72f else 36f), 0, 0, 0)
            addView(bubble, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun buildAssistantBubbleRow(
        state: AskSilanPanelState.Visible,
        msg: AskChatMessage,
        isLatestAssistant: Boolean,
        isHearing: Boolean,
    ): LinearLayout {
        val avatar = ImageView(context).apply {
            setImageResource(framelessMarkRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Silan"
        }

        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = asymmetricRoundedBg(
                fill = if (msg.isError) palette.errorSoft else palette.key,
                border = if (msg.isError) palette.errorBorder else palette.keyBorder,
                tlDp = 4f,
                trDp = 14f,
                brDp = 14f,
                blDp = 14f,
            )
            setPadding(dp(11f), dp(9f), dp(11f), dp(9f))
        }

        when {
            msg.isError -> {
                val err = msg.error ?: state.error ?: AiError.Unknown("unknown")
                card.addView(
                    TextView(context).apply {
                        text = "没做成 · ${err.userMessage.ifBlank { "生成失败，请重试" }}"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        typeface = ImeTypefaces.medium
                        setTextColor(palette.errorInk)
                        setLineSpacing(0f, 1.3f)
                    },
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
                card.addView(
                    TextView(context).apply {
                        text = if (isConfigError(err)) {
                            "请检查设置中的服务配置或密钥"
                        } else {
                            "可点击下方「重试」，或继续输入新消息"
                        }
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink2)
                        setLineSpacing(0f, 1.25f)
                    },
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(3f)
                    },
                )
                if (isLatestAssistant) {
                    card.addView(
                        buildErrorActionRow(state, err),
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(8f)
                        },
                    )
                }
            }

            msg.isStreaming && msg.text.isEmpty() -> {
                card.addView(
                    SkeletonLinesView(context, palette),
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
            }

            msg.isStreaming -> {
                val body = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                    setLineSpacing(0f, 1.36f)
                    text = buildStreamingSpannable(msg.text)
                }
                liveStreamingBodyView = body
                liveStreamingMessageId = msg.id
                card.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }

            else -> {
                card.addView(
                    TextView(context).apply {
                        text = msg.text
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                        setLineSpacing(0f, 1.36f)
                    },
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )

                val cleanedCitations = msg.citations.map { it.trim() }.filter { it.isNotEmpty() }
                if (cleanedCitations.isNotEmpty()) {
                    card.addView(
                        buildCitationsBlock(cleanedCitations),
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(8f)
                        },
                    )
                }

                if (!isHearing && msg.text.isNotBlank()) {
                    card.addView(
                        buildMessageActionsRow(
                            state = state,
                            msg = msg,
                            isLatestAssistant = isLatestAssistant,
                        ),
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(8f)
                        },
                    )
                }
            }
        }

        val cardLp = if (msg.isStreaming && msg.text.isEmpty()) {
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        } else {
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.START or Gravity.TOP
            setPadding(0, 0, dp(if (isWideLayout) 40f else 10f), 0)
            addView(
                avatar,
                LayoutParams(dp(18f), dp(17f)).apply {
                    topMargin = dp(5f)
                    marginEnd = dp(7f)
                },
            )
            addView(card, cardLp)
        }
    }

    private fun buildMessageActionsRow(
        state: AskSilanPanelState.Visible,
        msg: AskChatMessage,
        isLatestAssistant: Boolean,
    ): HorizontalScrollView {
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val gap = dp(6f)
        val pillH = dp(28f)
        val canInsert = state.stage != AskSilanPanelState.Visible.Stage.LOADING &&
            state.stage != AskSilanPanelState.Visible.Stage.STREAMING &&
            state.stage != AskSilanPanelState.Visible.Stage.HEARING

        val insertLabel = if (state.backfillMode == AskBackfillMode.REPLACE_SELECTION && state.selectionChanged) {
            "插入光标处"
        } else {
            state.backfillMode.buttonLabel
        }
        val insertBtn = TextView(context).apply {
            text = insertLabel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.medium
            setTextColor(if (canInsert) cobaltCtaInk else palette.btnDisabledInk)
            gravity = Gravity.CENTER
            isSingleLine = true
            isEnabled = canInsert
            setPadding(dp(11f), 0, dp(11f), 0)
            background = if (canInsert) {
                stateRoundedBg(
                    normalFill = palette.accent,
                    pressedFill = if (palette.isDark) 0xFF7AA6EA.toInt() else 0xFF244E91.toInt(),
                    borderColor = 0,
                    radiusDp = 14f,
                )
            } else {
                roundedBg(palette.btnDisabled, 0, 14f)
            }
            setOnClickListener {
                if (canInsert) {
                    if (msg.id > 0L) onBackfillMessage(msg.id) else onBackfill()
                }
            }
        }
        actions.addView(insertBtn, LayoutParams(LayoutParams.WRAP_CONTENT, pillH))

        val isCopied = state.copiedMessageId != null && state.copiedMessageId == msg.id
        val copyBtn = TextView(context).apply {
            text = if (isCopied) "已复制" else "复制"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.medium
            setTextColor(if (isCopied) palette.successInk else palette.ink2)
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(dp(10f), 0, dp(10f), 0)
            background = stateRoundedBg(
                normalFill = if (isCopied) palette.successSoft else palette.fn,
                pressedFill = palette.fnPressed,
                borderColor = if (isCopied) 0 else palette.fnBorder,
                radiusDp = 14f,
            )
            setOnClickListener {
                if (msg.id > 0L) onCopyMessage(msg.id)
            }
        }
        actions.addView(
            copyBtn,
            LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginStart = gap },
        )

        if (isLatestAssistant) {
            val canRefine = state.canRefine
            val altBtn = TextView(context).apply {
                text = "换一种"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = ImeTypefaces.regular
                setTextColor(if (canRefine) palette.ink2 else palette.hintInk)
                alpha = if (canRefine) 1f else 0.55f
                gravity = Gravity.CENTER
                isSingleLine = true
                isEnabled = canRefine
                setPadding(dp(10f), 0, dp(10f), 0)
                background = stateRoundedBg(
                    normalFill = palette.fn,
                    pressedFill = palette.fnPressed,
                    borderColor = palette.fnBorder,
                    radiusDp = 14f,
                )
                setOnClickListener { if (canRefine) onAlternative() }
            }
            val shortBtn = TextView(context).apply {
                text = "更短"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = ImeTypefaces.regular
                setTextColor(if (canRefine) palette.ink2 else palette.hintInk)
                alpha = if (canRefine) 1f else 0.55f
                gravity = Gravity.CENTER
                isSingleLine = true
                isEnabled = canRefine
                setPadding(dp(10f), 0, dp(10f), 0)
                background = stateRoundedBg(
                    normalFill = palette.fn,
                    pressedFill = palette.fnPressed,
                    borderColor = palette.fnBorder,
                    radiusDp = 14f,
                )
                setOnClickListener { if (canRefine) onShorter() }
            }
            actions.addView(
                altBtn,
                LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginStart = gap },
            )
            actions.addView(
                shortBtn,
                LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginStart = gap },
            )
        }

        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(
                actions,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun buildErrorActionRow(
        state: AskSilanPanelState.Visible,
        err: AiError,
    ): LinearLayout {
        val pillH = dp(28f)
        val gap = dp(6f)
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = "重试"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.btnInk)
                    gravity = Gravity.CENTER
                    setPadding(dp(12f), 0, dp(12f), 0)
                    background = stateRoundedBg(palette.btn, palette.ink2, 0, 14f)
                    setOnClickListener { onRetry() }
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, pillH),
            )
            when {
                isConfigError(err) -> {
                    addView(
                        TextView(context).apply {
                            text = "打开设置"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            typeface = ImeTypefaces.regular
                            setTextColor(palette.ink)
                            gravity = Gravity.CENTER
                            setPadding(dp(10f), 0, dp(10f), 0)
                            background = stateRoundedBg(palette.key, palette.keyPressed, palette.keyBorder, 14f)
                            setOnClickListener { onOpenSettings() }
                        },
                        LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginStart = gap },
                    )
                }
                state.canReturnToDraftFromError -> {
                    addView(
                        TextView(context).apply {
                            text = "查看上一稿"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            typeface = ImeTypefaces.regular
                            setTextColor(palette.ink)
                            gravity = Gravity.CENTER
                            setPadding(dp(10f), 0, dp(10f), 0)
                            background = stateRoundedBg(palette.key, palette.keyPressed, palette.keyBorder, 14f)
                            setOnClickListener { onSwitchDraft(-1) }
                        },
                        LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginStart = gap },
                    )
                }
            }
            if (state.messages.size <= 2) {
                addView(
                    TextView(context).apply {
                        text = "返回"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink2)
                        gravity = Gravity.CENTER
                        setPadding(dp(10f), 0, dp(10f), 0)
                        background = stateRoundedBg(palette.fn, palette.fnPressed, palette.fnBorder, 14f)
                        setOnClickListener { onReturnToMenu() }
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginStart = gap },
                )
            }
        }
    }

    private fun buildCitationsBlock(citations: List<String>): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        box.addView(
            View(context).apply { setBackgroundColor(palette.candDivider) },
            LayoutParams(LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)).apply {
                bottomMargin = dp(6f)
            },
        )
        val dotSize = dp(FeelDimens.ASK_PANEL_CITATION_DOT_SIZE_DP).coerceAtLeast(3)
        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.accent)
            }
        }
        val headerLabel = TextView(context).apply {
            text = "记忆依据"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_CITATION_LABEL_TEXT_SIZE_SP)
            typeface = ImeTypefaces.medium
            setTextColor(palette.hintInk)
            isSingleLine = true
        }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(dot, LayoutParams(dotSize, dotSize).apply { marginEnd = dp(5f) })
            addView(headerLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        box.addView(
            header,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(3f)
            },
        )
        citations.forEachIndexed { idx, item ->
            val bullet = TextView(context).apply {
                text = "·"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_CITATION_TEXT_SIZE_SP)
                typeface = ImeTypefaces.medium
                setTextColor(palette.hintInk)
                setLineSpacing(0f, 1.25f)
            }
            val line = TextView(context).apply {
                text = item
                setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_CITATION_TEXT_SIZE_SP)
                typeface = ImeTypefaces.regular
                setTextColor(palette.ink2)
                setLineSpacing(0f, 1.25f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.TOP
                addView(
                    bullet,
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(5f)
                    },
                )
                addView(line, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            box.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dp(2f)
                },
            )
        }
        return box
    }

    private fun renderComposer(
        state: AskSilanPanelState.Visible,
        hasConversation: Boolean,
        isHearing: Boolean,
        isBusy: Boolean,
    ) {
        val showMic = (state.voiceMicVisible || isHearing) && !isBusy
        voiceMicButton.visibility = if (showMic) View.VISIBLE else View.GONE
        if (!isHearing) {
            voiceMicButton.resetTouchTracking()
        }
        instructionTapZone.setPadding(
            dp(14f),
            0,
            dp(if (showMic) 4f else 14f),
            0,
        )

        if (isHearing) {
            instructionTapZone.isClickable = false
            instructionEntryRow.background = if (state.hearingCancelPending) {
                roundedBg(
                    fill = palette.errorSoft,
                    border = palette.errorBorder,
                    radiusDp = 20f,
                    strokeDp = FeelDimens.ASK_PANEL_HEARING_BORDER_DP,
                )
            } else {
                roundedBg(
                    fill = palette.key,
                    border = palette.accentBorder,
                    radiusDp = 20f,
                    strokeDp = FeelDimens.ASK_PANEL_HEARING_BORDER_DP,
                )
            }

            val isLatched = !state.hearingCancelPending &&
                !state.hearingFlushing &&
                state.hearingMode == VoiceListeningMode.LATCHED
            val isHolding = !state.hearingCancelPending &&
                !state.hearingFlushing &&
                state.hearingMode == VoiceListeningMode.HOLDING

            voiceMicButton.visualState = when {
                state.hearingCancelPending -> VoiceMicVisualState.CANCEL_PENDING
                state.hearingFlushing -> VoiceMicVisualState.DISABLED
                isLatched -> VoiceMicVisualState.LATCHED
                else -> VoiceMicVisualState.LISTENING
            }
            voiceMicButton.contentDescription = if (isLatched) {
                VoiceBarPresentation.latchedFinishHint(zhMode)
            } else {
                "点按或按住说话"
            }

            val showLevel = !state.hearingCancelPending && !state.hearingFlushing
            if (showLevel) {
                hearingLevelView.visibility = View.VISIBLE
                hearingLevelView.setLevel(state.hearingRmsLevel)
            } else {
                hearingLevelView.setLevel(0f)
                hearingLevelView.visibility = View.GONE
            }

            when {
                state.hearingCancelPending -> {
                    instructionEntryText.ellipsize = TextUtils.TruncateAt.START
                    instructionEntryText.typeface = ImeTypefaces.regular
                    instructionEntryText.setTextColor(palette.hintInk)
                    instructionEntryText.text = if (state.hearingText.isNotBlank()) "${state.hearingText}…" else "正在听…"
                    instructionEntryHint.visibility = View.GONE
                }
                state.hearingFlushing -> {
                    instructionEntryText.ellipsize = TextUtils.TruncateAt.START
                    instructionEntryText.typeface = ImeTypefaces.regular
                    instructionEntryText.setTextColor(palette.ink2)
                    instructionEntryText.text = if (state.hearingText.isNotBlank()) "${state.hearingText}…" else "正在识别…"
                    instructionEntryHint.visibility = View.GONE
                }
                isLatched -> {
                    val finishHint = VoiceBarPresentation.latchedFinishHint(zhMode)
                    val silenceHint = VoiceBarPresentation.latchedSilenceWarningHint(zhMode)
                    when {
                        state.hearingZeroAudioWarning -> {
                            instructionEntryText.ellipsize = TextUtils.TruncateAt.END
                            instructionEntryText.typeface = ImeTypefaces.medium
                            instructionEntryText.setTextColor(palette.warnInk)
                            instructionEntryText.text = "未检测到声音，请检查麦克风"
                            instructionEntryHint.text = finishHint
                            instructionEntryHint.visibility = View.VISIBLE
                        }
                        state.hearingNearingMaxDuration -> {
                            instructionEntryText.ellipsize = TextUtils.TruncateAt.END
                            instructionEntryText.typeface = ImeTypefaces.medium
                            instructionEntryText.setTextColor(palette.warnInk)
                            instructionEntryText.text = "即将到达单次上限"
                            instructionEntryHint.text = finishHint
                            instructionEntryHint.visibility = View.VISIBLE
                        }
                        state.hearingSilenceWarning && state.hearingText.isNotBlank() -> {
                            instructionEntryText.ellipsize = TextUtils.TruncateAt.START
                            instructionEntryText.typeface = ImeTypefaces.regular
                            instructionEntryText.setTextColor(palette.ink)
                            instructionEntryText.text = "${state.hearingText}…"
                            instructionEntryHint.text = silenceHint
                            instructionEntryHint.visibility = View.VISIBLE
                        }
                        state.hearingSilenceWarning -> {
                            instructionEntryText.ellipsize = TextUtils.TruncateAt.END
                            instructionEntryText.typeface = ImeTypefaces.regular
                            instructionEntryText.setTextColor(palette.ink2)
                            instructionEntryText.text = silenceHint
                            instructionEntryHint.visibility = View.GONE
                        }
                        state.hearingText.isNotBlank() -> {
                            instructionEntryText.ellipsize = TextUtils.TruncateAt.START
                            instructionEntryText.typeface = ImeTypefaces.regular
                            instructionEntryText.setTextColor(palette.ink)
                            instructionEntryText.text = "${state.hearingText}…"
                            instructionEntryHint.text = finishHint
                            instructionEntryHint.visibility = View.VISIBLE
                        }
                        else -> {
                            instructionEntryText.ellipsize = TextUtils.TruncateAt.END
                            instructionEntryText.typeface = ImeTypefaces.regular
                            instructionEntryText.setTextColor(palette.ink2)
                            instructionEntryText.text = if (zhMode) "正在听…" else "Listening…"
                            instructionEntryHint.text = finishHint
                            instructionEntryHint.visibility = View.VISIBLE
                        }
                    }
                }
                state.hearingZeroAudioWarning -> {
                    instructionEntryText.ellipsize = TextUtils.TruncateAt.END
                    instructionEntryText.typeface = ImeTypefaces.medium
                    instructionEntryText.setTextColor(palette.warnInk)
                    instructionEntryText.text = "未检测到声音，请检查麦克风"
                    instructionEntryHint.visibility = View.GONE
                }
                state.hearingNearingMaxDuration -> {
                    instructionEntryText.ellipsize = TextUtils.TruncateAt.END
                    instructionEntryText.typeface = ImeTypefaces.medium
                    instructionEntryText.setTextColor(palette.warnInk)
                    instructionEntryText.text = if (isHolding) "即将到达单次上限 · 松手结束" else "即将到达单次上限"
                    instructionEntryHint.visibility = View.GONE
                }
                state.hearingText.isNotBlank() -> {
                    instructionEntryText.ellipsize = TextUtils.TruncateAt.START
                    instructionEntryText.typeface = ImeTypefaces.regular
                    instructionEntryText.setTextColor(palette.ink)
                    instructionEntryText.text = "${state.hearingText}…"
                    if (isHolding) {
                        instructionEntryHint.text = "上滑取消"
                        instructionEntryHint.visibility = View.VISIBLE
                    } else {
                        instructionEntryHint.visibility = View.GONE
                    }
                }
                else -> {
                    instructionEntryText.ellipsize = TextUtils.TruncateAt.END
                    instructionEntryText.typeface = ImeTypefaces.regular
                    instructionEntryText.setTextColor(palette.ink2)
                    if (isHolding) {
                        instructionEntryText.text = "正在听…松手发送"
                        instructionEntryHint.text = "上滑取消"
                        instructionEntryHint.visibility = View.VISIBLE
                    } else {
                        instructionEntryText.text = "正在听…"
                        instructionEntryHint.visibility = View.GONE
                    }
                }
            }
            return
        }

        instructionTapZone.isClickable = !isBusy
        instructionEntryRow.alpha = if (isBusy) 0.65f else 1f
        instructionEntryRow.background = roundedBg(
            fill = palette.key,
            border = palette.keyBorder,
            radiusDp = 20f,
        )
        voiceMicButton.visualState = VoiceMicVisualState.IDLE
        voiceMicButton.contentDescription = "点按或按住说话"
        hearingLevelView.setLevel(0f)
        hearingLevelView.visibility = View.GONE
        instructionEntryText.ellipsize = TextUtils.TruncateAt.END
        instructionEntryText.typeface = ImeTypefaces.regular

        when {
            isBusy -> {
                instructionEntryText.text = "Silan 在想…"
                instructionEntryText.setTextColor(palette.hintInk)
                instructionEntryHint.visibility = View.GONE
            }
            state.instructionDraft.isNotBlank() -> {
                instructionEntryText.text = state.instructionDraft
                instructionEntryText.setTextColor(palette.ink)
                instructionEntryHint.visibility = View.GONE
            }
            hasConversation -> {
                instructionEntryText.text = if (showMic) {
                    AskSilanController.FOLLOWUP_VOICE_PLACEHOLDER
                } else {
                    AskSilanController.FOLLOWUP_PLACEHOLDER
                }
                instructionEntryText.setTextColor(palette.hintInk)
                instructionEntryHint.visibility = if (showMic) View.GONE else View.VISIBLE
                instructionEntryHint.text = "输入 ›"
            }
            else -> {
                instructionEntryText.text = if (showMic) {
                    AskSilanController.INSTRUCTION_VOICE_PLACEHOLDER
                } else {
                    AskSilanController.INSTRUCTION_PLACEHOLDER
                }
                instructionEntryText.setTextColor(palette.hintInk)
                instructionEntryHint.visibility = if (showMic) View.GONE else View.VISIBLE
                instructionEntryHint.text = "输入 ›"
            }
        }
    }

    private fun renderHearingFeedback(state: AskSilanPanelState.Visible) {
        when {
            state.hearingCancelPending -> {
                hearingCancelButton.visibility = View.GONE
                hearingFeedbackText.visibility = View.VISIBLE
                hearingFeedbackText.text = "松手取消"
                hearingFeedbackText.typeface = ImeTypefaces.medium
                hearingFeedbackText.setTextColor(palette.errorInk)
                hearingFeedbackText.background = roundedBg(
                    fill = palette.errorSoft,
                    border = palette.errorBorder,
                    radiusDp = 14f,
                )
                hearingFeedbackText.setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            }
            state.hearingFlushing -> {
                hearingCancelButton.visibility = View.GONE
                hearingFeedbackText.visibility = View.VISIBLE
                hearingFeedbackText.text = "正在识别，稍候自动发送…"
                hearingFeedbackText.typeface = ImeTypefaces.regular
                hearingFeedbackText.setTextColor(palette.ink2)
                hearingFeedbackText.background = null
                hearingFeedbackText.setPadding(0, 0, 0, 0)
            }
            state.hearingMode == VoiceListeningMode.LATCHED -> {
                hearingFeedbackText.visibility = View.GONE
                hearingCancelButton.text = if (zhMode) "取消" else "Cancel"
                hearingCancelButton.visibility = View.VISIBLE
            }
            state.hearingMode == VoiceListeningMode.PRESSING -> {
                hearingFeedbackText.visibility = View.GONE
                hearingCancelButton.visibility = View.GONE
            }
            else -> {
                hearingCancelButton.visibility = View.GONE
                hearingFeedbackText.visibility = View.VISIBLE
                hearingFeedbackText.text = "松手直接发送 · 上滑取消"
                hearingFeedbackText.typeface = ImeTypefaces.regular
                hearingFeedbackText.setTextColor(palette.hintInk)
                hearingFeedbackText.background = null
                hearingFeedbackText.setPadding(0, 0, 0, 0)
            }
        }
    }

    private fun renderHearingInlineStrip(state: AskSilanPanelState.Visible) {
        hearingInlineBar.removeAllViews()
        when {
            state.hearingCancelPending -> {
                hearingInlineBar.visibility = View.VISIBLE
                hearingInlineBar.addView(
                    TextView(context).apply {
                        text = "松手取消"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = ImeTypefaces.medium
                        setTextColor(palette.errorInk)
                        background = roundedBg(palette.errorSoft, palette.errorBorder, 12f)
                        setPadding(dp(12f), dp(3f), dp(12f), dp(3f))
                    },
                )
            }
            state.hearingMode == VoiceListeningMode.LATCHED && !state.hearingFlushing -> {
                hearingInlineBar.visibility = View.VISIBLE
                hearingInlineBar.addView(
                    TextView(context).apply {
                        text = if (zhMode) "取消语音" else "Cancel"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = ImeTypefaces.medium
                        setTextColor(palette.ink2)
                        background = stateRoundedBg(palette.fn, palette.fnPressed, palette.fnBorder, 12f)
                        setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
                        setOnClickListener { onVoiceMicCancel() }
                    },
                )
            }
            else -> {
                hearingInlineBar.visibility = View.GONE
            }
        }
    }

    private fun rebuildQuickCommands(commands: List<String>) {
        quickCommandsList.removeAllViews()
        val gapY = dp(if (isCompactLayout) 5f else 7f)
        val gapX = dp(7f)
        val itemH = dp(
            when {
                isCompactLayout -> 32f
                isWideLayout -> 40f
                else -> 38f
            },
        )

        commands.chunked(2).forEachIndexed { rowIdx, pair ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            pair.forEachIndexed { colIdx, cmd ->
                row.addView(
                    quickCommandCard(cmd),
                    LayoutParams(0, itemH, 1f).apply {
                        if (colIdx > 0) marginStart = gapX
                    },
                )
            }
            if (pair.size == 1) {
                row.addView(View(context), LayoutParams(0, itemH, 1f).apply { marginStart = gapX })
            }
            quickCommandsList.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (rowIdx > 0) topMargin = gapY
                },
            )
        }
        quickCommandsScroller.scrollTo(0, 0)
    }

    private fun quickCommandCard(command: String): LinearLayout {
        val label = TextView(context).apply {
            text = command
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompactLayout) 12.5f else 13f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val arrow = TextView(context).apply {
            text = "↗"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            isSingleLine = true
        }
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = false
            setPadding(dp(11f), 0, dp(10f), 0)
            background = stateRoundedBg(
                normalFill = palette.key,
                pressedFill = palette.keyPressed,
                borderColor = palette.keyBorder,
                radiusDp = 11f,
            )
            addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) })
            addView(arrow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            setOnClickListener { onSelectQuickCommand(command) }
        }
    }

    /**
     * Resolves messages to render; synthesizes a single-turn chat transcript when legacy callers
     * (e.g. screenshot tests) populate `activeInstruction` + `drafts` directly without `messages`.
     */
    private fun effectiveMessages(state: AskSilanPanelState.Visible): List<AskChatMessage> {
        if (state.messages.isNotEmpty()) return state.messages
        if (state.stage == AskSilanPanelState.Visible.Stage.ASK_MENU ||
            state.stage == AskSilanPanelState.Visible.Stage.HEARING
        ) {
            return emptyList()
        }
        val list = ArrayList<AskChatMessage>(2)
        if (state.activeInstruction.isNotBlank()) {
            list.add(
                AskChatMessage(
                    id = -1L,
                    role = AskChatRole.USER,
                    text = state.activeInstruction,
                    quotedClipboardExcerpt = state.quotedClipboardExcerpt,
                ),
            )
        }
        when (state.stage) {
            AskSilanPanelState.Visible.Stage.LOADING -> {
                list.add(AskChatMessage(id = -2L, role = AskChatRole.ASSISTANT, text = "", isStreaming = true))
            }
            AskSilanPanelState.Visible.Stage.STREAMING -> {
                list.add(
                    AskChatMessage(
                        id = -2L,
                        role = AskChatRole.ASSISTANT,
                        text = state.streamingText,
                        isStreaming = true,
                    ),
                )
            }
            AskSilanPanelState.Visible.Stage.READY -> {
                list.add(
                    AskChatMessage(
                        id = -2L,
                        role = AskChatRole.ASSISTANT,
                        text = state.currentDraft.orEmpty(),
                        citations = state.citations,
                    ),
                )
            }
            AskSilanPanelState.Visible.Stage.ERROR -> {
                list.add(
                    AskChatMessage(
                        id = -2L,
                        role = AskChatRole.ASSISTANT,
                        text = "",
                        isError = true,
                        error = state.error,
                    ),
                )
            }
            AskSilanPanelState.Visible.Stage.ASK_MENU,
            AskSilanPanelState.Visible.Stage.HEARING,
            -> Unit
        }
        return list
    }

    private fun buildStreamingSpannable(text: String): SpannableStringBuilder {
        val sb = SpannableStringBuilder(text).append(" ▍")
        sb.setSpan(
            ForegroundColorSpan(palette.accent),
            sb.length - 1,
            sb.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return sb
    }

    private fun isConfigError(error: AiError): Boolean =
        error is AiError.Unauthorized ||
            error is AiError.QuotaExceeded ||
            error is AiError.ModelUnsupported

    private fun applyLayoutSpec(spec: KeyboardLayoutSpec) {
        // On split tablet landscape, keep the chat column centered at an ideal 680dp reading width.
        innerFrame.maxWidthDp = spec.maxWidthDp ?: if (spec.split != null) 680f else null
        val compact = spec.rowHeightDp < 36f
        val wide = spec.split != null ||
            spec.rowHeightDp >= FeelDimens.TABLET_PORTRAIT_ROW_HEIGHT_DP ||
            spec.maxWidthDp != null
        val layoutKindChanged = isWideLayout != wide || isCompactLayout != compact
        isWideLayout = wide
        isCompactLayout = compact

        val padX = dp(if (wide) FeelDimens.REWRITE_PANEL_PAD_X_WIDE_DP else FeelDimens.REWRITE_PANEL_PAD_X_DP)
        val padY = dp(if (compact) FeelDimens.REWRITE_PANEL_PAD_Y_COMPACT_DP else 7f)
        innerColumn.setPadding(padX, padY, padX, padY)

        val headerH = dp(if (compact) 26f else 32f)
        (headerRow.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = headerH
            headerRow.layoutParams = lp
        }

        val iconBtnSize = dp(if (compact) FeelDimens.ASK_PANEL_ICON_BTN_SIZE_COMPACT_DP else FeelDimens.ASK_PANEL_ICON_BTN_SIZE_DP)
        for (btn in listOf(settingsButton, closeButton)) {
            (btn.layoutParams as? LayoutParams)?.let { lp ->
                lp.width = iconBtnSize
                lp.height = iconBtnSize
                btn.layoutParams = lp
            }
        }

        val inputH = dp(if (compact) 33f else 38f)
        (instructionEntryRow.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = inputH
            instructionEntryRow.layoutParams = lp
        }
        val micTouch = dp(if (compact) FeelDimens.ASK_PANEL_MIC_TOUCH_COMPACT_DP else FeelDimens.ASK_PANEL_MIC_TOUCH_DP)
        (voiceMicButton.layoutParams as? LayoutParams)?.let { lp ->
            lp.width = micTouch
            voiceMicButton.layoutParams = lp
        }
        voiceMicButton.activeCircleDp = if (compact) {
            FeelDimens.ASK_PANEL_MIC_ACTIVE_CIRCLE_COMPACT_DP
        } else {
            FeelDimens.ASK_PANEL_MIC_ACTIVE_CIRCLE_DP
        }
        voiceMicButton.iconSizeDp = if (compact) {
            FeelDimens.ASK_PANEL_MIC_ICON_SIZE_COMPACT_DP
        } else {
            FeelDimens.ASK_PANEL_MIC_ICON_SIZE_DP
        }

        if (layoutKindChanged) {
            lastRenderedState?.let { render(it) }
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val exactHeightPx = totalPanelHeightPx(layoutSpec)
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(exactHeightPx, MeasureSpec.EXACTLY),
        )
    }

    private fun totalPanelHeightPx(spec: KeyboardLayoutSpec): Int {
        val candH = (spec.candidateBarHeightDp * density).toInt()
        val kbH = ((spec.padTopDp + spec.padBottomDp + spec.rowHeightDp * 4f + spec.gapYDp * 3f) * density).toInt()
        return candH + kbH
    }

    private fun roundedBg(
        fill: Int,
        border: Int,
        radiusDp: Float,
        strokeDp: Float = FeelDimens.REWRITE_CHIP_BORDER_DP,
    ): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(radiusDp)
            setColor(fill)
            if (border != 0) {
                setStroke(dp(strokeDp).coerceAtLeast(1), border)
            }
        }

    private fun asymmetricRoundedBg(
        fill: Int,
        border: Int,
        tlDp: Float,
        trDp: Float,
        brDp: Float,
        blDp: Float,
    ): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            val tl = dpf(tlDp)
            val tr = dpf(trDp)
            val br = dpf(brDp)
            val bl = dpf(blDp)
            cornerRadii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
            setColor(fill)
            if (border != 0) {
                setStroke(dp(FeelDimens.REWRITE_CHIP_BORDER_DP).coerceAtLeast(1), border)
            }
        }

    private fun stateRoundedBg(
        normalFill: Int,
        pressedFill: Int,
        borderColor: Int,
        radiusDp: Float,
    ): StateListDrawable {
        val radius = dpf(radiusDp)
        val strokePx = dp(FeelDimens.REWRITE_CHIP_BORDER_DP).coerceAtLeast(1)
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(normalFill)
            if (borderColor != 0) setStroke(strokePx, borderColor)
        }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(pressedFill)
            if (borderColor != 0) setStroke(strokePx, borderColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private inner class CloseIconButton(
        context: Context,
        private val pal: Palette,
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = pal.ink2
            strokeWidth = FeelDimens.KEY_ICON_STROKE_WIDTH
        }
        private val iconPath = Path().apply {
            moveTo(7f, 7f)
            lineTo(17f, 17f)
            moveTo(17f, 7f)
            lineTo(7f, 17f)
        }

        init {
            isClickable = true
            isFocusable = false
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val r = minOf(width, height) * 0.5f
            bgPaint.color = if (isPressed) pal.fnPressed else pal.fn
            canvas.drawCircle(width * 0.5f, height * 0.5f, r, bgPaint)

            val iconSize = dpf(FeelDimens.REWRITE_PANEL_CLOSE_ICON_DP)
            canvas.save()
            canvas.translate((width - iconSize) * 0.5f, (height - iconSize) * 0.5f)
            canvas.scale(iconSize / 24f, iconSize / 24f)
            canvas.drawPath(iconPath, strokePaint)
            canvas.restore()
        }
    }

    /** Minimal gear glyph matching Direction A stroke weight for direct settings access. */
    private inner class SettingsIconButton(
        context: Context,
        private val pal: Palette,
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = pal.ink2
            strokeWidth = FeelDimens.KEY_ICON_STROKE_WIDTH
        }

        init {
            isClickable = true
            isFocusable = false
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val r = minOf(width, height) * 0.5f
            bgPaint.color = if (isPressed) pal.fnPressed else pal.fn
            canvas.drawCircle(width * 0.5f, height * 0.5f, r, bgPaint)

            val iconSize = dpf(FeelDimens.REWRITE_PANEL_CLOSE_ICON_DP)
            canvas.save()
            canvas.translate((width - iconSize) * 0.5f, (height - iconSize) * 0.5f)
            canvas.scale(iconSize / 24f, iconSize / 24f)
            canvas.drawCircle(12f, 12f, 3.2f, strokePaint)
            canvas.drawCircle(12f, 12f, 6.8f, strokePaint)
            for (deg in 0 until 360 step 60) {
                canvas.save()
                canvas.rotate(deg.toFloat(), 12f, 12f)
                canvas.drawLine(12f, 2.5f, 12f, 5.2f, strokePaint)
                canvas.restore()
            }
            canvas.restore()
        }
    }

    private inner class SkeletonLinesView(
        context: Context,
        pal: Palette,
    ) : View(context) {
        private val lineFractions = floatArrayOf(0.90f, 0.72f, 0.42f)
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = pal.skeleton
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val barH = dpf(FeelDimens.REWRITE_PANEL_SKELETON_HEIGHT_DP)
            val gap = dpf(FeelDimens.REWRITE_PANEL_SKELETON_GAP_DP)
            val desiredH = (barH * lineFractions.size + gap * (lineFractions.size - 1) + dpf(4f)).toInt()
            setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            val barH = dpf(FeelDimens.REWRITE_PANEL_SKELETON_HEIGHT_DP)
            val radius = dpf(FeelDimens.REWRITE_PANEL_SKELETON_RADIUS_DP)
            val gap = dpf(FeelDimens.REWRITE_PANEL_SKELETON_GAP_DP)
            val availW = width.toFloat()
            var y = dpf(2f)
            for (fraction in lineFractions) {
                canvas.drawRoundRect(0f, y, availW * fraction, y + barH, radius, radius, linePaint)
                y += barH + gap
            }
        }
    }
}
