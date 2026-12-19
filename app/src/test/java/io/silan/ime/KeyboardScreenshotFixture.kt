package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.cash.paparazzi.DeviceConfig
import com.android.resources.Density
import com.android.resources.NightMode
import com.android.resources.ScreenOrientation

enum class BoardFormFactor(
    val id: String,
    val widthDp: Int,
    val heightDp: Int,
    val smallestWidthDp: Int,
    val isLandscape: Boolean,
) {
    PHONE_PORTRAIT("phone_portrait", 412, 915, 412, false),
    PHONE_LANDSCAPE("phone_landscape", 915, 412, 412, true),
    TABLET_PORTRAIT("tablet_portrait", 800, 1280, 800, false),
    TABLET_LANDSCAPE("tablet_landscape", 1280, 800, 800, true),
    ;

    fun deviceConfig(theme: BoardTheme): DeviceConfig {
        val density = Density.XHIGH // 320dpi (2.0x) keeps PNGs crisp while staying well under 5MB total.
        val scale = density.dpiValue / 160
        return DeviceConfig.PIXEL_6.copy(
            screenWidth = widthDp * scale,
            screenHeight = heightDp * scale,
            xdpi = density.dpiValue,
            ydpi = density.dpiValue,
            density = density,
            orientation = if (isLandscape) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT,
            nightMode = if (theme == BoardTheme.DARK) NightMode.NIGHT else NightMode.NOTNIGHT,
        )
    }

    override fun toString(): String = id
}

enum class BoardTheme(
    val id: String,
    val themeRes: String,
) {
    LIGHT("light", "android:Theme.Material.Light.NoActionBar"),
    DARK("dark", "android:Theme.Material.NoActionBar"),
    ;

    override fun toString(): String = id
}

enum class BoardState(val id: String) {
    LETTERS("letters"),
    SYMBOLS("symbols"),
    ZH_COMPOSING("zh_composing"),
    ;

    override fun toString(): String = id
}

internal data class ScreenshotKeyboardRig(
    val root: FrameLayout,
    val column: LinearLayout,
    val bar: CandidateBar,
    val keyboard: KeyboardView,
    val overlay: KeyPopupOverlay,
    val deletePopupOverlay: CandidateDeletePopupOverlay,
)

internal fun applyScreenshotSheetChrome(
    column: LinearLayout,
    topBorder: View,
    palette: Palette,
    density: Float,
    bottomPadPx: Int,
) {
    if (palette.style.isLiquidGlass) {
        topBorder.visibility = View.GONE
        column.background = LiquidGlassSheetDrawable(palette, density, blurActive = false)
        column.setPadding(0, (LiquidGlassSheetDrawable.SHEET_TOP_PADDING_DP * density).toInt(), 0, bottomPadPx)
    } else {
        topBorder.visibility = View.VISIBLE
        column.setBackgroundColor(palette.kb)
        column.setPadding(0, 0, 0, bottomPadPx)
    }
}

internal fun buildKeyboardRig(
    context: Context,
    formFactor: BoardFormFactor,
    state: BoardState,
    zh: Boolean = true,
    bottomRowVariant: BottomRowVariant = BottomRowVariant.DEFAULT,
    returnLabelOverride: String? = null,
    splitSideMarginDp: Float = 0f,
): ScreenshotKeyboardRig {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = formFactor.smallestWidthDp,
        isLandscape = formFactor.isLandscape,
        splitSideMarginDp = splitSideMarginDp,
    )
    val screenWidthPx = (formFactor.widthDp * density).toInt()
    val topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
    val topBorderPx = (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1)
    val sheetTopChromePx = if (palette.style.isLiquidGlass) {
        (LiquidGlassSheetDrawable.SHEET_TOP_PADDING_DP * density).toInt()
    } else {
        topBorderPx
    }
    val preeditHeightPx = if (state == BoardState.ZH_COMPOSING) (FeelDimens.PREEDIT_BAR_HEIGHT_DP * density).toInt() else 0
    val candidateBarHeightPx = (spec.candidateBarHeightDp * density).toInt()
    val keyboardHeightPx = ((spec.padTopDp + spec.padBottomDp + spec.rowHeightDp * 4f + spec.gapYDp * 3f) * density).toInt()
    val bottomPadPx = (spec.bottomPadDp * density).toInt()
    val totalHeightPx = topOverflowPx + sheetTopChromePx + preeditHeightPx + candidateBarHeightPx + keyboardHeightPx + bottomPadPx

    val bar = CandidateBar(
        context = context,
        palette = palette,
        onPick = {},
        onExpand = {},
        onMark = {},
    ).apply {
        maxWidthDp = spec.maxWidthDp
        candidateRowHeightDp = spec.candidateBarHeightDp
    }

    val overlay = KeyPopupOverlay(context, palette)
    val deletePopupOverlay = CandidateDeletePopupOverlay(context, palette)
    val keyboard = KeyboardView(
        context = context,
        palette = palette,
        feedback = null,
        perf = PerfTracker(enabled = false),
        onKey = {},
    ).apply {
        popupOverlay = overlay
        layoutSpec = spec
        zhMode = zh
        upperCaseLabels = false
        capsOn = false
        returnActive = false
    }

    when (state) {
        BoardState.LETTERS -> {
            keyboard.rows = Layouts.letters(
                zh = zh,
                returnLabel = returnLabelOverride ?: "换行",
                bottomRowVariant = bottomRowVariant,
            )
            bar.show(emptyArray())
            bar.setStatus("")
        }
        BoardState.SYMBOLS -> {
            keyboard.rows = Layouts.symbols(zh = zh, returnLabel = returnLabelOverride ?: "换行")
            bar.show(emptyArray())
            bar.setStatus("")
        }
        BoardState.ZH_COMPOSING -> {
            keyboard.rows = Layouts.letters(zh = true, returnLabel = returnLabelOverride ?: "确定")
            bar.show(
                candidates = arrayOf("你好", "拟好", "尼好", "泥好", "你", "拟", "尼", "泥", "逆"),
                preedit = "ni hao",
            )
        }
    }

    val topBorder = View(context).apply {
        setBackgroundColor(palette.topBorder)
    }

    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        applyScreenshotSheetChrome(this, topBorder, palette, density, bottomPadPx)
        addView(
            topBorder,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                topBorderPx,
            ),
        )
        addView(
            bar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            keyboard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    val root = FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(
            screenWidthPx,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
        clipChildren = false
        clipToPadding = false
        minimumWidth = screenWidthPx
        addView(
            column,
            FrameLayout.LayoutParams(
                screenWidthPx,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = topOverflowPx },
        )
        addView(
            overlay,
            FrameLayout.LayoutParams(
                screenWidthPx,
                totalHeightPx,
            ),
        )
        addView(
            deletePopupOverlay,
            FrameLayout.LayoutParams(
                screenWidthPx,
                totalHeightPx,
            ),
        )
    }

    return ScreenshotKeyboardRig(root, column, bar, keyboard, overlay, deletePopupOverlay)
}

internal fun ScreenshotKeyboardRig.afterLayout(block: (ScreenshotKeyboardRig) -> Unit) {
    var applied = false
    overlay.addOnLayoutChangeListener(
        View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (applied || overlay.width <= 0) return@OnLayoutChangeListener
            applied = true
            block(this)
        },
    )
}

internal fun ScreenshotKeyboardRig.anchorInOverlay(code: String): KeyRect {
    val target = requireNotNull(keyboard.placedKeyForTest(code)) { "Key '$code' not found in layout" }
    val dx = (column.left + keyboard.left).toFloat()
    val dy = (column.top + keyboard.top).toFloat()
    return KeyRect(
        left = target.rect.left + dx,
        top = target.rect.top + dy,
        right = target.rect.right + dx,
        bottom = target.rect.bottom + dy,
    )
}

internal fun buildCandidateGridRig(
    context: Context,
    formFactor: BoardFormFactor,
    candidates: List<String>,
    preedit: String,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = formFactor.smallestWidthDp,
        isLandscape = formFactor.isLandscape,
    )
    val screenWidthPx = (formFactor.widthDp * density).toInt()
    val topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
    val topBorderPx = (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1)
    val bottomPadPx = (spec.bottomPadDp * density).toInt()

    val grid = CandidateGridView(
        context = context,
        palette = palette,
        onPick = {},
        onCollapse = {},
        onNeedMore = {},
    ).apply {
        layoutSpec = spec
        show(candidates = candidates, preedit = preedit, resetScroll = true)
    }

    val topBorder = View(context).apply {
        setBackgroundColor(palette.topBorder)
    }

    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        applyScreenshotSheetChrome(this, topBorder, palette, density, bottomPadPx)
        addView(topBorder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, topBorderPx))
        addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    return FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            column,
            FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = topOverflowPx
            },
        )
    }
}
