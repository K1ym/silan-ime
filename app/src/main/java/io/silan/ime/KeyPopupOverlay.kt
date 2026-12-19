package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View

/**
 * In-window Canvas overlay drawn above both CandidateBar and the transparent top overflow strip.
 * Renders both single-key preview bubbles and long-press symbol strips without PopupWindow IPC,
 * styled with the active [Palette] skin tokens and [FeelDimens] sizing constants.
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
        color = palette.keyBorder
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = palette.ink
    }
    private val textBounds = Rect()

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
        val multiChar = options.any { it.length > 1 }
        val cellWidthDp = if (multiChar) {
            FeelDimens.LONG_PRESS_MULTI_CHAR_ITEM_WIDTH_DP
        } else {
            FeelDimens.LONG_PRESS_ITEM_WIDTH_DP
        }
        val layout = computeLongPressStrip(
            options = options,
            anchor = anchorInOverlay,
            overlayWidth = width.toFloat(),
            cellWidth = dp(cellWidthDp),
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

    private fun drawPopupCard(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        borderWidth: Float,
        shadowRadius: Float,
        shadowOffsetY: Float,
    ) {
        if (palette.popupShadow != 0 && shadowRadius > 0f) {
            fillPaint.setShadowLayer(shadowRadius, 0f, shadowOffsetY, palette.popupShadow)
        } else {
            fillPaint.clearShadowLayer()
        }
        fillPaint.color = palette.popupBg
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, fillPaint)
        fillPaint.clearShadowLayer()

        if (palette.keyBorder != 0 && borderWidth > 0f) {
            val inset = borderWidth * 0.5f
            val br = (radius - inset).coerceAtLeast(0f)
            borderPaint.color = palette.keyBorder
            borderPaint.strokeWidth = borderWidth
            canvas.drawRoundRect(
                left + inset,
                top + inset,
                right - inset,
                bottom - inset,
                br,
                br,
                borderPaint,
            )
        }
        if (palette.style.isLiquidGlass && palette.keyTopHighlight != 0) {
            val glintW = (0.9f * density).coerceAtLeast(1f)
            val insetX = radius * 0.72f
            if (right - left > insetX * 2f) {
                val glintY = top + borderWidth + glintW * 0.5f
                highlightPaint.color = palette.keyTopHighlight
                highlightPaint.strokeWidth = glintW
                canvas.drawLine(left + insetX, glintY, right - insetX, glintY, highlightPaint)
            }
        }
    }

    private fun drawKeyPreview(canvas: Canvas, label: String, anchor: KeyRect) {
        val edgeMargin = dp(FeelDimens.PREVIEW_EDGE_MARGIN_DP)
        val bubbleW = (anchor.width * FeelDimens.PREVIEW_WIDTH_SCALE)
            .coerceIn(dp(FeelDimens.PREVIEW_MIN_WIDTH_DP), dp(FeelDimens.PREVIEW_MAX_WIDTH_DP))
        val bubbleH = dp(FeelDimens.PREVIEW_HEIGHT_DP)
        val radius = dp(if (palette.style.isLiquidGlass) 10f else FeelDimens.PREVIEW_CORNER_RADIUS_DP)

        val maxLeft = (width - bubbleW - edgeMargin).coerceAtLeast(edgeMargin)
        val left = (anchor.centerX - bubbleW * 0.5f).coerceIn(edgeMargin, maxLeft)
        val bottom = (anchor.top - dp(FeelDimens.PREVIEW_OFFSET_Y_DP)).coerceAtLeast(bubbleH + edgeMargin)
        val top = (bottom - bubbleH).coerceAtLeast(edgeMargin)
        val right = left + bubbleW

        drawPopupCard(
            canvas = canvas,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            radius = radius,
            borderWidth = dp(FeelDimens.PREVIEW_BORDER_WIDTH_DP),
            shadowRadius = dp(FeelDimens.PREVIEW_SHADOW_RADIUS_DP),
            shadowOffsetY = dp(FeelDimens.PREVIEW_SHADOW_OFFSET_Y_DP),
        )

        textPaint.typeface = ImeTypefaces.regular
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = palette.ink
        textPaint.textSize = dp(FeelDimens.PREVIEW_TEXT_SIZE_DP)
        val fm = textPaint.fontMetrics
        val baseline = (top + bottom) * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, (left + right) * 0.5f, baseline, textPaint)
    }

    private fun drawLongPressStrip(canvas: Canvas, strip: LongPressStripLayout) {
        val r = strip.stripRect
        val outerRadius = dp(if (palette.style.isLiquidGlass) 10f else FeelDimens.LONG_PRESS_STRIP_CORNER_RADIUS_DP)
        val itemRadius = dp(if (palette.style.isLiquidGlass) 7f else FeelDimens.LONG_PRESS_ITEM_CORNER_RADIUS_DP)

        drawPopupCard(
            canvas = canvas,
            left = r.left,
            top = r.top,
            right = r.right,
            bottom = r.bottom,
            radius = outerRadius,
            borderWidth = dp(FeelDimens.LONG_PRESS_BORDER_WIDTH_DP),
            shadowRadius = dp(FeelDimens.LONG_PRESS_SHADOW_RADIUS_DP),
            shadowOffsetY = dp(FeelDimens.LONG_PRESS_SHADOW_OFFSET_Y_DP),
        )

        val multiChar = strip.options.any { it.length > 1 }
        textPaint.textSize = dp(
            if (multiChar) FeelDimens.LONG_PRESS_MULTI_CHAR_TEXT_SIZE_DP else FeelDimens.LONG_PRESS_TEXT_SIZE_DP,
        )

        for (i in strip.options.indices) {
            val cell = strip.cellRects[i]
            val selected = i == stripSelectedIndex
            if (selected) {
                fillPaint.clearShadowLayer()
                fillPaint.color = palette.btn
                canvas.drawRoundRect(cell.left, cell.top, cell.right, cell.bottom, itemRadius, itemRadius, fillPaint)
            }
            val option = strip.options[i]
            textPaint.typeface = if (selected) ImeTypefaces.medium else ImeTypefaces.regular
            textPaint.color = if (selected) palette.btnInk else palette.ink
            val fm = textPaint.fontMetrics
            val baseline = cell.centerY - (fm.ascent + fm.descent) * 0.5f
            // Optically center each symbol via ink bounds so fullwidth CJK brackets (e.g. （ ） 【 】)
            // don't drift toward a cell edge due to asymmetric font sidebearings.
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.getTextBounds(option, 0, option.length, textBounds)
            val drawX = if (textBounds.width() > 0) {
                cell.centerX - textBounds.exactCenterX()
            } else {
                cell.centerX
            }
            canvas.drawText(option, drawX, baseline, textPaint)
        }
        textPaint.textAlign = Paint.Align.CENTER
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        clearAll()
    }
}
