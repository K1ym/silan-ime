package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The strip above the keys: the Silan mark when idle, candidates while composing. */
@SuppressLint("ViewConstructor")
class CandidateBar(
    context: Context,
    private val palette: Palette,
    private val onPick: (Int) -> Unit,
    private val onNextPage: () -> Unit,
    onMark: () -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    var maxWidthDp: Float? = null
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = maxWidthDp?.let { (it * density).toInt() }
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val adjustedWidthSpec = if (cap != null && (mode == MeasureSpec.EXACTLY || mode == MeasureSpec.AT_MOST) && avail > cap) {
            MeasureSpec.makeMeasureSpec(cap, MeasureSpec.EXACTLY)
        } else {
            widthMeasureSpec
        }
        super.onMeasure(adjustedWidthSpec, heightMeasureSpec)
    }

    private val idle = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(8), 0)
    }
    private val status = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(palette.ink2)
        setPadding(dp(8), 0, 0, 0)
    }
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(list)
        visibility = View.GONE
    }

    init {
        val mark = ImageView(context).apply {
            setImageResource(R.drawable.silan_mark)
            contentDescription = "Silan"
            setPadding(dp(3), dp(3), dp(3), dp(3))
            setOnClickListener { onMark() }
        }
        idle.addView(mark, LinearLayout.LayoutParams(dp(32), dp(32)))
        idle.addView(status)
        addView(idle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(scroller, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setStatus(message: String) {
        status.text = message
    }

    fun show(candidates: Array<String>, hasMore: Boolean) {
        val composing = candidates.isNotEmpty()
        idle.visibility = if (composing) View.GONE else View.VISIBLE
        scroller.visibility = if (composing) View.VISIBLE else View.GONE
        list.removeAllViews()
        candidates.forEachIndexed { i, word -> list.addView(item(word, if (i == 0) palette.accent else palette.ink) { onPick(i) }) }
        if (hasMore) list.addView(item("›", palette.ink2, onNextPage))
        scroller.scrollTo(0, 0)
    }

    private fun item(label: String, color: Int, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        setTextColor(color)
        gravity = Gravity.CENTER
        minWidth = dp(40)
        setPadding(dp(12), 0, dp(12), 0)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT)
        setOnClickListener { onClick() }
    }
}
