package io.silan.ime.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.silan.ime.CappedWidthFrameLayout
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.KeyboardLayoutSpec
import io.silan.ime.Palette
import io.silan.ime.R
import io.silan.ime.SplitLayoutParams
import io.silan.ime.computeSplitGeometry
import io.silan.ime.resolveKeyboardLayoutSpec

/**
 * Equal-height replacement for [io.silan.ime.CandidateBar] + [io.silan.ime.KeyboardView]
 * rendering local clipboard history (Direction A1, board frame 3):
 * - Header: `‹` back, 「剪贴板」, 「本机 · n/30」, and inline-confirm 「清空」 (keeps pinned items).
 * - Body: single-column paper strips (2-line clamp) split into 「已置顶」 and 「最近」, with
 *   long-press inline popover (置顶/取消置顶, 删除).
 * - Tablet split landscape: header spans full width; list flows left block then right block inside
 *   the exact [computeSplitGeometry] thumb bounds, respecting [io.silan.ime.FeelPrefs.splitSideMarginDp].
 */
@SuppressLint("ViewConstructor")
class ClipboardPanel(
    context: Context,
    private val palette: Palette,
    private val onClose: () -> Unit = {},
    private val onPaste: (ClipboardEntry) -> Unit = {},
    private val onTogglePin: (ClipboardEntry) -> Unit = {},
    private val onSaveAsPhrase: (ClipboardEntry) -> Unit = {},
    private val onDelete: (ClipboardEntry) -> Unit = {},
    private val onClearUnpinned: () -> Unit = {},
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    var layoutSpec: KeyboardLayoutSpec = resolveKeyboardLayoutSpec(0, isLandscape = false)
        set(value) {
            if (field == value) return
            field = value
            applyLayoutSpec(value)
        }

    private var currentState: ClipboardPanelUiState = ClipboardPanelUiState()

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
        text = "剪贴板"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_HEADER_TITLE_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink)
        isSingleLine = true
    }
    private val subtitleText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_HEADER_SUB_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        fontFeatureSettings = "tnum"
        isSingleLine = true
    }
    private val clearButton = TextView(context).apply {
        text = "清空"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_HEADER_ACTION_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        setOnClickListener {
            if (currentState.recent.isEmpty()) return@setOnClickListener
            render(currentState.copy(confirmClear = true, activeActionEntryId = null))
        }
    }
    private val confirmClearButton = TextView(context).apply {
        text = "确认清空"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_ACTION_POP_TEXT_SIZE_SP)
        typeface = ImeTypefaces.medium
        setTextColor(palette.errorInk)
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
        background = pressableRoundedBg(
            normalFill = palette.errorSoft,
            pressedFill = palette.keyPressed,
            borderColor = palette.errorBorder,
            radiusDp = 12f,
        )
        setOnClickListener {
            onClearUnpinned()
        }
    }
    private val cancelClearButton = TextView(context).apply {
        text = "取消"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_HEADER_ACTION_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        setOnClickListener {
            render(currentState.copy(confirmClear = false))
        }
    }
    private val confirmClearRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(
            confirmClearButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4f)
            },
        )
        addView(cancelClearButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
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
                marginEnd = dp(8f)
            },
        )
        addView(subtitleText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(clearButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(confirmClearRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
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

    private val emptyText = TextView(context).apply {
        text = "复制的文字会出现在这里，只存在本机"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_EMPTY_TEXT_SIZE_SP)
        typeface = ImeTypefaces.regular
        setTextColor(palette.hintInk)
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(dp(24f), dp(16f), dp(24f), dp(16f))
    }

    private val singleColumnList = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(
            dp(FeelDimens.CLIPBOARD_BODY_PAD_X_DP),
            dp(FeelDimens.CLIPBOARD_BODY_PAD_TOP_DP),
            dp(FeelDimens.CLIPBOARD_BODY_PAD_X_DP),
            dp(FeelDimens.CLIPBOARD_BODY_PAD_BOTTOM_DP),
        )
    }

    private val splitLeftColumn = LinearLayout(context).apply {
        orientation = VERTICAL
    }
    private val splitRightColumn = LinearLayout(context).apply {
        orientation = VERTICAL
    }
    private val splitColumnsLayout = SplitClipboardColumnsLayout(context).apply {
        visibility = View.GONE
        addView(splitLeftColumn)
        addView(splitRightColumn)
    }

    private val scrollContent = FrameLayout(context).apply {
        addView(
            singleColumnList,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            splitColumnsLayout,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private val scroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(
            scrollContent,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private val bodyFrame = FrameLayout(context).apply {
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
        setOnClickListener {
            if (currentState.activeActionEntryId != null || currentState.confirmClear) {
                render(currentState.copy(activeActionEntryId = null, confirmClear = false))
            }
        }
    }

    private val bodyInner = CappedWidthFrameLayout(context).apply {
        addView(
            bodyFrame,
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

        addView(headerContainer, LayoutParams(LayoutParams.MATCH_PARENT, dp(layoutSpec.candidateBarHeightDp)))
        addView(bodyInner, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        applyLayoutSpec(layoutSpec)
        render(currentState)
    }

    fun render(state: ClipboardPanelUiState, resetScroll: Boolean = false) {
        currentState = state
        subtitleText.text = state.notice?.takeIf { it.isNotEmpty() }
            ?: "本机 · ${state.recent.size}/${state.maxUnpinned}"

        val hasUnpinned = state.recent.isNotEmpty()
        if (state.confirmClear && hasUnpinned) {
            clearButton.visibility = View.GONE
            confirmClearRow.visibility = View.VISIBLE
        } else {
            confirmClearRow.visibility = View.GONE
            clearButton.visibility = View.VISIBLE
            clearButton.isEnabled = hasUnpinned
            clearButton.alpha = if (hasUnpinned) 1f else 0.4f
        }

        if (state.isEmpty) {
            emptyText.visibility = View.VISIBLE
            scroller.visibility = View.GONE
            return
        }

        emptyText.visibility = View.GONE
        scroller.visibility = View.VISIBLE

        if (layoutSpec.split != null) {
            singleColumnList.visibility = View.GONE
            splitColumnsLayout.visibility = View.VISIBLE
            rebuildSplitColumns(state)
        } else {
            splitColumnsLayout.visibility = View.GONE
            singleColumnList.visibility = View.VISIBLE
            rebuildSingleColumn(state)
        }

        if (resetScroll) {
            scroller.scrollTo(0, 0)
        }
    }

    private fun rebuildSingleColumn(state: ClipboardPanelUiState) {
        singleColumnList.removeAllViews()
        var hintShown = false
        if (state.pinned.isNotEmpty()) {
            singleColumnList.addView(
                sectionHeader("已置顶", rightHint = "轻点粘贴 · 长按管理"),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                },
            )
            hintShown = true
            for (entry in state.pinned) {
                singleColumnList.addView(
                    buildItemBlock(entry, state),
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                    },
                )
            }
        }
        if (state.recent.isNotEmpty()) {
            singleColumnList.addView(
                sectionHeader("最近", rightHint = if (hintShown) null else "轻点粘贴 · 长按管理"),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (state.pinned.isNotEmpty()) topMargin = dp(2f)
                    bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                },
            )
            for (entry in state.recent) {
                singleColumnList.addView(
                    buildItemBlock(entry, state),
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                    },
                )
            }
        }
    }

    private fun rebuildSplitColumns(state: ClipboardPanelUiState) {
        splitLeftColumn.removeAllViews()
        splitRightColumn.removeAllViews()

        val part = partitionSplitClipboardItems(state.pinned, state.recent)
        populateSplitColumn(
            column = splitLeftColumn,
            pinned = part.leftPinned,
            recent = part.leftRecent,
            state = state,
            showHintOnFirstSection = true,
        )
        populateSplitColumn(
            column = splitRightColumn,
            pinned = part.rightPinned,
            recent = part.rightRecent,
            state = state,
            showHintOnFirstSection = false,
        )
        splitColumnsLayout.requestLayout()
    }

    private fun populateSplitColumn(
        column: LinearLayout,
        pinned: List<ClipboardEntry>,
        recent: List<ClipboardEntry>,
        state: ClipboardPanelUiState,
        showHintOnFirstSection: Boolean,
    ) {
        var hintShown = !showHintOnFirstSection
        if (pinned.isNotEmpty()) {
            column.addView(
                sectionHeader("已置顶", rightHint = if (!hintShown) "轻点粘贴 · 长按管理" else null),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                },
            )
            hintShown = true
            for (entry in pinned) {
                column.addView(
                    buildItemBlock(entry, state),
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                    },
                )
            }
        }
        if (recent.isNotEmpty()) {
            column.addView(
                sectionHeader("最近", rightHint = if (!hintShown) "轻点粘贴 · 长按管理" else null),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (pinned.isNotEmpty()) topMargin = dp(2f)
                    bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                },
            )
            for (entry in recent) {
                column.addView(
                    buildItemBlock(entry, state),
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                    },
                )
            }
        }
    }

    private fun sectionHeader(title: String, rightHint: String?): LinearLayout =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), 0, dp(2f), 0)
            addView(
                TextView(context).apply {
                    text = title
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_SECTION_TEXT_SIZE_SP)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.hintInk)
                    isSingleLine = true
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            if (rightHint != null) {
                addView(
                    TextView(context).apply {
                        text = rightHint
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_SECTION_TEXT_SIZE_SP)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.hintInk)
                        isSingleLine = true
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                )
            }
        }

    private fun buildItemBlock(entry: ClipboardEntry, state: ClipboardPanelUiState): LinearLayout {
        val isActionOpen = state.activeActionEntryId == entry.id
        val container = LinearLayout(context).apply {
            orientation = VERTICAL
        }

        val strip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            isClickable = true
            isFocusable = false
            val padX = dp(FeelDimens.CLIPBOARD_ITEM_PAD_X_DP)
            val padY = dp(FeelDimens.CLIPBOARD_ITEM_PAD_Y_DP)
            setPadding(padX, padY, padX, padY)
            background = if (isActionOpen) {
                roundedBg(
                    fill = palette.keyPressed,
                    border = palette.accentBorder,
                    radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
                )
            } else {
                pressableRoundedBg(
                    normalFill = palette.key,
                    pressedFill = palette.keyPressed,
                    borderColor = palette.keyBorder,
                    radiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
                )
            }

            val textView = TextView(context).apply {
                text = entry.text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_ITEM_TEXT_SIZE_SP)
                typeface = ImeTypefaces.regular
                setTextColor(palette.ink)
                setLineSpacing(0f, 1.32f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(textView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

            if (entry.pinned) {
                val pinSize = dp(FeelDimens.CLIPBOARD_ITEM_PIN_ICON_DP)
                val pinIcon = ImageView(context).apply {
                    setImageResource(R.drawable.ic_clipboard_pin)
                    imageTintList = ColorStateList.valueOf(palette.accent)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                addView(
                    pinIcon,
                    LayoutParams(pinSize, pinSize).apply {
                        marginStart = dp(8f)
                        topMargin = dp(2f)
                    },
                )
            }

            setOnClickListener {
                if (currentState.activeActionEntryId != null || currentState.confirmClear) {
                    render(currentState.copy(activeActionEntryId = null, confirmClear = false))
                } else {
                    onPaste(entry)
                }
            }
            setOnLongClickListener {
                render(
                    currentState.copy(
                        activeActionEntryId = if (isActionOpen) null else entry.id,
                        confirmClear = false,
                    ),
                )
                true
            }
        }
        container.addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (isActionOpen) {
            val canPinOrUnpin = entry.pinned || state.canPinMore
            val pinLabel = when {
                entry.pinned -> "取消置顶"
                state.canPinMore -> "置顶"
                else -> "置顶已满"
            }
            val pop = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4f), dp(2f), dp(4f), dp(2f))
                background = roundedBg(
                    fill = palette.popupBg,
                    border = palette.accentBorder,
                    radiusDp = FeelDimens.CLIPBOARD_ACTION_POP_RADIUS_DP,
                )

                val pinBtn = popActionButton(
                    iconRes = R.drawable.ic_clipboard_pin,
                    label = pinLabel,
                    tintColor = if (canPinOrUnpin) palette.ink else palette.hintInk,
                    enabled = canPinOrUnpin,
                ) {
                    render(currentState.copy(activeActionEntryId = null))
                    onTogglePin(entry)
                }
                val sep1 = View(context).apply {
                    setBackgroundColor(palette.candSep)
                }
                val savePhraseBtn = popActionButton(
                    iconRes = R.drawable.ic_toolbar_phrases,
                    label = "存为常用语",
                    tintColor = palette.ink,
                    enabled = true,
                ) {
                    render(currentState.copy(activeActionEntryId = null))
                    onSaveAsPhrase(entry)
                }
                val sep2 = View(context).apply {
                    setBackgroundColor(palette.candSep)
                }
                val delBtn = popActionButton(
                    iconRes = R.drawable.ic_clipboard_delete,
                    label = "删除",
                    tintColor = palette.errorInk,
                    enabled = true,
                ) {
                    render(currentState.copy(activeActionEntryId = null))
                    onDelete(entry)
                }

                addView(pinBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(FeelDimens.CLIPBOARD_ACTION_POP_HEIGHT_DP)))
                addView(
                    sep1,
                    LayoutParams(dp(1f).coerceAtLeast(1), dp(16f)).apply {
                        marginStart = dp(2f)
                        marginEnd = dp(2f)
                    },
                )
                addView(savePhraseBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(FeelDimens.CLIPBOARD_ACTION_POP_HEIGHT_DP)))
                addView(
                    sep2,
                    LayoutParams(dp(1f).coerceAtLeast(1), dp(16f)).apply {
                        marginStart = dp(2f)
                        marginEnd = dp(2f)
                    },
                )
                addView(delBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(FeelDimens.CLIPBOARD_ACTION_POP_HEIGHT_DP)))
            }
            val popWrapper = FrameLayout(context).apply {
                addView(
                    pop,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.END,
                    ),
                )
            }
            container.addView(
                popWrapper,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4f)
                },
            )
        }

        return container
    }

    private fun popActionButton(
        iconRes: Int,
        label: String,
        tintColor: Int,
        enabled: Boolean,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = enabled
        isFocusable = false
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.5f
        setPadding(dp(8f), 0, dp(8f), 0)
        background = pressableRoundedBg(
            normalFill = 0,
            pressedFill = palette.keyPressed,
            borderColor = 0,
            radiusDp = 7f,
        )
        val iconPx = dp(FeelDimens.CLIPBOARD_ACTION_POP_ICON_DP)
        addView(
            ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(tintColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            LayoutParams(iconPx, iconPx).apply { marginEnd = dp(5f) },
        )
        addView(
            TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, FeelDimens.CLIPBOARD_ACTION_POP_TEXT_SIZE_SP)
                typeface = ImeTypefaces.medium
                setTextColor(tintColor)
                isSingleLine = true
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        if (enabled) {
            setOnClickListener { onClick() }
        }
    }

    private fun applyLayoutSpec(spec: KeyboardLayoutSpec) {
        headerInner.maxWidthDp = spec.maxWidthDp
        bodyInner.maxWidthDp = spec.maxWidthDp

        val headerH = dp(spec.candidateBarHeightDp)
        headerContainer.layoutParams?.let { lp ->
            if (lp.height != headerH) {
                lp.height = headerH
                headerContainer.layoutParams = lp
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

        render(currentState)
        requestLayout()
    }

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
     * Positions left and right clipboard columns inside the exact thumb bounds computed by
     * [computeSplitGeometry], honoring [io.silan.ime.FeelPrefs.splitSideMarginDp].
     */
    private inner class SplitClipboardColumnsLayout(context: Context) : ViewGroup(context) {
        private var lastLeftStart = 0
        private var lastRightStart = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val totalW = MeasureSpec.getSize(widthMeasureSpec)
            val padTop = dp(FeelDimens.CLIPBOARD_BODY_PAD_TOP_DP)
            val padBottom = dp(FeelDimens.CLIPBOARD_BODY_PAD_BOTTOM_DP)
            val splitSpec = layoutSpec.split
            val geom = splitSpec?.let { s ->
                computeSplitGeometry(
                    width = totalW.toFloat(),
                    padX = dpf(layoutSpec.padXDp),
                    split = SplitLayoutParams(
                        maxHalfWidth = dpf(s.maxHalfWidthDp),
                        minCenterGap = dpf(s.minCenterGapDp),
                        baseUnits = s.baseUnits,
                        sideMargin = dpf(s.sideMarginDp),
                    ),
                )
            }

            val halfW: Int
            if (geom != null) {
                halfW = geom.halfWidth.toInt().coerceAtLeast(0)
                lastLeftStart = geom.leftStart.toInt()
                lastRightStart = geom.rightStart.toInt()
            } else {
                val padX = dp(FeelDimens.CLIPBOARD_BODY_PAD_X_DP)
                val gap = dp(FeelDimens.CLIPBOARD_ITEM_GAP_DP)
                halfW = ((totalW - padX * 2 - gap) / 2).coerceAtLeast(0)
                lastLeftStart = padX
                lastRightStart = padX + halfW + gap
            }

            val colWidthSpec = MeasureSpec.makeMeasureSpec(halfW, MeasureSpec.EXACTLY)
            val colHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            splitLeftColumn.measure(colWidthSpec, colHeightSpec)
            splitRightColumn.measure(colWidthSpec, colHeightSpec)

            val contentH = maxOf(splitLeftColumn.measuredHeight, splitRightColumn.measuredHeight)
            setMeasuredDimension(totalW, padTop + contentH + padBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val top = dp(FeelDimens.CLIPBOARD_BODY_PAD_TOP_DP)
            splitLeftColumn.layout(
                lastLeftStart,
                top,
                lastLeftStart + splitLeftColumn.measuredWidth,
                top + splitLeftColumn.measuredHeight,
            )
            splitRightColumn.layout(
                lastRightStart,
                top,
                lastRightStart + splitRightColumn.measuredWidth,
                top + splitRightColumn.measuredHeight,
            )
        }
    }
}
