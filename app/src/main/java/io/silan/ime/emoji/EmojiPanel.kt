package io.silan.ime.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.silan.ime.CappedWidthFrameLayout
import io.silan.ime.FeedbackController
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.KeyFeedbackKind
import io.silan.ime.KeyboardLayoutSpec
import io.silan.ime.Palette
import io.silan.ime.R
import io.silan.ime.SplitLayoutParams
import io.silan.ime.computeSplitGeometry
import io.silan.ime.resolveKeyboardLayoutSpec
import kotlin.math.hypot

data class EmojiPanelUiState(
    val catalog: EmojiCatalog = EmojiCatalog.EMPTY,
    val recents: List<String> = emptyList(),
    val selectedCategory: EmojiCategory = EmojiCategory.SMILEYS,
)

/**
 * Equal-height replacement for [io.silan.ime.CandidateBar] + [io.silan.ime.KeyboardView]
 * rendering the system-font emoji picker:
 * - Header: `‹` back and 「表情」 (full width on tablet split landscape).
 * - Category tab row: 10 monochrome line glyphs with 「最近」 first (full width on tablet split).
 * - Body: single virtualized Canvas grid inside a [ScrollView] drawing only clip-visible rows
 *   at 60fps; spans both split thumb blocks on tablet split landscape via [computeSplitGeometry].
 * - Footer: active category label + repeatable `⌫` key.
 */
@SuppressLint("ViewConstructor")
class EmojiPanel(
    context: Context,
    private val palette: Palette,
    private val feedback: FeedbackController? = null,
    private val onClose: () -> Unit = {},
    private val onPickEmoji: (String) -> Unit = {},
    private val onBackspace: () -> Unit = {},
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private val repeater = Handler(Looper.getMainLooper())
    private var activeRepeatRunnable: Runnable? = null
    private var activeRepeatView: View? = null

    var layoutSpec: KeyboardLayoutSpec = resolveKeyboardLayoutSpec(0, isLandscape = false)
        set(value) {
            if (field == value) return
            field = value
            applyLayoutSpec(value)
        }

    private var currentState: EmojiPanelUiState = EmojiPanelUiState()
    private var latestRecents: List<String> = emptyList()

    private val backButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_panel_back)
        imageTintList = ColorStateList.valueOf(palette.ink)
        contentDescription = "返回键盘"
        scaleType = ImageView.ScaleType.FIT_CENTER
        isClickable = true
        isFocusable = false
        setOnClickListener { onClose() }
    }
    private val titleText = TextView(context).apply {
        text = "表情"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_HEADER_TITLE_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink)
        isSingleLine = true
    }
    private val headerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            backButton,
            LayoutParams(dp(FeelDimens.CLIPBOARD_HEADER_BACK_TOUCH_DP), LayoutParams.MATCH_PARENT),
        )
        addView(
            titleText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(2f)
            },
        )
    }
    private val headerInner = CappedWidthFrameLayout(context).apply {
        addView(
            headerRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }
    private val headerContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.candBg)
        addView(
            headerInner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
        addView(
            View(context).apply { setBackgroundColor(palette.candDivider) },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.BOTTOM,
            ),
        )
    }

    private data class TabViews(
        val category: EmojiCategory,
        val container: FrameLayout,
        val icon: ImageView,
        val indicator: View,
    )

    private val tabViews = ArrayList<TabViews>(EmojiCategory.entries.size)
    private val tabRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val tabInner = CappedWidthFrameLayout(context).apply {
        addView(
            tabRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }
    private val tabBarContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.candBg)
        addView(
            tabInner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
        addView(
            View(context).apply { setBackgroundColor(palette.candDivider) },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.BOTTOM,
            ),
        )
    }

    private val gridCanvas = EmojiGridCanvasView(context)
    private val scroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(
            gridCanvas,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }
    private val emptyText = TextView(context).apply {
        text = "最近使用的表情会出现在这里"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_EMPTY_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(dp(24f), dp(12f), dp(24f), dp(12f))
    }
    private val gridHost = FrameLayout(context).apply {
        addView(
            scroller,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            emptyText,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
    }

    private val categoryLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.EMOJI_FOOTER_LABEL_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        isSingleLine = true
    }
    private val backspaceKey = FrameLayout(context).apply {
        isClickable = true
        isFocusable = false
        contentDescription = "删除"
        background = pressableRoundedBg(
            normalFill = palette.fn,
            pressedFill = palette.fnPressed,
            borderColor = palette.fnBorder,
            radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
        )
        val iconPx = dp(FeelDimens.EMOJI_BACKSPACE_ICON_DP)
        addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_edit_backspace)
                imageTintList = ColorStateList.valueOf(palette.fnInk)
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER),
        )
    }.also { attachRepeatableTouch(it) { onBackspace() } }

    private val footerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(categoryLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            backspaceKey,
            LayoutParams(dp(FeelDimens.EMOJI_BACKSPACE_WIDTH_DP), LayoutParams.MATCH_PARENT),
        )
    }
    private val footerContainer = FrameLayout(context).apply {
        setBackgroundColor(palette.panelBg)
        addView(
            View(context).apply { setBackgroundColor(palette.candDivider) },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(FeelDimens.CANDIDATE_BAR_DIVIDER_DP).coerceAtLeast(1),
                Gravity.TOP,
            ),
        )
        addView(
            footerRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private val bodyColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(gridHost, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(footerContainer, LayoutParams(LayoutParams.MATCH_PARENT, footerHeightPx(layoutSpec)))
    }
    private val bodyInner = CappedWidthFrameLayout(context).apply {
        addView(
            bodyColumn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(palette.panelBg)

        buildCategoryTabs()

        addView(headerContainer, LayoutParams(LayoutParams.MATCH_PARENT, dp(layoutSpec.candidateBarHeightDp)))
        addView(tabBarContainer, LayoutParams(LayoutParams.MATCH_PARENT, tabBarHeightPx(layoutSpec)))
        addView(bodyInner, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        applyLayoutSpec(layoutSpec)
        render(currentState, resetScroll = true)
    }

    fun render(state: EmojiPanelUiState, resetScroll: Boolean = false) {
        currentState = state
        latestRecents = state.recents
        updateTabSelection(state.selectedCategory)
        categoryLabel.text = state.selectedCategory.label

        val items = when (state.selectedCategory) {
            EmojiCategory.RECENT -> state.recents
            else -> state.catalog.emojisFor(state.selectedCategory)
        }
        if (items.isEmpty()) {
            emptyText.text = if (state.selectedCategory == EmojiCategory.RECENT) {
                "最近使用的表情会出现在这里"
            } else {
                "暂无可用表情"
            }
            emptyText.visibility = View.VISIBLE
            scroller.visibility = View.GONE
            gridCanvas.setEmojis(emptyList())
        } else {
            emptyText.visibility = View.GONE
            scroller.visibility = View.VISIBLE
            gridCanvas.setEmojis(items)
        }
        if (resetScroll) {
            scroller.scrollTo(0, 0)
        }
    }

    /**
     * Updates cached recents after a pick. When [keepCurrentTabStable] is true and the user is
     * currently browsing 「最近」, avoids reshuffling emojis directly under their thumb until they
     * switch tabs or reopen the panel.
     */
    fun updateRecents(recents: List<String>, keepCurrentTabStable: Boolean = true) {
        latestRecents = recents
        if (currentState.selectedCategory == EmojiCategory.RECENT && !keepCurrentTabStable) {
            render(currentState.copy(recents = recents), resetScroll = false)
        } else if (currentState.selectedCategory != EmojiCategory.RECENT) {
            currentState = currentState.copy(recents = recents)
        }
    }

    fun cancelPendingRepeats() {
        activeRepeatRunnable?.let(repeater::removeCallbacks)
        activeRepeatRunnable = null
        activeRepeatView?.isPressed = false
        activeRepeatView = null
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            cancelPendingRepeats()
        }
    }

    override fun onDetachedFromWindow() {
        cancelPendingRepeats()
        super.onDetachedFromWindow()
    }

    private fun buildCategoryTabs() {
        tabRow.removeAllViews()
        tabViews.clear()
        val iconPx = dp(FeelDimens.EMOJI_TAB_ICON_SIZE_DP)
        val indW = dp(FeelDimens.EMOJI_TAB_INDICATOR_WIDTH_DP)
        val indH = dp(FeelDimens.EMOJI_TAB_INDICATOR_HEIGHT_DP).coerceAtLeast(2)
        val indR = dpf(FeelDimens.EMOJI_TAB_INDICATOR_RADIUS_DP)

        for (category in EmojiCategory.entries) {
            val iconView = ImageView(context).apply {
                setImageResource(tabIconRes(category))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val indicator = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = indR
                    setColor(palette.accent)
                }
                visibility = View.INVISIBLE
            }
            val tab = FrameLayout(context).apply {
                isClickable = true
                isFocusable = false
                contentDescription = category.label
                addView(
                    iconView,
                    FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER),
                )
                addView(
                    indicator,
                    FrameLayout.LayoutParams(indW, indH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                        bottomMargin = dp(2f)
                    },
                )
                setOnClickListener {
                    selectCategory(category)
                }
            }
            tabRow.addView(tab, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            tabViews.add(TabViews(category, tab, iconView, indicator))
        }
    }

    private fun selectCategory(category: EmojiCategory) {
        if (currentState.selectedCategory == category &&
            (category != EmojiCategory.RECENT || currentState.recents == latestRecents)
        ) {
            scroller.scrollTo(0, 0)
            return
        }
        render(
            currentState.copy(
                recents = latestRecents,
                selectedCategory = category,
            ),
            resetScroll = true,
        )
    }

    private fun updateTabSelection(selected: EmojiCategory) {
        for (tv in tabViews) {
            val active = tv.category == selected
            tv.icon.setImageResource(tabIconRes(tv.category, active = active))
            tv.icon.imageTintList = ColorStateList.valueOf(if (active) palette.accent else palette.hintInk)
            tv.indicator.visibility = if (active) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun tabIconRes(category: EmojiCategory, active: Boolean = false): Int = if (active) {
        when (category) {
            EmojiCategory.RECENT -> R.drawable.ic_emoji_cat_recent_duotone
            EmojiCategory.SMILEYS -> R.drawable.ic_toolbar_emoji_duotone
            EmojiCategory.PEOPLE -> R.drawable.ic_emoji_cat_people_duotone
            EmojiCategory.ANIMALS -> R.drawable.ic_emoji_cat_animals_duotone
            EmojiCategory.FOOD -> R.drawable.ic_emoji_cat_food_duotone
            EmojiCategory.TRAVEL -> R.drawable.ic_emoji_cat_travel_duotone
            EmojiCategory.ACTIVITIES -> R.drawable.ic_emoji_cat_activities_duotone
            EmojiCategory.OBJECTS -> R.drawable.ic_emoji_cat_objects_duotone
            EmojiCategory.SYMBOLS -> R.drawable.ic_emoji_cat_symbols_duotone
            EmojiCategory.FLAGS -> R.drawable.ic_emoji_cat_flags_duotone
        }
    } else {
        when (category) {
            EmojiCategory.RECENT -> R.drawable.ic_emoji_cat_recent
            EmojiCategory.SMILEYS -> R.drawable.ic_toolbar_emoji
            EmojiCategory.PEOPLE -> R.drawable.ic_emoji_cat_people
            EmojiCategory.ANIMALS -> R.drawable.ic_emoji_cat_animals
            EmojiCategory.FOOD -> R.drawable.ic_emoji_cat_food
            EmojiCategory.TRAVEL -> R.drawable.ic_emoji_cat_travel
            EmojiCategory.ACTIVITIES -> R.drawable.ic_emoji_cat_activities
            EmojiCategory.OBJECTS -> R.drawable.ic_emoji_cat_objects
            EmojiCategory.SYMBOLS -> R.drawable.ic_emoji_cat_symbols
            EmojiCategory.FLAGS -> R.drawable.ic_emoji_cat_flags
        }
    }

    private fun applyLayoutSpec(spec: KeyboardLayoutSpec) {
        headerInner.maxWidthDp = spec.maxWidthDp
        tabInner.maxWidthDp = spec.maxWidthDp
        bodyInner.maxWidthDp = spec.maxWidthDp

        val headerH = dp(spec.candidateBarHeightDp)
        headerContainer.layoutParams?.let { lp ->
            if (lp.height != headerH) {
                lp.height = headerH
                headerContainer.layoutParams = lp
            }
        }
        val tabH = tabBarHeightPx(spec)
        tabBarContainer.layoutParams?.let { lp ->
            if (lp.height != tabH) {
                lp.height = tabH
                tabBarContainer.layoutParams = lp
            }
        }
        val footerH = footerHeightPx(spec)
        footerContainer.layoutParams?.let { lp ->
            if (lp.height != footerH) {
                lp.height = footerH
                footerContainer.layoutParams = lp
            }
        }

        val backTouchW = dp(FeelDimens.CLIPBOARD_HEADER_BACK_TOUCH_DP)
        val backIconPx = dp(FeelDimens.CLIPBOARD_HEADER_BACK_ICON_DP)
        val backPadX = ((backTouchW - backIconPx) / 2).coerceAtLeast(0)
        val backPadY = ((headerH - backIconPx) / 2).coerceAtLeast(0)
        backButton.setPadding(backPadX, backPadY, backPadX, backPadY)

        val headerPadX = if (spec.split != null) {
            dp(FeelDimens.TABLET_LANDSCAPE_PAD_X_DP)
        } else {
            dp(FeelDimens.CLIPBOARD_HEADER_PAD_X_DP)
        }
        val startPad = (headerPadX - backPadX).coerceAtLeast(0)
        headerRow.setPadding(startPad, 0, headerPadX, 0)

        val tabPadX = if (spec.split != null) dp(FeelDimens.TABLET_LANDSCAPE_PAD_X_DP) else dp(4f)
        tabRow.setPadding(tabPadX, 0, tabPadX, 0)

        val footerPadX = if (spec.split != null) {
            dp(FeelDimens.TABLET_LANDSCAPE_PAD_X_DP + spec.split.sideMarginDp)
        } else {
            dp(FeelDimens.EMOJI_FOOTER_PAD_X_DP)
        }
        val footerPadY = dp(FeelDimens.EMOJI_FOOTER_PAD_Y_DP)
        footerRow.setPadding(footerPadX, footerPadY, footerPadX, footerPadY)

        gridCanvas.onLayoutSpecChanged()
        requestLayout()
    }

    private fun tabBarHeightPx(spec: KeyboardLayoutSpec): Int = dp(
        if (spec.candidateBarHeightDp < 40f) {
            FeelDimens.EMOJI_TAB_BAR_HEIGHT_COMPACT_DP
        } else {
            FeelDimens.EMOJI_TAB_BAR_HEIGHT_DP
        },
    )

    private fun footerHeightPx(spec: KeyboardLayoutSpec): Int = dp(
        when {
            spec.candidateBarHeightDp < 40f -> FeelDimens.EMOJI_FOOTER_HEIGHT_COMPACT_DP
            spec.rowHeightDp >= FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP -> FeelDimens.EMOJI_FOOTER_HEIGHT_TABLET_DP
            else -> FeelDimens.EMOJI_FOOTER_HEIGHT_DP
        },
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalHeightPx = panelHeightPx(layoutSpec)
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(totalHeightPx, MeasureSpec.EXACTLY),
        )
    }

    private fun panelHeightPx(spec: KeyboardLayoutSpec): Int {
        val headerH = dp(spec.candidateBarHeightDp)
        val keyboardH = ((spec.padTopDp + spec.padBottomDp + spec.rowHeightDp * 4f + spec.gapYDp * 3f) * density).toInt()
        return headerH + keyboardH
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachRepeatableTouch(
        view: View,
        onFire: () -> Unit,
    ) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelPendingRepeats()
                    v.isPressed = true
                    feedback?.play(v, KeyFeedbackKind.DELETE)
                    onFire()
                    val repeat = object : Runnable {
                        override fun run() {
                            if (activeRepeatView !== v || !v.isPressed) return
                            feedback?.play(v, KeyFeedbackKind.DELETE)
                            onFire()
                            repeater.postDelayed(this, FeelDimens.DEL_REPEAT_INTERVAL_MS)
                        }
                    }
                    activeRepeatView = v
                    activeRepeatRunnable = repeat
                    repeater.postDelayed(repeat, FeelDimens.DEL_REPEAT_INITIAL_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val inside = event.x >= 0f && event.x <= v.width && event.y >= 0f && event.y <= v.height
                    if (!inside && activeRepeatView === v) {
                        cancelPendingRepeats()
                    }
                    true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    if (activeRepeatView === v) {
                        cancelPendingRepeats()
                    } else {
                        v.isPressed = false
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun roundedBg(fill: Int, border: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(radiusDp)
            setColor(fill)
            if (border != 0) {
                setStroke(dp(FeelDimens.KEY_BORDER_WIDTH_DP).coerceAtLeast(1), border)
            }
        }

    private fun pressableRoundedBg(
        normalFill: Int,
        pressedFill: Int,
        borderColor: Int,
        radiusDp: Float,
    ): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            roundedBg(pressedFill, borderColor, radiusDp),
        )
        addState(
            intArrayOf(),
            roundedBg(normalFill, borderColor, radiusDp),
        )
    }

    /**
     * Single-view virtualized Canvas emoji grid: draws only rows intersecting `canvas.getClipBounds`,
     * supporting both full-width phone/tablet grids and dual-block tablet split grids.
     */
    private inner class EmojiGridCanvasView(context: Context) : View(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val clipRect = Rect()
        private val pressedRect = RectF()

        private var items: List<String> = emptyList()
        private var metrics: EmojiGridMetrics = EmojiGridMetrics(
            columnsPerRow = 8,
            leftHalfCols = 8,
            leftStartPx = 0f,
            rightStartPx = 0f,
            cellWidthPx = dpf(FeelDimens.EMOJI_CELL_MIN_WIDTH_DP),
            cellHeightPx = dpf(FeelDimens.EMOJI_CELL_HEIGHT_PHONE_DP),
            padTopPx = dpf(FeelDimens.EMOJI_GRID_PAD_TOP_DP),
            isSplit = false,
        )
        private var lastMeasuredWidth = 0
        private var pressedIndex: Int? = null
        private var downX = 0f
        private var downY = 0f

        private val emojiPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = palette.ink
        }
        private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.keyPressed
        }

        private fun spPx(sp: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

        fun setEmojis(emojis: List<String>) {
            items = emojis
            pressedIndex = null
            requestLayout()
            invalidate()
        }

        fun onLayoutSpecChanged() {
            lastMeasuredWidth = 0
            pressedIndex = null
            requestLayout()
            invalidate()
        }

        private fun recomputeMetrics(totalWidthPx: Int) {
            if (totalWidthPx <= 0) return
            lastMeasuredWidth = totalWidthPx
            val spec = layoutSpec
            val padTop = dpf(FeelDimens.EMOJI_GRID_PAD_TOP_DP)
            val cellH = dpf(
                when {
                    spec.candidateBarHeightDp < 40f -> FeelDimens.EMOJI_CELL_HEIGHT_COMPACT_DP
                    spec.rowHeightDp >= FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP -> FeelDimens.EMOJI_CELL_HEIGHT_TABLET_DP
                    else -> FeelDimens.EMOJI_CELL_HEIGHT_PHONE_DP
                },
            )
            val glyphSp = when {
                spec.candidateBarHeightDp < 40f -> FeelDimens.EMOJI_GLYPH_TEXT_SIZE_COMPACT_SP
                spec.rowHeightDp >= FeelDimens.TABLET_LANDSCAPE_ROW_HEIGHT_DP -> FeelDimens.EMOJI_GLYPH_TEXT_SIZE_TABLET_SP
                else -> FeelDimens.EMOJI_GLYPH_TEXT_SIZE_SP
            }
            emojiPaint.textSize = spPx(glyphSp)

            val geom = spec.split?.let { splitSpec ->
                computeSplitGeometry(
                    width = totalWidthPx.toFloat(),
                    padX = dpf(spec.padXDp),
                    split = SplitLayoutParams(
                        maxHalfWidth = dpf(splitSpec.maxHalfWidthDp),
                        minCenterGap = dpf(splitSpec.minCenterGapDp),
                        baseUnits = splitSpec.baseUnits,
                        sideMargin = dpf(splitSpec.sideMarginDp),
                    ),
                )
            }
            if (geom != null) {
                val halfCols = FeelDimens.EMOJI_SPLIT_HALF_COLS
                val cellW = (geom.halfWidth / halfCols).coerceAtLeast(1f)
                metrics = EmojiGridMetrics(
                    columnsPerRow = halfCols * 2,
                    leftHalfCols = halfCols,
                    leftStartPx = geom.leftStart,
                    rightStartPx = geom.rightStart,
                    cellWidthPx = cellW,
                    cellHeightPx = cellH,
                    padTopPx = padTop,
                    isSplit = true,
                )
            } else {
                val padX = dpf(FeelDimens.EMOJI_GRID_PAD_X_DP)
                val availW = (totalWidthPx - padX * 2f).coerceAtLeast(1f)
                val availDp = availW / density
                val cols = (availDp / FeelDimens.EMOJI_CELL_MIN_WIDTH_DP).toInt().coerceIn(7, 12)
                val cellW = availW / cols
                metrics = EmojiGridMetrics(
                    columnsPerRow = cols,
                    leftHalfCols = cols,
                    leftStartPx = padX,
                    rightStartPx = padX,
                    cellWidthPx = cellW,
                    cellHeightPx = cellH,
                    padTopPx = padTop,
                    isSplit = false,
                )
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            if (w > 0 && w != lastMeasuredWidth) {
                recomputeMetrics(w)
            }
            val rows = metrics.rowCount(items.size)
            val padBottom = dpf(FeelDimens.EMOJI_GRID_PAD_BOTTOM_DP)
            val desiredH = (metrics.padTopPx + rows * metrics.cellHeightPx + padBottom).toInt()
            val resolvedH = resolveSize(desiredH, heightMeasureSpec)
            setMeasuredDimension(w, resolvedH)
        }

        override fun onDraw(canvas: Canvas) {
            if (items.isEmpty() || width <= 0) return
            val m = metrics
            val totalRows = m.rowCount(items.size)
            if (totalRows <= 0) return

            canvas.getClipBounds(clipRect)
            val firstRow = (((clipRect.top - m.padTopPx) / m.cellHeightPx).toInt() - 1).coerceAtLeast(0)
            val lastRow = (((clipRect.bottom - m.padTopPx) / m.cellHeightPx).toInt() + 1).coerceAtMost(totalRows - 1)
            val fm = emojiPaint.fontMetrics
            val baselineOffset = -(fm.ascent + fm.descent) * 0.5f
            val cornerR = dpf(FeelDimens.KEY_CORNER_RADIUS_DP)
            val inset = dpf(2f)

            for (row in firstRow..lastRow) {
                val top = m.cellTop(row)
                val centerY = top + m.cellHeightPx * 0.5f
                val baseline = centerY + baselineOffset
                val rowStartIndex = row * m.columnsPerRow
                val rowEndExclusive = minOf(items.size, rowStartIndex + m.columnsPerRow)
                for (index in rowStartIndex until rowEndExclusive) {
                    val col = index - rowStartIndex
                    val left = m.cellLeft(col)
                    if (pressedIndex == index) {
                        pressedRect.set(left + inset, top + inset, left + m.cellWidthPx - inset, top + m.cellHeightPx - inset)
                        canvas.drawRoundRect(pressedRect, cornerR, cornerR, pressedPaint)
                    }
                    canvas.drawText(items[index], left + m.cellWidthPx * 0.5f, baseline, emojiPaint)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    pressedIndex = metrics.hitTest(event.x, event.y, items.size)
                    if (pressedIndex != null) invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pressedIndex != null && hypot(event.x - downX, event.y - downY) > touchSlop) {
                        pressedIndex = null
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val picked = pressedIndex
                    pressedIndex = null
                    invalidate()
                    if (picked != null && metrics.hitTest(event.x, event.y, items.size) == picked) {
                        items.getOrNull(picked)?.let(onPickEmoji)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (pressedIndex != null) {
                        pressedIndex = null
                        invalidate()
                    }
                }
            }
            return true
        }
    }
}
