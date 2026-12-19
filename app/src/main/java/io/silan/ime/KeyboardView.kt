package io.silan.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import io.silan.ime.telemetry.TelemetryRuntime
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
            if (field == value) return
            field = value
            layoutKeys()
            invalidate()
        }
    var layoutRecomputeCountForTest: Int = 0
        private set
    var upperCaseLabels = false
    var zhMode = true
    var shiftState: ShiftState = ShiftState.OFF
    var capsOn: Boolean
        get() = shiftState != ShiftState.OFF
        set(value) {
            shiftState = if (value) ShiftState.ONE_SHOT else ShiftState.OFF
        }
    var numpadMode = false
    var returnActive = false
    var showKeyHints: Boolean = palette.style.defaultShowKeyHints
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var inputBlocked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                cancelActive()
                invalidate()
            }
        }
    var popupOverlay: KeyPopupOverlay? = null
    var layoutSpec: KeyboardLayoutSpec = resolveKeyboardLayoutSpec(0, isLandscape = false)
        set(value) {
            if (field == value) return
            val sizeChanged = field.maxWidthDp != value.maxWidthDp ||
                field.rowHeightDp != value.rowHeightDp ||
                field.gapYDp != value.gapYDp ||
                field.padTopDp != value.padTopDp ||
                field.padBottomDp != value.padBottomDp
            field = value
            if (activePlaced != null || activePointerId != MotionEvent.INVALID_POINTER_ID) {
                cancelActive()
            }
            applyMetrics()
            layoutKeys()
            if (sizeChanged) requestLayout()
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = v * density * resources.configuration.fontScale.coerceIn(0.85f, 1.15f)
    private val selfLoc = IntArray(2)
    private val overlayLoc = IntArray(2)

    private var rowH = dp(FeelDimens.PHONE_PORTRAIT_ROW_HEIGHT_DP)
    private var gapX = dp(FeelDimens.PHONE_PORTRAIT_GAP_X_DP)
    private var gapY = dp(FeelDimens.PHONE_PORTRAIT_GAP_Y_DP)
    private var padX = dp(FeelDimens.PHONE_PORTRAIT_PAD_X_DP)
    private var padTop = dp(FeelDimens.PHONE_PORTRAIT_PAD_TOP_DP)
    private var padBottom = dp(FeelDimens.PHONE_PORTRAIT_PAD_BOTTOM_DP)

    private var placed: List<PlacedKey> = emptyList()
    private var splitGeom: SplitGeometry? = null
    private val rowTops = FloatArray(4)
    private val rowKeyShaders = arrayOfNulls<LinearGradient>(4)
    private val rowFnShaders = arrayOfNulls<LinearGradient>(4)
    private var activeReturnShader: LinearGradient? = null
    private var cachedRowCount = 0
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val glyphBounds = Rect()
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        color = palette.hintInk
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
        padTop = dp(layoutSpec.padTopDp)
        padBottom = dp(layoutSpec.padBottomDp)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val availW = MeasureSpec.getSize(widthSpec)
        val maxW = layoutSpec.maxWidthDp?.let { dp(it).toInt() } ?: availW
        val measuredW = if (availW > 0) minOf(availW, maxW) else maxW
        val height = padTop + rowH * 4 + gapY * 3 + padBottom
        setMeasuredDimension(measuredW, height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutKeys()

    private fun splitLayoutParams(): SplitLayoutParams? = layoutSpec.split?.let {
        SplitLayoutParams(
            maxHalfWidth = dp(it.maxHalfWidthDp),
            minCenterGap = dp(it.minCenterGapDp),
            baseUnits = it.baseUnits,
            sideMargin = dp(it.sideMarginDp),
        )
    }

    private fun layoutKeys() {
        val splitParams = splitLayoutParams()
        splitGeom = splitParams?.let { computeSplitGeometry(width.toFloat(), padX, it) }
        placed = layoutKeyRows(
            rows = rows,
            width = width.toFloat(),
            rowHeight = rowH,
            gapX = gapX,
            gapY = gapY,
            padX = padX,
            padTop = padTop,
            split = splitParams,
        )
        rebuildGlassShaders()
        if (width > 0 && rows.isNotEmpty()) {
            layoutRecomputeCountForTest++
            TelemetryRuntime.storeIfInitialized()?.recordLayoutRecompute()
        }
    }

    private fun rebuildGlassShaders() {
        cachedRowCount = 0
        activeReturnShader = null
        for (i in rowKeyShaders.indices) {
            rowKeyShaders[i] = null
            rowFnShaders[i] = null
        }
        if (!palette.style.isLiquidGlass || placed.isEmpty()) return
        for (p in placed) {
            val k = p.key
            if (k.code == "none") continue
            val rect = p.rect
            if (k.code == "ret" && activeReturnShader == null) {
                activeReturnShader = LinearGradient(
                    0f,
                    rect.top,
                    0f,
                    rect.bottom,
                    palette.btnGradTop,
                    palette.btnGradBottom,
                    Shader.TileMode.CLAMP,
                )
            }
            var idx = -1
            for (i in 0 until cachedRowCount) {
                if (rowTops[i] == rect.top) {
                    idx = i
                    break
                }
            }
            if (idx < 0 && cachedRowCount < rowTops.size) {
                idx = cachedRowCount++
                rowTops[idx] = rect.top
                rowKeyShaders[idx] = LinearGradient(
                    0f,
                    rect.top,
                    0f,
                    rect.bottom,
                    palette.key,
                    palette.keyGradBottom,
                    Shader.TileMode.CLAMP,
                )
                rowFnShaders[idx] = LinearGradient(
                    0f,
                    rect.top,
                    0f,
                    rect.bottom,
                    palette.fn,
                    palette.fnGradBottom,
                    Shader.TileMode.CLAMP,
                )
            }
        }
    }

    private fun rowShaderIndex(top: Float): Int {
        for (i in 0 until cachedRowCount) {
            if (rowTops[i] == top) return i
        }
        return -1
    }

    private fun hitTestConfig(): HitTestConfig {
        val geom = splitGeom
        val innerTol = layoutSpec.split?.let { dp(it.innerEdgeToleranceDp) } ?: 0f
        return HitTestConfig(
            keyboardLeft = geom?.leftStart ?: padX,
            keyboardRight = geom?.rightEnd ?: (width - padX).coerceAtLeast(padX),
            maxVerticalGapReach = gapY,
            bottomRowTopAllowance = dp(FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP),
            topEdgeTolerance = dp(FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP),
            bottomEdgeTolerance = dp(FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP),
            outerHorizontalTolerance = dp(FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP),
            splitCenterGapLeft = geom?.leftEnd,
            splitCenterGapRight = geom?.rightStart,
            splitInnerTolerance = innerTol,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val skinStyle = palette.style
        val isLiquidGlass = skinStyle.isLiquidGlass
        val r = dp(skinStyle.keyCornerRadiusDp)
        val borderW = dp(skinStyle.keyBorderWidthDp)
        val shadowRadius = dp(skinStyle.keyShadowRadiusDp)
        val shadowDy = dp(skinStyle.keyShadowOffsetYDp)
        val highlightW = (0.9f * density).coerceAtLeast(1f)
        val pressedKey = activePlaced?.key

        hintPaint.typeface = ImeTypefaces.regular
        hintPaint.textSize = dp(FeelDimens.HINT_TEXT_SIZE_DP)
        hintPaint.color = palette.hintInk
        val hintTopInset = dp(FeelDimens.HINT_MARGIN_TOP_DP) - hintPaint.fontMetrics.ascent
        val hintEndInset = dp(FeelDimens.HINT_MARGIN_END_DP)

        var shadowActive = false
        for (p in placed) {
            val k = p.key
            if (k.code == "none") continue

            val rect = p.rect
            val isReturnOn = k.code == "ret" && returnActive
            val isPressed = k === pressedKey
            val bg = when {
                isReturnOn -> palette.btn
                isPressed -> if (k.fn) palette.fnPressed else palette.keyPressed
                k.fn -> palette.fn
                else -> palette.key
            }

            val drawShadow = (!isReturnOn || isLiquidGlass) && !isPressed && (!k.fn || skinStyle.fnHasShadow) &&
                palette.keyShadow != 0 && shadowRadius > 0f
            if (drawShadow != shadowActive) {
                if (drawShadow) {
                    fill.setShadowLayer(shadowRadius, 0f, shadowDy, palette.keyShadow)
                } else {
                    fill.clearShadowLayer()
                }
                shadowActive = drawShadow
            }
            val glassShader = if (isLiquidGlass && !isPressed) {
                when {
                    isReturnOn -> activeReturnShader
                    else -> {
                        val rowIdx = rowShaderIndex(rect.top)
                        if (rowIdx >= 0) {
                            if (k.fn) rowFnShaders[rowIdx] else rowKeyShaders[rowIdx]
                        } else {
                            null
                        }
                    }
                }
            } else {
                null
            }
            fill.shader = glassShader
            fill.color = if (glassShader != null) Color.WHITE else bg
            canvas.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, r, r, fill)
            if (glassShader != null) {
                fill.shader = null
            }

            val borderColor = when {
                isReturnOn -> if (isLiquidGlass) 0x45FFFFFF else palette.btn
                k.fn -> palette.fnBorder
                else -> palette.keyBorder
            }
            if (borderColor != 0 && borderW > 0f) {
                val inset = borderW * 0.5f
                val br = (r - inset).coerceAtLeast(0f)
                keyBorder.color = borderColor
                keyBorder.strokeWidth = borderW
                canvas.drawRoundRect(
                    rect.left + inset,
                    rect.top + inset,
                    rect.right - inset,
                    rect.bottom - inset,
                    br,
                    br,
                    keyBorder,
                )
            }
            if (isLiquidGlass && !isPressed) {
                val glintColor = if (isReturnOn) 0x55FFFFFF else palette.keyTopHighlight
                if (glintColor != 0) {
                    val insetX = r * 0.72f
                    if (rect.right - rect.left > insetX * 2f) {
                        val glintY = rect.top + borderW + highlightW * 0.5f
                        highlightPaint.color = glintColor
                        highlightPaint.strokeWidth = highlightW
                        canvas.drawLine(rect.left + insetX, glintY, rect.right - insetX, glintY, highlightPaint)
                    }
                }
            }

            when (k.code) {
                "shift" -> {
                    if (shadowActive) {
                        fill.clearShadowLayer()
                        shadowActive = false
                    }
                    drawShiftIcon(canvas, rect)
                }
                "del" -> drawIcon(canvas, rect, palette.fnInk, deletePath, filled = false)
                "space" -> {
                    if (shadowActive) {
                        fill.clearShadowLayer()
                        shadowActive = false
                    }
                    drawSpaceKey(canvas, rect, isActive = isPressed)
                }
                else -> {
                    val label = labelOf(k)
                    val isReturn = k.code == "ret"
                    val isFnText = k.fn || isReturn
                    val isNumpadDigit = numpadMode && !k.fn && label.length == 1 && label[0] in '0'..'9'
                    text.typeface = if (isFnText) ImeTypefaces.medium else ImeTypefaces.regular
                    text.textSize = sp(
                        when {
                            isReturn -> FeelDimens.KEY_RETURN_TEXT_SIZE_SP
                            isNumpadDigit -> FeelDimens.KEY_NUMPAD_DIGIT_TEXT_SIZE_SP
                            k.fn || label.length > 1 -> FeelDimens.KEY_FN_TEXT_SIZE_SP
                            else -> FeelDimens.KEY_LETTER_TEXT_SIZE_SP
                        },
                    )
                    text.color = when {
                        isReturnOn -> palette.btnInk
                        isFnText -> palette.fnInk
                        else -> palette.ink
                    }
                    val fm = text.fontMetrics
                    val baseline = rect.centerY - (fm.ascent + fm.descent) * 0.5f
                    if (label.length == 1 && label[0] in FULLWIDTH_PUNCTUATION) {
                        text.textAlign = Paint.Align.LEFT
                        text.getTextBounds(label, 0, 1, glyphBounds)
                        canvas.drawText(label, rect.centerX - glyphBounds.exactCenterX(), baseline, text)
                        text.textAlign = Paint.Align.CENTER
                    } else {
                        canvas.drawText(label, rect.centerX, baseline, text)
                    }

                    if (showKeyHints) {
                        val hint = LongPressMap.hintFor(k.code, zhMode)
                        if (hint != null) {
                            canvas.drawText(hint, rect.right - hintEndInset, rect.top + hintTopInset, hintPaint)
                        }
                    }
                }
            }
        }
        if (shadowActive) {
            fill.clearShadowLayer()
        }
    }

    private fun drawSpaceKey(canvas: Canvas, rect: KeyRect, isActive: Boolean) {
        if (inSpaceCursorDrag && isActive) {
            text.typeface = ImeTypefaces.medium
            text.textSize = sp(FeelDimens.KEY_FN_TEXT_SIZE_SP)
            text.color = palette.hintInk
            val fm = text.fontMetrics
            canvas.drawText("◀  ▶", rect.centerX, rect.centerY - (fm.ascent + fm.descent) * 0.5f, text)
            return
        }
        val dashW = dp(FeelDimens.SPACE_DASH_WIDTH_DP)
        val dashH = dp(FeelDimens.SPACE_DASH_HEIGHT_DP)
        val dashR = dp(FeelDimens.SPACE_DASH_RADIUS_DP)
        val left = rect.centerX - dashW * 0.5f
        val top = rect.centerY - dashH * 0.5f
        fill.clearShadowLayer()
        fill.color = palette.spaceDash
        canvas.drawRoundRect(left, top, left + dashW, top + dashH, dashR, dashR, fill)
    }

    private fun labelOf(k: Key): String {
        if (k.label.length != 1 || k.label[0] !in 'a'..'z') return k.label
        return if (upperCaseLabels || capsOn) k.label.uppercase() else k.label
    }

    // Icons drawn in a 24-unit box, matching the reference board SVGs.
    private val shiftPath = Path().apply {
        moveTo(12f, 4.5f); lineTo(19.5f, 12f); lineTo(15.2f, 12f); lineTo(15.2f, 19f)
        lineTo(8.8f, 19f); lineTo(8.8f, 12f); lineTo(4.5f, 12f); close()
    }
    private val shiftLockedArrowPath = Path().apply {
        moveTo(12f, 3f); lineTo(19.5f, 10.5f); lineTo(15.2f, 10.5f); lineTo(15.2f, 16.5f)
        lineTo(8.8f, 16.5f); lineTo(8.8f, 10.5f); lineTo(4.5f, 10.5f); close()
    }
    private val deletePath = Path().apply {
        moveTo(9f, 5.5f); lineTo(20f, 5.5f); lineTo(20f, 18.5f); lineTo(9f, 18.5f); lineTo(3.5f, 12f); close()
        moveTo(12.5f, 9.5f); lineTo(17f, 14.5f); moveTo(17f, 9.5f); lineTo(12.5f, 14.5f)
    }

    private fun drawShiftIcon(canvas: Canvas, rect: KeyRect) {
        when (shiftState) {
            ShiftState.OFF -> drawIcon(canvas, rect, palette.fnInk, shiftPath, filled = false)
            ShiftState.ONE_SHOT -> drawIcon(canvas, rect, palette.ink, shiftPath, filled = true)
            ShiftState.CAPS_LOCK -> {
                val size = dp(FeelDimens.KEY_ICON_SIZE_DP)
                canvas.save()
                canvas.translate(rect.centerX - size / 2, rect.centerY - size / 2)
                canvas.scale(size / 24f, size / 24f)
                stroke.color = palette.ink
                stroke.strokeWidth = FeelDimens.KEY_ICON_STROKE_WIDTH
                stroke.style = Paint.Style.FILL_AND_STROKE
                canvas.drawPath(shiftLockedArrowPath, stroke)
                fill.clearShadowLayer()
                fill.color = palette.ink
                canvas.drawRoundRect(6.5f, 19.6f, 17.5f, 21.8f, 1.1f, 1.1f, fill)
                canvas.restore()
            }
        }
    }

    private fun drawIcon(canvas: Canvas, rect: KeyRect, color: Int, path: Path, filled: Boolean) {
        val size = dp(FeelDimens.KEY_ICON_SIZE_DP)
        canvas.save()
        canvas.translate(rect.centerX - size / 2, rect.centerY - size / 2)
        canvas.scale(size / 24f, size / 24f)
        stroke.color = color
        stroke.strokeWidth = FeelDimens.KEY_ICON_STROKE_WIDTH
        stroke.style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        canvas.drawPath(path, stroke)
        canvas.restore()
    }

    private fun shouldShowPreview(k: Key): Boolean =
        !numpadMode && !k.fn && k.code != "space" && k.code != "lang" && k.code != "none" && labelOf(k).length == 1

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
        if (inputBlocked) {
            if (activePlaced != null || activePointerId != MotionEvent.INVALID_POINTER_ID) {
                cancelActive()
                invalidate()
            }
            return true
        }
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

    private companion object {
        const val FULLWIDTH_PUNCTUATION = "。，、？！“”‘’（）：；【】《》「」『』"
    }
}
