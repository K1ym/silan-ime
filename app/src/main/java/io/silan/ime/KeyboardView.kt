package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    private val palette: Palette,
    private val feedback: FeedbackController? = null,
    private val perf: PerfTracker = PerfTracker(enabled = false),
    private val onKey: (String) -> Unit = {},
    private val onMoveCursor: (Int) -> Unit = {},
    private val onClearSwipe: () -> Unit = {},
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
    var layoutSpec: KeyboardLayoutSpec = resolveKeyboardLayoutSpec(0, isLandscape = false)
        set(value) {
            if (field == value) return
            field = value
            applyMetrics()
            layoutKeys()
            requestLayout()
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val selfLoc = IntArray(2)
    private val overlayLoc = IntArray(2)

    private var rowH = dp(FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP)
    private var gapX = dp(FeelDimens.PHONE_PORTRAIT_GAP_X_DP)
    private var gapY = dp(FeelDimens.PHONE_PORTRAIT_GAP_Y_DP)
    private var padX = dp(FeelDimens.PHONE_PORTRAIT_PAD_X_DP)
    private var padY = dp(FeelDimens.PHONE_PORTRAIT_PAD_Y_DP)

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
    private var downX = 0f
    private var downY = 0f

    private var inLongPressPopup = false

    private var inSpaceCursorDrag = false
    private var spaceOriginX = 0f
    private var spaceLastX = 0f
    private var spaceAccumDx = 0f
    private var spaceLastDir = 0

    private var delRepeated = false
    private var delSwipeCleared = false

    private val repeater = Handler(Looper.getMainLooper())
    private val repeatDelete = object : Runnable {
        override fun run() {
            if (activePlaced?.key?.code != "del" || delSwipeCleared) return
            delRepeated = true
            perf.markKeyStart()
            feedback?.play(this@KeyboardView, KeyFeedbackKind.DELETE)
            onKey("del")
            repeater.postDelayed(this, FeelDimens.DEL_REPEAT_INTERVAL_MS)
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
            feedback?.play(this@KeyboardView, KeyFeedbackKind.LONG_PRESS)
        }
    }

    init {
        isHapticFeedbackEnabled = true
    }

    private fun applyMetrics() {
        rowH = dp(layoutSpec.rowHeightDp)
        gapX = dp(layoutSpec.gapXDp)
        gapY = dp(layoutSpec.gapYDp)
        padX = dp(layoutSpec.padXDp)
        padY = dp(layoutSpec.padYDp)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val availW = MeasureSpec.getSize(widthSpec)
        val maxW = layoutSpec.maxWidthDp?.let { dp(it).toInt() } ?: availW
        val measuredW = if (availW > 0) minOf(availW, maxW) else maxW
        val height = padY + rowH * 4 + gapY * 3 + padY
        setMeasuredDimension(measuredW, height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutKeys()

    private fun layoutKeys() {
        placed = layoutKeyRows(
            rows = rows,
            width = width.toFloat(),
            rowHeight = rowH,
            gapX = gapX,
            gapY = gapY,
            padX = padX,
            padTop = padY,
        )
    }

    private fun hitTestConfig(): HitTestConfig = HitTestConfig(
        keyboardLeft = padX,
        keyboardRight = (width - padX).coerceAtLeast(padX),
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
                    val label = if (k.code == "space" && inSpaceCursorDrag) "◀  ▶" else labelOf(k)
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

    private fun press(target: PlacedKey, pointerId: Int, x: Float, y: Float) {
        activePlaced = target
        activePointerId = pointerId
        downX = x
        downY = y
        inLongPressPopup = false
        inSpaceCursorDrag = false
        spaceAccumDx = 0f
        spaceLastDir = 0
        delRepeated = false
        delSwipeCleared = false
        updatePreview(target)
        scheduleLongPress(target)
        feedback?.play(this, feedbackKindForKey(target.key.code))
        if (target.key.code == "del") {
            repeater.postDelayed(repeatDelete, FeelDimens.DEL_REPEAT_INITIAL_DELAY_MS)
        }
    }

    private fun handleSpaceMove(x: Float, y: Float, cfg: HitTestConfig) {
        if (!inSpaceCursorDrag) {
            val dx = x - downX
            val dy = y - downY
            if (abs(dx) >= dp(FeelDimens.SPACE_SWIPE_SLOP_DP) && abs(dx) >= abs(dy)) {
                inSpaceCursorDrag = true
                spaceOriginX = x
                spaceLastX = x
                spaceAccumDx = 0f
                spaceLastDir = if (dx > 0f) 1 else -1
                onMoveCursor(spaceLastDir)
                feedback?.play(this, KeyFeedbackKind.CURSOR_STEP)
                return
            }
            // Only leave spacebar if moving clearly upward onto another key; horizontal drag stays on spacebar.
            if (dy < -dp(FeelDimens.SPACE_SWIPE_SLOP_DP) && abs(dy) > abs(dx)) {
                val moved = resolveMovedKey(placed, activePlaced, x, y, cfg, dp(FeelDimens.HIT_MOVE_HYSTERESIS_DP))
                if (moved != null && moved !== activePlaced) {
                    activePlaced = moved
                    downX = x
                    downY = y
                    updatePreview(moved)
                    scheduleLongPress(moved)
                }
            }
            return
        }

        val deltaX = x - spaceLastX
        spaceLastX = x
        if (deltaX == 0f) return

        val dir = if (deltaX > 0f) 1 else -1
        if (spaceLastDir != 0 && dir != spaceLastDir) {
            // Reversing direction resets speed tier back to fine positioning.
            spaceOriginX = x
            spaceAccumDx = 0f
            spaceLastDir = dir
        }

        spaceAccumDx += deltaX
        val distFromOrigin = abs(x - spaceOriginX)
        val stepPx = when {
            distFromOrigin >= dp(FeelDimens.SPACE_CURSOR_TIER3_DIST_DP) -> dp(FeelDimens.SPACE_CURSOR_STEP_FAR_DP)
            distFromOrigin >= dp(FeelDimens.SPACE_CURSOR_TIER2_DIST_DP) -> dp(FeelDimens.SPACE_CURSOR_STEP_MID_DP)
            else -> dp(FeelDimens.SPACE_CURSOR_STEP_NEAR_DP)
        }
        while (abs(spaceAccumDx) >= stepPx) {
            val stepDir = if (spaceAccumDx > 0f) 1 else -1
            spaceAccumDx -= stepDir * stepPx
            onMoveCursor(stepDir)
            feedback?.play(this, KeyFeedbackKind.CURSOR_STEP)
        }
    }

    private fun handleDeleteMove(x: Float, y: Float) {
        if (delRepeated || delSwipeCleared) return
        val dx = x - downX
        val dy = y - downY
        if (dx <= -dp(FeelDimens.DEL_SWIPE_MIN_LEFT_DP) &&
            dy <= -dp(FeelDimens.DEL_SWIPE_MIN_UP_DP) &&
            hypot(dx, dy) >= dp(FeelDimens.DEL_SWIPE_THRESHOLD_DP)
        ) {
            delSwipeCleared = true
            repeater.removeCallbacks(repeatDelete)
            activePlaced = null
            feedback?.play(this, KeyFeedbackKind.CLEAR_SWIPE)
            onClearSwipe()
        }
    }

    private fun resetGestureState() {
        inLongPressPopup = false
        inSpaceCursorDrag = false
        spaceAccumDx = 0f
        spaceLastDir = 0
        delRepeated = false
        delSwipeCleared = false
    }

    private fun commitActive(hidePreview: Boolean = true, eventStartNs: Long = 0L) {
        repeater.removeCallbacks(repeatDelete)
        repeater.removeCallbacks(triggerLongPress)
        if (inLongPressPopup) {
            val selected = popupOverlay?.currentLongPressSelection()
            resetGestureState()
            activePlaced = null
            activePointerId = MotionEvent.INVALID_POINTER_ID
            popupOverlay?.clearAll()
            if (selected != null) {
                perf.markKeyStart(eventStartNs)
                onKey(selected)
            }
            return
        }
        if (inSpaceCursorDrag || delSwipeCleared) {
            resetGestureState()
            activePlaced = null
            activePointerId = MotionEvent.INVALID_POINTER_ID
            popupOverlay?.clearAll()
            return
        }
        val key = activePlaced?.key
        val shouldSkipDel = key?.code == "del" && delRepeated
        resetGestureState()
        activePlaced = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (hidePreview) popupOverlay?.hideKeyPreviewDelayed()
        if (key != null && !shouldSkipDel) {
            perf.markKeyStart(eventStartNs)
            onKey(key.code)
        }
    }

    private fun cancelActive() {
        repeater.removeCallbacks(repeatDelete)
        repeater.removeCallbacks(triggerLongPress)
        resetGestureState()
        activePlaced = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        popupOverlay?.clearAll()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val touchStartNs = perf.nowIfEnabled()
        val cfg = hitTestConfig()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (inLongPressPopup || inSpaceCursorDrag) return true
                val i = e.actionIndex
                val x = e.getX(i)
                val y = e.getY(i)
                val target = hitTestKey(placed, x, y, cfg)
                if (target != null) {
                    // Rolling input: commit the previous finger's key before starting the new one so
                    // rapid two-finger alternating typing preserves exact press order and never drops keys.
                    if (activePlaced != null || delSwipeCleared) {
                        commitActive(hidePreview = false, eventStartNs = touchStartNs)
                    }
                    // Re-resolve if committing the previous key switched layouts (e.g., sym/lang).
                    val resolved = hitTestKey(placed, x, y, hitTestConfig()) ?: target
                    press(resolved, e.getPointerId(i), x, y)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    val i = e.findPointerIndex(activePointerId)
                    if (i >= 0) {
                        val x = e.getX(i)
                        val y = e.getY(i)
                        when {
                            inLongPressPopup -> {
                                val changed = popupOverlay?.updateLongPressSelection(x + overlayOffsetX()) ?: false
                                if (changed) feedback?.play(this, KeyFeedbackKind.LONG_PRESS_TICK)
                            }
                            activePlaced?.key?.code == "space" || inSpaceCursorDrag -> handleSpaceMove(x, y, cfg)
                            activePlaced?.key?.code == "del" || delSwipeCleared -> handleDeleteMove(x, y)
                            else -> {
                                val moved = resolveMovedKey(
                                    placed = placed,
                                    current = activePlaced,
                                    x = x,
                                    y = y,
                                    config = cfg,
                                    hysteresis = dp(FeelDimens.HIT_MOVE_HYSTERESIS_DP),
                                )
                                if (moved != null && moved !== activePlaced) {
                                    activePlaced = moved
                                    downX = x
                                    downY = y
                                    updatePreview(moved)
                                    scheduleLongPress(moved)
                                }
                            }
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) == activePointerId) {
                    commitActive(eventStartNs = touchStartNs)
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

    internal fun placedKeyForTest(code: String): PlacedKey? = placed.firstOrNull { it.key.code == code }

    internal fun setPressedKeyForTest(code: String?) {
        activePlaced = code?.let(::placedKeyForTest)
        invalidate()
    }
}
