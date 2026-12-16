package io.silan.ime.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.Palette

data class ClipboardSettingsUiState(
    val enabled: Boolean = ClipboardPrefs.DEFAULT_ENABLED,
    val totalCount: Int = 0,
)

/**
 * Self-contained "剪贴板记录" settings section embedded in [io.silan.ime.SetupActivity].
 * Turning off the switch stops capture and immediately wipes local encrypted storage.
 */
@SuppressLint("ViewConstructor")
class ClipboardSettingsSectionView(
    context: Context,
    private val palette: Palette,
    private val isDark: Boolean,
    private val onEnabledChanged: (Boolean) -> Unit = {},
    private val onClearAllClick: () -> Unit = {},
) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val subtitleText: TextView
    private val enabledSwitch: Switch
    private val clearAllButton: TextView
    private var updatingSwitch = false

    init {
        orientation = VERTICAL
        setPadding(0, dp(14f), 0, dp(6f))

        subtitleText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, 0)
        }

        enabledSwitch = Switch(context).apply {
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    if (isDark) palette.btn else palette.key,
                    if (isDark) palette.fnInk else palette.key,
                ),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    palette.accent,
                    if (isDark) palette.keyPressed else palette.fnPressed,
                ),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (updatingSwitch) return@setOnCheckedChangeListener
                onEnabledChanged(isChecked)
            }
        }

        val toggleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    TextView(context).apply {
                        text = "剪贴板记录"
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
            addView(enabledSwitch)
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

        val actionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(0, dp(8f), 0, 0)
            addView(clearAllButton)
        }

        addView(toggleRow)
        addView(actionRow)
        render(ClipboardSettingsUiState())
    }

    fun render(state: ClipboardSettingsUiState) {
        updatingSwitch = true
        enabledSwitch.isChecked = state.enabled
        updatingSwitch = false

        subtitleText.text = if (state.enabled) {
            "只存在本机并加密，保留最近 ${EncryptedClipboardStore.MAX_UNPINNED} 条（已存 ${state.totalCount} 条）"
        } else {
            "已关闭；关闭后会停止记录并清空本机历史"
        }

        val canClear = state.totalCount > 0
        clearAllButton.isEnabled = canClear
        clearAllButton.alpha = if (canClear) 1f else 0.45f
        clearAllButton.setTextColor(if (canClear) palette.errorInk else palette.hintInk)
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
