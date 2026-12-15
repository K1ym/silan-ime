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
 * Avoids PopupWindow Binder IPC on every keystroke and OEM IME window clipping issues.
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

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun showKeyPreview(label: String, anchorInOverlay: KeyRect) {
        handler.removeCallbacks(hidePreviewRunnable)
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

    fun clearAll() {
        handler.removeCallbacks(hidePreviewRunnable)
        if (previewLabel != null) {
            previewLabel = null
            previewAnchor = null
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val label = previewLabel ?: return
        val anchor = previewAnchor ?: return
        if (width <= 0 || height <= 0) return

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
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, borderPaint)

        textPaint.color = palette.ink
        textPaint.textSize = dp(FeelDimens.PREVIEW_TEXT_SIZE_DP)
        val fm = textPaint.fontMetrics
        val baseline = (top + bottom) * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, (left + right) * 0.5f, baseline, textPaint)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        clearAll()
    }
}
