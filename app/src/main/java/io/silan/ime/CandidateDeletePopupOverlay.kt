package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.silan.ime.prediction.CandidateDeleteController

/**
 * In-window interactive overlay hosting the compact 「删除这个词」 inline popup anchored directly
 * below a long-pressed candidate (inside the IME's touchable content insets, never a Dialog).
 *
 * Contributes zero height to the wrap-content IME root, stays [View.GONE] when inactive, and
 * dismisses on any tap outside the popup pill.
 */
@SuppressLint("ViewConstructor")
class CandidateDeletePopupOverlay(
    context: Context,
    private val palette: Palette,
) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private var anchorRect: KeyRect? = null
    private var confirmAction: (() -> Unit)? = null
    private var dismissAction: (() -> Unit)? = null

    private val actionLabel = TextView(context).apply {
        text = CandidateDeleteController.ACTION_LABEL
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CANDIDATE_DELETE_POP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.errorInk)
        isSingleLine = true
    }

    private val actionIcon = ImageView(context).apply {
        setImageResource(R.drawable.ic_clipboard_delete)
        imageTintList = ColorStateList.valueOf(palette.errorInk)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private val popCard = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = false
        val padX = dp(FeelDimens.CANDIDATE_DELETE_POP_PAD_X_DP)
        setPadding(padX, 0, padX, 0)
        background = pressableCardBackground()
        elevation = dpf(FeelDimens.CANDIDATE_DELETE_POP_ELEVATION_DP)
        val iconPx = dp(FeelDimens.CANDIDATE_DELETE_POP_ICON_DP)
        addView(
            actionIcon,
            LinearLayout.LayoutParams(iconPx, iconPx).apply {
                marginEnd = dp(FeelDimens.CANDIDATE_DELETE_POP_ICON_GAP_DP)
            },
        )
        addView(
            actionLabel,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        setOnClickListener {
            confirmAction?.invoke()
        }
    }

    init {
        visibility = View.INVISIBLE
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        addView(popCard)
        setOnClickListener {
            dismissAction?.invoke()
        }
        isClickable = false
    }

    val isShowing: Boolean get() = visibility == View.VISIBLE && anchorRect != null

    fun show(
        anchorInOverlay: KeyRect,
        label: String = CandidateDeleteController.ACTION_LABEL,
        onConfirm: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        anchorRect = anchorInOverlay
        confirmAction = onConfirm
        dismissAction = onDismiss
        actionLabel.text = label
        popCard.contentDescription = label
        isClickable = true
        visibility = View.VISIBLE
        if (width > 0 && height > 0) {
            measureAndLayoutCard(width, height)
        } else {
            val host = parent as? View
            if (host != null && host.width > 0 && host.height > 0) {
                layout(0, 0, host.width, host.height)
                measureAndLayoutCard(host.width, host.height)
            }
        }
        requestLayout()
        invalidate()
    }

    fun dismiss() {
        anchorRect = null
        confirmAction = null
        dismissAction = null
        isClickable = false
        if (visibility != View.INVISIBLE) {
            visibility = View.INVISIBLE
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val exactH = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val h = if (exactH) MeasureSpec.getSize(heightMeasureSpec) else 0
        if (visibility == View.VISIBLE) {
            measureCard(w)
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (visibility != View.VISIBLE || anchorRect == null) return
        layoutCard(r - l, b - t)
    }

    private fun measureCard(overlayW: Int) {
        val edgeMargin = dp(FeelDimens.CANDIDATE_DELETE_POP_EDGE_MARGIN_DP)
        val maxCardW = (overlayW - edgeMargin * 2).coerceAtLeast(0)
        val cardH = dp(FeelDimens.CANDIDATE_DELETE_POP_HEIGHT_DP)
        popCard.measure(
            MeasureSpec.makeMeasureSpec(maxCardW, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(cardH, MeasureSpec.EXACTLY),
        )
    }

    private fun layoutCard(overlayW: Int, overlayH: Int) {
        val anchor = anchorRect ?: return
        val cardW = popCard.measuredWidth
        val cardH = popCard.measuredHeight
        val edgeMargin = dp(FeelDimens.CANDIDATE_DELETE_POP_EDGE_MARGIN_DP)
        val offsetY = dp(FeelDimens.CANDIDATE_DELETE_POP_OFFSET_Y_DP)

        val maxLeft = (overlayW - cardW - edgeMargin).coerceAtLeast(edgeMargin)
        val left = (anchor.centerX - cardW * 0.5f).toInt().coerceIn(edgeMargin, maxLeft)
        val desiredTop = anchor.bottom.toInt() + offsetY
        val maxTop = (overlayH - cardH - edgeMargin).coerceAtLeast(edgeMargin)
        val top = desiredTop.coerceIn(edgeMargin, maxTop)

        popCard.layout(left, top, left + cardW, top + cardH)
    }

    private fun measureAndLayoutCard(overlayW: Int, overlayH: Int) {
        measureCard(overlayW)
        layoutCard(overlayW, overlayH)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        dismiss()
    }

    private fun pressableCardBackground(): StateListDrawable {
        val radius = dpf(FeelDimens.CANDIDATE_DELETE_POP_RADIUS_DP)
        val strokePx = dp(FeelDimens.LONG_PRESS_BORDER_WIDTH_DP).coerceAtLeast(1)
        val borderColor = if (palette.accentBorder != 0) palette.accentBorder else palette.keyBorder
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(palette.popupBg)
            setStroke(strokePx, borderColor)
        }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(palette.keyPressed)
            setStroke(strokePx, borderColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    companion object {
        /** Computes [target]'s bounding rect in [ancestor]'s coordinate space (works in layoutlib too). */
        fun anchorRelativeTo(target: View, ancestor: View): KeyRect {
            var x = 0f
            var y = 0f
            var cur: View? = target
            while (cur != null && cur !== ancestor) {
                x += cur.left - cur.scrollX
                y += cur.top - cur.scrollY
                cur = cur.parent as? View
            }
            return KeyRect(
                left = x,
                top = y,
                right = x + target.width,
                bottom = y + target.height,
            )
        }
    }
}
