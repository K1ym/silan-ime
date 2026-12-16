package io.silan.ime

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.silan.ime.rime.Keysym
import io.silan.ime.rime.Rime
import io.silan.ime.rime.RimeEngine

class SilanImeService : InputMethodService() {
    private var keyboard: KeyboardView? = null
    private var bar: CandidateBar? = null
    private var candidateGrid: CandidateGridView? = null
    private var popupOverlay: KeyPopupOverlay? = null
    private var contentColumn: LinearLayout? = null
    private lateinit var feedback: FeedbackController
    private lateinit var perf: PerfTracker
    private val candidatePager = CandidateGridPager(PAGE_SIZE)
    private val rimePageSource = object : CandidatePageSource {
        override fun currentCandidates(): Array<String> =
            if (RimeEngine.ready) Rime.candidates() else emptyArray()

        override fun changePage(backward: Boolean): Boolean =
            RimeEngine.ready && Rime.changePage(backward)

        override fun selectCandidateOnCurrentPage(index: Int): Boolean =
            RimeEngine.ready && Rime.selectCandidate(index)
    }
    private var topOverflowPx = 0
    private var bottomPadPx = 0
    private var navInsetBottomPx = 0
    private var imeNavBarPx = 0
    private var watchedNavBar: View? = null
    private val insetLoc = IntArray(2)
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        feedback.reload()
    }

    private var zh = true
    private var symbols = false
    private var caps = false
    private var composing = false
    private var gridExpanded = false
    private var showOnboardingHint = false

    override fun onCreate() {
        super.onCreate()
        feedback = FeedbackController(this)
        perf = PerfTracker.forContext(this)
        FeelPrefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        RimeEngine.start(this) { refresh() }
    }

    override fun onDestroy() {
        RimeEngine.syncUserData(force = true)
        FeelPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val palette = Palette.of(this)
        val density = resources.displayMetrics.density
        val spec = currentLayoutSpec(resources.configuration)
        topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
        bottomPadPx = (spec.bottomPadDp * density).toInt()
        val bar = CandidateBar(
            this, palette,
            onPick = { i -> if (RimeEngine.ready) Rime.selectCandidate(i); sync() },
            onExpand = ::expandCandidateGrid,
            onMark = {
                FeelPrefs.dismissOnboardingHint(this)
                showOnboardingHint = false
                this.bar?.setOnboardingHint(null)
                startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
        ).apply {
            maxWidthDp = spec.maxWidthDp
            candidateRowHeightDp = spec.candidateBarHeightDp
        }
        val overlay = KeyPopupOverlay(this, palette)
        val keyboard = KeyboardView(
            this,
            palette,
            feedback,
            perf,
            onKey = ::onKey,
            onMoveCursor = ::onMoveCursor,
            onClearSwipe = ::onClearSwipe,
        ).apply {
            popupOverlay = overlay
            layoutSpec = spec
        }
        val grid = CandidateGridView(
            this,
            palette,
            onPick = ::onPickGridCandidate,
            onCollapse = { collapseCandidateGrid() },
            onNeedMore = ::loadMoreGridCandidates,
        ).apply {
            layoutSpec = spec
            visibility = View.GONE
        }
        gridExpanded = false
        candidatePager.clear()
        this.bar = bar
        this.keyboard = keyboard
        this.candidateGrid = grid
        this.popupOverlay = overlay
        refresh()
        val topBorder = View(this).apply {
            setBackgroundColor(palette.topBorder)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(palette.kb)
            setPadding(0, 0, 0, bottomInsetPx())
            // Since Android 15 the keyboard draws behind the navigation bar, whose back and switcher buttons would cover the bottom row.
            setOnApplyWindowInsetsListener { _, insets ->
                navInsetBottomPx = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                else @Suppress("DEPRECATION") insets.systemWindowInsetBottom
                applyBottomPadding()
                insets
            }
            addView(
                topBorder,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1),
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
            addView(
                grid,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        this.contentColumn = column
        return FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(
                column,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = topOverflowPx },
            )
            addView(
                overlay,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayoutSpec(newConfig)
    }

    private fun currentLayoutSpec(config: Configuration): KeyboardLayoutSpec =
        resolveKeyboardLayoutSpec(
            smallestScreenWidthDp = config.smallestScreenWidthDp,
            isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE,
        )

    private fun applyLayoutSpec(config: Configuration) {
        val density = resources.displayMetrics.density
        val spec = currentLayoutSpec(config)
        bottomPadPx = (spec.bottomPadDp * density).toInt()
        popupOverlay?.clearAll()
        keyboard?.layoutSpec = spec
        candidateGrid?.layoutSpec = spec
        bar?.let { b ->
            b.maxWidthDp = spec.maxWidthDp
            b.candidateRowHeightDp = spec.candidateBarHeightDp
            b.requestLayout()
        }
        applyBottomPadding()
    }

    // Android 16 lets an IME hide the IME navigation bar (back + switcher buttons) by hiding captionBar
    // insets; the IME must then offer its own switcher. Back still works through the system back gesture.
    private fun hideSystemImeNavBar() {
        val hidden = Build.VERSION.SDK_INT >= 36 &&
            window?.window?.insetsController?.hide(WindowInsets.Type.captionBar()) != null
        bar?.setImeSwitcher(
            visible = hidden && shouldOfferSwitchingToNextInputMethod(),
            onTap = { switchToNextInputMethod(false) },
            onLongPress = { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() },
        )
    }

    private fun bottomInsetPx() = bottomPadPx + maxOf(navInsetBottomPx, imeNavBarPx)

    private fun applyBottomPadding() {
        contentColumn?.let { if (it.paddingBottom != bottomInsetPx()) it.setPadding(0, 0, 0, bottomInsetPx()) }
    }

    // With gesture navigation (API 33+) the framework draws the IME's back and switcher buttons inside this
    // window, in a ~48dp strip, while the navigationBars inset only covers the ~12dp gesture handle.
    private fun watchImeNavBar() {
        val decor = window?.window?.decorView ?: return
        decor.post {
            if (watchedNavBar?.isAttachedToWindow == false) watchedNavBar = null
            val frame = watchedNavBar ?: findViewByClassName(decor, "NavigationBarFrame")?.also { f ->
                watchedNavBar = f
                f.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateImeNavBar(f) }
            } ?: return@post
            updateImeNavBar(frame)
        }
    }

    private fun updateImeNavBar(frame: View) {
        imeNavBarPx = if (frame.isShown) frame.height else 0
        applyBottomPadding()
    }

    private fun findViewByClassName(v: View, name: String): View? {
        if (v.javaClass.simpleName == name) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findViewByClassName(v.getChildAt(i), name)?.let { return it }
        return null
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (!isFullscreenMode) {
            val column = contentColumn
            val contentTop = if (column != null && column.isLaidOut && column.height > 0) {
                column.getLocationInWindow(insetLoc)
                insetLoc[1]
            } else {
                outInsets.contentTopInsets + topOverflowPx
            }
            outInsets.contentTopInsets = contentTop
            outInsets.visibleTopInsets = contentTop
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_CONTENT
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        feedback.reload()
        perf.clearPending()
        showOnboardingHint = if (restarting) {
            FeelPrefs.isOnboardingHintActive(this)
        } else {
            FeelPrefs.recordKeyboardOpen(this)
        }
        applyLayoutSpec(resources.configuration)
        hideSystemImeNavBar()
        watchImeNavBar()
        popupOverlay?.clearAll()
        collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        if (RimeEngine.ready) Rime.clearComposition()
        composing = false
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        symbols = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
        zh = !(cls == InputType.TYPE_CLASS_TEXT && variation in LATIN_VARIATIONS)
        caps = false
        refresh()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        perf.clearPending()
        popupOverlay?.clearAll()
        collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        if (RimeEngine.ready) Rime.clearComposition()
        composing = false
        RimeEngine.syncUserData()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && gridExpanded && event.repeatCount == 0) {
            collapseCandidateGrid()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun expandCandidateGrid() {
        if (!composing || !RimeEngine.ready || gridExpanded) return
        popupOverlay?.clearAll()
        val items = candidatePager.open(rimePageSource)
        if (items.isEmpty()) return
        gridExpanded = true
        candidateGrid?.show(items, preedit = Rime.preedit(), resetScroll = true)
        updateGridVisibility()
    }

    private fun loadMoreGridCandidates() {
        if (!gridExpanded || !RimeEngine.ready) return
        if (candidatePager.loadMore(rimePageSource)) {
            candidateGrid?.show(candidatePager.candidates, preedit = Rime.preedit(), resetScroll = false)
        }
    }

    private fun onPickGridCandidate(globalIndex: Int) {
        if (!RimeEngine.ready) return
        gridExpanded = false
        candidatePager.select(rimePageSource, globalIndex)
        updateGridVisibility()
        sync()
    }

    private fun collapseCandidateGrid(rewindPage: Boolean = true, refreshAfter: Boolean = true) {
        if (!gridExpanded && !candidatePager.isActive) return
        gridExpanded = false
        if (rewindPage && RimeEngine.ready) {
            candidatePager.close(rimePageSource)
        } else {
            candidatePager.clear()
        }
        updateGridVisibility()
        if (refreshAfter) refresh()
    }

    private fun updateGridVisibility() {
        bar?.visibility = if (gridExpanded) View.GONE else View.VISIBLE
        keyboard?.visibility = if (gridExpanded) View.GONE else View.VISIBLE
        candidateGrid?.visibility = if (gridExpanded) View.VISIBLE else View.GONE
    }

    private fun onKey(code: String) {
        val ic = currentInputConnection ?: return
        val rime = zh && RimeEngine.ready
        when (code) {
            "shift" -> caps = !caps
            "sym" -> { commitRaw(); symbols = !symbols }
            "lang" -> { commitRaw(); zh = !zh; symbols = false }
            "del" -> if (composing) rimeKey(Keysym.BACKSPACE) else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            "space" -> if (composing) rimeKey(Keysym.SPACE) else ic.commitText(" ", 1)
            "ret" -> if (composing) commitRaw() else enter()
            "，" -> if (rime) rimeKey(','.code) else ic.commitText(if (zh) "，" else ",", 1)
            else -> when {
                !symbols && code.length == 1 && code[0] in 'a'..'z' -> {
                    if (rime && !caps) rimeKey(code[0].code) else ic.commitText(if (caps) code.uppercase() else code, 1)
                    caps = false
                }
                else -> { commitRaw(); ic.commitText(code, 1) }
            }
        }
        refresh()
    }

    private fun onMoveCursor(delta: Int) {
        if (delta == 0) return
        if (composing) {
            commitRaw()
            refresh()
        }
        sendDownUpKeyEvents(if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
    }

    private fun onClearSwipe() {
        val ic = currentInputConnection ?: return
        if (composing) {
            if (RimeEngine.ready) Rime.clearComposition()
            composing = false
            ic.setComposingText("", 1)
            ic.finishComposingText()
            refresh()
            return
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            refresh()
        }
    }

    private fun rimeKey(keysym: Int) {
        Rime.processKey(keysym, 0)
        sync(refreshUi = false)
    }

    /** Pulls Rime's committed text and composition into the editor and the candidate bar. */
    private fun sync(refreshUi: Boolean = true) {
        val ic = currentInputConnection ?: return
        if (!RimeEngine.ready) return
        Rime.takeCommit()?.let { ic.commitText(it, 1) }
        val preedit = Rime.preedit()
        composing = preedit.isNotEmpty()
        if (composing) ic.setComposingText(preedit, 1) else ic.finishComposingText()
        if (refreshUi) refresh()
    }

    private fun commitRaw() {
        if (!composing) return
        val raw = Rime.rawInput()
        Rime.clearComposition()
        composing = false
        currentInputConnection?.commitText(raw, 1)
    }

    private fun enter() {
        val info = currentInputEditorInfo
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val noAction = info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        if (!noAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun returnLabel(): String {
        if (composing) return "确定"
        val info = currentInputEditorInfo ?: return "换行"
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return "换行"
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> "发送"
            EditorInfo.IME_ACTION_SEARCH -> "搜索"
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_NEXT -> "下一项"
            EditorInfo.IME_ACTION_DONE -> "完成"
            else -> "换行"
        }
    }

    private fun refresh() {
        if (!composing && gridExpanded) {
            collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        }
        val keyboard = keyboard ?: return
        val label = returnLabel()
        keyboard.rows = if (symbols) Layouts.symbols(zh, label) else Layouts.letters(zh, label)
        keyboard.upperCaseLabels = false
        keyboard.zhMode = zh
        keyboard.capsOn = caps
        keyboard.returnActive = !composing && label != "换行" &&
            !currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty()
        keyboard.invalidate()

        val bar = bar ?: return
        val candidates = if (composing && RimeEngine.ready) Rime.candidates() else emptyArray()
        val preedit = if (composing && RimeEngine.ready) Rime.preedit() else ""
        bar.show(candidates, preedit = preedit)
        bar.setOnboardingHint(if (showOnboardingHint) getString(R.string.idle_hint_open_settings) else null)
        bar.setStatus(if (RimeEngine.ready || !zh) "" else "正在准备词库…")
        perf.markCandidatesUpdated()
    }

    private companion object {
        const val PAGE_SIZE = 9 // matches menu/page_size in default.custom.yaml
        val LATIN_VARIATIONS = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
        )
    }
}
