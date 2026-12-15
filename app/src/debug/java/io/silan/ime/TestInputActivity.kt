package io.silan.ime

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout

/** Debug-only scratchpad with a single auto-focused EditText for automated adb device checks. */
class TestInputActivity : Activity() {
    private lateinit var input: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        input = EditText(this).apply {
            hint = "Silan 输入法测试"
            textSize = 18f
            gravity = Gravity.TOP or Gravity.START
            setPadding(pad, pad, pad, pad)
            isFocusableInTouchMode = true
        }
        val root = FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(
                input,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        setContentView(root)
        input.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            input.post {
                input.requestFocus()
                getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }
}
