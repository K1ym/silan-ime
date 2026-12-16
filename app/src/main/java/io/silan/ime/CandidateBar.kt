package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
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
    private val onRewriteAction: (RewriteAction, TonePreset?) -> Unit = { _, _ -> },
    private val onRewriteToneBack: () -> Unit = {},
    private val onRewriteUndo: () -> Unit = {},
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private var statusMessage: String = ""
    private var onboardingHint: String? = null
    private var rewriteBarState: RewriteBarState = RewriteBarState.Hidden

    var maxWidthDp: Float? = null
        set(value) {
            if (field == value) return
            field = value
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
            if (rewriteBarState != RewriteBarState.Hidden) {
                renderIdleMiddle()
            }
            requestLayout()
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
        setOnClickListener { onRewriteUndo() }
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

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL

        val mark = ImageView(context).apply {
            setImageResource(R.drawable.silan_mark)
            contentDescription = "Silan"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(markPadPx, markPadPx, markPadPx, markPadPx)
            setOnClickListener { onMark() }
        }
        val markBox = dp(FeelDimens.CANDIDATE_MARK_TOUCH_DP)
        idle.addView(mark, LayoutParams(markBox, markBox))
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

    fun setRewriteBarState(state: RewriteBarState) {
        if (rewriteBarState == state) return
        rewriteBarState = state
        renderIdleMiddle()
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
        when (val s = rewriteBarState) {
            RewriteBarState.Hidden -> {
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                status.setTextColor(palette.hintInk)
                status.text = statusMessage.ifEmpty { onboardingHint.orEmpty() }
            }
            is RewriteBarState.SelectionTooLong -> {
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                status.setTextColor(palette.ink2)
                status.text = "选中内容过长（上限 ${s.maxChars} 字）"
            }
            is RewriteBarState.Notice -> {
                status.visibility = View.VISIBLE
                rewriteChipsScroller.visibility = View.GONE
                undoRow.visibility = View.GONE
                status.setTextColor(palette.ink2)
                status.text = s.message
            }
            is RewriteBarState.UndoAvailable -> {
                status.visibility = View.GONE
                rewriteChipsScroller.visibility = View.GONE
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
                rewriteChipsScroller.visibility = View.VISIBLE
                rebuildRewriteChips(s)
            }
        }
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
        preeditText.text = preedit
        preeditContainer.visibility = if (preedit.isNotEmpty()) View.VISIBLE else View.GONE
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
