package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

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
    var zhMode = true
    var capsOn = false
    var returnActive = false
    var popupOverlay: KeyPopupOverlay? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val selfLoc = IntArray(2)
    private val overlayLoc = IntArray(2)

    private val rowH = dp(44f)
    private val gapX = dp(6f)
    private val gapY = dp(10f)
    private val pad = dp(4f)

    private var placed: List<PlacedKey> = emptyList()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        color = palette.ink2
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private var activePlaced: PlacedKey? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var inLongPressPopup = false

    private val repeater = Handler(Looper.getMainLooper())
    private val repeatDelete = object : Runnable {
        override fun run() {
            onKey("del")
            repeater.postDelayed(this, 50)
        }
    }
    private val triggerLongPress = Runnable {
        val target = activePlaced ?: return@Runnable
        val options = LongPressMap.optionsFor(target.key.code, zhMode)
        if (options.isEmpty()) return@Runnable
        val anchor = toOverlayRect(target.rect) ?: return@Runnable
        val shown = popupOverlay?.showLongPressStrip(options, anchor) ?: false
        if (shown) {
            inLongPressPopup = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val height = pad + rowH * 4 + gapY * 3 + pad
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutKeys()

    private fun layoutKeys() {
        placed = layoutKeyRows(
            rows = rows,
            width = width.toFloat(),
            rowHeight = rowH,
            gapX = gapX,
            gapY = gapY,
            padX = pad,
            padTop = pad,
        )
    }

    private fun hitTestConfig(): HitTestConfig = HitTestConfig(
        keyboardLeft = pad,
        keyboardRight = (width - pad).coerceAtLeast(pad),
        maxVerticalGapReach = gapY,
        bottomRowTopAllowance = dp(FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP),
        topEdgeTolerance = dp(FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP),
        bottomEdgeTolerance = dp(FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP),
        outerHorizontalTolerance = dp(FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP),
    )

    override fun onDraw(canvas: Canvas) {
        val r = dp(6f)
        val pressedKey = activePlaced?.key
        hintPaint.textSize = dp(FeelDimens.HINT_TEXT_SIZE_DP)
        hintPaint.color = palette.ink2
        val hintTopInset = dp(FeelDimens.HINT_MARGIN_TOP_DP) - hintPaint.fontMetrics.ascent
        val hintEndInset = dp(FeelDimens.HINT_MARGIN_END_DP)

        for (p in placed) {
            val rect = p.rect
            val k = p.key
            val isReturnOn = k.code == "ret" && returnActive
            val bg = when {
                isReturnOn -> palette.btn
                k === pressedKey -> if (k.fn) palette.key else palette.fn
                k.fn -> palette.fn
                else -> palette.key
            }
            fill.color = palette.shadow
            canvas.drawRoundRect(rect.left, rect.top + dp(1f), rect.right, rect.bottom + dp(1f), r, r, fill)
            fill.color = bg
            canvas.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, r, r, fill)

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
                    canvas.drawText(label, rect.centerX, rect.centerY - (fm.ascent + fm.descent) / 2, text)

                    val hint = LongPressMap.hintFor(k.code, zhMode)
                    if (hint != null) {
                        canvas.drawText(hint, rect.right - hintEndInset, rect.top + hintTopInset, hintPaint)
                    }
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

    private fun drawIcon(canvas: Canvas, rect: KeyRect, color: Int, path: Path, filled: Boolean) {
        val size = dp(22f)
        canvas.save()
        canvas.translate(rect.centerX - size / 2, rect.centerY - size / 2)
        canvas.scale(size / 24f, size / 24f)
        stroke.color = color
        stroke.strokeWidth = 1.7f
        stroke.style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        canvas.drawPath(path, stroke)
        canvas.restore()
    }

    private fun shouldShowPreview(k: Key): Boolean =
        !k.fn && k.code != "space" && k.code != "lang" && k.code != "none" && labelOf(k).length == 1

    private fun overlayOffsetX(): Float {
        val overlay = popupOverlay ?: return 0f
        getLocationInWindow(selfLoc)
        overlay.getLocationInWindow(overlayLoc)
        return (selfLoc[0] - overlayLoc[0]).toFloat()
    }

    private fun toOverlayRect(rect: KeyRect): KeyRect? {
        val overlay = popupOverlay ?: return null
        getLocationInWindow(selfLoc)
        overlay.getLocationInWindow(overlayLoc)
        val dx = (selfLoc[0] - overlayLoc[0]).toFloat()
        val dy = (selfLoc[1] - overlayLoc[1]).toFloat()
        return KeyRect(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy)
    }

    private fun updatePreview(target: PlacedKey?) {
        val overlay = popupOverlay ?: return
        if (target == null || !shouldShowPreview(target.key)) {
            overlay.clearAll()
            return
        }
        val anchor = toOverlayRect(target.rect) ?: return
        overlay.showKeyPreview(labelOf(target.key), anchor)
    }

    private fun scheduleLongPress(target: PlacedKey) {
        repeater.removeCallbacks(triggerLongPress)
        if (LongPressMap.optionsFor(target.key.code, zhMode).isNotEmpty()) {
            repeater.postDelayed(triggerLongPress, FeelDimens.LONG_PRESS_TIMEOUT_MS)
        }
    }

    private fun press(target: PlacedKey, pointerId: Int) {
        activePlaced = target
        activePointerId = pointerId
        inLongPressPopup = false
        updatePreview(target)
        scheduleLongPress(target)
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (target.key.code == "del") {
            onKey("del")
            repeater.postDelayed(repeatDelete, 400)
        }
    }

    // Letters fire on release (or when a second finger presses a key in rolling input); delete fires on press and repeats.
    private fun commitActive(hidePreview: Boolean = true) {
        repeater.removeCallbacks(repeatDelete)
        repeater.removeCallbacks(triggerLongPress)
        if (inLongPressPopup) {
            val selected = popupOverlay?.currentLongPressSelection()
            inLongPressPopup = false
            activePlaced = null
            activePointerId = MotionEvent.INVALID_POINTER_ID
            popupOverlay?.clearAll()
            if (selected != null) onKey(selected)
            return
        }
        val key = activePlaced?.key
        activePlaced = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (hidePreview) popupOverlay?.hideKeyPreviewDelayed()
        if (key != null && key.code != "del") onKey(key.code)
    }

    private fun cancelActive() {
        repeater.removeCallbacks(repeatDelete)
        repeater.removeCallbacks(triggerLongPress)
        inLongPressPopup = false
        activePlaced = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        popupOverlay?.clearAll()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val cfg = hitTestConfig()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (inLongPressPopup) return true
                val i = e.actionIndex
                val target = hitTestKey(placed, e.getX(i), e.getY(i), cfg)
                if (target != null) {
                    // Rolling input: commit the previous finger's key before starting the new one so
                    // rapid two-finger alternating typing preserves exact press order and never drops keys.
                    if (activePlaced != null) commitActive(hidePreview = false)
                    // Re-resolve if committing the previous key switched layouts (e.g., sym/lang).
                    val resolved = hitTestKey(placed, e.getX(i), e.getY(i), hitTestConfig()) ?: target
                    press(resolved, e.getPointerId(i))
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    val i = e.findPointerIndex(activePointerId)
                    if (i >= 0) {
                        if (inLongPressPopup) {
                            val changed = popupOverlay?.updateLongPressSelection(e.getX(i) + overlayOffsetX()) ?: false
                            if (changed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        } else if (activePlaced?.key?.code != "del") {
                            val moved = resolveMovedKey(
                                placed = placed,
                                current = activePlaced,
                                x = e.getX(i),
                                y = e.getY(i),
                                config = cfg,
                                hysteresis = dp(FeelDimens.HIT_MOVE_HYSTERESIS_DP),
                            )
                            if (moved != null && moved !== activePlaced) {
                                activePlaced = moved
                                updatePreview(moved)
                                scheduleLongPress(moved)
                            }
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) == activePointerId) {
                    commitActive()
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelActive()
        }
        invalidate()
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelActive()
    }
}
