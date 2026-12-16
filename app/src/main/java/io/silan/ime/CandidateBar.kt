package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.silan.ime.ai.AskSilanBarState
import io.silan.ime.ai.CompletionBarState
import io.silan.ime.ai.RewriteAction
import io.silan.ime.ai.RewriteBarState
import io.silan.ime.ai.TonePreset
import io.silan.ime.voice.VoiceBarAction
import io.silan.ime.voice.VoiceBarPresentation
import io.silan.ime.voice.VoiceBarStripModel
import io.silan.ime.voice.VoiceChipTone
import io.silan.ime.voice.VoiceMicVisualState
import io.silan.ime.voice.VoicePhase
import io.silan.ime.voice.VoiceTextTone
import io.silan.ime.voice.VoiceUiState
import kotlin.math.abs

/**
 * The strip above the keys: optional pinyin preedit row + candidate row.
 * Idle state shows only the 22dp Silan forget-me-not mark at left (with an optional onboarding
 * hint in the middle for the first 3 opens) and reserves a right slot for future voice input.
 * Composing state hides the mark and highlights the first candidate with 500 ink + a cobalt bar.
 */
@SuppressLint("ViewConstructor")
class CandidateBar(
    context: Context,
    private val palette: Palette,
    private val onPick: (Int) -> Unit,
    private val onExpand: () -> Unit,
    onMark: () -> Unit,
    private val onMarkLongPress: () -> Unit = {},
    private val onRewriteAction: (RewriteAction, TonePreset?) -> Unit = { _, _ -> },
    private val onRewriteToneBack: () -> Unit = {},
    private val onRewriteUndo: () -> Unit = {},
    private val onCompletionAccept: () -> Unit = {},
    private val onCompletionDismiss: () -> Unit = {},
    private val onCompletionLongPress: () -> Unit = {},
    private val onCompletionQuickBack: () -> Unit = {},
    private val onCompletionPauseSession: () -> Unit = {},
    private val onCompletionDisable: () -> Unit = {},
    private val onAskSetupOpen: () -> Unit = {},
    private val onAskSetupDismiss: () -> Unit = {},
    private val onAskInstructionBack: () -> Unit = {},
    private val onAskInstructionClose: () -> Unit = {},
    private val onAskUndo: () -> Unit = {},
    private val onVoiceMicPressDown: () -> Boolean = { false },
    private val onVoiceMicDrag: (Float) -> Unit = {},
    private val onVoiceMicRelease: () -> Unit = {},
    private val onVoiceMicCancel: () -> Unit = {},
    private val onVoiceRequestPermission: () -> Unit = {},
    private val onVoiceConfirmModelDownload: () -> Unit = {},
    private val onVoiceCancelModelDownload: () -> Unit = {},
    private val onVoiceDismissPrompt: () -> Unit = {},
    private val onVoiceUseRawDuringPolish: () -> Unit = {},
    private val onVoiceTogglePolishedAndRaw: () -> Unit = {},
    private val onVoiceUndoRawCommit: () -> Unit = {},
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private var statusMessage: String = ""
    private var onboardingHint: String? = null
    private var lastPreedit: String = ""
    private var askSilanBarState: AskSilanBarState = AskSilanBarState.Hidden
    private var rewriteBarState: RewriteBarState = RewriteBarState.Hidden
    private var completionBarState: CompletionBarState = CompletionBarState.Hidden
    private var voiceUiState: VoiceUiState = VoiceUiState(micVisible = false)
    private var activeVoiceAction: VoiceBarAction? = null
    private var imeSwitcherVisible: Boolean = false

    var isSplitLayout: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            updateIdlePadding()
            requestLayout()
        }

    var maxWidthDp: Float? = null
        set(value) {
            if (field == value) return
            field = value
            instructionInner.maxWidthDp = value
            preeditInner.maxWidthDp = value
            candInner.maxWidthDp = value
            requestLayout()
        }

    var candidateRowHeightDp: Float = FeelDimens.PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP
        set(value) {
            if (field == value) return
            field = value
            val lp = candContainer.layoutParams
            val targetH = dp(value)
            if (lp != null && lp.height != targetH) {
                lp.height = targetH
                candContainer.layoutParams = lp
            }
            updateInstructionBarHeight()
            if (askSilanBarState != AskSilanBarState.Hidden ||
                rewriteBarState != RewriteBarState.Hidden ||
                completionBarState != CompletionBarState.Hidden ||
                voiceUiState.isActive
            ) {
                renderIdleMiddle()
            }
            requestLayout()
        }

    private val instructionInner = CappedWidthFrameLayout(context)
    private val instructionBackBtn = InstructionBackButton(context, palette).apply {
        contentDescription = "返回指令列表"
        setOnClickListener { onAskInstructionBack() }
    }
    private val instructionInputText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.ASK_INSTRUCTION_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.START
    }
    private val instructionClipTag = TextView(context).apply {
        text = "含剪贴板"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.accent)
        gravity = Gravity.CENTER
        isSingleLine = true
        visibility = View.GONE
        setPadding(dp(6f), dp(1f), dp(6f), dp(1f))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(8f)
            setColor(palette.accentSoft)
        }
    }
    private val instructionFieldBox = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10f), 0, dp(8f), 0)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(FeelDimens.ASK_PANEL_INPUT_RADIUS_DP)
            setColor(palette.key)
            setStroke(dp(FeelDimens.REWRITE_CHIP_BORDER_DP).coerceAtLeast(1), palette.accentBorder)
        }
        addView(instructionInputText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            instructionClipTag,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6f)
            },
        )
    }
    private val instructionCloseBtn = CompletionDismissButton(context, palette).apply {
        contentDescription = "退出指令输入"
        setOnClickListener { onAskInstructionClose() }
    }
    private val instructionRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8f), 0, dp(8f), 0)
        val btnTouch = dp(FeelDimens.COMPLETION_DISMISS_TOUCH_DP)
        addView(
            instructionBackBtn,
            LayoutParams(btnTouch, btnTouch).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            instructionFieldBox,
            LayoutParams(0, dp(FeelDimens.ASK_INSTRUCTION_FIELD_HEIGHT_DP), 1f).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            instructionCloseBtn,
            LayoutParams(btnTouch, btnTouch),
        )
    }
    private val instructionContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.preeditBg)
        visibility = View.GONE
        instructionInner.addView(
            instructionRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            instructionInner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
        addView(
            dividerView(palette.preeditDivider),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.BOTTOM,
            ),
        )
    }

    private val preeditInner = CappedWidthFrameLayout(context)
    private val preeditText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.PREEDIT_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.START
        val px = dp(FeelDimens.PREEDIT_PAD_X_DP)
        setPadding(px, 0, px, 0)
    }
    private val preeditContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.preeditBg)
        visibility = View.GONE
        preeditInner.addView(
            preeditText,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        addView(
            preeditInner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
        addView(
            dividerView(palette.preeditDivider),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.BOTTOM,
            ),
        )
    }

    private val markPadPx = ((FeelDimens.CANDIDATE_MARK_TOUCH_DP - FeelDimens.CANDIDATE_MARK_SIZE_DP) * 0.5f)
        .let(::dp)
    private val micPadPx = ((FeelDimens.VOICE_MIC_TOUCH_DP - FeelDimens.VOICE_MIC_ICON_SIZE_DP) * 0.5f)
        .let(::dp)
    private val voiceHaloView = VoiceHaloView(context).apply {
        visibility = View.GONE
    }
    private val idle = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val startPad = (dp(FeelDimens.CANDIDATE_BAR_PAD_X_DP) - markPadPx).coerceAtLeast(0)
        setPadding(startPad, 0, dp(FeelDimens.CANDIDATE_BAR_PAD_X_DP), 0)
    }
    private val status = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CANDIDATE_HINT_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        val gapStart = (dp(FeelDimens.CANDIDATE_HINT_GAP_DP) - markPadPx).coerceAtLeast(0)
        setPadding(gapStart, 0, dp(FeelDimens.CANDIDATE_HINT_GAP_DP), 0)
    }

    private val rewriteChipsList = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val rewriteChipsScroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(12f))
        visibility = View.GONE
        val gapStart = (dp(FeelDimens.CANDIDATE_HINT_GAP_DP) - markPadPx).coerceAtLeast(0)
        setPadding(gapStart, 0, dp(4f), 0)
        clipToPadding = false
        addView(
            rewriteChipsList,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private val undoLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_UNDO_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(220f)
    }
    private val undoButton = TextView(context).apply {
        text = "撤销"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.accent)
        gravity = Gravity.CENTER
        isSingleLine = true
        val padX = dp(FeelDimens.REWRITE_CHIP_PAD_X_DP)
        setPadding(padX, 0, padX, 0)
        background = chipBackground(
            normalFill = palette.accentSoft,
            pressedFill = palette.keyPressed,
            borderColor = palette.accentBorder,
        )
        setOnClickListener {
            if (askSilanBarState is AskSilanBarState.UndoAvailable) {
                onAskUndo()
            } else {
                onRewriteUndo()
            }
        }
    }
    private val undoRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        val gapStart = (dp(FeelDimens.CANDIDATE_HINT_GAP_DP) - markPadPx).coerceAtLeast(0)
        setPadding(gapStart, 0, dp(4f), 0)
        addView(
            undoLabel,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(FeelDimens.REWRITE_UNDO_GAP_DP)
            },
        )
        addView(undoButton, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx()))
    }

    private val setupPromptLabel = TextView(context).apply {
        text = "配置 AI 后可用「叫 Silan」"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_UNDO_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }
    private val setupPromptButton = TextView(context).apply {
        text = "去设置"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.accent)
        gravity = Gravity.CENTER
        isSingleLine = true
        val padX = dp(FeelDimens.REWRITE_CHIP_PAD_X_DP)
        setPadding(padX, 0, padX, 0)
        background = chipBackground(
            normalFill = palette.accentSoft,
            pressedFill = palette.keyPressed,
            borderColor = palette.accentBorder,
        )
        setOnClickListener { onAskSetupOpen() }
    }
    private val setupPromptDismiss = CompletionDismissButton(context, palette).apply {
        contentDescription = "关闭配置提示"
        setOnClickListener { onAskSetupDismiss() }
    }
    private val setupPromptRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        val gapStart = (dp(FeelDimens.CANDIDATE_HINT_GAP_DP) - markPadPx).coerceAtLeast(0)
        setPadding(gapStart, 0, dp(4f), 0)
        addView(
            setupPromptLabel,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            },
        )
        addView(
            setupPromptButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx()).apply {
                marginEnd = dp(6f)
            },
        )
        addView(
            setupPromptDismiss,
            LayoutParams(dp(FeelDimens.COMPLETION_DISMISS_TOUCH_DP), dp(FeelDimens.COMPLETION_DISMISS_TOUCH_DP)),
        )
    }

    private val completionSparkle = SparkleIconView(context, palette)
    private val completionText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.COMPLETION_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink)
        gravity = Gravity.CENTER_VERTICAL
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }
    private val completionCapsule = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = false
        contentDescription = "采纳补全建议"
        setPadding(
            dp(FeelDimens.COMPLETION_CAPSULE_PAD_START_DP),
            0,
            dp(FeelDimens.COMPLETION_CAPSULE_PAD_END_DP),
            0,
        )
        background = chipBackground(
            normalFill = palette.accentSoft,
            pressedFill = palette.keyPressed,
            borderColor = palette.accentBorder,
        )
        val sparklePx = dp(FeelDimens.COMPLETION_SPARKLE_SIZE_DP)
        addView(
            completionSparkle,
            LayoutParams(sparklePx, sparklePx).apply {
                marginEnd = dp(FeelDimens.COMPLETION_SPARKLE_GAP_DP)
            },
        )
        addView(
            completionText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        setOnClickListener { onCompletionAccept() }
        setOnLongClickListener {
            onCompletionLongPress()
            true
        }
    }
    private val completionDismissButton = CompletionDismissButton(context, palette).apply {
        contentDescription = "关闭补全建议"
        setOnClickListener { onCompletionDismiss() }
    }
    private val completionRow = CompletionRowLayout(context).apply {
        visibility = View.GONE
        val gapStart = (dp(FeelDimens.CANDIDATE_HINT_GAP_DP) - markPadPx).coerceAtLeast(0)
        setPadding(gapStart, 0, dp(4f), 0)
        addView(completionCapsule)
        addView(completionDismissButton)
    }

    private val completionQuickDisableList = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val completionQuickDisableScroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(12f))
        visibility = View.GONE
        val gapStart = (dp(FeelDimens.CANDIDATE_HINT_GAP_DP) - markPadPx).coerceAtLeast(0)
        setPadding(gapStart, 0, dp(4f), 0)
        clipToPadding = false
        addView(
            completionQuickDisableList,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private val voiceLevelView = VoiceLevelView(context, palette).apply {
        visibility = View.GONE
    }
    private val voicePrimaryText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.VOICE_STATUS_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }
    private val voiceSecondaryHint = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.VOICE_HINT_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        isSingleLine = true
        visibility = View.GONE
    }
    private val voiceDownloadProgress = VoiceInlineProgressBar(context, palette).apply {
        visibility = View.GONE
    }
    private val voiceActionChip = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        gravity = Gravity.CENTER
        isSingleLine = true
        val padX = dp(FeelDimens.VOICE_INLINE_CHIP_PAD_X_DP)
        setPadding(padX, 0, padX, 0)
        visibility = View.GONE
        setOnClickListener {
            when (activeVoiceAction) {
                VoiceBarAction.REQUEST_PERMISSION -> onVoiceRequestPermission()
                VoiceBarAction.CONFIRM_DOWNLOAD -> onVoiceConfirmModelDownload()
                VoiceBarAction.CANCEL_DOWNLOAD -> onVoiceCancelModelDownload()
                VoiceBarAction.USE_RAW_DURING_POLISH -> onVoiceUseRawDuringPolish()
                VoiceBarAction.TOGGLE_POLISHED_RAW -> onVoiceTogglePolishedAndRaw()
                VoiceBarAction.UNDO_RAW_COMMIT -> onVoiceUndoRawCommit()
                null -> Unit
            }
        }
    }
    private val voiceDismissButton = CompletionDismissButton(context, palette).apply {
        contentDescription = "关闭语音提示"
        visibility = View.GONE
        setOnClickListener { onVoiceDismissPrompt() }
    }
    private val voiceRow = VoiceRowLayout(context).apply {
        visibility = View.GONE
        val gapStart = (dp(FeelDimens.CANDIDATE_HINT_GAP_DP) - markPadPx).coerceAtLeast(0)
        setPadding(gapStart, 0, dp(4f), 0)
        addView(voiceLevelView)
        addView(voicePrimaryText)
        addView(voiceDownloadProgress)
        addView(voiceSecondaryHint)
        addView(voiceActionChip)
        addView(voiceDismissButton)
    }

    private val idleMiddle = FrameLayout(context).apply {
        addView(
            status,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL,
            ),
        )
        addView(
            rewriteChipsScroller,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            undoRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            setupPromptRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            completionRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            completionQuickDisableScroller,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            voiceRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    // Right-side slot: optional Android 16 IME switcher + right-anchored voice mic button.
    private val rightActionSlot = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
    }
    private val switcher = ImageView(context).apply {
        setImageResource(R.drawable.ic_ime_switch)
        imageTintList = android.content.res.ColorStateList.valueOf(palette.ink2)
        contentDescription = "切换输入法"
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp((FeelDimens.CANDIDATE_MARK_TOUCH_DP - FeelDimens.CANDIDATE_MARK_SIZE_DP) * 0.5f)
        setPadding(pad, pad, pad, pad)
        visibility = View.GONE
    }
    private val voiceMicButton = VoiceMicButton(context, palette).apply {
        contentDescription = "按住说话"
        visibility = View.GONE
    }

    /** Shows our IME switcher button; [onTap] switches to the next IME, [onLongPress] opens the picker. */
    fun setImeSwitcher(visible: Boolean, onTap: () -> Unit = {}, onLongPress: () -> Unit = {}) {
        imeSwitcherVisible = visible
        switcher.setOnClickListener { onTap() }
        switcher.setOnLongClickListener { onLongPress(); true }
        updateRightActionSlot()
    }

    fun setVoiceUiState(state: VoiceUiState) {
        if (voiceUiState == state) return
        voiceUiState = state
        if (!state.isCapturing) {
            voiceMicButton.resetTouchTracking()
        }
        markView.isEnabled = !state.blocksKeyboardTouch
        updateRightActionSlot()
        updateVoiceHalo()
        renderIdleMiddle()
    }

    private val list = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val pad = dp(FeelDimens.CANDIDATE_LIST_PAD_X_DP)
        setPadding(pad, 0, pad, 0)
    }
    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(14f))
        addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }
    private val expandButton = ChevronButtonView(context, palette, pointDown = true).apply {
        contentDescription = "展开候选"
        setOnClickListener { onExpand() }
    }
    private val composingRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(scroller, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(separator())
        addView(
            expandButton,
            LayoutParams(dp(FeelDimens.CANDIDATE_EXPAND_BTN_WIDTH_DP), LayoutParams.MATCH_PARENT),
        )
    }
    private val candInner = CappedWidthFrameLayout(context)
    private val candContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.candBg)
    }

    private val markView = ImageView(context).apply {
        setImageResource(R.drawable.silan_mark)
        contentDescription = "Silan"
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(markPadPx, markPadPx, markPadPx, markPadPx)
        setOnClickListener { onMark() }
        setOnLongClickListener {
            onMarkLongPress()
            true
        }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL

        val markBox = dp(FeelDimens.CANDIDATE_MARK_TOUCH_DP)
        val micBox = dp(FeelDimens.VOICE_MIC_TOUCH_DP)
        idle.addView(markView, LayoutParams(markBox, markBox))
        idle.addView(idleMiddle, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        idle.addView(rightActionSlot, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        rightActionSlot.addView(switcher, LayoutParams(markBox, markBox))
        rightActionSlot.addView(voiceMicButton, LayoutParams(micBox, micBox))

        candInner.addView(
            voiceHaloView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        candInner.addView(idle, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        candInner.addView(composingRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        candContainer.addView(
            candInner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
        candContainer.addView(
            dividerView(palette.candDivider),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.BOTTOM,
            ),
        )

        addView(
            instructionContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(FeelDimens.ASK_INSTRUCTION_BAR_HEIGHT_DP)),
        )
        addView(preeditContainer, LayoutParams(LayoutParams.MATCH_PARENT, dp(FeelDimens.PREEDIT_BAR_HEIGHT_DP)))
        addView(candContainer, LayoutParams(LayoutParams.MATCH_PARENT, dp(candidateRowHeightDp)))
    }

    fun setStatus(message: String) {
        statusMessage = message
        renderIdleMiddle()
    }

    fun setOnboardingHint(hint: String?) {
        onboardingHint = hint
        renderIdleMiddle()
    }

    fun setAskSilanBarState(state: AskSilanBarState) {
        if (askSilanBarState == state) return
        askSilanBarState = state
        renderAskSilanInstructionBar()
        updateRightActionSlot()
        updateVoiceHalo()
        renderIdleMiddle()
    }

    fun setRewriteBarState(state: RewriteBarState) {
        if (rewriteBarState == state) return
        rewriteBarState = state
        renderIdleMiddle()
    }

    fun setCompletionBarState(state: CompletionBarState) {
        if (completionBarState == state) return
        completionBarState = state
        renderIdleMiddle()
    }

    private fun updateInstructionBarHeight() {
        val compact = candidateRowHeightDp < 40f
        val barH = dp(
            if (compact) FeelDimens.ASK_INSTRUCTION_BAR_HEIGHT_COMPACT_DP else FeelDimens.ASK_INSTRUCTION_BAR_HEIGHT_DP,
        )
        instructionContainer.layoutParams?.let { lp ->
            if (lp.height != barH) {
                lp.height = barH
                instructionContainer.layoutParams = lp
            }
        }
        val fieldH = dp(
            if (compact) FeelDimens.ASK_INSTRUCTION_FIELD_HEIGHT_COMPACT_DP else FeelDimens.ASK_INSTRUCTION_FIELD_HEIGHT_DP,
        )
        instructionFieldBox.layoutParams?.let { lp ->
            if (lp.height != fieldH) {
                lp.height = fieldH
                instructionFieldBox.layoutParams = lp
            }
        }
    }

    private fun renderAskSilanInstructionBar() {
        val typing = askSilanBarState as? AskSilanBarState.InstructionTyping
        if (typing == null) {
            instructionContainer.visibility = View.GONE
            markView.visibility = View.VISIBLE
            preeditContainer.visibility = if (lastPreedit.isNotEmpty()) View.VISIBLE else View.GONE
            return
        }
        instructionContainer.visibility = View.VISIBLE
        markView.visibility = View.GONE
        preeditContainer.visibility = View.GONE
        instructionClipTag.visibility = if (typing.hasClipboard) View.VISIBLE else View.GONE

        if (typing.isEmpty) {
            instructionInputText.text = typing.placeholder
            instructionInputText.setTextColor(palette.hintInk)
        } else {
            val sb = SpannableStringBuilder()
            sb.append(typing.textBeforeCursor)
            if (typing.composing.isNotEmpty()) {
                val compStart = sb.length
                sb.append(typing.composing)
                sb.setSpan(ForegroundColorSpan(palette.accent), compStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(UnderlineSpan(), compStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val caretStart = sb.length
            sb.append("|")
            sb.setSpan(ForegroundColorSpan(palette.accent), caretStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(typing.textAfterCursor)
            instructionInputText.setTextColor(palette.ink)
            instructionInputText.text = sb
        }
    }

    private fun chipHeightPx(): Int =
        dp(
            if (candidateRowHeightDp < 40f) {
                FeelDimens.REWRITE_CHIP_HEIGHT_COMPACT_DP
            } else {
                FeelDimens.REWRITE_CHIP_HEIGHT_DP
            },
        )

    private fun updateRightActionSlot() {
        val inInstructionTyping = askSilanBarState is AskSilanBarState.InstructionTyping
        val showMic = voiceUiState.micVisible && !inInstructionTyping
        val showSwitcher = imeSwitcherVisible && !voiceUiState.blocksKeyboardTouch && !inInstructionTyping
        switcher.visibility = if (showSwitcher) View.VISIBLE else View.GONE
        voiceMicButton.visibility = if (showMic) View.VISIBLE else View.GONE
        (switcher.layoutParams as? LayoutParams)?.let { lp ->
            val targetEnd = if (showSwitcher && showMic) dp(FeelDimens.VOICE_RIGHT_ACTION_GAP_DP) else 0
            if (lp.marginEnd != targetEnd) {
                lp.marginEnd = targetEnd
                switcher.layoutParams = lp
            }
        }
        rightActionSlot.visibility = if (showSwitcher || showMic) View.VISIBLE else View.GONE
        voiceMicButton.visualState = VoiceBarPresentation.resolveMicVisualState(voiceUiState.phase)
        updateIdlePadding()
    }

    private fun updateIdlePadding() {
        val defaultStartPad = (dp(FeelDimens.CANDIDATE_BAR_PAD_X_DP) - markPadPx).coerceAtLeast(0)
        val startPad = if (isSplitLayout) dp(FeelDimens.TABLET_LANDSCAPE_PAD_X_DP) else defaultStartPad
        val endPad = when {
            rightActionSlot.visibility == View.GONE -> dp(FeelDimens.CANDIDATE_BAR_PAD_X_DP)
            isSplitLayout -> dp(FeelDimens.TABLET_LANDSCAPE_PAD_X_DP)
            else -> (dp(FeelDimens.CANDIDATE_BAR_PAD_X_DP) - micPadPx).coerceAtLeast(0)
        }
        if (idle.paddingLeft != startPad || idle.paddingRight != endPad) {
            idle.setPadding(startPad, 0, endPad, 0)
        }
    }

    private fun updateVoiceHalo() {
        val inInstructionTyping = askSilanBarState is AskSilanBarState.InstructionTyping
        val isComposing = composingRow.visibility == View.VISIBLE
        val haloColor = if (inInstructionTyping || isComposing) {
            0
        } else {
            when (voiceUiState.phase) {
                is VoicePhase.Listening -> palette.accentSoft
                is VoicePhase.CancelPending -> palette.errorSoft
                else -> 0
            }
        }
        voiceHaloView.setHaloColor(haloColor)
    }

    private fun bindVoiceStrip(strip: VoiceBarStripModel) {
        activeVoiceAction = strip.action
        voiceRow.visibility = View.VISIBLE

        if (strip.showLevelMeter) {
            voiceLevelView.visibility = View.VISIBLE
            voiceLevelView.setLevel(strip.rmsLevel)
        } else {
            voiceLevelView.setLevel(0f)
            voiceLevelView.visibility = View.GONE
        }

        voicePrimaryText.text = strip.primaryText
        voicePrimaryText.ellipsize = if (strip.ellipsizeStart) {
            TextUtils.TruncateAt.START
        } else {
            TextUtils.TruncateAt.END
        }
        when (strip.textTone) {
            VoiceTextTone.MUTED -> {
                voicePrimaryText.typeface = ImeTypefaces.regular
                voicePrimaryText.setTextColor(palette.ink2)
            }
            VoiceTextTone.LIVE_PARTIAL -> {
                voicePrimaryText.typeface = ImeTypefaces.regular
                voicePrimaryText.setTextColor(palette.ink)
            }
            VoiceTextTone.WARNING -> {
                voicePrimaryText.typeface = ImeTypefaces.medium
                voicePrimaryText.setTextColor(palette.warnInk)
            }
            VoiceTextTone.ERROR -> {
                voicePrimaryText.typeface = ImeTypefaces.regular
                voicePrimaryText.setTextColor(palette.errorInk)
            }
            VoiceTextTone.ERROR_BOLD -> {
                voicePrimaryText.typeface = ImeTypefaces.medium
                voicePrimaryText.setTextColor(palette.errorInk)
            }
        }

        if (strip.secondaryHint != null) {
            voiceSecondaryHint.text = strip.secondaryHint
            voiceSecondaryHint.visibility = View.VISIBLE
        } else {
            voiceSecondaryHint.visibility = View.GONE
        }

        val progress = strip.downloadProgressFraction
        if (progress != null) {
            voiceDownloadProgress.visibility = View.VISIBLE
            voiceDownloadProgress.progress = progress
        } else {
            voiceDownloadProgress.visibility = View.GONE
        }

        if (strip.actionLabel != null && strip.action != null) {
            voiceActionChip.visibility = View.VISIBLE
            voiceActionChip.text = strip.actionLabel
            when (strip.actionTone) {
                VoiceChipTone.ACCENT -> {
                    voiceActionChip.setTextColor(palette.accent)
                    voiceActionChip.background = chipBackground(
                        normalFill = palette.accentSoft,
                        pressedFill = palette.keyPressed,
                        borderColor = palette.accentBorder,
                    )
                }
                VoiceChipTone.NEUTRAL -> {
                    voiceActionChip.setTextColor(palette.ink)
                    voiceActionChip.background = chipBackground(
                        normalFill = palette.key,
                        pressedFill = palette.keyPressed,
                        borderColor = palette.keyBorder,
                    )
                }
                VoiceChipTone.SUBTLE -> {
                    voiceActionChip.setTextColor(palette.ink2)
                    voiceActionChip.background = chipBackground(
                        normalFill = palette.fn,
                        pressedFill = palette.fnPressed,
                        borderColor = palette.fnBorder,
                    )
                }
            }
        } else {
            voiceActionChip.visibility = View.GONE
        }

        voiceDismissButton.visibility = if (strip.showDismiss) View.VISIBLE else View.GONE
        voiceRow.requestLayout()
    }

    private fun hideVoiceStrip() {
        activeVoiceAction = null
        voiceLevelView.setLevel(0f)
        voiceLevelView.visibility = View.GONE
        voiceRow.visibility = View.GONE
    }

    private fun renderIdleMiddle() {
        val voiceStrip = VoiceBarPresentation.resolveStrip(voiceUiState.phase)
        if (askSilanBarState is AskSilanBarState.InstructionTyping) {
            hideVoiceStrip()
            rewriteChipsScroller.visibility = View.GONE
            undoRow.visibility = View.GONE
            setupPromptRow.visibility = View.GONE
            completionRow.visibility = View.GONE
            completionQuickDisableScroller.visibility = View.GONE
            status.visibility = View.VISIBLE
            status.setTextColor(palette.hintInk)
            status.text = "输入指令，点右下角「生成」"
            return
        }

        if (voiceStrip != null && !voiceStrip.isBackgroundDownload) {
            status.visibility = View.GONE
            rewriteChipsScroller.visibility = View.GONE
            undoRow.visibility = View.GONE
            setupPromptRow.visibility = View.GONE
            completionRow.visibility = View.GONE
            completionQuickDisableScroller.visibility = View.GONE
            bindVoiceStrip(voiceStrip)
            return
        }

        when (val ask = askSilanBarState) {
            is AskSilanBarState.InstructionTyping -> return
            AskSilanBarState.SetupPrompt -> {
                hideVoiceStrip()
                status.visibility = View.GONE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                setupPromptRow.visibility = View.VISIBLE
                val targetH = chipHeightPx()
                setupPromptButton.layoutParams?.let { lp ->
                    if (lp.height != targetH) {
                        lp.height = targetH
                        setupPromptButton.layoutParams = lp
                    }
                }
                return
            }
            is AskSilanBarState.UndoAvailable -> {
                hideVoiceStrip()
                status.visibility = View.GONE
                rewriteChipsScroller.visibility = View.GONE
                setupPromptRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                undoRow.visibility = View.VISIBLE
                undoLabel.text = "已完成 · ${ask.actionLabel}"
                val targetH = chipHeightPx()
                val lp = undoButton.layoutParams
                if (lp != null && lp.height != targetH) {
                    lp.height = targetH
                    undoButton.layoutParams = lp
                }
                return
            }
            is AskSilanBarState.Notice -> {
                hideVoiceStrip()
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                setupPromptRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                status.setTextColor(palette.ink2)
                status.text = ask.message
                return
            }
            AskSilanBarState.Hidden -> {
                setupPromptRow.visibility = View.GONE
            }
        }

        when (val s = rewriteBarState) {
            RewriteBarState.Hidden -> {
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                when (val c = completionBarState) {
                    CompletionBarState.Hidden -> {
                        completionRow.visibility = View.GONE
                        completionQuickDisableScroller.visibility = View.GONE
                        if (voiceStrip != null) {
                            status.visibility = View.GONE
                            bindVoiceStrip(voiceStrip)
                        } else {
                            hideVoiceStrip()
                            status.visibility = View.VISIBLE
                            status.setTextColor(palette.hintInk)
                            status.text = statusMessage.ifEmpty { onboardingHint.orEmpty() }
                        }
                    }
                    is CompletionBarState.Suggestion -> {
                        hideVoiceStrip()
                        status.visibility = View.GONE
                        completionQuickDisableScroller.visibility = View.GONE
                        completionRow.visibility = View.VISIBLE
                        completionText.text = c.displayText
                        completionRow.requestLayout()
                    }
                    is CompletionBarState.QuickDisable -> {
                        hideVoiceStrip()
                        status.visibility = View.GONE
                        completionRow.visibility = View.GONE
                        completionQuickDisableScroller.visibility = View.VISIBLE
                        rebuildCompletionQuickDisableChips()
                    }
                }
            }
            is RewriteBarState.SelectionTooLong -> {
                hideVoiceStrip()
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                status.setTextColor(palette.ink2)
                status.text = "选中内容过长（上限 ${s.maxChars} 字）"
            }
            is RewriteBarState.Notice -> {
                hideVoiceStrip()
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                status.setTextColor(palette.ink2)
                status.text = s.message
            }
            is RewriteBarState.UndoAvailable -> {
                hideVoiceStrip()
                status.visibility = View.GONE
                rewriteChipsScroller.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                undoRow.visibility = View.VISIBLE
                undoLabel.text = "已替换 · ${s.actionLabel}"
                val targetH = chipHeightPx()
                val lp = undoButton.layoutParams
                if (lp != null && lp.height != targetH) {
                    lp.height = targetH
                    undoButton.layoutParams = lp
                }
            }
            is RewriteBarState.Actions -> {
                hideVoiceStrip()
                status.visibility = View.GONE
                undoRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                rewriteChipsScroller.visibility = View.VISIBLE
                rebuildRewriteChips(s)
            }
        }
    }

    private fun rebuildCompletionQuickDisableChips() {
        completionQuickDisableList.removeAllViews()
        val gap = dp(FeelDimens.REWRITE_CHIP_GAP_DP)
        val heightPx = chipHeightPx()

        fun addQuickChip(
            label: String,
            subtle: Boolean = false,
            compactPad: Boolean = false,
            onClick: () -> Unit,
        ) {
            val isFirst = completionQuickDisableList.childCount == 0
            val padX = dp(if (compactPad) FeelDimens.REWRITE_CHIP_BACK_PAD_X_DP else FeelDimens.REWRITE_CHIP_PAD_X_DP)
            val fill = if (subtle) palette.fn else palette.key
            val pressed = if (subtle) palette.fnPressed else palette.keyPressed
            val border = if (subtle) palette.fnBorder else palette.keyBorder
            val textColor = if (subtle) palette.ink2 else palette.ink
            val chip = TextView(context).apply {
                text = label
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    if (compactPad) FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP + 2f else FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP,
                )
                typeface = ImeTypefaces.medium
                setTextColor(textColor)
                gravity = Gravity.CENTER
                isSingleLine = true
                setPadding(padX, 0, padX, 0)
                background = chipBackground(normalFill = fill, pressedFill = pressed, borderColor = border)
                setOnClickListener { onClick() }
            }
            completionQuickDisableList.addView(
                chip,
                LayoutParams(LayoutParams.WRAP_CONTENT, heightPx).apply {
                    if (!isFirst) marginStart = gap
                },
            )
        }

        addQuickChip(label = "←", subtle = true, compactPad = true, onClick = onCompletionQuickBack)
        addQuickChip(label = "暂停本次补全", onClick = onCompletionPauseSession)
        addQuickChip(label = "关闭整句补全", onClick = onCompletionDisable)
        completionQuickDisableScroller.scrollTo(0, 0)
    }

    private fun rebuildRewriteChips(state: RewriteBarState.Actions) {
        rewriteChipsList.removeAllViews()
        val gap = dp(FeelDimens.REWRITE_CHIP_GAP_DP)
        val heightPx = chipHeightPx()

        fun addChip(
            label: String,
            active: Boolean,
            subtle: Boolean = false,
            compactPad: Boolean = false,
            onClick: () -> Unit,
        ) {
            val isFirst = rewriteChipsList.childCount == 0
            val padX = dp(if (compactPad) FeelDimens.REWRITE_CHIP_BACK_PAD_X_DP else FeelDimens.REWRITE_CHIP_PAD_X_DP)
            val fill = when {
                active -> palette.accentSoft
                subtle -> palette.fn
                else -> palette.key
            }
            val pressed = if (subtle) palette.fnPressed else palette.keyPressed
            val border = when {
                active -> palette.accentBorder
                subtle -> palette.fnBorder
                else -> palette.keyBorder
            }
            val textColor = when {
                active -> palette.accent
                subtle -> palette.ink2
                else -> palette.ink
            }
            val chip = TextView(context).apply {
                text = label
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    if (compactPad) FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP + 2f else FeelDimens.REWRITE_CHIP_TEXT_SIZE_SP,
                )
                typeface = ImeTypefaces.medium
                setTextColor(textColor)
                gravity = Gravity.CENTER
                isSingleLine = true
                setPadding(padX, 0, padX, 0)
                background = chipBackground(normalFill = fill, pressedFill = pressed, borderColor = border)
                setOnClickListener { onClick() }
            }
            rewriteChipsList.addView(
                chip,
                LayoutParams(LayoutParams.WRAP_CONTENT, heightPx).apply {
                    if (!isFirst) marginStart = gap
                },
            )
        }

        if (!state.toneExpanded) {
            addChip(
                label = RewriteAction.POLISH.label,
                active = state.activeAction == RewriteAction.POLISH,
                onClick = { onRewriteAction(RewriteAction.POLISH, null) },
            )
            addChip(
                label = RewriteAction.TRANSLATE.label,
                active = state.activeAction == RewriteAction.TRANSLATE,
                onClick = { onRewriteAction(RewriteAction.TRANSLATE, null) },
            )
            addChip(
                label = RewriteAction.SHORTEN.label,
                active = state.activeAction == RewriteAction.SHORTEN,
                onClick = { onRewriteAction(RewriteAction.SHORTEN, null) },
            )
            addChip(
                label = RewriteAction.TONE.label,
                active = state.activeAction == RewriteAction.TONE,
                onClick = { onRewriteAction(RewriteAction.TONE, null) },
            )
        } else {
            addChip(
                label = "←",
                active = false,
                subtle = true,
                compactPad = true,
                onClick = onRewriteToneBack,
            )
            for (preset in TonePreset.entries) {
                addChip(
                    label = preset.label,
                    active = state.activeAction == RewriteAction.TONE && state.activeTone == preset,
                    onClick = { onRewriteAction(RewriteAction.TONE, preset) },
                )
            }
        }
        rewriteChipsScroller.scrollTo(0, 0)
    }

    private fun chipBackground(normalFill: Int, pressedFill: Int, borderColor: Int): StateListDrawable {
        val radius = dpf(FeelDimens.REWRITE_CHIP_CORNER_RADIUS_DP)
        val strokePx = dp(FeelDimens.REWRITE_CHIP_BORDER_DP).coerceAtLeast(1)
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(normalFill)
            setStroke(strokePx, borderColor)
        }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(pressedFill)
            setStroke(strokePx, borderColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    fun show(candidates: Array<String>, preedit: String = "") {
        val composing = candidates.isNotEmpty()
        lastPreedit = preedit
        preeditText.text = preedit
        val inInstructionTyping = askSilanBarState is AskSilanBarState.InstructionTyping
        preeditContainer.visibility = if (preedit.isNotEmpty() && !inInstructionTyping) View.VISIBLE else View.GONE
        idle.visibility = if (composing) View.GONE else View.VISIBLE
        composingRow.visibility = if (composing) View.VISIBLE else View.GONE
        updateVoiceHalo()
        list.removeAllViews()
        candidates.forEachIndexed { i, word ->
            if (i > 0) list.addView(separator())
            list.addView(candidateItem(word, isFirst = i == 0) { onPick(i) })
        }
        scroller.scrollTo(0, 0)
    }

    private fun dividerView(color: Int) = View(context).apply {
        setBackgroundColor(color)
    }

    private fun separator() = View(context).apply {
        setBackgroundColor(palette.candSep)
        layoutParams = LayoutParams(
            dp(FeelDimens.CANDIDATE_SEP_WIDTH_DP).coerceAtLeast(1),
            dp(FeelDimens.CANDIDATE_SEP_HEIGHT_DP),
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
    }

    private fun candidateItem(label: String, isFirst: Boolean, onClick: () -> Unit) =
        CandidateItemView(context, isFirst, palette).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CANDIDATE_TEXT_SIZE_SP)
            typeface = if (isFirst) ImeTypefaces.medium else ImeTypefaces.regular
            setTextColor(if (isFirst) palette.ink else palette.ink2)
            gravity = Gravity.CENTER
            minWidth = dp(FeelDimens.CANDIDATE_ITEM_MIN_WIDTH_DP)
            val padX = dp(FeelDimens.CANDIDATE_ITEM_PAD_X_DP)
            setPadding(padX, 0, padX, 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
            setOnClickListener { onClick() }
        }

    private inner class CandidateItemView(
        context: Context,
        private val isFirst: Boolean,
        private val palette: Palette,
    ) : TextView(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.accent
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (isFirst && palette.style.firstCandidateStyle == FirstCandidateStyle.UNDERLINE_BAR) {
                val barW = dpf(FeelDimens.CANDIDATE_FIRST_BAR_WIDTH_DP)
                val barH = dpf(FeelDimens.CANDIDATE_FIRST_BAR_HEIGHT_DP)
                val barR = dpf(FeelDimens.CANDIDATE_FIRST_BAR_RADIUS_DP)
                val compactShrink = (dpf(FeelDimens.PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP) - height)
                    .coerceAtLeast(0f) * 0.45f
                val bottomMargin = (dpf(FeelDimens.CANDIDATE_FIRST_BAR_BOTTOM_MARGIN_DP) - compactShrink)
                    .coerceAtLeast(dpf(FeelDimens.CANDIDATE_FIRST_BAR_MIN_BOTTOM_MARGIN_DP))
                val left = (width - barW) * 0.5f
                val top = height - bottomMargin - barH
                canvas.drawRoundRect(left, top, left + barW, top + barH, barR, barR, barPaint)
            }
        }
    }

    /**
     * Measures the completion capsule up to available width (minus `[×]` dismiss button) so long
     * suggestions ellipsize cleanly on phones while short suggestions hug their text on tablets.
     */
    private inner class CompletionRowLayout(context: Context) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val totalW = MeasureSpec.getSize(widthMeasureSpec)
            val innerW = (totalW - paddingLeft - paddingRight).coerceAtLeast(0)
            val chipH = chipHeightPx()
            val dismissSize = dp(FeelDimens.COMPLETION_DISMISS_TOUCH_DP)
            val dismissGap = dp(FeelDimens.COMPLETION_DISMISS_GAP_DP)

            completionDismissButton.measure(
                MeasureSpec.makeMeasureSpec(dismissSize, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(chipH.coerceAtLeast(dismissSize), MeasureSpec.EXACTLY),
            )

            val maxCapsuleW = minOf(
                (innerW - dismissSize - dismissGap).coerceAtLeast(0),
                dp(FeelDimens.COMPLETION_CAPSULE_MAX_WIDTH_DP),
            )
            val sparkleW = dp(FeelDimens.COMPLETION_SPARKLE_SIZE_DP)
            val sparkleGap = dp(FeelDimens.COMPLETION_SPARKLE_GAP_DP)
            val maxTextW = (
                maxCapsuleW -
                    completionCapsule.paddingLeft -
                    completionCapsule.paddingRight -
                    sparkleW -
                    sparkleGap
                ).coerceAtLeast(0)
            if (completionText.maxWidth != maxTextW) {
                completionText.maxWidth = maxTextW
            }

            completionCapsule.measure(
                MeasureSpec.makeMeasureSpec(maxCapsuleW, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY),
            )

            setMeasuredDimension(totalW, resolveSize(chipH, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val h = b - t
            val capW = completionCapsule.measuredWidth
            val capH = completionCapsule.measuredHeight
            val capTop = (h - capH) / 2
            val capLeft = paddingLeft
            completionCapsule.layout(capLeft, capTop, capLeft + capW, capTop + capH)

            val disW = completionDismissButton.measuredWidth
            val disH = completionDismissButton.measuredHeight
            val disTop = (h - disH) / 2
            val disLeft = capLeft + capW + dp(FeelDimens.COMPLETION_DISMISS_GAP_DP)
            completionDismissButton.layout(disLeft, disTop, disLeft + disW, disTop + disH)
        }
    }

    /** Quiet cobalt 4-point sparkle glyph rendered inside the completion capsule. */
    private inner class SparkleIconView(
        context: Context,
        pal: Palette,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = pal.accent
        }
        private val path = Path().apply {
            moveTo(12f, 2f)
            cubicTo(12f, 8.2f, 15.8f, 12f, 22f, 12f)
            cubicTo(15.8f, 12f, 12f, 15.8f, 12f, 22f)
            cubicTo(12f, 15.8f, 8.2f, 12f, 2f, 12f)
            cubicTo(8.2f, 12f, 12f, 8.2f, 12f, 2f)
            close()
        }

        override fun onDraw(canvas: Canvas) {
            val size = minOf(width, height).toFloat()
            if (size <= 0f) return
            canvas.save()
            canvas.translate((width - size) * 0.5f, (height - size) * 0.5f)
            canvas.scale(size / 24f, size / 24f)
            canvas.drawPath(path, paint)
            canvas.restore()
        }
    }

    /** Quiet circular back-chevron button symmetrically paired with [CompletionDismissButton]. */
    private inner class InstructionBackButton(
        context: Context,
        private val pal: Palette,
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(FeelDimens.REWRITE_CHIP_BORDER_DP)
            color = pal.fnBorder
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = (dpf(FeelDimens.COMPLETION_DISMISS_CIRCLE_DP) * 0.5f)
                .coerceAtMost(minOf(width, height) * 0.5f)
            bgPaint.color = if (isPressed) pal.fnPressed else pal.fn
            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r - borderPaint.strokeWidth * 0.5f, borderPaint)

            val iconSize = dpf(FeelDimens.COMPLETION_DISMISS_ICON_DP)
            canvas.save()
            canvas.translate(cx - iconSize * 0.5f, cy - iconSize * 0.5f)
            canvas.scale(iconSize / 24f, iconSize / 24f)
            canvas.drawPath(iconPath, iconPaint)
            canvas.restore()
        }
    }

    /** Quiet circular `[×]` dismiss button matching Direction A's stroke weight. */
    private inner class CompletionDismissButton(
        context: Context,
        private val pal: Palette,
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(FeelDimens.REWRITE_CHIP_BORDER_DP)
            color = pal.fnBorder
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = (dpf(FeelDimens.COMPLETION_DISMISS_CIRCLE_DP) * 0.5f)
                .coerceAtMost(minOf(width, height) * 0.5f)
            bgPaint.color = if (isPressed) pal.fnPressed else pal.fn
            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r - borderPaint.strokeWidth * 0.5f, borderPaint)

            val iconSize = dpf(FeelDimens.COMPLETION_DISMISS_ICON_DP)
            canvas.save()
            canvas.translate(cx - iconSize * 0.5f, cy - iconSize * 0.5f)
            canvas.scale(iconSize / 24f, iconSize / 24f)
            canvas.drawPath(iconPath, iconPaint)
            canvas.restore()
        }
    }

    /**
     * Measures inline voice status rows so action chips and `[×]` always stay visible without
     * clipping while short labels hug their buttons cleanly on wide tablets.
     */
    private inner class VoiceRowLayout(context: Context) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val totalW = MeasureSpec.getSize(widthMeasureSpec)
            val totalH = MeasureSpec.getSize(heightMeasureSpec)
            val innerW = (totalW - paddingLeft - paddingRight).coerceAtLeast(0)
            val chipH = chipHeightPx()
            val gap = dp(FeelDimens.VOICE_INLINE_GAP_DP)
            val chipGap = dp(FeelDimens.VOICE_INLINE_CHIP_GAP_DP)
            val dismissGap = dp(FeelDimens.VOICE_INLINE_DISMISS_GAP_DP)

            var reservedW = 0
            if (voiceLevelView.visibility != View.GONE) {
                val lw = dp(FeelDimens.VOICE_LEVEL_VIEW_WIDTH_DP)
                val lh = dp(FeelDimens.VOICE_LEVEL_VIEW_HEIGHT_DP)
                voiceLevelView.measure(
                    MeasureSpec.makeMeasureSpec(lw, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(lh, MeasureSpec.EXACTLY),
                )
                reservedW += lw + gap
            }

            if (voiceDismissButton.visibility != View.GONE) {
                val disSize = dp(FeelDimens.COMPLETION_DISMISS_TOUCH_DP)
                voiceDismissButton.measure(
                    MeasureSpec.makeMeasureSpec(disSize, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(chipH.coerceAtLeast(disSize), MeasureSpec.EXACTLY),
                )
                reservedW += disSize + dismissGap
            }

            if (voiceActionChip.visibility != View.GONE) {
                val maxChipW = (innerW - reservedW).coerceAtLeast(0)
                voiceActionChip.measure(
                    MeasureSpec.makeMeasureSpec(maxChipW, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY),
                )
                reservedW += voiceActionChip.measuredWidth + chipGap
            }

            if (voiceSecondaryHint.visibility != View.GONE) {
                val maxHintW = (innerW - reservedW).coerceAtLeast(0)
                voiceSecondaryHint.measure(
                    MeasureSpec.makeMeasureSpec(maxHintW, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(totalH.coerceAtLeast(chipH), MeasureSpec.AT_MOST),
                )
                reservedW += voiceSecondaryHint.measuredWidth + gap
            }

            val availTextW = (innerW - reservedW).coerceAtLeast(0)
            voicePrimaryText.measure(
                MeasureSpec.makeMeasureSpec(availTextW, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(totalH.coerceAtLeast(chipH), MeasureSpec.AT_MOST),
            )

            if (voiceDownloadProgress.visibility != View.GONE) {
                val barW = maxOf(
                    voicePrimaryText.measuredWidth,
                    dp(FeelDimens.VOICE_PROGRESS_BAR_MIN_WIDTH_DP),
                ).coerceAtMost(availTextW)
                val barH = dp(FeelDimens.VOICE_PROGRESS_BAR_HEIGHT_DP).coerceAtLeast(2)
                voiceDownloadProgress.measure(
                    MeasureSpec.makeMeasureSpec(barW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(barH, MeasureSpec.EXACTLY),
                )
            }

            setMeasuredDimension(totalW, resolveSize(chipH, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val h = b - t
            val w = r - l
            val gap = dp(FeelDimens.VOICE_INLINE_GAP_DP)
            val chipGap = dp(FeelDimens.VOICE_INLINE_CHIP_GAP_DP)
            val dismissGap = dp(FeelDimens.VOICE_INLINE_DISMISS_GAP_DP)
            var x = paddingLeft

            if (voiceLevelView.visibility != View.GONE) {
                val lw = voiceLevelView.measuredWidth
                val lh = voiceLevelView.measuredHeight
                val top = (h - lh) / 2
                voiceLevelView.layout(x, top, x + lw, top + lh)
                x += lw + gap
            }

            val textW = voicePrimaryText.measuredWidth
            val textH = voicePrimaryText.measuredHeight
            val textBlockW = if (voiceDownloadProgress.visibility != View.GONE) {
                val barW = voiceDownloadProgress.measuredWidth
                val barH = voiceDownloadProgress.measuredHeight
                val topGap = dp(FeelDimens.VOICE_PROGRESS_BAR_TOP_GAP_DP)
                val blockH = textH + topGap + barH
                val blockTop = (h - blockH) / 2
                voicePrimaryText.layout(x, blockTop, x + textW, blockTop + textH)
                val barTop = blockTop + textH + topGap
                voiceDownloadProgress.layout(x, barTop, x + barW, barTop + barH)
                maxOf(textW, barW)
            } else {
                val textTop = (h - textH) / 2
                voicePrimaryText.layout(x, textTop, x + textW, textTop + textH)
                textW
            }
            x += textBlockW

            if (voiceSecondaryHint.visibility != View.GONE) {
                val hw = voiceSecondaryHint.measuredWidth
                val hh = voiceSecondaryHint.measuredHeight
                val top = (h - hh) / 2
                val hintLeft = maxOf(x + gap, w - paddingRight - hw)
                voiceSecondaryHint.layout(hintLeft, top, hintLeft + hw, top + hh)
                x = hintLeft + hw
            }

            if (voiceActionChip.visibility != View.GONE) {
                x += chipGap
                val cw = voiceActionChip.measuredWidth
                val ch = voiceActionChip.measuredHeight
                val top = (h - ch) / 2
                voiceActionChip.layout(x, top, x + cw, top + ch)
                x += cw
            }

            if (voiceDismissButton.visibility != View.GONE) {
                x += dismissGap
                val dw = voiceDismissButton.measuredWidth
                val dh = voiceDismissButton.measuredHeight
                val top = (h - dh) / 2
                voiceDismissButton.layout(x, top, x + dw, top + dh)
            }
        }
    }

    /**
     * Right-anchored hold-to-talk microphone button with slide-up cancel tracking.
     * Uses `rawY` screen coordinates so layout updates never skew the 48dp / 42dp hysteresis.
     */
    private inner class VoiceMicButton(
        context: Context,
        private val pal: Palette,
    ) : View(context) {
        private val iconDrawable = context.getDrawable(R.drawable.ic_voice_mic)?.mutate()
        private val circleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val circleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(FeelDimens.REWRITE_CHIP_BORDER_DP)
            color = pal.errorBorder
        }

        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var downRawY = 0f
        private var trackingHold = false

        var visualState: VoiceMicVisualState = VoiceMicVisualState.IDLE
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        init {
            isClickable = true
            isFocusable = false
        }

        fun resetTouchTracking() {
            trackingHold = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    downRawY = event.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    trackingHold = onVoiceMicPressDown()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!trackingHold) return true
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        val currentRawY = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            event.getRawY(idx)
                        } else {
                            event.rawY + (event.getY(idx) - event.getY(0))
                        }
                        val dragUpDp = VoiceBarPresentation.computeMicDragUpDp(downRawY, currentRawY, density)
                        onVoiceMicDrag(dragUpDp)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    val liftedId = event.getPointerId(event.actionIndex)
                    if (event.actionMasked == MotionEvent.ACTION_UP || liftedId == activePointerId) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                        val wasHolding = trackingHold
                        resetTouchTracking()
                        if (wasHolding) onVoiceMicRelease()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    val wasHolding = trackingHold
                    resetTouchTracking()
                    if (wasHolding) onVoiceMicCancel()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            resetTouchTracking()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val radius = (dpf(FeelDimens.VOICE_MIC_ACTIVE_CIRCLE_DP) * 0.5f)
                .coerceAtMost(minOf(width, height) * 0.5f)

            val iconTint = when (visualState) {
                VoiceMicVisualState.IDLE -> pal.ink2
                VoiceMicVisualState.LISTENING -> {
                    circleFillPaint.color = pal.btn
                    canvas.drawCircle(cx, cy, radius, circleFillPaint)
                    pal.btnInk
                }
                VoiceMicVisualState.CANCEL_PENDING -> {
                    circleFillPaint.color = pal.errorSoft
                    canvas.drawCircle(cx, cy, radius, circleFillPaint)
                    canvas.drawCircle(cx, cy, radius - circleStrokePaint.strokeWidth * 0.5f, circleStrokePaint)
                    pal.errorInk
                }
                VoiceMicVisualState.DISABLED -> pal.hintInk
            }

            val icon = iconDrawable ?: return
            val iconPx = dp(FeelDimens.VOICE_MIC_ICON_SIZE_DP)
            val left = ((width - iconPx) * 0.5f).toInt()
            val top = ((height - iconPx) * 0.5f).toInt()
            icon.setTint(iconTint)
            icon.setBounds(left, top, left + iconPx, top + iconPx)
            icon.draw(canvas)
        }
    }

    /**
     * Three-bar audio level meter driven strictly by incoming RMS updates (zero idle loops).
     */
    private inner class VoiceLevelView(
        context: Context,
        pal: Palette,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = pal.accent
        }
        private val rect = RectF()
        private var barFractions = floatArrayOf(0f, 0f, 0f)

        fun setLevel(rmsLevel: Float) {
            val next = VoiceBarPresentation.computeLevelBarFractions(rmsLevel)
            var changed = false
            for (i in barFractions.indices) {
                if (abs(barFractions[i] - next[i]) >= 0.02f) {
                    changed = true
                    break
                }
            }
            if (!changed) return
            barFractions = next
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val barW = dpf(FeelDimens.VOICE_LEVEL_BAR_WIDTH_DP)
            val gap = dpf(FeelDimens.VOICE_LEVEL_BAR_GAP_DP)
            val minH = dpf(FeelDimens.VOICE_LEVEL_BAR_MIN_HEIGHT_DP)
            val maxH = dpf(FeelDimens.VOICE_LEVEL_BAR_MAX_HEIGHT_DP).coerceAtMost(height.toFloat())
            val totalW = barW * barFractions.size + gap * (barFractions.size - 1)
            val startX = (width - totalW) * 0.5f
            val centerY = height * 0.5f
            val r = barW * 0.5f

            for (i in barFractions.indices) {
                val barH = (minH + (maxH - minH) * barFractions[i]).coerceIn(minH, maxH)
                val left = startX + i * (barW + gap)
                val top = centerY - barH * 0.5f
                rect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(rect, r, r, paint)
            }
        }
    }

    /** Subtle 3dp cobalt progress track rendered under inline model-download text. */
    private inner class VoiceInlineProgressBar(
        context: Context,
        pal: Palette,
    ) : View(context) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = pal.fn
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = pal.accent
        }
        private val rect = RectF()
        private val radius = dpf(FeelDimens.VOICE_PROGRESS_BAR_RADIUS_DP)

        var progress: Float = 0f
            set(value) {
                val clamped = value.coerceIn(0f, 1f)
                if (abs(field - clamped) < 0.005f) return
                field = clamped
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)
            if (progress > 0f) {
                val fillW = (w * progress).coerceIn(radius * 2f, w)
                rect.set(0f, 0f, fillW, h)
                canvas.drawRoundRect(rect, radius, radius, fillPaint)
            }
        }
    }

    /** Right-to-left soft gradient wash behind the candidate bar while capturing voice. */
    private inner class VoiceHaloView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var haloColor: Int = 0
        private var shaderWidth: Int = -1
        private var shaderColor: Int = 0

        fun setHaloColor(color: Int) {
            if (haloColor == color) return
            haloColor = color
            visibility = if (color == 0) View.GONE else View.VISIBLE
            shaderColor = 0
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val color = haloColor
            if (color == 0 || width <= 0 || height <= 0) return
            if (shaderWidth != width || shaderColor != color) {
                val haloW = minOf(width * 0.5f, dpf(FeelDimens.VOICE_HALO_MAX_WIDTH_DP))
                val startX = (width - haloW).coerceAtLeast(0f)
                paint.shader = LinearGradient(
                    startX,
                    0f,
                    width.toFloat(),
                    0f,
                    Color.TRANSPARENT,
                    color,
                    Shader.TileMode.CLAMP,
                )
                shaderWidth = width
                shaderColor = color
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }
}

internal class CappedWidthFrameLayout(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    var maxWidthDp: Float? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = maxWidthDp?.let { (it * density).toInt() }
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val adjustedWidthSpec = if (cap != null && (mode == MeasureSpec.EXACTLY || mode == MeasureSpec.AT_MOST) && avail > cap) {
            MeasureSpec.makeMeasureSpec(cap, MeasureSpec.EXACTLY)
        } else {
            widthMeasureSpec
        }
        super.onMeasure(adjustedWidthSpec, heightMeasureSpec)
    }
}
