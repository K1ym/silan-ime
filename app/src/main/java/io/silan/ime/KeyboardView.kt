package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

data class Key(val code: String, val label: String = code, val weight: Float = 1f, val fn: Boolean = false)

/** A row either stretches edge to edge or is centered at the width of a ten-key row's keys. */
data class KeyRow(val keys: List<Key>, val stretch: Boolean = true)

object Layouts {
    private fun letters(s: String) = s.map { Key(it.toString()) }

    private fun bottom(symbolLabel: String, zh: Boolean, returnLabel: String) = KeyRow(
        listOf(
            Key("sym", symbolLabel, 1.35f, fn = true),
            Key("，", if (zh) "，" else ","),
            Key("space", "Silan 输入法", 4.2f),
            Key("lang", if (zh) "中" else "英"),
            Key("ret", returnLabel, 1.6f, fn = true),
        ),
    )

    fun letters(zh: Boolean, returnLabel: String) = listOf(
        KeyRow(letters("qwertyuiop")),
        KeyRow(letters("asdfghjkl"), stretch = false),
        KeyRow(listOf(Key("shift", "", 1.35f, fn = true)) + letters("zxcvbnm") + Key("del", "", 1.35f, fn = true)),
        bottom("123", zh, returnLabel),
    )

    fun symbols(zh: Boolean, returnLabel: String) = listOf(
        KeyRow(letters("1234567890")),
        KeyRow("-/:;()¥@“”".map { Key(it.toString()) }),
        KeyRow(
            listOf(Key("none", "", 1.35f, fn = true)) +
                (if (zh) "。，、？！." else ".,?!'\"").map { Key(it.toString()) } +
                Key("del", "", 1.35f, fn = true),
        ),
        bottom(if (zh) "拼音" else "ABC", zh, returnLabel),
    )
}

@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    private val palette: Palette,
    private val onKey: (String) -> Unit,
) : View(context) {
    var rows: List<KeyRow> = emptyList()
        set(value) {
            field = value
            layoutKeys()
            invalidate()
        }
    var upperCaseLabels = true
    var capsOn = false
    var returnActive = false

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val rowH = dp(44f)
    private val gapX = dp(6f)
    private val gapY = dp(10f)
    private val pad = dp(4f)

    private val placed = mutableListOf<Pair<RectF, Key>>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private var pressed: Key? = null
    private var pressedId = -1
    private val repeater = Handler(Looper.getMainLooper())
    private val repeatDelete = object : Runnable {
        override fun run() {
            onKey("del")
            repeater.postDelayed(this, 50)
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val height = pad + rowH * 4 + gapY * 3 + pad
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutKeys()

    private fun layoutKeys() {
        placed.clear()
        if (width == 0) return
        val avail = width - pad * 2
        val unit = (avail - gapX * 9) / 10
        var y = pad
        for (row in rows) {
            val total = row.keys.sumOf { it.weight.toDouble() }.toFloat()
            val gaps = gapX * (row.keys.size - 1)
            val scale = if (row.stretch) (avail - gaps) / total else unit
            var x = (width - (scale * total + gaps)) / 2
            for (k in row.keys) {
                val w = scale * k.weight
                placed += RectF(x, y, x + w, y + rowH) to k
                x += w + gapX
            }
            y += rowH + gapY
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = dp(6f)
        for ((rect, k) in placed) {
            val isReturnOn = k.code == "ret" && returnActive
            val bg = when {
                isReturnOn -> palette.btn
                k === pressed -> if (k.fn) palette.key else palette.fn
                k.fn -> palette.fn
                else -> palette.key
            }
            fill.color = palette.shadow
            canvas.drawRoundRect(rect.left, rect.top + dp(1f), rect.right, rect.bottom + dp(1f), r, r, fill)
            fill.color = bg
            canvas.drawRoundRect(rect, r, r, fill)

            val ink = if (isReturnOn) palette.btnInk else palette.ink
            when (k.code) {
                "shift" -> drawIcon(canvas, rect, ink, shiftPath, filled = capsOn)
                "del" -> drawIcon(canvas, rect, ink, deletePath, filled = false)
                else -> {
                    val label = labelOf(k)
                    val single = label.length == 1 && !k.fn
                    text.textSize = dp(if (single) 21f else if (k.code == "space") 13f else 15f)
                    text.color = if (k.code == "space") palette.ink2 else ink
                    val fm = text.fontMetrics
                    canvas.drawText(label, rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2, text)
                }
            }
        }
    }

    private fun labelOf(k: Key): String {
        if (k.label.length != 1 || k.label[0] !in 'a'..'z') return k.label
        return if (upperCaseLabels || capsOn) k.label.uppercase() else k.label
    }

    // Icons drawn in a 24-unit box, matching the prototype's SVGs.
    private val shiftPath = Path().apply {
        moveTo(12f, 4f); lineTo(20f, 12f); lineTo(15.5f, 12f); lineTo(15.5f, 19f)
        lineTo(8.5f, 19f); lineTo(8.5f, 12f); lineTo(4f, 12f); close()
    }
    private val deletePath = Path().apply {
        moveTo(9f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(9f, 19f); lineTo(3f, 12f); close()
        moveTo(12.5f, 9.5f); lineTo(17.5f, 14.5f); moveTo(17.5f, 9.5f); lineTo(12.5f, 14.5f)
    }

    private fun drawIcon(canvas: Canvas, rect: RectF, color: Int, path: Path, filled: Boolean) {
        val size = dp(22f)
        canvas.save()
        canvas.translate(rect.centerX() - size / 2, rect.centerY() - size / 2)
        canvas.scale(size / 24f, size / 24f)
        stroke.color = color
        stroke.strokeWidth = 1.7f
        stroke.style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        canvas.drawPath(path, stroke)
        canvas.restore()
    }

    private fun keyAt(x: Float, y: Float): Key? =
        placed.firstOrNull { (rect, _) ->
            x >= rect.left - gapX / 2 && x <= rect.right + gapX / 2 && y >= rect.top - gapY / 2 && y <= rect.bottom + gapY / 2
        }?.second?.takeIf { it.code != "none" }

    private fun press(key: Key?, id: Int) {
        pressed = key
        pressedId = id
        if (key == null) return
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (key.code == "del") {
            onKey("del")
            repeater.postDelayed(repeatDelete, 400)
        }
    }

    // Letters fire on release so a finger can slide to the right key; delete fires on press and repeats.
    private fun release() {
        repeater.removeCallbacks(repeatDelete)
        val key = pressed
        pressed = null
        pressedId = -1
        if (key != null && key.code != "del") onKey(key.code)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (pressed != null) release() // rolling input: a new finger commits the previous key
                val i = e.actionIndex
                press(keyAt(e.getX(i), e.getY(i)), e.getPointerId(i))
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pressedId)
                if (i >= 0 && pressed?.code != "del") {
                    val k = keyAt(e.getX(i), e.getY(i))
                    if (k != null && k !== pressed) pressed = k
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) == pressedId) release()
            }
            MotionEvent.ACTION_CANCEL -> {
                repeater.removeCallbacks(repeatDelete)
                pressed = null
                pressedId = -1
            }
        }
        invalidate()
        return true
    }
}
