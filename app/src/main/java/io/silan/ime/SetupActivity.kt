package io.silan.ime

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import io.silan.ime.rime.RimeEngine

/** Launcher screen: enable the keyboard, switch to it, try it, adjust feel feedback, and warm up the dictionary. */
class SetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val status = TextView(this).apply {
            textSize = 14f
            setPadding(0, pad / 2, 0, pad)
            text = "正在准备词库，第一次大约需要半分钟…"
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            addView(TextView(context).apply {
                text = "Silan 输入法"
                textSize = 24f
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(status)
            addView(Button(context).apply {
                text = "1. 在系统设置里启用 Silan 输入法"
                isAllCaps = false
                setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            })
            addView(Button(context).apply {
                text = "2. 切换到 Silan 输入法"
                isAllCaps = false
                setOnClickListener { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            })
            addView(EditText(context).apply { hint = "3. 在这里试试打字" })
            addView(feedbackRow(
                title = "按键震动",
                initial = FeelPrefs.hapticLevel(context),
                topPad = (16 * density).toInt(),
                onSelect = { FeelPrefs.setHapticLevel(context, it) },
            ))
            addView(feedbackRow(
                title = "按键音",
                initial = FeelPrefs.soundLevel(context),
                topPad = (8 * density).toInt(),
                onSelect = { FeelPrefs.setSoundLevel(context, it) },
            ))
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(column) })
        RimeEngine.start(this) {
            status.text = if (RimeEngine.ready) "词库已就绪" else "词库准备失败，请重新打开应用"
        }
    }

    private fun feedbackRow(
        title: String,
        initial: FeedbackLevel,
        topPad: Int,
        onSelect: (FeedbackLevel) -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, topPad, 0, 0)
        addView(TextView(context).apply {
            text = title
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val group = RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val idToLevel = HashMap<Int, FeedbackLevel>()
        for (level in FeedbackLevel.entries) {
            val btnId = View.generateViewId()
            idToLevel[btnId] = level
            group.addView(RadioButton(context).apply {
                id = btnId
                text = level.label
                isChecked = level == initial
            })
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            idToLevel[checkedId]?.let(onSelect)
        }
        addView(group)
    }
}
