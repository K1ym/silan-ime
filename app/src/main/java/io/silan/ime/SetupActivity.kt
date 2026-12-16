package io.silan.ime

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import io.silan.ime.rime.RimeEngine

/** Launcher screen: enable the keyboard, switch to it, try it, adjust feel/engine settings, and warm up the dictionary. */
class SetupActivity : Activity() {
    private var fuzzyRow: LinearLayout? = null
    private var fuzzySubtitle: TextView? = null
    private var fuzzySwitch: Switch? = null
    private var updatingFuzzySwitch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Palette.of(this)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        applySystemBars(palette, isDark)

        val status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setPadding(0, dp(8f), 0, dp(20f))
            text = if (RimeEngine.ready) "词库已就绪" else "正在准备词库，第一次大约需要半分钟…"
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                ImageView(context).apply {
                    setImageResource(R.drawable.silan_mark)
                    contentDescription = "Silan"
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginEnd = dp(10f) },
            )
            addView(
                TextView(context).apply {
                    text = getString(R.string.app_name)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
            )
        }

        val primaryButton = Button(this).apply {
            text = "1. 在系统设置里启用 Silan 输入法"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.btnInk)
            minHeight = dp(46f)
            minimumHeight = dp(46f)
            stateListAnimator = null
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = pressableRoundedRect(
                normalColor = palette.btn,
                pressedColor = blendAlpha(palette.btn, if (isDark) 0.85f else 0.88f),
                borderColor = palette.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        }

        val secondaryButton = Button(this).apply {
            text = "2. 切换到 Silan 输入法"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
            minHeight = dp(46f)
            minimumHeight = dp(46f)
            stateListAnimator = null
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        }

        val tryInput = EditText(this).apply {
            hint = "3. 在这里试试打字"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            setHintTextColor(palette.hintInk)
            minHeight = dp(46f)
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        }

        val divider = View(this).apply {
            setBackgroundColor(palette.candDivider)
        }

        val fuzzySub = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, 0)
        }
        val fuzzyToggle = Switch(this).apply {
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
                if (updatingFuzzySwitch) return@setOnCheckedChangeListener
                if (!RimeEngine.ready) {
                    syncFuzzyPinyinUi(loadFailed = false)
                    return@setOnCheckedChangeListener
                }
                if (!RimeEngine.setFuzzyPinyin(isChecked)) {
                    syncFuzzyPinyinUi(loadFailed = false)
                }
            }
        }
        val fuzzyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16f), 0, dp(8f))
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = "模糊音"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(fuzzySub)
            }
            addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12f)
            })
            addView(fuzzyToggle)
        }
        fuzzyRow = fuzzyContainer
        fuzzySubtitle = fuzzySub
        fuzzySwitch = fuzzyToggle

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(28f), dp(20f), dp(28f))
            addView(headerRow)
            addView(status)
            addView(
                primaryButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10f) },
            )
            addView(
                secondaryButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(12f) },
            )
            addView(
                tryInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                divider,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1f).coerceAtLeast(1),
                ).apply {
                    topMargin = dp(22f)
                    bottomMargin = dp(8f)
                },
            )
            addView(
                feedbackRow(
                    title = "按键震动",
                    initial = FeelPrefs.hapticLevel(context),
                    palette = palette,
                    topPad = dp(12f),
                    onSelect = { FeelPrefs.setHapticLevel(context, it) },
                ),
            )
            addView(
                feedbackRow(
                    title = "按键音",
                    initial = FeelPrefs.soundLevel(context),
                    palette = palette,
                    topPad = dp(14f),
                    onSelect = { FeelPrefs.setSoundLevel(context, it) },
                ),
            )
            addView(fuzzyContainer)
        }

        val capped = CappedWidthFrameLayout(this).apply {
            maxWidthDp = MAX_CONTENT_WIDTH_DP
            addView(
                column,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val centeredHost = FrameLayout(this).apply {
            addView(
                capped,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL,
                ),
            )
        }
        setContentView(
            ScrollView(this).apply {
                fitsSystemWindows = true
                setBackgroundColor(palette.kb)
                addView(centeredHost)
            },
        )

        syncFuzzyPinyinUi(loadFailed = false)
        RimeEngine.start(this) {
            val ready = RimeEngine.ready
            status.text = if (ready) "词库已就绪" else "词库准备失败，请重新打开应用"
            syncFuzzyPinyinUi(loadFailed = !ready)
        }
    }

    override fun onResume() {
        super.onResume()
        if (RimeEngine.ready) {
            syncFuzzyPinyinUi(loadFailed = false)
        }
    }

    private fun syncFuzzyPinyinUi(loadFailed: Boolean) {
        val ready = RimeEngine.ready
        val row = fuzzyRow ?: return
        val sub = fuzzySubtitle ?: return
        val toggle = fuzzySwitch ?: return

        updatingFuzzySwitch = true
        toggle.isEnabled = ready
        toggle.isChecked = if (ready) RimeEngine.isFuzzyPinyinEnabled() else false
        updatingFuzzySwitch = false

        row.alpha = if (ready) 1f else 0.48f
        sub.text = when {
            ready -> FUZZY_PINYIN_DESC
            loadFailed -> "词库未就绪"
            else -> "词库准备中"
        }
    }

    private fun applySystemBars(palette: Palette, isDark: Boolean) {
        @Suppress("DEPRECATION")
        window.statusBarColor = palette.kb
        @Suppress("DEPRECATION")
        window.navigationBarColor = palette.kb
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.post {
                val flags = if (isDark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                window.insetsController?.setSystemBarsAppearance(
                    flags,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                )
            }
        } else {
            @Suppress("DEPRECATION")
            val vis = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isDark) {
                vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }
    }

    private fun feedbackRow(
        title: String,
        initial: FeedbackLevel,
        palette: Palette,
        topPad: Int,
        onSelect: (FeedbackLevel) -> Unit,
    ): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, topPad, 0, 0)
            addView(
                TextView(context).apply {
                    text = title
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )

            val track = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                val pad = dp(3f)
                setPadding(pad, pad, pad, pad)
                background = roundedRect(
                    fillColor = palette.fn,
                    borderColor = palette.fnBorder,
                    borderWidthPx = dp(1f).coerceAtLeast(1),
                    radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
                )
            }

            var selected = initial
            val buttons = ArrayList<Pair<FeedbackLevel, TextView>>(FeedbackLevel.entries.size)

            fun renderSelection() {
                for ((level, tv) in buttons) {
                    val active = level == selected
                    tv.typeface = if (active) ImeTypefaces.medium else ImeTypefaces.regular
                    tv.setTextColor(if (active) palette.ink else palette.ink2)
                    tv.background = if (active) {
                        roundedRect(
                            fillColor = palette.key,
                            borderColor = palette.keyBorder,
                            borderWidthPx = dp(1f).coerceAtLeast(1),
                            radiusPx = dpf(6f),
                        )
                    } else {
                        null
                    }
                }
            }

            for (level in FeedbackLevel.entries) {
                val tv = TextView(context).apply {
                    text = level.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    gravity = Gravity.CENTER
                    minWidth = dp(44f)
                    setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                    setOnClickListener {
                        if (selected == level) return@setOnClickListener
                        selected = level
                        renderSelection()
                        onSelect(level)
                    }
                }
                buttons.add(level to tv)
                track.addView(tv)
            }
            renderSelection()
            addView(track)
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

    private fun blendAlpha(color: Int, alphaScale: Float): Int {
        val a = ((Color.alpha(color) * alphaScale).toInt()).coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private companion object {
        const val MAX_CONTENT_WIDTH_DP = 520f
        const val FUZZY_PINYIN_DESC = "z/zh、c/ch、s/sh、n/l、前后鼻音"
    }
}
