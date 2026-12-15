package io.silan.ime

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.silan.ime.rime.RimeEngine

/** Launcher screen: enable the keyboard, switch to it, try it, and warm up the dictionary. */
class SetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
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
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(column) })
        RimeEngine.start(this) {
            status.text = if (RimeEngine.ready) "词库已就绪" else "词库准备失败，请重新打开应用"
        }
    }
}
