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
 * the Ask Silan ("叫 Silan") instruction menu and streaming draft panel.
 *
 * Follows Direction A ("素笺浮键") colors from [Palette], sizes from [FeelDimens], and font weights
 * strictly limited to 400/500 via [ImeTypefaces]. Preserves exact IME height across phone portrait,
 * phone landscape, tablet portrait, and tablet landscape (split) layouts.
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
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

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

    private val backButton = BackIconButton(context, palette).apply {
        contentDescription = "返回指令列表"
        visibility = View.GONE
        setOnClickListener { onReturnToMenu() }
    }

    private val logoView = ImageView(context).apply {
        setImageResource(R.drawable.silan_mark)
        contentDescription = "Silan"
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private val titleText = TextView(context).apply {
        text = "叫 Silan"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_TITLE_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink)
        isSingleLine = true
    }

    private val statusBadge = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.accent)
        isSingleLine = true
        visibility = View.GONE
    }

    private val prevDraftBtn = TextView(context).apply {
        text = "‹"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        setPadding(dp(8f), 0, dp(6f), 0)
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
        setPadding(dp(6f), 0, dp(8f), 0)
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

    private val settingsButton = SettingsIconButton(context, palette).apply {
        contentDescription = "打开设置"
        setOnClickListener { onOpenSettings() }
    }

    private val closeButton = CloseIconButton(context, palette).apply {
        contentDescription = "关闭叫 Silan"
        setOnClickListener { onClose() }
    }

    private val headerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val iconBtnSize = dp(FeelDimens.ASK_PANEL_ICON_BTN_SIZE_DP)
        addView(
            backButton,
            LayoutParams(iconBtnSize, iconBtnSize).apply {
                marginEnd = dp(6f)
            },
        )
        val logoPx = dp(FeelDimens.ASK_PANEL_LOGO_SIZE_DP)
        addView(
            logoView,
            LayoutParams(logoPx, logoPx).apply {
                marginEnd = dp(7f)
            },
        )
        addView(
            titleText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8f)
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
            settingsButton,
            LayoutParams(iconBtnSize, iconBtnSize).apply {
                marginEnd = dp(6f)
            },
        )
        addView(closeButton, LayoutParams(iconBtnSize, iconBtnSize))
    }

    // --- Stage: ASK_MENU ---

    private val contextText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_CTX_TEXT_SIZE_SP)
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
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(FeelDimens.ASK_PANEL_CLIP_CHIP_HEIGHT_DP)),
        )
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
        text = "输入 ›"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        isSingleLine = true
    }

    private val instructionTapZone = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = false
        contentDescription = "输入自定义指令"
        setPadding(dp(FeelDimens.ASK_PANEL_INPUT_PAD_X_DP), 0, dp(6f), 0)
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
        contentDescription = "点按或按住说出指令"
        activeCircleDp = FeelDimens.ASK_PANEL_MIC_ACTIVE_CIRCLE_DP
        iconSizeDp = FeelDimens.ASK_PANEL_MIC_ICON_SIZE_DP
    }

    private val instructionEntryRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg(
            fill = palette.key,
            border = palette.keyBorder,
            radiusDp = FeelDimens.ASK_PANEL_INPUT_RADIUS_DP,
        )
        addView(instructionTapZone, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(
            voiceMicButton,
            LayoutParams(dp(FeelDimens.ASK_PANEL_MIC_TOUCH_DP), LayoutParams.MATCH_PARENT),
        )
    }

    private val hearingFeedbackText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_CTX_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        gravity = Gravity.CENTER
        isSingleLine = true
    }

    private val hearingCancelButton = TextView(context).apply {
        text = "取消"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        isSingleLine = true
        contentDescription = "取消语音"
        visibility = View.GONE
        setPadding(dp(18f), 0, dp(18f), 0)
        background = stateRoundedBg(
            normalFill = palette.fn,
            pressedFill = palette.fnPressed,
            borderColor = palette.fnBorder,
            radiusDp = FeelDimens.REWRITE_CHIP_CORNER_RADIUS_DP,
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
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(FeelDimens.REWRITE_CHIP_HEIGHT_DP)),
        )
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

    private val menuContainer = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(
            contextRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3f)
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
            instructionEntryRow,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(FeelDimens.ASK_PANEL_INPUT_HEIGHT_DP)).apply {
                bottomMargin = dp(6f)
            },
        )
        addView(
            quickCommandsScroller,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f),
        )
        addView(
            hearingStatusArea,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f),
        )
    }

    // --- Stage: LOADING / STREAMING / READY / ERROR ---

    private val instructionQuoteText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_QUOTE_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true
        isFocusable = false
        setOnClickListener { onEnterInstructionTyping() }
    }

    private val selectionWarnBanner = TextView(context).apply {
        text = "选区已变动，未自动覆盖原文；可插入光标处"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.warnInk)
        visibility = View.GONE
        background = roundedBg(
            fill = palette.warnSoft,
            border = 0,
            radiusDp = FeelDimens.REWRITE_PANEL_WARN_RADIUS_DP,
        )
        setPadding(
            dp(FeelDimens.REWRITE_PANEL_WARN_PAD_X_DP),
            dp(FeelDimens.REWRITE_PANEL_WARN_PAD_Y_DP),
            dp(FeelDimens.REWRITE_PANEL_WARN_PAD_X_DP),
            dp(FeelDimens.REWRITE_PANEL_WARN_PAD_Y_DP),
        )
    }

    private val skeletonView = SkeletonLinesView(context, palette).apply {
        visibility = View.GONE
    }

    private val draftText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_BODY_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink)
        setLineSpacing(0f, 1.35f)
        visibility = View.GONE
    }

    /** Quiet personal-memory citations slot rendered below the ready draft when non-empty. */
    private val citationsContainer = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
    }

    private val errorTitleText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_ERROR_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.errorInk)
        setLineSpacing(0f, 1.3f)
    }
    private val errorHintText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        setLineSpacing(0f, 1.3f)
    }
    private val errorBox = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
        background = roundedBg(
            fill = palette.errorSoft,
            border = 0,
            radiusDp = FeelDimens.REWRITE_PANEL_WARN_RADIUS_DP,
        )
        val px = dp(FeelDimens.REWRITE_PANEL_WARN_PAD_X_DP)
        val py = dp(8f)
        setPadding(px, py, px, py)
        addView(errorTitleText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(
            errorHintText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3f)
            },
        )
    }

    private val cardContent = LinearLayout(context).apply {
        orientation = VERTICAL
        val px = dp(FeelDimens.REWRITE_PANEL_CARD_PAD_X_DP)
        val py = dp(FeelDimens.REWRITE_PANEL_CARD_PAD_Y_DP)
        setPadding(px, py, px, py)
        addView(
            selectionWarnBanner,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            },
        )
        addView(skeletonView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(draftText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(
            citationsContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
            },
        )
        addView(errorBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private val draftScroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(
            cardContent,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private val draftCard = FrameLayout(context).apply {
        background = roundedBg(
            fill = palette.key,
            border = palette.keyBorder,
            radiusDp = FeelDimens.REWRITE_PANEL_CARD_RADIUS_DP,
        )
        addView(
            draftScroller,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private val primaryButton = actionButton(isPrimary = true)
    private val alternativeButton = actionButton(isPrimary = false).apply {
        text = "换个说法"
    }
    private val shorterButton = actionButton(isPrimary = false).apply {
        text = "短一点"
    }
    private val wideSpacer = View(context).apply {
        visibility = View.GONE
    }

    private val actionRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val gap = dp(FeelDimens.REWRITE_PANEL_ACTION_GAP_DP)
        addView(primaryButton, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(
            alternativeButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginStart = gap },
        )
        addView(
            shorterButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginStart = gap },
        )
        addView(wideSpacer, LayoutParams(0, 1, 1f))
    }

    private val draftContainer = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
        addView(
            instructionQuoteText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
                bottomMargin = dp(6f)
            },
        )
        addView(
            draftCard,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                bottomMargin = dp(FeelDimens.REWRITE_PANEL_CARD_GAP_Y_DP)
            },
        )
        addView(
            actionRow,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(FeelDimens.REWRITE_PANEL_ACTION_HEIGHT_DP)),
        )
    }

    private val innerColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(
            headerRow,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(FeelDimens.ASK_PANEL_HEADER_HEIGHT_DP)),
        )
        addView(menuContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(draftContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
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

        val inMenu = state.stage == AskSilanPanelState.Visible.Stage.ASK_MENU ||
            state.stage == AskSilanPanelState.Visible.Stage.HEARING
        backButton.visibility = if (inMenu) View.GONE else View.VISIBLE

        when (state.stage) {
            AskSilanPanelState.Visible.Stage.HEARING -> {
                if (state.hearingCancelPending) {
                    statusBadge.visibility = View.GONE
                } else {
                    statusBadge.text = if (state.hearingFlushing) "识别中…" else "正在听…"
                    statusBadge.setTextColor(palette.accent)
                    statusBadge.visibility = View.VISIBLE
                }
            }
            AskSilanPanelState.Visible.Stage.LOADING,
            AskSilanPanelState.Visible.Stage.STREAMING,
            -> {
                statusBadge.text = if (state.isMakingShorter) "精简中…" else "生成中…"
                statusBadge.setTextColor(palette.accent)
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

        if (inMenu) {
            menuContainer.visibility = View.VISIBLE
            draftContainer.visibility = View.GONE
            renderMenu(state, prev)
        } else {
            voiceMicButton.resetTouchTracking()
            hearingLevelView.setLevel(0f)
            menuContainer.visibility = View.GONE
            draftContainer.visibility = View.VISIBLE
            renderDraft(state, prev)
        }
    }

    private fun renderMenu(
        state: AskSilanPanelState.Visible,
        prev: AskSilanPanelState.Visible?,
    ) {
        val isHearing = state.stage == AskSilanPanelState.Visible.Stage.HEARING
        contextText.text = state.contextPreview

        val showClipChip = state.clipboardAvailable || state.quotedClipboard != null
        clipboardChip.visibility = if (showClipChip) View.VISIBLE else View.GONE
        if (showClipChip) {
            clipboardChip.isEnabled = !isHearing
            clipboardChip.alpha = if (isHearing) 0.55f else 1f
            clipboardChip.maxWidth = dp(if (isWideLayout) 320f else 176f)
            if (state.quotedClipboard != null) {
                clipboardChip.text = "✓ 剪贴板：${state.quotedClipboardExcerpt.orEmpty()}"
                clipboardChip.setTextColor(palette.accent)
                clipboardChip.background = stateRoundedBg(
                    normalFill = palette.accentSoft,
                    pressedFill = palette.keyPressed,
                    borderColor = palette.accentBorder,
                    radiusDp = FeelDimens.ASK_PANEL_CLIP_CHIP_RADIUS_DP,
                )
            } else {
                clipboardChip.text = "+ 引用剪贴板"
                clipboardChip.setTextColor(palette.ink)
                clipboardChip.background = stateRoundedBg(
                    normalFill = palette.key,
                    pressedFill = palette.keyPressed,
                    borderColor = palette.keyBorder,
                    radiusDp = FeelDimens.ASK_PANEL_CLIP_CHIP_RADIUS_DP,
                )
            }
        }

        renderMenuNoticeOrVoiceGuidance(state, isHearing)
        renderInstructionEntry(state, isHearing)

        if (isHearing) {
            quickCommandsScroller.visibility = View.GONE
            hearingStatusArea.visibility = View.VISIBLE
            renderHearingFeedback(state)
        } else {
            hearingStatusArea.visibility = View.GONE
            quickCommandsScroller.visibility = View.VISIBLE
            if (prev?.quickCommands != state.quickCommands || quickCommandsList.childCount == 0) {
                rebuildQuickCommands(state.quickCommands)
            }
        }
    }

    private fun renderMenuNoticeOrVoiceGuidance(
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

    private fun renderInstructionEntry(
        state: AskSilanPanelState.Visible,
        isHearing: Boolean,
    ) {
        val showMic = state.voiceMicVisible || isHearing
        voiceMicButton.visibility = if (showMic) View.VISIBLE else View.GONE
        instructionTapZone.setPadding(
            dp(FeelDimens.ASK_PANEL_INPUT_PAD_X_DP),
            0,
            dp(if (showMic) 4f else FeelDimens.ASK_PANEL_INPUT_PAD_X_DP),
            0,
        )

        if (isHearing) {
            instructionTapZone.isClickable = false
            instructionEntryRow.background = if (state.hearingCancelPending) {
                roundedBg(
                    fill = palette.errorSoft,
                    border = palette.errorBorder,
                    radiusDp = FeelDimens.ASK_PANEL_INPUT_RADIUS_DP,
                    strokeDp = FeelDimens.ASK_PANEL_HEARING_BORDER_DP,
                )
            } else {
                roundedBg(
                    fill = palette.key,
                    border = palette.accentBorder,
                    radiusDp = FeelDimens.ASK_PANEL_INPUT_RADIUS_DP,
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
                "点按或按住说出指令"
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
                    instructionEntryText.text = if (state.hearingText.isNotBlank()) {
                        "${state.hearingText}…"
                    } else {
                        "正在听…"
                    }
                    instructionEntryHint.visibility = View.GONE
                }
                state.hearingFlushing -> {
                    instructionEntryText.ellipsize = TextUtils.TruncateAt.START
                    instructionEntryText.typeface = ImeTypefaces.regular
                    instructionEntryText.setTextColor(palette.ink2)
                    instructionEntryText.text = if (state.hearingText.isNotBlank()) {
                        "${state.hearingText}…"
                    } else {
                        "正在识别…"
                    }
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
                        instructionEntryText.text = "正在听…松手即生成"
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

        instructionTapZone.isClickable = true
        instructionEntryRow.background = roundedBg(
            fill = palette.key,
            border = palette.keyBorder,
            radiusDp = FeelDimens.ASK_PANEL_INPUT_RADIUS_DP,
        )
        voiceMicButton.visualState = VoiceMicVisualState.IDLE
        voiceMicButton.contentDescription = "点按或按住说出指令"
        hearingLevelView.setLevel(0f)
        hearingLevelView.visibility = View.GONE
        instructionEntryText.ellipsize = TextUtils.TruncateAt.END
        instructionEntryText.typeface = ImeTypefaces.regular

        if (state.instructionDraft.isNotBlank()) {
            instructionEntryText.text = state.instructionDraft
            instructionEntryText.setTextColor(palette.ink)
        } else {
            instructionEntryText.text = if (showMic) {
                AskSilanController.INSTRUCTION_VOICE_PLACEHOLDER
            } else {
                AskSilanController.INSTRUCTION_PLACEHOLDER
            }
            instructionEntryText.setTextColor(palette.hintInk)
        }

        if (showMic) {
            instructionEntryHint.visibility = View.GONE
        } else {
            instructionEntryHint.text = "输入 ›"
            instructionEntryHint.visibility = View.VISIBLE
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
                hearingFeedbackText.text = "正在识别指令，稍候自动生成…"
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
                hearingFeedbackText.text = "松手直接生成草稿 · 上滑取消"
                hearingFeedbackText.typeface = ImeTypefaces.regular
                hearingFeedbackText.setTextColor(palette.hintInk)
                hearingFeedbackText.background = null
                hearingFeedbackText.setPadding(0, 0, 0, 0)
            }
        }
    }

    private fun rebuildQuickCommands(commands: List<String>) {
        quickCommandsList.removeAllViews()
        val gapY = dp(
            if (isWideLayout) FeelDimens.ASK_PANEL_QUICK_ITEM_GAP_WIDE_DP else FeelDimens.ASK_PANEL_QUICK_ITEM_GAP_DP,
        )
        val itemH = dp(
            when {
                isCompactLayout -> FeelDimens.ASK_PANEL_QUICK_ITEM_HEIGHT_COMPACT_DP
                isWideLayout -> FeelDimens.ASK_PANEL_QUICK_ITEM_HEIGHT_WIDE_DP
                else -> FeelDimens.ASK_PANEL_QUICK_ITEM_HEIGHT_DP
            },
        )

        if (isWideLayout) {
            val gapX = dp(8f)
            commands.chunked(2).forEachIndexed { rowIdx, pair ->
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                pair.forEachIndexed { colIdx, cmd ->
                    row.addView(
                        quickCommandRow(cmd),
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
        } else {
            commands.forEachIndexed { idx, cmd ->
                quickCommandsList.addView(
                    quickCommandRow(cmd),
                    LayoutParams(LayoutParams.MATCH_PARENT, itemH).apply {
                        if (idx > 0) topMargin = gapY
                    },
                )
            }
        }
        quickCommandsScroller.scrollTo(0, 0)
    }

    private fun quickCommandRow(command: String): LinearLayout {
        val padX = dp(FeelDimens.ASK_PANEL_QUICK_ITEM_PAD_X_DP)
        val label = TextView(context).apply {
            text = command
            setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_PANEL_QUICK_ITEM_TEXT_SIZE_SP)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val chevron = TextView(context).apply {
            text = "›"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            isSingleLine = true
        }
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = false
            setPadding(padX, 0, padX, 0)
            background = stateRoundedBg(
                normalFill = palette.key,
                pressedFill = palette.keyPressed,
                borderColor = palette.keyBorder,
                radiusDp = FeelDimens.ASK_PANEL_QUICK_ITEM_RADIUS_DP,
            )
            addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) })
            addView(chevron, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            setOnClickListener { onSelectQuickCommand(command) }
        }
    }

    private fun renderDraft(
        state: AskSilanPanelState.Visible,
        prev: AskSilanPanelState.Visible?,
    ) {
        val clipSuffix = if (state.quotedClipboard != null) " · 已引用剪贴板" else ""
        instructionQuoteText.text = "「${state.activeInstruction}」$clipSuffix"

        selectionWarnBanner.visibility =
            if (state.selectionChanged && state.stage != AskSilanPanelState.Visible.Stage.ERROR) {
                View.VISIBLE
            } else {
                View.GONE
            }

        when (state.stage) {
            AskSilanPanelState.Visible.Stage.LOADING -> {
                skeletonView.visibility = View.VISIBLE
                draftText.visibility = View.GONE
                citationsContainer.visibility = View.GONE
                errorBox.visibility = View.GONE
                draftScroller.scrollTo(0, 0)
            }
            AskSilanPanelState.Visible.Stage.STREAMING -> {
                skeletonView.visibility = View.GONE
                errorBox.visibility = View.GONE
                citationsContainer.visibility = View.GONE
                draftText.visibility = View.VISIBLE
                val sb = SpannableStringBuilder(state.streamingText).append(" ▍")
                sb.setSpan(
                    ForegroundColorSpan(palette.accent),
                    sb.length - 1,
                    sb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                draftText.text = sb
                if (prev != null && prev.streamingText != state.streamingText) {
                    draftScroller.post { draftScroller.fullScroll(View.FOCUS_DOWN) }
                }
            }
            AskSilanPanelState.Visible.Stage.READY -> {
                skeletonView.visibility = View.GONE
                errorBox.visibility = View.GONE
                draftText.visibility = View.VISIBLE
                draftText.text = state.currentDraft.orEmpty()
                renderCitations(state.citations)
                if (prev?.stage != AskSilanPanelState.Visible.Stage.READY ||
                    prev.currentDraftIndex != state.currentDraftIndex
                ) {
                    draftScroller.scrollTo(0, 0)
                }
            }
            AskSilanPanelState.Visible.Stage.ERROR -> {
                skeletonView.visibility = View.GONE
                draftText.visibility = View.GONE
                citationsContainer.visibility = View.GONE
                errorBox.visibility = View.VISIBLE
                val err = state.error ?: AiError.Unknown("unknown")
                errorTitleText.text = err.userMessage.ifBlank { "生成失败，请重试" }
                errorHintText.text = if (isConfigError(err)) {
                    "请检查设置页中的接口地址、模型名与 API Key"
                } else {
                    "可点击下方「重试」，或返回调整指令"
                }
                draftScroller.scrollTo(0, 0)
            }
            AskSilanPanelState.Visible.Stage.ASK_MENU,
            AskSilanPanelState.Visible.Stage.HEARING,
            -> Unit
        }

        renderDraftActions(state)
    }

    private fun renderCitations(citations: List<String>) {
        citationsContainer.removeAllViews()
        val cleaned = citations.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) {
            citationsContainer.visibility = View.GONE
            return
        }
        citationsContainer.visibility = View.VISIBLE
        citationsContainer.addView(
            View(context).apply { setBackgroundColor(palette.candDivider) },
            LayoutParams(LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)).apply {
                bottomMargin = dp(7f)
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
            addView(
                dot,
                LayoutParams(dotSize, dotSize).apply {
                    marginEnd = dp(5f)
                },
            )
            addView(headerLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        citationsContainer.addView(
            header,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4f)
            },
        )

        cleaned.forEachIndexed { idx, item ->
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
            citationsContainer.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dp(3f)
                },
            )
        }
    }

    private fun renderDraftActions(state: AskSilanPanelState.Visible) {
        when (state.stage) {
            AskSilanPanelState.Visible.Stage.LOADING,
            AskSilanPanelState.Visible.Stage.STREAMING,
            -> {
                configurePrimaryButton(label = state.primaryActionLabel, enabled = false, onClick = {})
                alternativeButton.visibility = View.VISIBLE
                alternativeButton.text = "换个说法"
                setSecondaryEnabled(alternativeButton, enabled = false)
                alternativeButton.setOnClickListener {}

                shorterButton.visibility = View.VISIBLE
                shorterButton.text = "短一点"
                setSecondaryEnabled(shorterButton, enabled = false)
                shorterButton.setOnClickListener {}
            }
            AskSilanPanelState.Visible.Stage.READY -> {
                configurePrimaryButton(
                    label = state.primaryActionLabel,
                    enabled = state.canBackfill,
                    onClick = onBackfill,
                )
                alternativeButton.visibility = View.VISIBLE
                alternativeButton.text = "换个说法"
                setSecondaryEnabled(alternativeButton, enabled = state.canRefine)
                alternativeButton.setOnClickListener { if (state.canRefine) onAlternative() }

                shorterButton.visibility = View.VISIBLE
                shorterButton.text = "短一点"
                setSecondaryEnabled(shorterButton, enabled = state.canRefine)
                shorterButton.setOnClickListener { if (state.canRefine) onShorter() }
            }
            AskSilanPanelState.Visible.Stage.ERROR -> {
                configurePrimaryButton(label = "重试", enabled = true, onClick = onRetry)
                val err = state.error
                when {
                    err != null && isConfigError(err) -> {
                        alternativeButton.visibility = View.VISIBLE
                        alternativeButton.text = "打开设置"
                        setSecondaryEnabled(alternativeButton, enabled = true)
                        alternativeButton.setOnClickListener { onOpenSettings() }
                    }
                    state.canReturnToDraftFromError -> {
                        alternativeButton.visibility = View.VISIBLE
                        alternativeButton.text = "查看上一稿"
                        setSecondaryEnabled(alternativeButton, enabled = true)
                        alternativeButton.setOnClickListener { onSwitchDraft(-1) }
                    }
                    else -> {
                        alternativeButton.visibility = View.GONE
                    }
                }
                shorterButton.visibility = View.VISIBLE
                shorterButton.text = "返回指令"
                setSecondaryEnabled(shorterButton, enabled = true)
                shorterButton.setOnClickListener { onReturnToMenu() }
            }
            AskSilanPanelState.Visible.Stage.ASK_MENU,
            AskSilanPanelState.Visible.Stage.HEARING,
            -> Unit
        }
    }

    private fun configurePrimaryButton(label: String, enabled: Boolean, onClick: () -> Unit) {
        primaryButton.text = label
        primaryButton.isEnabled = enabled
        primaryButton.setTextColor(if (enabled) palette.btnInk else palette.btnDisabledInk)
        primaryButton.background = if (enabled) {
            pillButtonBg(
                normalFill = palette.btn,
                pressedFill = palette.ink2,
                borderColor = 0,
            )
        } else {
            roundedBg(
                fill = palette.btnDisabled,
                border = 0,
                radiusDp = FeelDimens.REWRITE_PANEL_ACTION_RADIUS_DP,
            )
        }
        primaryButton.setOnClickListener { if (enabled) onClick() }
    }

    private fun setSecondaryEnabled(btn: TextView, enabled: Boolean) {
        btn.isEnabled = enabled
        btn.setTextColor(if (enabled) palette.ink else palette.hintInk)
        btn.alpha = if (enabled) 1f else 0.55f
    }

    private fun isConfigError(error: AiError): Boolean =
        error is AiError.Unauthorized ||
            error is AiError.QuotaExceeded ||
            error is AiError.ModelUnsupported

    private fun applyLayoutSpec(spec: KeyboardLayoutSpec) {
        innerFrame.maxWidthDp = spec.maxWidthDp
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

        val headerH = dp(if (compact) FeelDimens.ASK_PANEL_HEADER_HEIGHT_COMPACT_DP else FeelDimens.ASK_PANEL_HEADER_HEIGHT_DP)
        (headerRow.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = headerH
            headerRow.layoutParams = lp
        }

        val iconBtnSize = dp(if (compact) FeelDimens.ASK_PANEL_ICON_BTN_SIZE_COMPACT_DP else FeelDimens.ASK_PANEL_ICON_BTN_SIZE_DP)
        for (btn in listOf(backButton, settingsButton, closeButton)) {
            (btn.layoutParams as? LayoutParams)?.let { lp ->
                lp.width = iconBtnSize
                lp.height = iconBtnSize
                btn.layoutParams = lp
            }
        }

        val inputH = dp(if (compact) FeelDimens.ASK_PANEL_INPUT_HEIGHT_COMPACT_DP else FeelDimens.ASK_PANEL_INPUT_HEIGHT_DP)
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

        val actionH = dp(if (compact) FeelDimens.REWRITE_PANEL_ACTION_HEIGHT_COMPACT_DP else FeelDimens.REWRITE_PANEL_ACTION_HEIGHT_DP)
        (actionRow.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = actionH
            actionRow.layoutParams = lp
        }

        (primaryButton.layoutParams as? LayoutParams)?.let { lp ->
            if (wide) {
                lp.width = dp(FeelDimens.REWRITE_PANEL_PRIMARY_WIDE_WIDTH_DP)
                lp.weight = 0f
            } else {
                lp.width = 0
                lp.weight = 1f
            }
            primaryButton.layoutParams = lp
        }
        wideSpacer.visibility = if (wide) View.VISIBLE else View.GONE

        if (layoutKindChanged) {
            lastRenderedState?.let { st ->
                if (st.stage == AskSilanPanelState.Visible.Stage.ASK_MENU ||
                    st.stage == AskSilanPanelState.Visible.Stage.HEARING
                ) {
                    rebuildQuickCommands(st.quickCommands)
                }
            }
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

    private fun actionButton(isPrimary: Boolean): TextView =
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_ACTION_TEXT_SIZE_SP)
            typeface = if (isPrimary) ImeTypefaces.medium else ImeTypefaces.regular
            setTextColor(if (isPrimary) palette.btnInk else palette.ink)
            gravity = Gravity.CENTER
            isSingleLine = true
            val padX = dp(FeelDimens.REWRITE_PANEL_ACTION_PAD_X_DP)
            setPadding(padX, 0, padX, 0)
            background = if (isPrimary) {
                pillButtonBg(palette.btn, palette.ink2, 0)
            } else {
                pillButtonBg(palette.key, palette.keyPressed, palette.keyBorder)
            }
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

    private fun pillButtonBg(normalFill: Int, pressedFill: Int, borderColor: Int): StateListDrawable =
        stateRoundedBg(
            normalFill = normalFill,
            pressedFill = pressedFill,
            borderColor = borderColor,
            radiusDp = FeelDimens.REWRITE_PANEL_ACTION_RADIUS_DP,
        )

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

    private inner class BackIconButton(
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
        private val iconPath = Path().apply {
            moveTo(14.5f, 6.5f)
            lineTo(9f, 12f)
            lineTo(14.5f, 17.5f)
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
        private val lineFractions = floatArrayOf(0.92f, 0.74f, 0.44f)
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
