package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.hypot

/** Thin chevron icon button matching Direction A icon stroke weight and [Palette.ink2]. */
@SuppressLint("ViewConstructor")
internal class ChevronButtonView(
    context: Context,
    private val palette: Palette,
    private val pointDown: Boolean,
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = palette.keyPressed
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = palette.ink2
        strokeWidth = FeelDimens.KEY_ICON_STROKE_WIDTH
    }
    private val chevronPath = Path().apply {
        if (pointDown) {
            moveTo(6.5f, 9.5f)
            lineTo(12f, 15f)
            lineTo(17.5f, 9.5f)
        } else {
            moveTo(6.5f, 14.5f)
            lineTo(12f, 9f)
            lineTo(17.5f, 14.5f)
        }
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
        if (isPressed) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        }
        val size = dp(FeelDimens.CANDIDATE_CHEVRON_SIZE_DP)
        canvas.save()
        canvas.translate((width - size) * 0.5f, (height - size) * 0.5f)
        canvas.scale(size / 24f, size / 24f)
        canvas.drawPath(chevronPath, strokePaint)
        canvas.restore()
    }
}

/**
 * Full-area expanded candidate grid that replaces the keyboard while composing Chinese.
 * Preserves exact IME height to prevent host app viewport jumps, renders Direction A typography
 * and dividers on a single lightweight Canvas inside a ScrollView, and triggers [onNeedMore]
 * near the bottom so additional Rime pages load seamlessly.
 */
@SuppressLint("ViewConstructor")
class CandidateGridView(
    context: Context,
    private val palette: Palette,
    private val onPick: (Int) -> Unit,
    private val onCollapse: () -> Unit,
    private val onNeedMore: () -> Unit,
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

    private val preeditText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.PREEDIT_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.START
        setPadding(dp(FeelDimens.PREEDIT_PAD_X_DP), 0, dp(8f), 0)
    }

    private val collapseButton = ChevronButtonView(context, palette, pointDown = false).apply {
        contentDescription = "收起候选"
        setOnClickListener { onCollapse() }
    }

    private val headerInner = CappedWidthFrameLayout(context)
    private val headerContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.candBg)
    }

    private val gridContent = GridContentView(context)
    private val scroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(
            gridContent,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        setOnScrollChangeListener { _, _, scrollY, _, _ ->
            maybeRequestMore(scrollY)
        }
    }
    private val bodyInner = CappedWidthFrameLayout(context)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(palette.candBg)

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(preeditText, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(
                View(context).apply { setBackgroundColor(palette.candSep) },
                LayoutParams(
                    dp(FeelDimens.CANDIDATE_SEP_WIDTH_DP).coerceAtLeast(1),
                    dp(FeelDimens.CANDIDATE_SEP_HEIGHT_DP),
                ).apply { gravity = Gravity.CENTER_VERTICAL },
            )
            addView(
                collapseButton,
                LayoutParams(dp(FeelDimens.CANDIDATE_EXPAND_BTN_WIDTH_DP), LayoutParams.MATCH_PARENT),
            )
        }
        headerInner.addView(
            headerRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        headerContainer.addView(
            headerInner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
        headerContainer.addView(
            View(context).apply { setBackgroundColor(palette.candDivider) },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.BOTTOM,
            ),
        )

        bodyInner.addView(
            scroller,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        addView(headerContainer, LayoutParams(LayoutParams.MATCH_PARENT, dp(layoutSpec.candidateBarHeightDp)))
        addView(bodyInner, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        applyLayoutSpec(layoutSpec)
    }

    fun show(candidates: List<String>, preedit: String, resetScroll: Boolean = false) {
        preeditText.text = preedit
        gridContent.setCandidates(candidates)
        if (resetScroll) {
            scroller.scrollTo(0, 0)
        }
        post { maybeRequestMore(scroller.scrollY) }
    }

    private fun maybeRequestMore(scrollY: Int) {
        if (visibility != View.VISIBLE) return
        val viewportH = scroller.height
        val contentH = gridContent.height
        if (viewportH <= 0) return
        val threshold = gridContent.rowHeightPx * 2f
        if (scrollY + viewportH >= contentH - threshold) {
            onNeedMore()
        }
    }

    private fun applyLayoutSpec(spec: KeyboardLayoutSpec) {
        headerInner.maxWidthDp = spec.maxWidthDp
        bodyInner.maxWidthDp = spec.maxWidthDp
        val headerLp = headerContainer.layoutParams
        val targetHeaderH = dp(spec.candidateBarHeightDp)
        if (headerLp != null && headerLp.height != targetHeaderH) {
            headerLp.height = targetHeaderH
            headerContainer.layoutParams = headerLp
        }
        gridContent.rowHeightDp = resolveCandidateGridRowHeightDp(spec)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalHeightPx = expandedHeightPx(layoutSpec)
        val exactHeightSpec = MeasureSpec.makeMeasureSpec(totalHeightPx, MeasureSpec.EXACTLY)
        super.onMeasure(widthMeasureSpec, exactHeightSpec)
    }

    private fun expandedHeightPx(spec: KeyboardLayoutSpec): Int {
        val preeditH = dp(FeelDimens.PREEDIT_BAR_HEIGHT_DP)
        val candBarH = dp(spec.candidateBarHeightDp)
        val keyboardH = ((spec.padTopDp + spec.padBottomDp + spec.rowHeightDp * 4f + spec.gapYDp * 3f) * density).toInt()
        return preeditH + candBarH + keyboardH
    }

    private inner class GridContentView(context: Context) : View(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val clipRect = Rect()

        var rowHeightDp: Float = FeelDimens.CANDIDATE_GRID_ROW_HEIGHT_PHONE_DP
            set(value) {
                if (field == value) return
                field = value
                rowHeightPx = dpf(value)
                requestLayout()
                invalidate()
            }

        var rowHeightPx: Float = dpf(rowHeightDp)
            private set

        private var items: List<String> = emptyList()
        private var gridLayout: CandidateGridLayoutResult = CandidateGridLayoutResult(FeelDimens.CANDIDATE_GRID_MIN_COLS, emptyList())
        private var lastLayoutWidth = 0

        private var pressedIndex: Int? = null
        private var downX = 0f
        private var downY = 0f

        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.candDivider
        }
        private val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.candSep
        }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.accent
        }
        private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.keyPressed
        }

        private fun spPx(sp: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

        fun setCandidates(candidates: List<String>) {
            items = candidates.toList()
            pressedIndex = null
            if (width > 0) {
                recomputeLayout(width)
            }
            requestLayout()
            invalidate()
        }

        private fun recomputeLayout(availWidthPx: Int) {
            if (availWidthPx <= 0) return
            lastLayoutWidth = availWidthPx
            val availWidthDp = availWidthPx / density
            val cols = resolveCandidateGridColumns(availWidthDp)
            val textSizePx = spPx(FeelDimens.CANDIDATE_TEXT_SIZE_SP)
            textPaint.textSize = textSizePx
            val widths = ArrayList<Float>(items.size)
            for (i in items.indices) {
                textPaint.typeface = if (i == 0) ImeTypefaces.medium else ImeTypefaces.regular
                widths.add(textPaint.measureText(items[i]))
            }
            gridLayout = layoutCandidateGrid(
                candidates = items,
                textWidths = widths,
                availableWidth = availWidthPx.toFloat(),
                baseColumns = cols,
                cellPadX = dpf(FeelDimens.CANDIDATE_GRID_CELL_PAD_X_DP),
            )
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            if (w > 0 && (w != lastLayoutWidth || (items.isNotEmpty() && gridLayout.rows.isEmpty()))) {
                recomputeLayout(w)
            }
            val desiredH = (gridLayout.rows.size * rowHeightPx).toInt()
            val resolvedH = resolveSize(desiredH, heightMeasureSpec)
            setMeasuredDimension(w, resolvedH)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (w > 0 && w != lastLayoutWidth) {
                recomputeLayout(w)
                requestLayout()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val rows = gridLayout.rows
            if (rows.isEmpty() || width <= 0) return

            canvas.getClipBounds(clipRect)
            val dividerH = dpf(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1f)
            val sepW = dpf(FeelDimens.CANDIDATE_SEP_WIDTH_DP).coerceAtLeast(1f)
            val sepH = dpf(FeelDimens.CANDIDATE_SEP_HEIGHT_DP)
            val cellPadX = dpf(FeelDimens.CANDIDATE_GRID_CELL_PAD_X_DP)
            val textSizePx = spPx(FeelDimens.CANDIDATE_TEXT_SIZE_SP)
            val barW = dpf(FeelDimens.CANDIDATE_FIRST_BAR_WIDTH_DP)
            val barH = dpf(FeelDimens.CANDIDATE_FIRST_BAR_HEIGHT_DP)
            val barR = dpf(FeelDimens.CANDIDATE_FIRST_BAR_RADIUS_DP)
            val compactShrink = (dpf(FeelDimens.PHONE_PORTRAIT_CANDIDATE_BAR_HEIGHT_DP) - rowHeightPx)
                .coerceAtLeast(0f) * 0.45f
            val barBottomMargin = (dpf(FeelDimens.CANDIDATE_FIRST_BAR_BOTTOM_MARGIN_DP) - compactShrink)
                .coerceAtLeast(dpf(FeelDimens.CANDIDATE_FIRST_BAR_MIN_BOTTOM_MARGIN_DP))

            textPaint.textSize = textSizePx
            textPaint.textAlign = Paint.Align.CENTER

            val firstVisible = ((clipRect.top / rowHeightPx).toInt() - 1).coerceAtLeast(0)
            val lastVisible = ((clipRect.bottom / rowHeightPx).toInt() + 1).coerceAtMost(rows.lastIndex)

            for (r in firstVisible..lastVisible) {
                val row = rows[r]
                val rowTop = r * rowHeightPx
                val rowBottom = rowTop + rowHeightPx
                val rowCenterY = (rowTop + rowBottom) * 0.5f

                for (c in row.cells.indices) {
                    val cell = row.cells[c]
                    val isFirst = cell.candidateIndex == 0
                    val isPressed = pressedIndex == cell.candidateIndex

                    if (isPressed) {
                        canvas.drawRect(cell.left, rowTop, cell.right, rowBottom - dividerH, pressedPaint)
                    }
                    if (c > 0) {
                        val sepTop = rowCenterY - sepH * 0.5f
                        canvas.drawRect(cell.left - sepW * 0.5f, sepTop, cell.left + sepW * 0.5f, sepTop + sepH, sepPaint)
                    }

                    textPaint.typeface = if (isFirst) ImeTypefaces.medium else ImeTypefaces.regular
                    textPaint.color = if (isFirst) palette.ink else palette.ink2
                    val availTextW = (cell.width - cellPadX * 2f).coerceAtLeast(0f)
                    val drawn = if (textPaint.measureText(cell.text) > availTextW && availTextW > 0f) {
                        TextUtils.ellipsize(cell.text, textPaint, availTextW, TextUtils.TruncateAt.END).toString()
                    } else {
                        cell.text
                    }
                    val fm = textPaint.fontMetrics
                    val baseline = rowCenterY - (fm.ascent + fm.descent) * 0.5f
                    canvas.drawText(drawn, (cell.left + cell.right) * 0.5f, baseline, textPaint)

                    if (isFirst && palette.style.firstCandidateStyle == FirstCandidateStyle.UNDERLINE_BAR) {
                        val barLeft = (cell.left + cell.right - barW) * 0.5f
                        val barTop = rowBottom - dividerH - barBottomMargin - barH
                        canvas.drawRoundRect(barLeft, barTop, barLeft + barW, barTop + barH, barR, barR, barPaint)
                    }
                }

                canvas.drawRect(0f, rowBottom - dividerH, width.toFloat(), rowBottom, dividerPaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    pressedIndex = hitTestCandidateGrid(gridLayout.rows, event.x, event.y, rowHeightPx)
                    if (pressedIndex != null) invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pressedIndex != null && hypot(event.x - downX, event.y - downY) > touchSlop) {
                        pressedIndex = null
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val picked = pressedIndex
                    pressedIndex = null
                    invalidate()
                    if (picked != null &&
                        hitTestCandidateGrid(gridLayout.rows, event.x, event.y, rowHeightPx) == picked
                    ) {
                        onPick(picked)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (pressedIndex != null) {
                        pressedIndex = null
                        invalidate()
                    }
                }
            }
            return true
        }
    }
}
