package io.silan.ime.phrases

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.Palette

data class QuickPhraseSettingsUiState(
    val entries: List<QuickPhraseEntry> = emptyList(),
    val maxEntries: Int = EncryptedQuickPhraseStore.MAX_PHRASES,
)

/**
 * Self-contained 「常用语」 management section embedded in [io.silan.ime.SetupActivity].
 * Supports adding, editing, deleting, reordering (上移/下移), and clearing all saved phrases.
 */
@SuppressLint("ViewConstructor")
class QuickPhraseSettingsSectionView(
    context: Context,
    private val palette: Palette,
    private val onAddClick: () -> Unit = {},
    private val onEditClick: (QuickPhraseEntry) -> Unit = {},
    private val onDeleteClick: (QuickPhraseEntry) -> Unit = {},
    private val onMoveUpClick: (QuickPhraseEntry) -> Unit = {},
    private val onMoveDownClick: (QuickPhraseEntry) -> Unit = {},
    private val onClearAllClick: () -> Unit = {},
) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val subtitleText: TextView
    private val addButton: TextView
    private val clearAllButton: TextView
    private val emptyHintText: TextView
    private val listContainer: LinearLayout

    init {
        orientation = VERTICAL
        setPadding(0, dp(14f), 0, dp(6f))

        subtitleText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            fontFeatureSettings = "tnum"
            setPadding(0, dp(2f), 0, 0)
        }

        addButton = TextView(context).apply {
            text = "添加"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.accent)
            gravity = Gravity.CENTER
            minHeight = dp(32f)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = pressableRoundedRect(
                normalColor = palette.accentSoft,
                pressedColor = palette.keyPressed,
                borderColor = palette.accentBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener {
                if (!isEnabled) return@setOnClickListener
                onAddClick()
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    TextView(context).apply {
                        text = "常用语"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(subtitleText)
            }
            addView(
                labels,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12f) },
            )
            addView(addButton)
        }

        emptyHintText = TextView(context).apply {
            text = "把地址、邮箱、常用回复存在这里，一点就能输入"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(10f), 0, dp(4f))
        }

        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }

        clearAllButton = TextView(context).apply {
            text = "清空全部"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            gravity = Gravity.CENTER
            minHeight = dp(32f)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener {
                if (!isEnabled) return@setOnClickListener
                onClearAllClick()
            }
        }
        val footerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(0, dp(6f), 0, 0)
            addView(clearAllButton)
        }

        addView(headerRow)
        addView(emptyHintText)
        addView(listContainer)
        addView(footerRow)
        render(QuickPhraseSettingsUiState())
    }

    fun render(state: QuickPhraseSettingsUiState) {
        val count = state.entries.size
        subtitleText.text = "只存在本机并加密，每条上限 ${EncryptedQuickPhraseStore.MAX_PHRASE_CHARS} 字（已存 $count/${state.maxEntries} 条）"

        val canAdd = count < state.maxEntries
        addButton.isEnabled = canAdd
        addButton.alpha = if (canAdd) 1f else 0.45f

        val canClear = count > 0
        clearAllButton.isEnabled = canClear
        clearAllButton.alpha = if (canClear) 1f else 0.45f
        clearAllButton.setTextColor(if (canClear) palette.errorInk else palette.hintInk)

        listContainer.removeAllViews()
        if (state.entries.isEmpty()) {
            emptyHintText.visibility = View.VISIBLE
            listContainer.visibility = View.GONE
            return
        }
        emptyHintText.visibility = View.GONE
        listContainer.visibility = View.VISIBLE

        state.entries.forEachIndexed { index, entry ->
            listContainer.addView(
                buildPhraseCard(
                    entry = entry,
                    canMoveUp = index > 0,
                    canMoveDown = index < state.entries.lastIndex,
                ),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8f)
                },
            )
        }
    }

    private fun buildPhraseCard(
        entry: QuickPhraseEntry,
        canMoveUp: Boolean,
        canMoveDown: Boolean,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(12f), dp(10f), dp(12f), dp(8f))
        background = roundedRect(
            fillColor = palette.key,
            borderColor = palette.keyBorder,
            borderWidthPx = dp(1f).coerceAtLeast(1),
            radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
        )

        val textView = TextView(context).apply {
            text = entry.text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            setLineSpacing(0f, 1.32f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            isClickable = true
            isFocusable = false
            setOnClickListener { onEditClick(entry) }
        }
        addView(textView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val actionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, 0)

            addView(
                inlineAction("上移", palette.ink2, enabled = canMoveUp) { onMoveUpClick(entry) },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6f)
                },
            )
            addView(
                inlineAction("下移", palette.ink2, enabled = canMoveDown) { onMoveDownClick(entry) },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
            addView(View(context), LayoutParams(0, 1, 1f))
            addView(
                inlineAction("编辑", palette.accent, enabled = true) { onEditClick(entry) },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6f)
                },
            )
            addView(
                inlineAction("删除", palette.errorInk, enabled = true) { onDeleteClick(entry) },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        }
        addView(actionsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun inlineAction(
        label: String,
        color: Int,
        enabled: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = ImeTypefaces.regular
        setTextColor(if (enabled) color else palette.hintInk)
        alpha = if (enabled) 1f else 0.45f
        isEnabled = enabled
        isClickable = enabled
        isFocusable = false
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        if (enabled) {
            background = pressableRoundedRect(
                normalColor = 0,
                pressedColor = palette.keyPressed,
                borderColor = 0,
                borderWidthPx = 0,
                radiusPx = dpf(6f),
            )
            setOnClickListener { onClick() }
        }
    }

    private fun roundedRect(
        fillColor: Int,
        borderColor: Int,
        borderWidthPx: Int,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (borderColor != 0 && borderWidthPx > 0) {
            setStroke(borderWidthPx, borderColor)
        }
    }

    private fun pressableRoundedRect(
        normalColor: Int,
        pressedColor: Int,
        borderColor: Int,
        borderWidthPx: Int,
        radiusPx: Float,
    ): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            roundedRect(pressedColor, borderColor, borderWidthPx, radiusPx),
        )
        addState(
            intArrayOf(),
            roundedRect(normalColor, borderColor, borderWidthPx, radiusPx),
        )
    }
}
