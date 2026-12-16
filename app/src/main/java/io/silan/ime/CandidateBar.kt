package io.silan.ime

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
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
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
                completionBarState != CompletionBarState.Hidden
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
    }

    // Right-side slot: our own IME switcher when the system's IME navigation bar is hidden; later also voice.
    private val rightActionSlot = FrameLayout(context).apply {
        visibility = View.GONE
    }
    private val switcher = ImageView(context).apply {
        setImageResource(R.drawable.ic_ime_switch)
        imageTintList = android.content.res.ColorStateList.valueOf(palette.ink2)
        contentDescription = "切换输入法"
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp((FeelDimens.CANDIDATE_MARK_TOUCH_DP - FeelDimens.CANDIDATE_MARK_SIZE_DP) * 0.5f)
        setPadding(pad, pad, pad, pad)
    }

    /** Shows our IME switcher button; [onTap] switches to the next IME, [onLongPress] opens the picker. */
    fun setImeSwitcher(visible: Boolean, onTap: () -> Unit = {}, onLongPress: () -> Unit = {}) {
        switcher.setOnClickListener { onTap() }
        switcher.setOnLongClickListener { onLongPress(); true }
        rightActionSlot.visibility = if (visible) View.VISIBLE else View.GONE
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
        idle.addView(markView, LayoutParams(markBox, markBox))
        idle.addView(idleMiddle, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        idle.addView(rightActionSlot, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        rightActionSlot.addView(switcher, FrameLayout.LayoutParams(markBox, markBox))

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

    private fun renderIdleMiddle() {
        when (val ask = askSilanBarState) {
            is AskSilanBarState.InstructionTyping -> {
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
            AskSilanBarState.SetupPrompt -> {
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
                        status.visibility = View.VISIBLE
                        status.setTextColor(palette.hintInk)
                        status.text = statusMessage.ifEmpty { onboardingHint.orEmpty() }
                    }
                    is CompletionBarState.Suggestion -> {
                        status.visibility = View.GONE
                        completionQuickDisableScroller.visibility = View.GONE
                        completionRow.visibility = View.VISIBLE
                        completionText.text = c.displayText
                        completionRow.requestLayout()
                    }
                    is CompletionBarState.QuickDisable -> {
                        status.visibility = View.GONE
                        completionRow.visibility = View.GONE
                        completionQuickDisableScroller.visibility = View.VISIBLE
                        rebuildCompletionQuickDisableChips()
                    }
                }
            }
            is RewriteBarState.SelectionTooLong -> {
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                status.setTextColor(palette.ink2)
                status.text = "选中内容过长（上限 ${s.maxChars} 字）"
            }
            is RewriteBarState.Notice -> {
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                completionRow.visibility = View.GONE
                completionQuickDisableScroller.visibility = View.GONE
                status.setTextColor(palette.ink2)
                status.text = s.message
            }
            is RewriteBarState.UndoAvailable -> {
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
