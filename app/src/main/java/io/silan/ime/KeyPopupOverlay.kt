package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View

/**
 * In-window Canvas overlay drawn above both CandidateBar and the transparent top overflow strip.
 * Renders both single-key preview bubbles and long-press symbol strips without PopupWindow IPC.
 * Strictly uses existing [Palette] colors and [FeelDimens] sizing constants.
 */
@SuppressLint("ViewConstructor")
class KeyPopupOverlay(
    context: Context,
    private val palette: Palette,
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(FeelDimens.PREVIEW_BORDER_WIDTH_DP)
        color = palette.shadow
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = palette.ink
    }

    private val handler = Handler(Looper.getMainLooper())
    private val hidePreviewRunnable = Runnable {
        previewLabel = null
        previewAnchor = null
        invalidate()
    }

    private var previewLabel: String? = null
    private var previewAnchor: KeyRect? = null

    private var stripLayout: LongPressStripLayout? = null
    private var stripSelectedIndex = 0

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun showKeyPreview(label: String, anchorInOverlay: KeyRect) {
        handler.removeCallbacks(hidePreviewRunnable)
        stripLayout = null
        previewLabel = label
        previewAnchor = anchorInOverlay
        invalidate()
    }

    fun hideKeyPreviewDelayed() {
        handler.removeCallbacks(hidePreviewRunnable)
        if (previewLabel != null) {
            handler.postDelayed(hidePreviewRunnable, FeelDimens.PREVIEW_DISMISS_DELAY_MS)
        }
    }

    fun showLongPressStrip(options: List<String>, anchorInOverlay: KeyRect): Boolean {
        handler.removeCallbacks(hidePreviewRunnable)
        val layout = computeLongPressStrip(
            options = options,
            anchor = anchorInOverlay,
            overlayWidth = width.toFloat(),
            cellWidth = dp(FeelDimens.LONG_PRESS_ITEM_WIDTH_DP),
            cellHeight = dp(FeelDimens.LONG_PRESS_ITEM_HEIGHT_DP),
            stripPad = dp(FeelDimens.LONG_PRESS_STRIP_PAD_DP),
            offsetY = dp(FeelDimens.LONG_PRESS_STRIP_OFFSET_Y_DP),
            edgeMargin = dp(FeelDimens.PREVIEW_EDGE_MARGIN_DP),
        ) ?: return false
        previewLabel = null
        previewAnchor = null
        stripLayout = layout
        stripSelectedIndex = layout.defaultIndex
        invalidate()
        return true
    }

    fun updateLongPressSelection(xInOverlay: Float): Boolean {
        val layout = stripLayout ?: return false
        val next = selectLongPressIndex(layout, xInOverlay)
        if (next == stripSelectedIndex) return false
        stripSelectedIndex = next
        invalidate()
        return true
    }

    fun currentLongPressSelection(): String? =
        stripLayout?.options?.getOrNull(stripSelectedIndex)

    fun clearAll() {
        handler.removeCallbacks(hidePreviewRunnable)
        if (previewLabel != null || stripLayout != null) {
            previewLabel = null
            previewAnchor = null
            stripLayout = null
            stripSelectedIndex = 0
            invalidate()
        }
    }

    // Contributes no height of its own: inside the wrap-content IME root it would otherwise take the
    // whole screen and push the keyboard to the top. FrameLayout re-measures it to the keyboard's height.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val exact = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), if (exact) MeasureSpec.getSize(heightMeasureSpec) else 0)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val strip = stripLayout
        if (strip != null) {
            drawLongPressStrip(canvas, strip)
            return
        }
        val label = previewLabel ?: return
        val anchor = previewAnchor ?: return
        drawKeyPreview(canvas, label, anchor)
    }

    private fun drawKeyPreview(canvas: Canvas, label: String, anchor: KeyRect) {
        val edgeMargin = dp(FeelDimens.PREVIEW_EDGE_MARGIN_DP)
        val bubbleW = (anchor.width * FeelDimens.PREVIEW_WIDTH_SCALE)
            .coerceIn(dp(FeelDimens.PREVIEW_MIN_WIDTH_DP), dp(FeelDimens.PREVIEW_MAX_WIDTH_DP))
        val bubbleH = dp(FeelDimens.PREVIEW_HEIGHT_DP)
        val radius = dp(FeelDimens.PREVIEW_CORNER_RADIUS_DP)
        val shadowOffset = dp(FeelDimens.PREVIEW_SHADOW_OFFSET_DP)

        val maxLeft = (width - bubbleW - edgeMargin).coerceAtLeast(edgeMargin)
        val left = (anchor.centerX - bubbleW * 0.5f).coerceIn(edgeMargin, maxLeft)
        val bottom = (anchor.top - dp(FeelDimens.PREVIEW_OFFSET_Y_DP)).coerceAtLeast(bubbleH + edgeMargin)
        val top = (bottom - bubbleH).coerceAtLeast(edgeMargin)
        val right = left + bubbleW

        fillPaint.color = palette.shadow
        canvas.drawRoundRect(left, top + shadowOffset, right, bottom + shadowOffset, radius, radius, fillPaint)

        fillPaint.color = palette.key
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, fillPaint)
        borderPaint.strokeWidth = dp(FeelDimens.PREVIEW_BORDER_WIDTH_DP)
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, borderPaint)

        textPaint.color = palette.ink
        textPaint.textSize = dp(FeelDimens.PREVIEW_TEXT_SIZE_DP)
        val fm = textPaint.fontMetrics
        val baseline = (top + bottom) * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, (left + right) * 0.5f, baseline, textPaint)
    }

    private fun drawLongPressStrip(canvas: Canvas, strip: LongPressStripLayout) {
        val r = strip.stripRect
        val outerRadius = dp(FeelDimens.LONG_PRESS_STRIP_CORNER_RADIUS_DP)
        val itemRadius = dp(FeelDimens.LONG_PRESS_ITEM_CORNER_RADIUS_DP)
        val shadowOffset = dp(FeelDimens.LONG_PRESS_SHADOW_OFFSET_DP)

        fillPaint.color = palette.shadow
        canvas.drawRoundRect(r.left, r.top + shadowOffset, r.right, r.bottom + shadowOffset, outerRadius, outerRadius, fillPaint)

        fillPaint.color = palette.key
        canvas.drawRoundRect(r.left, r.top, r.right, r.bottom, outerRadius, outerRadius, fillPaint)
        borderPaint.strokeWidth = dp(FeelDimens.LONG_PRESS_BORDER_WIDTH_DP)
        canvas.drawRoundRect(r.left, r.top, r.right, r.bottom, outerRadius, outerRadius, borderPaint)

        textPaint.textSize = dp(FeelDimens.LONG_PRESS_TEXT_SIZE_DP)
        val fm = textPaint.fontMetrics

        for (i in strip.options.indices) {
            val cell = strip.cellRects[i]
            val selected = i == stripSelectedIndex
            if (selected) {
                fillPaint.color = palette.accent
                canvas.drawRoundRect(cell.left, cell.top, cell.right, cell.bottom, itemRadius, itemRadius, fillPaint)
            }
            textPaint.color = if (selected) palette.btnInk else palette.ink
            val baseline = cell.centerY - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(strip.options[i], cell.centerX, baseline, textPaint)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        clearAll()
    }
}
