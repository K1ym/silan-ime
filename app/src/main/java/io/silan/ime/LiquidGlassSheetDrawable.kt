package io.silan.ime

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Floating top-rounded Liquid Glass sheet drawable for the Silan IME container.
 *
 * - Renders a smooth optical frost gradient (`glassSheetBlurTop -> glassSheetBlurBottom` when
 *   Android 12+ cross-window blur is active behind the window, or higher-opacity fallback frost
 *   `glassSheetTop -> glassSheetBottom` otherwise).
 * - Renders a dual optical rim along the curved top arch:
 *   1) an inner luminous specular glint (`glassSheetRimTop -> glassSheetRimBottom`), and
 *   2) a delicate outer refraction hairline (`keyBorder`) so the curved silhouette stays sharp
 *      even over pure white light pages or pure OLED black dark pages.
 * - Exposes a matching top-rounded [Outline] so SurfaceFlinger clips hardware window blur cleanly
 *   to the curved sheet boundary.
 */
class LiquidGlassSheetDrawable(
    private val palette: Palette,
    private val density: Float,
    blurActive: Boolean = false,
) : Drawable() {
    var blurActive: Boolean = blurActive
        set(value) {
            if (field == value) return
            field = value
            rebuildShaders(bounds)
            invalidateSelf()
        }

    private val topRadiusPx = palette.style.sheetTopCornerRadiusDp * density
    private val outerStrokePx = (0.65f * density).coerceAtLeast(1f)
    private val innerRimStrokePx = (0.9f * density).coerceAtLeast(1f)
    private val radii = floatArrayOf(
        topRadiusPx, topRadiusPx,
        topRadiusPx, topRadiusPx,
        0f, 0f,
        0f, 0f,
    )

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val outerEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = outerStrokePx
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = innerRimStrokePx
    }
    private val fillPath = Path()
    private val outerEdgePath = Path()
    private val innerRimPath = Path()
    private val rectF = RectF()
    private val strokeRectF = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildPaths(bounds)
        rebuildShaders(bounds)
    }

    private fun rebuildPaths(b: Rect) {
        fillPath.reset()
        outerEdgePath.reset()
        innerRimPath.reset()
        if (b.isEmpty) return

        rectF.set(b)
        fillPath.addRoundRect(rectF, radii, Path.Direction.CW)

        val outerHalf = outerStrokePx * 0.5f
        val outerR = (topRadiusPx - outerHalf).coerceAtLeast(0f)
        val outerRadii = floatArrayOf(outerR, outerR, outerR, outerR, 0f, 0f, 0f, 0f)
        // Extend bottom past bounds so no bottom seam line is ever drawn.
        strokeRectF.set(b.left + outerHalf, b.top + outerHalf, b.right - outerHalf, b.bottom + outerStrokePx * 2f)
        outerEdgePath.addRoundRect(strokeRectF, outerRadii, Path.Direction.CW)

        val innerInset = outerStrokePx + innerRimStrokePx * 0.5f
        val innerR = (topRadiusPx - innerInset).coerceAtLeast(0f)
        val innerRadii = floatArrayOf(innerR, innerR, innerR, innerR, 0f, 0f, 0f, 0f)
        strokeRectF.set(b.left + innerInset, b.top + innerInset, b.right - innerInset, b.bottom + innerRimStrokePx * 2f)
        innerRimPath.addRoundRect(strokeRectF, innerRadii, Path.Direction.CW)
    }

    private fun rebuildShaders(b: Rect) {
        if (b.isEmpty) return
        val topColor = if (blurActive) palette.glassSheetBlurTop else palette.glassSheetTop
        val bottomColor = if (blurActive) palette.glassSheetBlurBottom else palette.glassSheetBottom
        fillPaint.shader = LinearGradient(
            0f,
            b.top.toFloat(),
            0f,
            b.bottom.toFloat(),
            topColor,
            bottomColor,
            Shader.TileMode.CLAMP,
        )
        val rimFadeSpan = (topRadiusPx * 1.9f).coerceAtLeast(1f)
        innerRimPaint.shader = LinearGradient(
            0f,
            b.top.toFloat(),
            0f,
            b.top.toFloat() + rimFadeSpan,
            palette.glassSheetRimTop,
            palette.glassSheetRimBottom,
            Shader.TileMode.CLAMP,
        )
        val edgeColor = if (palette.isDark) 0x22FFFFFF else 0x18111113
        outerEdgePaint.shader = LinearGradient(
            0f,
            b.top.toFloat(),
            0f,
            b.top.toFloat() + (topRadiusPx * 2.2f).coerceAtLeast(1f),
            edgeColor,
            0x00000000,
            Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.drawPath(fillPath, fillPaint)
        if (palette.glassSheetRimTop != 0) {
            canvas.drawPath(innerRimPath, innerRimPaint)
        }
        canvas.drawPath(outerEdgePath, outerEdgePaint)
    }

    override fun getOutline(outline: Outline) {
        val b = bounds
        if (b.isEmpty) return
        // Extend bottom by topRadiusPx so only top-left and top-right corners are rounded.
        outline.setRoundRect(
            b.left,
            b.top,
            b.right,
            b.bottom + topRadiusPx.toInt(),
            topRadiusPx,
        )
        outline.alpha = 1f
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        outerEdgePaint.alpha = alpha
        innerRimPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        outerEdgePaint.colorFilter = colorFilter
        innerRimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        const val SHEET_TOP_PADDING_DP = 4f
    }
}
