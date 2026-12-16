package io.silan.ime.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.View
import io.silan.ime.FeelDimens
import io.silan.ime.Palette
import io.silan.ime.R
import kotlin.math.abs

/**
 * Tap-to-toggle and hold-to-talk microphone button with slide-up cancel tracking shared between
 * [io.silan.ime.CandidateBar] and [io.silan.ime.ai.AskSilanPanel].
 * Uses `rawY` screen coordinates so layout updates never skew the 48dp / 42dp hysteresis.
 */
@SuppressLint("ViewConstructor")
class VoiceMicButton(
    context: Context,
    private val pal: Palette,
    private val onPressDown: () -> Boolean = { false },
    private val onDrag: (Float) -> Unit = {},
    private val onRelease: () -> Unit = {},
    private val onCancel: () -> Unit = {},
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private val iconDrawable = context.getDrawable(R.drawable.ic_voice_mic)?.mutate()
    private val circleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val circleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(FeelDimens.REWRITE_CHIP_BORDER_DP)
        color = pal.errorBorder
    }
    private val stopGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = pal.btnInk
    }
    private val stopGlyphRect = RectF()

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downRawY = 0f
    private var trackingHold = false

    var activeCircleDp: Float = FeelDimens.VOICE_MIC_ACTIVE_CIRCLE_DP
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var iconSizeDp: Float = FeelDimens.VOICE_MIC_ICON_SIZE_DP
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var visualState: VoiceMicVisualState = VoiceMicVisualState.IDLE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        isClickable = true
        isFocusable = false
    }

    fun resetTouchTracking() {
        trackingHold = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downRawY = event.rawY
                parent?.requestDisallowInterceptTouchEvent(true)
                trackingHold = onPressDown()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!trackingHold) return true
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0) {
                    val currentRawY = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        event.getRawY(idx)
                    } else {
                        event.rawY + (event.getY(idx) - event.getY(0))
                    }
                    val dragUpDp = VoiceBarPresentation.computeMicDragUpDp(downRawY, currentRawY, density)
                    onDrag(dragUpDp)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (event.actionMasked == MotionEvent.ACTION_UP || liftedId == activePointerId) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    val wasHolding = trackingHold
                    resetTouchTracking()
                    if (wasHolding) onRelease()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val wasHolding = trackingHold
                resetTouchTracking()
                if (wasHolding) onCancel()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        resetTouchTracking()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = (dpf(activeCircleDp) * 0.5f)
            .coerceAtMost(minOf(width, height) * 0.5f)

        if (visualState == VoiceMicVisualState.LATCHED) {
            circleFillPaint.color = pal.accent
            canvas.drawCircle(cx, cy, radius, circleFillPaint)
            val side = dpf(iconSizeDp) * 0.45f
            val half = side * 0.5f
            val corner = side * 0.24f
            stopGlyphRect.set(cx - half, cy - half, cx + half, cy + half)
            canvas.drawRoundRect(stopGlyphRect, corner, corner, stopGlyphPaint)
            return
        }

        val iconTint = when (visualState) {
            VoiceMicVisualState.IDLE -> pal.ink2
            VoiceMicVisualState.LISTENING -> {
                circleFillPaint.color = pal.btn
                canvas.drawCircle(cx, cy, radius, circleFillPaint)
                pal.btnInk
            }
            VoiceMicVisualState.LATCHED -> pal.btnInk
            VoiceMicVisualState.CANCEL_PENDING -> {
                circleFillPaint.color = pal.errorSoft
                canvas.drawCircle(cx, cy, radius, circleFillPaint)
                canvas.drawCircle(cx, cy, radius - circleStrokePaint.strokeWidth * 0.5f, circleStrokePaint)
                pal.errorInk
            }
            VoiceMicVisualState.DISABLED -> pal.hintInk
        }

        val icon = iconDrawable ?: return
        val iconPx = dp(iconSizeDp)
        val left = ((width - iconPx) * 0.5f).toInt()
        val top = ((height - iconPx) * 0.5f).toInt()
        icon.setTint(iconTint)
        icon.setBounds(left, top, left + iconPx, top + iconPx)
        icon.draw(canvas)
    }
}

/**
 * Three-bar audio level meter driven strictly by incoming RMS updates (zero idle loops).
 */
@SuppressLint("ViewConstructor")
class VoiceLevelView(
    context: Context,
    pal: Palette,
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dpf(v: Float) = v * density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = pal.accent
    }
    private val rect = RectF()
    private var barFractions = floatArrayOf(0f, 0f, 0f)

    fun setLevel(rmsLevel: Float) {
        val next = VoiceBarPresentation.computeLevelBarFractions(rmsLevel)
        var changed = false
        for (i in barFractions.indices) {
            if (abs(barFractions[i] - next[i]) >= 0.02f) {
                changed = true
                break
            }
        }
        if (!changed) return
        barFractions = next
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val barW = dpf(FeelDimens.VOICE_LEVEL_BAR_WIDTH_DP)
        val gap = dpf(FeelDimens.VOICE_LEVEL_BAR_GAP_DP)
        val minH = dpf(FeelDimens.VOICE_LEVEL_BAR_MIN_HEIGHT_DP)
        val maxH = dpf(FeelDimens.VOICE_LEVEL_BAR_MAX_HEIGHT_DP).coerceAtMost(height.toFloat())
        val totalW = barW * barFractions.size + gap * (barFractions.size - 1)
        val startX = (width - totalW) * 0.5f
        val centerY = height * 0.5f
        val r = barW * 0.5f

        for (i in barFractions.indices) {
            val barH = (minH + (maxH - minH) * barFractions[i]).coerceIn(minH, maxH)
            val left = startX + i * (barW + gap)
            val top = centerY - barH * 0.5f
            rect.set(left, top, left + barW, top + barH)
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}

/** Subtle 3dp cobalt progress track rendered under inline model-download text. */
@SuppressLint("ViewConstructor")
class VoiceInlineProgressBar(
    context: Context,
    pal: Palette,
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dpf(v: Float) = v * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = pal.fn
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = pal.accent
    }
    private val rect = RectF()
    private val radius = dpf(FeelDimens.VOICE_PROGRESS_BAR_RADIUS_DP)

    var progress: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (abs(field - clamped) < 0.005f) return
            field = clamped
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)
        if (progress > 0f) {
            val fillW = (w * progress).coerceIn(radius * 2f, w)
            rect.set(0f, 0f, fillW, h)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
    }
}
