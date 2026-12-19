package io.silan.ime.edit

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.silan.ime.CappedWidthFrameLayout
import io.silan.ime.FeedbackController
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.KeyFeedbackKind
import io.silan.ime.KeyboardLayoutSpec
import io.silan.ime.Palette
import io.silan.ime.R
import io.silan.ime.SplitLayoutParams
import io.silan.ime.computeSplitGeometry
import io.silan.ime.resolveKeyboardLayoutSpec

data class EditPanelUiState(
    val hasSelection: Boolean = false,
    val selectedCharCount: Int = 0,
    val selectionMode: Boolean = false,
    val showAiRewriteChip: Boolean = false,
)

/**
 * Equal-height replacement for [io.silan.ime.CandidateBar] + [io.silan.ime.KeyboardView]
 * rendering the text editing panel (Direction A1, board frame 4):
 * - Header: `‹` back, 「编辑」, optional 「已选 n 字」, and optional 「AI 改写」 chip on selection.
 * - Left block: cursor D-pad (← → ↑ ↓ around 「选择」/「选择中」 toggle) + bottom row (「撤销」 and ⌫).
 * - Right column: 全选 / 复制 / 剪切 / 粘贴 (with 复制 & 剪切 disabled when nothing is selected).
 * - Tablet split landscape: header spans full width; cursor pad occupies the left split block and
 *   the action column occupies the right split block via [computeSplitGeometry].
 */
@SuppressLint("ViewConstructor")
class EditPanel(
    context: Context,
    private val palette: Palette,
    private val feedback: FeedbackController? = null,
    private val onClose: () -> Unit = {},
    private val onAiRewrite: () -> Unit = {},
    private val onDirectionStep: (EditDirection) -> Unit = {},
    private val onToggleSelectionMode: () -> Unit = {},
    private val onSelectAll: () -> Unit = {},
    private val onCopy: () -> Unit = {},
    private val onCut: () -> Unit = {},
    private val onPaste: () -> Unit = {},
    private val onUndo: () -> Unit = {},
    private val onBackspace: () -> Unit = {},
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private val repeater = Handler(Looper.getMainLooper())
    private var activeRepeatRunnable: Runnable? = null
    private var activeRepeatView: View? = null

    var layoutSpec: KeyboardLayoutSpec = resolveKeyboardLayoutSpec(0, isLandscape = false)
        set(value) {
            if (field == value) return
            field = value
            applyLayoutSpec(value)
        }

    private var currentState: EditPanelUiState = EditPanelUiState()

    private val backButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_panel_back)
        imageTintList = ColorStateList.valueOf(palette.ink)
        contentDescription = "返回键盘"
        scaleType = ImageView.ScaleType.FIT_CENTER
        isClickable = true
        isFocusable = false
        setOnClickListener { onClose() }
    }
    private val titleText = TextView(context).apply {
        text = "编辑"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_HEADER_TITLE_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink)
        isSingleLine = true
    }
    private val selectionCountText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_HEADER_SUB_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        fontFeatureSettings = "tnum"
        isSingleLine = true
        visibility = View.GONE
    }
    private val aiSparkleIcon = ImageView(context).apply {
        setImageResource(R.drawable.ic_ai_sparkle)
        imageTintList = ColorStateList.valueOf(palette.accent)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private val aiRewriteLabel = TextView(context).apply {
        text = "AI 改写"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.QUICK_PASTE_AI_CHIP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.accent)
        isSingleLine = true
    }
    private val aiRewriteChip = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = false
        visibility = View.GONE
        contentDescription = "AI 改写选中文字"
        val padX = dp(FeelDimens.QUICK_PASTE_AI_CHIP_PAD_X_DP)
        setPadding(padX, 0, padX, 0)
        background = pressableRoundedBg(
            normalFill = palette.accentSoft,
            pressedFill = palette.keyPressed,
            borderColor = palette.accentBorder,
            radiusDp = FeelDimens.QUICK_PASTE_AI_CHIP_RADIUS_DP,
        )
        val iconPx = dp(FeelDimens.EDIT_AI_CHIP_SPARKLE_DP)
        addView(
            aiSparkleIcon,
            LayoutParams(iconPx, iconPx).apply {
                marginEnd = dp(FeelDimens.EDIT_AI_CHIP_SPARKLE_GAP_DP)
            },
        )
        addView(aiRewriteLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        setOnClickListener {
            feedback?.play(this, KeyFeedbackKind.MODIFIER)
            onAiRewrite()
        }
    }

    private val headerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            backButton,
            LayoutParams(dp(FeelDimens.CLIPBOARD_HEADER_BACK_TOUCH_DP), LayoutParams.MATCH_PARENT),
        )
        addView(
            titleText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(2f)
                marginEnd = dp(8f)
            },
        )
        addView(selectionCountText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(
            aiRewriteChip,
            LayoutParams(LayoutParams.WRAP_CONTENT, aiChipHeightPx(layoutSpec)),
        )
    }
    private val headerInner = CappedWidthFrameLayout(context).apply {
        addView(
            headerRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }
    private val headerContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.candBg)
        addView(
            headerInner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
        addView(
            View(context).apply { setBackgroundColor(palette.candDivider) },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.BOTTOM,
            ),
        )
    }

    // Left block: cursor pad + bottom row (撤销 / ⌫)
    private val leftKey = createIconKey(
        iconRes = R.drawable.ic_edit_left,
        iconSizeDp = FeelDimens.EDIT_ARROW_SIDE_ICON_DP,
        tintColor = palette.ink,
        isFn = false,
        contentDesc = "向左移动光标",
    ).also { attachRepeatableTouch(it, KeyFeedbackKind.CURSOR_STEP) { onDirectionStep(EditDirection.LEFT) } }

    private val upKey = createIconKey(
        iconRes = R.drawable.ic_edit_up,
        iconSizeDp = FeelDimens.EDIT_ARROW_VERT_ICON_DP,
        tintColor = palette.ink,
        isFn = false,
        contentDesc = "向上移动光标",
    ).also { attachRepeatableTouch(it, KeyFeedbackKind.CURSOR_STEP) { onDirectionStep(EditDirection.UP) } }

    private val selectKey = TextView(context).apply {
        text = "选择"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.EDIT_KEY_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        gravity = Gravity.CENTER
        isSingleLine = true
        isClickable = true
        isFocusable = false
        contentDescription = "切换选择模式"
        setOnClickListener {
            feedback?.play(this, KeyFeedbackKind.MODIFIER)
            onToggleSelectionMode()
        }
    }

    private val downKey = createIconKey(
        iconRes = R.drawable.ic_edit_down,
        iconSizeDp = FeelDimens.EDIT_ARROW_VERT_ICON_DP,
        tintColor = palette.ink,
        isFn = false,
        contentDesc = "向下移动光标",
    ).also { attachRepeatableTouch(it, KeyFeedbackKind.CURSOR_STEP) { onDirectionStep(EditDirection.DOWN) } }

    private val rightKey = createIconKey(
        iconRes = R.drawable.ic_edit_right,
        iconSizeDp = FeelDimens.EDIT_ARROW_SIDE_ICON_DP,
        tintColor = palette.ink,
        isFn = false,
        contentDesc = "向右移动光标",
    ).also { attachRepeatableTouch(it, KeyFeedbackKind.CURSOR_STEP) { onDirectionStep(EditDirection.RIGHT) } }

    private val undoKey = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = false
        contentDescription = "撤销"
        background = pressableRoundedBg(
            normalFill = palette.fn,
            pressedFill = palette.fnPressed,
            borderColor = palette.fnBorder,
            radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
        )
        val iconPx = dp(FeelDimens.EDIT_UNDO_ICON_DP)
        addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_edit_undo)
                imageTintList = ColorStateList.valueOf(palette.fnInk)
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            LayoutParams(iconPx, iconPx).apply {
                marginEnd = dp(FeelDimens.EDIT_UNDO_ICON_GAP_DP)
            },
        )
        addView(
            TextView(context).apply {
                text = "撤销"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.EDIT_KEY_TEXT_SIZE_SP)
                typeface = ImeTypefaces.medium
                setTextColor(palette.fnInk)
                isSingleLine = true
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        setOnClickListener {
            feedback?.play(this, KeyFeedbackKind.MODIFIER)
            onUndo()
        }
    }

    private val backspaceKey = createIconKey(
        iconRes = R.drawable.ic_edit_backspace,
        iconSizeDp = FeelDimens.EDIT_BACKSPACE_ICON_DP,
        tintColor = palette.fnInk,
        isFn = true,
        contentDesc = "删除",
    ).also { attachRepeatableTouch(it, KeyFeedbackKind.DELETE) { onBackspace() } }

    private val cursorPadLayout = DpadGridLayout(context).apply {
        addView(leftKey)
        addView(upKey)
        addView(selectKey)
        addView(downKey)
        addView(rightKey)
        addView(undoKey)
        addView(backspaceKey)
    }

    // Right column: 全选 / 复制 / 剪切 / 粘贴
    private val selectAllKey = createActionKey("全选", isFn = true) {
        feedback?.play(it, KeyFeedbackKind.MODIFIER)
        onSelectAll()
    }
    private val copyKey = createActionKey("复制", isFn = false) {
        feedback?.play(it, KeyFeedbackKind.LETTER)
        onCopy()
    }
    private val cutKey = createActionKey("剪切", isFn = false) {
        feedback?.play(it, KeyFeedbackKind.LETTER)
        onCut()
    }
    private val pasteKey = createActionKey("粘贴", isFn = false) {
        feedback?.play(it, KeyFeedbackKind.LETTER)
        onPaste()
    }

    private val actionsColumn = EditActionsColumnLayout(context).apply {
        addView(selectAllKey)
        addView(copyKey)
        addView(cutKey)
        addView(pasteKey)
    }

    private val bodyLayout = EditBodyLayout(context).apply {
        addView(cursorPadLayout)
        addView(actionsColumn)
    }

    private val bodyInner = CappedWidthFrameLayout(context).apply {
        addView(
            bodyLayout,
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

        addView(headerContainer, LayoutParams(LayoutParams.MATCH_PARENT, dp(layoutSpec.candidateBarHeightDp)))
        addView(bodyInner, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        applyLayoutSpec(layoutSpec)
        render(currentState)
    }

    fun render(state: EditPanelUiState) {
        currentState = state

        if (state.hasSelection && state.selectedCharCount > 0) {
            selectionCountText.text = "已选 ${state.selectedCharCount} 字"
            selectionCountText.visibility = View.VISIBLE
        } else {
            selectionCountText.visibility = View.GONE
        }

        aiRewriteChip.visibility = if (state.showAiRewriteChip) View.VISIBLE else View.GONE

        if (state.selectionMode) {
            selectKey.text = "选择中"
            selectKey.setTextColor(palette.btnInk)
            selectKey.background = pressableRoundedBg(
                normalFill = palette.btn,
                pressedFill = palette.btn,
                borderColor = palette.btn,
                radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
            )
        } else {
            selectKey.text = "选择"
            selectKey.setTextColor(palette.ink)
            selectKey.background = pressableRoundedBg(
                normalFill = palette.key,
                pressedFill = palette.keyPressed,
                borderColor = palette.keyBorder,
                radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
            )
        }

        applySelectionActionEnabled(copyKey, enabled = state.hasSelection)
        applySelectionActionEnabled(cutKey, enabled = state.hasSelection)
    }

    fun cancelPendingRepeats() {
        activeRepeatRunnable?.let(repeater::removeCallbacks)
        activeRepeatRunnable = null
        activeRepeatView?.isPressed = false
        activeRepeatView = null
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            cancelPendingRepeats()
        }
    }

    override fun onDetachedFromWindow() {
        cancelPendingRepeats()
        super.onDetachedFromWindow()
    }

    private fun applySelectionActionEnabled(button: TextView, enabled: Boolean) {
        button.isEnabled = enabled
        button.isClickable = enabled
        if (enabled) {
            button.alpha = 1f
            button.setTextColor(palette.ink)
            button.background = pressableRoundedBg(
                normalFill = palette.key,
                pressedFill = palette.keyPressed,
                borderColor = palette.keyBorder,
                radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
            )
        } else {
            button.alpha = 0.6f
            button.setTextColor(palette.btnDisabledInk)
            button.background = roundedBg(
                fill = palette.key,
                border = palette.fnBorder,
                radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
            )
        }
    }

    private fun createIconKey(
        iconRes: Int,
        iconSizeDp: Float,
        tintColor: Int,
        isFn: Boolean,
        contentDesc: String,
    ): FrameLayout = FrameLayout(context).apply {
        isClickable = true
        isFocusable = false
        contentDescription = contentDesc
        background = pressableRoundedBg(
            normalFill = if (isFn) palette.fn else palette.key,
            pressedFill = if (isFn) palette.fnPressed else palette.keyPressed,
            borderColor = if (isFn) palette.fnBorder else palette.keyBorder,
            radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
        )
        val iconPx = dp(iconSizeDp)
        addView(
            ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(tintColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER),
        )
    }

    private fun createActionKey(
        label: String,
        isFn: Boolean,
        onClick: (View) -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.EDIT_KEY_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(if (isFn) palette.fnInk else palette.ink)
        gravity = Gravity.CENTER
        isSingleLine = true
        isClickable = true
        isFocusable = false
        background = pressableRoundedBg(
            normalFill = if (isFn) palette.fn else palette.key,
            pressedFill = if (isFn) palette.fnPressed else palette.keyPressed,
            borderColor = if (isFn) palette.fnBorder else palette.keyBorder,
            radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
        )
        setOnClickListener(onClick)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachRepeatableTouch(
        view: View,
        feedbackKind: KeyFeedbackKind,
        onFire: () -> Unit,
    ) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelPendingRepeats()
                    v.isPressed = true
                    feedback?.play(v, feedbackKind)
                    onFire()
                    val repeat = object : Runnable {
                        override fun run() {
                            if (activeRepeatView !== v || !v.isPressed) return
                            feedback?.play(v, feedbackKind)
                            onFire()
                            repeater.postDelayed(this, FeelDimens.DEL_REPEAT_INTERVAL_MS)
                        }
                    }
                    activeRepeatView = v
                    activeRepeatRunnable = repeat
                    repeater.postDelayed(repeat, FeelDimens.DEL_REPEAT_INITIAL_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val inside = event.x >= 0f && event.x <= v.width && event.y >= 0f && event.y <= v.height
                    if (!inside && activeRepeatView === v) {
                        cancelPendingRepeats()
                    }
                    true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    if (activeRepeatView === v) {
                        cancelPendingRepeats()
                    } else {
                        v.isPressed = false
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun applyLayoutSpec(spec: KeyboardLayoutSpec) {
        headerInner.maxWidthDp = spec.maxWidthDp
        bodyInner.maxWidthDp = spec.maxWidthDp

        val headerH = dp(spec.candidateBarHeightDp)
        headerContainer.layoutParams?.let { lp ->
            if (lp.height != headerH) {
                lp.height = headerH
                headerContainer.layoutParams = lp
            }
        }

        val chipH = aiChipHeightPx(spec)
        aiRewriteChip.layoutParams?.let { lp ->
            if (lp.height != chipH) {
                lp.height = chipH
                aiRewriteChip.layoutParams = lp
            }
        }

        val backTouchW = dp(FeelDimens.CLIPBOARD_HEADER_BACK_TOUCH_DP)
        val backIconPx = dp(FeelDimens.CLIPBOARD_HEADER_BACK_ICON_DP)
        val backPadX = ((backTouchW - backIconPx) / 2).coerceAtLeast(0)
        val backPadY = ((headerH - backIconPx) / 2).coerceAtLeast(0)
        backButton.setPadding(backPadX, backPadY, backPadX, backPadY)

        val headerPadX = if (spec.split != null) {
            dp(FeelDimens.TABLET_LANDSCAPE_PAD_X_DP)
        } else {
            dp(FeelDimens.CLIPBOARD_HEADER_PAD_X_DP)
        }
        val startPad = (headerPadX - backPadX).coerceAtLeast(0)
        headerRow.setPadding(startPad, 0, headerPadX, 0)

        bodyLayout.requestLayout()
        requestLayout()
    }

    private fun aiChipHeightPx(spec: KeyboardLayoutSpec): Int = dp(
        if (spec.candidateBarHeightDp < 40f) {
            FeelDimens.QUICK_PASTE_AI_CHIP_HEIGHT_COMPACT_DP
        } else {
            FeelDimens.QUICK_PASTE_AI_CHIP_HEIGHT_DP
        },
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalHeightPx = panelHeightPx(layoutSpec)
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(totalHeightPx, MeasureSpec.EXACTLY),
        )
    }

    private fun panelHeightPx(spec: KeyboardLayoutSpec): Int {
        val headerH = dp(spec.candidateBarHeightDp)
        val keyboardH = ((spec.padTopDp + spec.padBottomDp + spec.rowHeightDp * 4f + spec.gapYDp * 3f) * density).toInt()
        return headerH + keyboardH
    }

    private fun roundedBg(fill: Int, border: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(radiusDp)
            setColor(fill)
            if (border != 0) {
                setStroke(dp(FeelDimens.KEY_BORDER_WIDTH_DP).coerceAtLeast(1), border)
            }
        }

    private fun pressableRoundedBg(
        normalFill: Int,
        pressedFill: Int,
        borderColor: Int,
        radiusDp: Float,
    ): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            roundedBg(pressedFill, borderColor, radiusDp),
        )
        addState(
            intArrayOf(),
            roundedBg(normalFill, borderColor, radiusDp),
        )
    }

    /**
     * Places the cursor pad and action column either side-by-side (`1.55fr : 1fr`) on phones or in
     * the left/right thumb blocks computed by [computeSplitGeometry] on tablet split landscape.
     */
    private inner class EditBodyLayout(context: Context) : ViewGroup(context) {
        private var leftX = 0
        private var rightX = 0
        private var contentTop = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val totalW = MeasureSpec.getSize(widthMeasureSpec)
            val totalH = MeasureSpec.getSize(heightMeasureSpec)
            val padTop = dp(FeelDimens.EDIT_BODY_PAD_TOP_DP)
            val padBottom = dp(FeelDimens.EDIT_BODY_PAD_BOTTOM_DP)
            val contentH = (totalH - padTop - padBottom).coerceAtLeast(0)
            contentTop = padTop

            val splitSpec = layoutSpec.split
            val geom = splitSpec?.let { s ->
                computeSplitGeometry(
                    width = totalW.toFloat(),
                    padX = dpf(layoutSpec.padXDp),
                    split = SplitLayoutParams(
                        maxHalfWidth = dpf(s.maxHalfWidthDp),
                        minCenterGap = dpf(s.minCenterGapDp),
                        baseUnits = s.baseUnits,
                        sideMargin = dpf(s.sideMarginDp),
                    ),
                )
            }

            val padW: Int
            val actionsW: Int
            if (geom != null) {
                val halfW = geom.halfWidth.toInt().coerceAtLeast(0)
                padW = halfW
                actionsW = halfW
                leftX = geom.leftStart.toInt()
                rightX = geom.rightStart.toInt()
            } else {
                val padX = dp(FeelDimens.EDIT_BODY_PAD_X_DP)
                val gap = dp(FeelDimens.EDIT_SECTION_GAP_DP)
                val availW = (totalW - padX * 2 - gap).coerceAtLeast(0)
                val totalWeight = FeelDimens.EDIT_PAD_WEIGHT + FeelDimens.EDIT_ACTIONS_WEIGHT
                padW = (availW * (FeelDimens.EDIT_PAD_WEIGHT / totalWeight)).toInt()
                actionsW = (availW - padW).coerceAtLeast(0)
                leftX = padX
                rightX = padX + padW + gap
            }

            cursorPadLayout.measure(
                MeasureSpec.makeMeasureSpec(padW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(contentH, MeasureSpec.EXACTLY),
            )
            actionsColumn.measure(
                MeasureSpec.makeMeasureSpec(actionsW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(contentH, MeasureSpec.EXACTLY),
            )
            setMeasuredDimension(totalW, totalH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            cursorPadLayout.layout(
                leftX,
                contentTop,
                leftX + cursorPadLayout.measuredWidth,
                contentTop + cursorPadLayout.measuredHeight,
            )
            actionsColumn.layout(
                rightX,
                contentTop,
                rightX + actionsColumn.measuredWidth,
                contentTop + actionsColumn.measuredHeight,
            )
        }
    }

    /**
     * 3-column × 4-row asymmetric cursor pad matching board A1 frame 4:
     * - Left & Right arrows span rows 0..2;
     * - Up / Select / Down occupy the center column of rows 0..2;
     * - Undo spans cols 0..1 on row 3; Backspace occupies col 2 on row 3.
     */
    private inner class DpadGridLayout(context: Context) : ViewGroup(context) {
        private val colLeft = IntArray(3)
        private val colWidth = IntArray(3)
        private val rowTop = IntArray(4)
        private val rowHeight = IntArray(4)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val gap = dp(FeelDimens.EDIT_KEY_GAP_DP)

            val availW = (w - gap * 2).coerceAtLeast(0)
            val colWeightSum = FeelDimens.EDIT_DPAD_SIDE_COL_WEIGHT * 2f + FeelDimens.EDIT_DPAD_CENTER_COL_WEIGHT
            val sideW = (availW * (FeelDimens.EDIT_DPAD_SIDE_COL_WEIGHT / colWeightSum)).toInt()
            val centerW = (availW - sideW * 2).coerceAtLeast(0)
            colWidth[0] = sideW
            colWidth[1] = centerW
            colWidth[2] = sideW
            colLeft[0] = 0
            colLeft[1] = sideW + gap
            colLeft[2] = colLeft[1] + centerW + gap

            val availH = (h - gap * 3).coerceAtLeast(0)
            val rowWeightSum = 3f + FeelDimens.EDIT_DPAD_BOTTOM_ROW_WEIGHT
            val bottomH = (availH * (FeelDimens.EDIT_DPAD_BOTTOM_ROW_WEIGHT / rowWeightSum)).toInt()
            val upperAvailH = (availH - bottomH).coerceAtLeast(0)
            val upperRowH = upperAvailH / 3
            val upperRem = upperAvailH - upperRowH * 3
            rowHeight[0] = upperRowH
            rowHeight[1] = upperRowH + upperRem
            rowHeight[2] = upperRowH
            rowHeight[3] = bottomH
            rowTop[0] = 0
            rowTop[1] = rowHeight[0] + gap
            rowTop[2] = rowTop[1] + rowHeight[1] + gap
            rowTop[3] = rowTop[2] + rowHeight[2] + gap

            val tallSideH = rowTop[2] + rowHeight[2]
            val undoW = colWidth[0] + gap + colWidth[1]

            measureExact(leftKey, colWidth[0], tallSideH)
            measureExact(upKey, colWidth[1], rowHeight[0])
            measureExact(selectKey, colWidth[1], rowHeight[1])
            measureExact(downKey, colWidth[1], rowHeight[2])
            measureExact(rightKey, colWidth[2], tallSideH)
            measureExact(undoKey, undoW, rowHeight[3])
            measureExact(backspaceKey, colWidth[2], rowHeight[3])

            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            place(leftKey, colLeft[0], rowTop[0])
            place(upKey, colLeft[1], rowTop[0])
            place(selectKey, colLeft[1], rowTop[1])
            place(downKey, colLeft[1], rowTop[2])
            place(rightKey, colLeft[2], rowTop[0])
            place(undoKey, colLeft[0], rowTop[3])
            place(backspaceKey, colLeft[2], rowTop[3])
        }

        private fun measureExact(child: View, w: Int, h: Int) {
            child.measure(
                MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h.coerceAtLeast(0), MeasureSpec.EXACTLY),
            )
        }

        private fun place(child: View, x: Int, y: Int) {
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }

    /** 4 equal-height vertical action keys (全选 / 复制 / 剪切 / 粘贴). */
    private inner class EditActionsColumnLayout(context: Context) : ViewGroup(context) {
        private val rowTop = IntArray(4)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val gap = dp(FeelDimens.EDIT_KEY_GAP_DP)
            val availH = (h - gap * 3).coerceAtLeast(0)
            val baseRowH = availH / 4
            val rem = availH - baseRowH * 4

            var y = 0
            for (i in 0 until childCount) {
                val rh = baseRowH + if (i < rem) 1 else 0
                rowTop[i] = y
                getChildAt(i).measure(
                    MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(rh.coerceAtLeast(0), MeasureSpec.EXACTLY),
                )
                y += rh + gap
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val y = rowTop[i]
                child.layout(0, y, child.measuredWidth, y + child.measuredHeight)
            }
        }
    }
}
