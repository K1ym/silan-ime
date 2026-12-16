package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

data class SplitMarginSettingsUiState(
    val isTablet: Boolean = true,
    val marginDp: Float = FeelPrefs.DEFAULT_SPLIT_SIDE_MARGIN_DP,
    val maxMarginDp: Float = 0f,
)

/**
 * Self-contained "分体键盘边距" control embedded in [SetupActivity]'s feel section and
 * directly renderable in Paparazzi screenshot tests.
 */
@SuppressLint("ViewConstructor")
class SplitMarginSettingsSectionView(
    context: Context,
    private val palette: Palette,
    private val isDark: Boolean,
    private val onMarginChanged: (Float) -> Unit = {},
    private val onResetClick: () -> Unit = {},
) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val valueBadge: TextView
    private val helperText: TextView
    private val slider: SplitMarginSliderView
    private val footerRow: LinearLayout
    private val rangeLabel: TextView
    private val resetButton: TextView

    private var currentState: SplitMarginSettingsUiState = SplitMarginSettingsUiState()

    init {
        orientation = VERTICAL
        setPadding(0, dp(14f), 0, dp(4f))

        valueBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = ImeTypefaces.medium
            fontFeatureSettings = "tnum"
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = "分体键盘边距"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12f) },
            )
            addView(valueBadge)
        }

        helperText = TextView(context).apply {
            text = "平板横屏时，左右两半往中间靠的距离"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, dp(6f))
        }

        slider = SplitMarginSliderView(
            context = context,
            palette = palette,
            isDark = isDark,
            onValueChanged = { nextDp ->
                val updated = currentState.copy(marginDp = nextDp)
                currentState = updated
                updateReadouts(updated)
                onMarginChanged(nextDp)
            },
        )

        rangeLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            fontFeatureSettings = "tnum"
        }

        resetButton = TextView(context).apply {
            text = "恢复默认"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            gravity = Gravity.CENTER
            minHeight = dp(30f)
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(6f),
            )
            setOnClickListener {
                if (!isEnabled) return@setOnClickListener
                onResetClick()
            }
        }

        footerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2f), 0, 0)
            addView(rangeLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12f) })
            addView(resetButton)
        }

        addView(headerRow)
        addView(helperText)
        addView(
            slider,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(36f)),
        )
        addView(footerRow)

        render(currentState)
    }

    fun render(state: SplitMarginSettingsUiState) {
        currentState = state
        val maxDp = state.maxMarginDp.takeIf { it.isFinite() && it > 0f } ?: 0f
        val interactive = state.isTablet && maxDp > 0f
        val storedMargin = FeelPrefs.sanitizeSplitSideMarginDp(state.marginDp)
        val displayedMargin = if (interactive) storedMargin.coerceIn(0f, maxDp) else 0f

        alpha = if (interactive) 1f else 0.48f
        slider.setRangeAndValue(
            value = displayedMargin,
            maxValue = if (interactive) maxDp else 1f,
            interactive = interactive,
        )
        updateReadouts(state)
    }

    private fun updateReadouts(state: SplitMarginSettingsUiState) {
        val maxDp = state.maxMarginDp.takeIf { it.isFinite() && it > 0f } ?: 0f
        val interactive = state.isTablet && maxDp > 0f
        val storedMargin = FeelPrefs.sanitizeSplitSideMarginDp(state.marginDp)
        val displayedMargin = if (interactive) storedMargin.coerceIn(0f, maxDp) else 0f

        if (!state.isTablet) {
            valueBadge.text = "仅平板横屏分体时生效"
            valueBadge.typeface = ImeTypefaces.regular
            valueBadge.setTextColor(palette.hintInk)
            footerRow.visibility = View.GONE
            return
        }

        valueBadge.text = formatMarginDp(displayedMargin)
        valueBadge.typeface = ImeTypefaces.medium
        valueBadge.setTextColor(if (displayedMargin > 0f) palette.accent else palette.ink2)

        footerRow.visibility = View.VISIBLE
        rangeLabel.text = if (interactive) {
            "0 dp – ${formatMarginDp(maxDp)}"
        } else {
            "当前屏幕宽度已无余量"
        }

        val canReset = storedMargin > 0f
        resetButton.isEnabled = canReset
        resetButton.alpha = if (canReset) 1f else 0.5f
        resetButton.setTextColor(if (canReset) palette.ink else palette.hintInk)
    }

    private fun roundedRect(
        fillColor: Int,
        borderColor: Int,
        borderWidthPx: Int,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (borderColor != 0 && borderWidthPx > 0) {
            setStroke(borderWidthPx, borderColor)
        }
    }

    private fun pressableRoundedRect(
        normalColor: Int,
        pressedColor: Int,
        borderColor: Int,
        borderWidthPx: Int,
        radiusPx: Float,
    ): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            roundedRect(pressedColor, borderColor, borderWidthPx, radiusPx),
        )
        addState(
            intArrayOf(),
            roundedRect(normalColor, borderColor, borderWidthPx, radiusPx),
        )
    }

    companion object {
        fun formatMarginDp(dp: Float): String {
            val clean = FeelPrefs.sanitizeSplitSideMarginDp(dp)
            return when {
                clean <= 0f -> "0 dp"
                clean < 1f -> String.format(Locale.US, "%.1f dp", clean)
                else -> "${clean.roundToInt()} dp"
            }
        }
    }
}

/**
 * Stepless continuous float slider styled with Direction A [Palette] tokens so live-dragged
 * values have zero step quantization and render identically in Paparazzi and on device.
 */
@SuppressLint("ViewConstructor")
internal class SplitMarginSliderView(
    context: Context,
    private val palette: Palette,
    private val isDark: Boolean,
    private val onValueChanged: (Float) -> Unit,
) : View(context) {

    private val density = context.resources.displayMetrics.density
    private fun dpf(v: Float): Float = v * density

    private var value: Float = 0f
    private var maxValue: Float = 1f
    private var interactive: Boolean = true
    private var dragging: Boolean = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val activeTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val trackRect = RectF()
    private val activeRect = RectF()

    fun setRangeAndValue(value: Float, maxValue: Float, interactive: Boolean) {
        val safeMax = if (maxValue.isFinite() && maxValue > 0f) maxValue else 1f
        val safeVal = if (value.isFinite()) value.coerceIn(0f, safeMax) else 0f
        if (this.value == safeVal && this.maxValue == safeMax && this.interactive == interactive) return
        this.value = safeVal
        this.maxValue = safeMax
        this.interactive = interactive
        isEnabled = interactive
        if (!interactive) dragging = false
        invalidate()
    }

    private fun trackPaddingPx(): Float = dpf(12f)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = trackPaddingPx()
        val trackStart = pad
        val trackEnd = (w - pad).coerceAtLeast(trackStart)
        val trackW = trackEnd - trackStart
        val cy = h * 0.5f
        val trackH = dpf(4f)
        val trackR = trackH * 0.5f

        val fraction = if (interactive && maxValue > 0f) (value / maxValue).coerceIn(0f, 1f) else 0f
        val thumbX = trackStart + trackW * fraction

        trackPaint.color = if (isDark) palette.keyPressed else palette.fnPressed
        trackRect.set(trackStart, cy - trackR, trackEnd, cy + trackR)
        canvas.drawRoundRect(trackRect, trackR, trackR, trackPaint)

        if (fraction > 0f) {
            activeTrackPaint.color = if (interactive) palette.accent else palette.btnDisabled
            activeRect.set(trackStart, cy - trackR, thumbX, cy + trackR)
            canvas.drawRoundRect(activeRect, trackR, trackR, activeTrackPaint)
        }

        val thumbR = dpf(if (dragging) 10.5f else 9.5f)
        val strokeW = dpf(2f)
        if (interactive && !isDark && palette.popupShadow != 0) {
            thumbFillPaint.setShadowLayer(dpf(2f), 0f, dpf(1f), palette.popupShadow)
        } else {
            thumbFillPaint.clearShadowLayer()
        }
        thumbFillPaint.color = when {
            !interactive -> palette.btnDisabled
            isDark -> palette.btn
            else -> palette.key
        }
        canvas.drawCircle(thumbX, cy, thumbR, thumbFillPaint)
        thumbFillPaint.clearShadowLayer()

        thumbStrokePaint.strokeWidth = strokeW
        thumbStrokePaint.color = if (interactive) palette.accent else palette.btnDisabledInk
        canvas.drawCircle(thumbX, cy, (thumbR - strokeW * 0.5f).coerceAtLeast(0f), thumbStrokePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                updateFromTouchX(event.x)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                updateFromTouchX(event.x)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromTouchX(x: Float) {
        val pad = trackPaddingPx()
        val trackStart = pad
        val trackW = (width.toFloat() - pad * 2f).coerceAtLeast(1f)
        val fraction = ((x - trackStart) / trackW).coerceIn(0f, 1f)
        val next = fraction * maxValue
        if (next != value) {
            value = next
            onValueChanged(next)
        }
    }
}
