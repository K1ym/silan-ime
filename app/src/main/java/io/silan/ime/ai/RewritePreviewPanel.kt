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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.silan.ime.CappedWidthFrameLayout
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.KeyboardLayoutSpec
import io.silan.ime.Palette
import io.silan.ime.resolveKeyboardLayoutSpec

/**
 * Equal-height replacement for [io.silan.ime.KeyboardView] displaying streaming AI rewrite previews.
 *
 * Follows Direction A ("素笺浮键") colors from [Palette], sizes from [FeelDimens], and font weights
 * strictly limited to 400/500 via [ImeTypefaces]. Spans full width on tablet portrait & landscape
 * (`layoutSpec.maxWidthDp == null`) and caps cleanly on phone landscape (`680dp`).
 */
@SuppressLint("ViewConstructor")
class RewritePreviewPanel(
    context: Context,
    private val palette: Palette,
    private val onReplace: () -> Unit = {},
    private val onRegenerate: () -> Unit = {},
    private val onCopy: () -> Unit = {},
    private val onCancel: () -> Unit = {},
    private val onRetry: () -> Unit = {},
    private val onOpenSettings: () -> Unit = {},
    private val onSwitchDraft: (Int) -> Unit = {},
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

    private var lastRenderedState: RewritePanelState.Visible? = null

    private val titleText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_TITLE_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val metaBadge = TextView(context).apply {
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

    private val closeButton = CloseIconButton(context, palette).apply {
        contentDescription = "关闭改写预览"
        setOnClickListener { onCancel() }
    }

    private val headerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            titleText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8f)
            },
        )
        addView(
            metaBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(
            versionSwitcher,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(24f)).apply {
                marginEnd = dp(8f)
            },
        )
        addView(
            closeButton,
            LayoutParams(dp(FeelDimens.REWRITE_PANEL_CLOSE_SIZE_DP), dp(FeelDimens.REWRITE_PANEL_CLOSE_SIZE_DP)),
        )
    }

    private val excerptText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_EXCERPT_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val selectionWarnBanner = TextView(context).apply {
        text = "选区已变动，未自动覆盖原文；可插入光标处或复制"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_META_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.warnInk)
        visibility = View.GONE
        background = roundedBg(
            fill = palette.warnSoft,
            border = 0,
            radiusDp = FeelDimens.REWRITE_PANEL_WARN_RADIUS_DP,
        )
        val px = dp(FeelDimens.REWRITE_PANEL_WARN_PAD_X_DP)
        val py = dp(FeelDimens.REWRITE_PANEL_WARN_PAD_Y_DP)
        setPadding(px, py, px, py)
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
            excerptText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            },
        )
        addView(
            selectionWarnBanner,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            },
        )
        addView(
            skeletonView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        addView(
            draftText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        addView(
            errorBox,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private val draftScroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = false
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
    private val regenerateButton = actionButton(isPrimary = false).apply {
        text = "换一个"
        setOnClickListener { onRegenerate() }
    }
    private val copyButton = actionButton(isPrimary = false).apply {
        text = "复制"
        setOnClickListener { onCopy() }
    }
    private val secondaryExtraButton = actionButton(isPrimary = false).apply {
        visibility = View.GONE
    }
    private val wideSpacer = View(context).apply {
        visibility = View.GONE
    }
    private val cancelButton = actionButton(isPrimary = false, subtle = true).apply {
        text = "取消"
        setOnClickListener { onCancel() }
    }

    private val actionRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val gap = dp(FeelDimens.REWRITE_PANEL_ACTION_GAP_DP)
        addView(primaryButton, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(
            regenerateButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginStart = gap },
        )
        addView(
            copyButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginStart = gap },
        )
        addView(
            secondaryExtraButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginStart = gap },
        )
        addView(wideSpacer, LayoutParams(0, 1, 1f))
        addView(
            cancelButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginStart = gap },
        )
    }

    private val innerColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(FeelDimens.REWRITE_PANEL_HEADER_HEIGHT_DP)))
        addView(draftCard, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(actionRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(FeelDimens.REWRITE_PANEL_ACTION_HEIGHT_DP)))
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
        setBackgroundColor(palette.panelBg)
        addView(
            innerFrame,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        applyLayoutSpec(layoutSpec)
    }

    fun render(state: RewritePanelState.Visible) {
        val prev = lastRenderedState
        lastRenderedState = state

        titleText.text = "${state.actionTitle} · ${state.originalCharCount} 字"
        excerptText.text = if (state.insertOnly) {
            "剪贴板：${state.originalExcerpt}"
        } else {
            "原文：${state.originalExcerpt}"
        }

        when {
            state.copiedNotice -> {
                metaBadge.text = "已复制"
                metaBadge.visibility = View.VISIBLE
            }
            state.phase == RewritePanelState.Visible.Phase.LOADING -> {
                metaBadge.text = "生成中…"
                metaBadge.visibility = View.VISIBLE
            }
            state.phase == RewritePanelState.Visible.Phase.STREAMING -> {
                metaBadge.text = "生成中…"
                metaBadge.visibility = View.VISIBLE
            }
            else -> {
                metaBadge.visibility = View.GONE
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

        selectionWarnBanner.visibility =
            if (state.selectionChanged && state.phase != RewritePanelState.Visible.Phase.ERROR) View.VISIBLE else View.GONE

        when (state.phase) {
            RewritePanelState.Visible.Phase.LOADING -> {
                skeletonView.visibility = View.VISIBLE
                draftText.visibility = View.GONE
                errorBox.visibility = View.GONE
                draftScroller.scrollTo(0, 0)
            }
            RewritePanelState.Visible.Phase.STREAMING -> {
                skeletonView.visibility = View.GONE
                errorBox.visibility = View.GONE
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
            RewritePanelState.Visible.Phase.READY -> {
                skeletonView.visibility = View.GONE
                errorBox.visibility = View.GONE
                draftText.visibility = View.VISIBLE
                draftText.text = state.currentDraft.orEmpty()
                if (prev?.phase != RewritePanelState.Visible.Phase.READY ||
                    prev.currentDraftIndex != state.currentDraftIndex
                ) {
                    draftScroller.scrollTo(0, 0)
                }
            }
            RewritePanelState.Visible.Phase.ERROR -> {
                skeletonView.visibility = View.GONE
                draftText.visibility = View.GONE
                errorBox.visibility = View.VISIBLE
                val err = state.error ?: AiError.Unknown("unknown")
                errorTitleText.text = err.userMessage.ifBlank { "生成失败，请重试" }
                errorHintText.text = if (isConfigError(err)) {
                    "请检查设置页中的接口地址、模型名与 API Key"
                } else {
                    "可点击下方「重试」，或取消返回键盘"
                }
                draftScroller.scrollTo(0, 0)
            }
        }

        renderActions(state)
    }

    private fun renderActions(state: RewritePanelState.Visible) {
        val primaryLabel = when {
            state.insertOnly -> "插入"
            state.selectionChanged -> "插入光标处"
            else -> "替换"
        }
        when (state.phase) {
            RewritePanelState.Visible.Phase.LOADING,
            RewritePanelState.Visible.Phase.STREAMING,
            -> {
                configurePrimaryButton(
                    label = primaryLabel,
                    enabled = false,
                    onClick = {},
                )
                regenerateButton.visibility = View.VISIBLE
                setSecondaryEnabled(regenerateButton, enabled = false)
                copyButton.visibility = View.GONE
                secondaryExtraButton.visibility = View.GONE
            }
            RewritePanelState.Visible.Phase.READY -> {
                configurePrimaryButton(
                    label = primaryLabel,
                    enabled = state.canReplace,
                    onClick = onReplace,
                )
                if (!state.insertOnly && state.selectionChanged) {
                    regenerateButton.visibility = View.GONE
                    copyButton.visibility = View.VISIBLE
                    setSecondaryEnabled(copyButton, enabled = true)
                    secondaryExtraButton.visibility = View.GONE
                } else {
                    regenerateButton.visibility = View.VISIBLE
                    setSecondaryEnabled(regenerateButton, enabled = state.canRegenerate)
                    copyButton.visibility = View.VISIBLE
                    setSecondaryEnabled(copyButton, enabled = true)
                    secondaryExtraButton.visibility = View.GONE
                }
            }
            RewritePanelState.Visible.Phase.ERROR -> {
                configurePrimaryButton(label = "重试", enabled = true, onClick = onRetry)
                regenerateButton.visibility = View.GONE
                copyButton.visibility = View.GONE
                val err = state.error
                when {
                    err != null && isConfigError(err) -> {
                        secondaryExtraButton.visibility = View.VISIBLE
                        secondaryExtraButton.text = "打开设置"
                        setSecondaryEnabled(secondaryExtraButton, enabled = true)
                        secondaryExtraButton.setOnClickListener { onOpenSettings() }
                    }
                    state.canReturnToDraftFromError -> {
                        secondaryExtraButton.visibility = View.VISIBLE
                        secondaryExtraButton.text = "查看上一稿"
                        setSecondaryEnabled(secondaryExtraButton, enabled = true)
                        secondaryExtraButton.setOnClickListener { onSwitchDraft(-1) }
                    }
                    else -> {
                        secondaryExtraButton.visibility = View.GONE
                    }
                }
            }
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

        val padX = dp(if (wide) FeelDimens.REWRITE_PANEL_PAD_X_WIDE_DP else FeelDimens.REWRITE_PANEL_PAD_X_DP)
        val padY = dp(if (compact) FeelDimens.REWRITE_PANEL_PAD_Y_COMPACT_DP else FeelDimens.REWRITE_PANEL_PAD_Y_DP)
        innerColumn.setPadding(padX, padY, padX, padY)

        val headerH = dp(if (compact) FeelDimens.REWRITE_PANEL_HEADER_HEIGHT_COMPACT_DP else FeelDimens.REWRITE_PANEL_HEADER_HEIGHT_DP)
        (headerRow.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = headerH
            headerRow.layoutParams = lp
        }

        val closeSize = dp(if (compact) FeelDimens.REWRITE_PANEL_CLOSE_SIZE_COMPACT_DP else FeelDimens.REWRITE_PANEL_CLOSE_SIZE_DP)
        (closeButton.layoutParams as? LayoutParams)?.let { lp ->
            lp.width = closeSize
            lp.height = closeSize
            closeButton.layoutParams = lp
        }

        val cardGap = dp(if (compact) FeelDimens.REWRITE_PANEL_CARD_GAP_Y_COMPACT_DP else FeelDimens.REWRITE_PANEL_CARD_GAP_Y_DP)
        (draftCard.layoutParams as? LayoutParams)?.let { lp ->
            lp.topMargin = cardGap
            lp.bottomMargin = cardGap
            draftCard.layoutParams = lp
        }

        val actionH = dp(if (compact) FeelDimens.REWRITE_PANEL_ACTION_HEIGHT_COMPACT_DP else FeelDimens.REWRITE_PANEL_ACTION_HEIGHT_DP)
        (actionRow.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = actionH
            actionRow.layoutParams = lp
        }

        // On tablets and wide landscape screens, cap the primary CTA width and right-align Cancel
        // instead of stretching the primary button across 1000dp+.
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

        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val exactHeightPx = keyboardHeightPx(layoutSpec)
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(exactHeightPx, MeasureSpec.EXACTLY),
        )
    }

    private fun keyboardHeightPx(spec: KeyboardLayoutSpec): Int =
        ((spec.padTopDp + spec.padBottomDp + spec.rowHeightDp * 4f + spec.gapYDp * 3f) * density).toInt()

    private fun actionButton(isPrimary: Boolean, subtle: Boolean = false): TextView =
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.REWRITE_PANEL_ACTION_TEXT_SIZE_SP)
            typeface = if (isPrimary) ImeTypefaces.medium else ImeTypefaces.regular
            setTextColor(
                when {
                    isPrimary -> palette.btnInk
                    subtle -> palette.ink2
                    else -> palette.ink
                },
            )
            gravity = Gravity.CENTER
            isSingleLine = true
            val padX = dp(FeelDimens.REWRITE_PANEL_ACTION_PAD_X_DP)
            setPadding(padX, 0, padX, 0)
            background = when {
                isPrimary -> pillButtonBg(palette.btn, palette.ink2, 0)
                subtle -> pillButtonBg(palette.fn, palette.fnPressed, palette.fnBorder)
                else -> pillButtonBg(palette.key, palette.keyPressed, palette.keyBorder)
            }
        }

    private fun roundedBg(fill: Int, border: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(radiusDp)
            setColor(fill)
            if (border != 0) {
                setStroke(dp(FeelDimens.REWRITE_CHIP_BORDER_DP).coerceAtLeast(1), border)
            }
        }

    private fun pillButtonBg(normalFill: Int, pressedFill: Int, borderColor: Int): StateListDrawable {
        val radius = dpf(FeelDimens.REWRITE_PANEL_ACTION_RADIUS_DP)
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

    /** Crisp vector close button matching Direction A icon stroke weight. */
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

    /** Static 3-line skeleton placeholder rendered before the first SSE token arrives. */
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
