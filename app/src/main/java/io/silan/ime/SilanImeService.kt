package io.silan.ime

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.silan.ime.ai.AiBackendProvider
import io.silan.ime.ai.AiMetricsLogger
import io.silan.ime.ai.AiPrefs
import io.silan.ime.ai.AskClipboardReadResult
import io.silan.ime.ai.AskSilanBarState
import io.silan.ime.ai.AskSilanClipboardBridge
import io.silan.ime.ai.AskSilanController
import io.silan.ime.ai.AskSilanEditorBridge
import io.silan.ime.ai.AskSilanPanel
import io.silan.ime.ai.AskSilanPanelState
import io.silan.ime.ai.AskSilanScheduler
import io.silan.ime.ai.AskSilanUiState
import io.silan.ime.ai.CompletionBarState
import io.silan.ime.ai.CompletionController
import io.silan.ime.ai.CompletionEditorBridge
import io.silan.ime.ai.CompletionScheduler
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.ai.EditorSignal
import io.silan.ime.ai.RewriteBarState
import io.silan.ime.ai.RewriteController
import io.silan.ime.ai.RewriteEditorBridge
import io.silan.ime.ai.RewritePanelState
import io.silan.ime.ai.RewritePreviewPanel
import io.silan.ime.ai.RewriteScheduler
import io.silan.ime.ai.RewriteUiState
import io.silan.ime.clipboard.ClipboardCapture
import io.silan.ime.clipboard.ClipboardEntry
import io.silan.ime.clipboard.ClipboardPanel
import io.silan.ime.clipboard.ClipboardPanelUiState
import io.silan.ime.clipboard.ClipboardPrefs
import io.silan.ime.clipboard.ClipboardRuntime
import io.silan.ime.clipboard.EncryptedClipboardStore
import io.silan.ime.clipboard.QuickPasteAiChip
import io.silan.ime.clipboard.QuickPasteController
import io.silan.ime.data.TypingDataRuntime
import io.silan.ime.data.TypingEventKind
import io.silan.ime.data.TypingSessionAccumulator
import io.silan.ime.pairing.SilanPairingPrefs
import io.silan.ime.rime.Keysym
import io.silan.ime.rime.Rime
import io.silan.ime.rime.RimeEngine
import io.silan.ime.voice.AndroidAudioCapture
import io.silan.ime.voice.VoiceBarPresentation
import io.silan.ime.voice.VoiceController
import io.silan.ime.voice.VoiceDownloadState
import io.silan.ime.voice.VoiceEditorBridge
import io.silan.ime.voice.VoiceMetricsLogger
import io.silan.ime.voice.VoicePermissionActivity
import io.silan.ime.voice.VoicePermissionBridge
import io.silan.ime.voice.VoicePermissionState
import io.silan.ime.voice.VoicePermissionStatus
import io.silan.ime.voice.VoicePhase
import io.silan.ime.voice.VoicePrefs
import io.silan.ime.voice.VoiceRuntime
import io.silan.ime.voice.VoiceScheduler
import io.silan.ime.voice.VoiceSelectionReaction
import io.silan.ime.voice.VoiceTarget
import io.silan.ime.voice.VoiceUiState

class SilanImeService : InputMethodService() {
    private var keyboard: KeyboardView? = null
    private var bar: CandidateBar? = null
    private var rewritePanel: RewritePreviewPanel? = null
    private var askSilanPanel: AskSilanPanel? = null
    private var clipboardPanel: ClipboardPanel? = null
    private var candidateGrid: CandidateGridView? = null
    private var popupOverlay: KeyPopupOverlay? = null
    private var contentColumn: LinearLayout? = null
    private lateinit var feedback: FeedbackController
    private lateinit var perf: PerfTracker
    private lateinit var aiMetrics: AiMetricsLogger
    private lateinit var voiceMetrics: VoiceMetricsLogger
    private lateinit var rewriteController: RewriteController
    private lateinit var completionController: CompletionController
    private lateinit var askSilanController: AskSilanController
    private lateinit var voiceController: VoiceController
    private lateinit var typingAccumulator: TypingSessionAccumulator
    private lateinit var pairingPrefs: SilanPairingPrefs
    private lateinit var clipboardPrefs: ClipboardPrefs
    private lateinit var clipboardStore: EncryptedClipboardStore
    private lateinit var quickPasteController: QuickPasteController
    private var clipboardManager: ClipboardManager? = null
    private var voicePermissionListener: ((VoicePermissionStatus) -> Unit)? = null
    private var voiceDownloadListener: ((VoiceDownloadState) -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val typingIdleFlushRunnable = Runnable {
        if (::typingAccumulator.isInitialized) {
            typingAccumulator.onIdleTick()
        }
    }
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
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == FeelPrefs.KEY_HAPTIC_LEVEL || key == FeelPrefs.KEY_SOUND_LEVEL) {
            feedback.reload()
        }
        if (key == null || key == FeelPrefs.KEY_SPLIT_SIDE_MARGIN_DP) {
            applySplitSideMargin()
        }
        if (key == null || key == FeelPrefs.KEY_TOOLBAR_COLLAPSED) {
            mainHandler.post(::syncIdleToolbarState)
        }
    }
    private val clipboardPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == ClipboardPrefs.KEY_ENABLED || key == ClipboardPrefs.KEY_DATA_REVISION) {
            mainHandler.post {
                if (!clipboardPrefs.isEnabled() || clipboardStore.totalCount() == 0) {
                    quickPasteController.onHistoryWiped()
                }
                if (clipboardPanelOpen) {
                    renderClipboardPanel(resetScroll = false)
                }
            }
        }
    }
    private val primaryClipListener = ClipboardManager.OnPrimaryClipChangedListener {
        capturePrimaryClip(isResync = false)
    }

    private var zh = true
    private var symbols = false
    private var caps = false
    private var composing = false
    private var gridExpanded = false
    private var clipboardPanelOpen = false
    private var isPasswordField = false
    private var bottomRowVariant = BottomRowVariant.DEFAULT
    private var showOnboardingHint = false
    private var aiConfigured = false
    private var wasInstructionTyping = false
    private var lastVoicePhase: VoicePhase = VoicePhase.Idle
    private var currentEditorSignal: EditorSignal? = null

    override fun onCreate() {
        super.onCreate()
        feedback = FeedbackController(this)
        perf = PerfTracker.forContext(this)
        aiMetrics = AiMetricsLogger.forContext(this)
        voiceMetrics = VoiceMetricsLogger.forContext(this)
        val mainScheduler = MainHandlerScheduler(mainHandler)
        pairingPrefs = SilanPairingPrefs.create(this)
        clipboardPrefs = ClipboardRuntime.prefs(this)
        clipboardStore = ClipboardRuntime.store(this)
        quickPasteController = QuickPasteController(
            prefs = clipboardPrefs,
            onStateChanged = { state -> bar?.setQuickPasteBarState(state) },
        )
        typingAccumulator = TypingSessionAccumulator(
            onEventReady = { event -> TypingDataRuntime.submitEventAsync(this, event) },
        )
        askSilanController = AskSilanController(
            backendProvider = { AiBackendProvider.createOrNull(this, aiMetrics) },
            editorBridge = createAskSilanEditorBridge(),
            clipboardBridge = createAskSilanClipboardBridge(),
            scheduler = mainScheduler,
            metricsLogger = aiMetrics,
            onOpenSettings = ::openSettings,
            onCancelVoice = {
                if (::voiceController.isInitialized) {
                    voiceController.cancelActiveVoice()
                }
            },
            onBackfillAccepted = { instruction, draft ->
                val meta = instruction.trim().takeIf { it.isNotEmpty() }
                    ?.let { mapOf("instruction" to it) }
                    ?: emptyMap()
                typingAccumulator.recordAiInteraction(TypingEventKind.AI_ASK, draft, meta)
            },
            appNameProvider = ::resolveCurrentAppNameForSilan,
            onStateChanged = ::applyAskSilanUiState,
        )
        rewriteController = RewriteController(
            backendProvider = { AiBackendProvider.createOrNull(this, aiMetrics) },
            editorBridge = createRewriteEditorBridge(),
            scheduler = mainScheduler,
            metricsLogger = aiMetrics,
            onDraftAccepted = { action, tone, draft ->
                val meta = buildMap {
                    put("action", action.metricTag)
                    if (tone != null) put("tone", tone.metricTag)
                }
                typingAccumulator.recordAiInteraction(TypingEventKind.AI_REWRITE, draft, meta)
            },
            appNameProvider = ::resolveCurrentAppNameForSilan,
            onStateChanged = ::applyRewriteUiState,
        )
        completionController = CompletionController(
            backendProvider = { AiBackendProvider.createOrNull(this, aiMetrics) },
            editorBridge = createCompletionEditorBridge(),
            scheduler = mainScheduler,
            quotaStore = AiPrefs.completionDailyQuotaStore(this),
            dailyLimitProvider = { AiPrefs.completionDailyLimit(this) },
            isSuppressed = {
                composing ||
                    gridExpanded ||
                    clipboardPanelOpen ||
                    askSilanController.isActive ||
                    rewriteController.isPanelVisible ||
                    rewriteController.state.bar != RewriteBarState.Hidden ||
                    (voiceController.state.isActive && voiceController.state.phase !is VoicePhase.ModelDownloading)
            },
            onDisableCompletionPermanently = { AiPrefs.setCompletionEnabled(this, false) },
            metricsLogger = aiMetrics,
            onSuggestionAccepted = { accepted ->
                typingAccumulator.recordAiInteraction(TypingEventKind.AI_COMPLETION, accepted)
            },
            appNameProvider = ::resolveCurrentAppNameForSilan,
            onStateChanged = { state -> bar?.setCompletionBarState(state) },
        )
        val voiceDownloader = VoiceRuntime.downloader(this)
        voiceController = VoiceController(
            asrEngine = VoiceRuntime.engine(this),
            audioCapture = AndroidAudioCapture(),
            backendProvider = { AiBackendProvider.createOrNull(this, aiMetrics) },
            editorBridge = createVoiceEditorBridge(),
            scheduler = mainScheduler,
            permissionStatusProvider = { VoicePermissionState.currentForService(this) },
            modelDownloadStateProvider = { voiceDownloader.state },
            isMeteredNetworkProvider = ::isActiveNetworkMetered,
            isInputViewShownProvider = { isInputViewShown },
            aiConfiguredProvider = { AiBackendProvider.isConfigured(this) },
            autoPolishEnabledProvider = { VoicePrefs.isAutoPolishEnabled(this) },
            onRequestMicPermission = { startActivity(VoicePermissionActivity.launchIntent(this)) },
            onOpenAppPermissionSettings = {
                startActivity(VoicePermissionState.appPermissionSettingsIntent(packageName))
            },
            onStartModelDownload = { voiceDownloader.startDownload() },
            onCancelModelDownload = { voiceDownloader.cancel() },
            onVoiceStarting = ::onVoiceStarting,
            onAskPanelTranscriptReady = { rawInstruction ->
                askSilanController.submitVoiceInstruction(rawInstruction)
            },
            voiceMetricsLogger = voiceMetrics,
            aiMetricsLogger = aiMetrics,
            onTextFinalized = { text, polished ->
                if (polished) {
                    typingAccumulator.recordAiInteraction(TypingEventKind.VOICE_POLISH, text)
                } else {
                    onHostTextCommitted(text)
                }
            },
            appNameProvider = ::resolveCurrentAppNameForSilan,
            onStateChanged = ::applyVoiceUiState,
        )
        val permListener: (VoicePermissionStatus) -> Unit = { status ->
            mainScheduler.postMain { voiceController.onPermissionResult(status) }
        }
        voicePermissionListener = permListener
        VoicePermissionBridge.setListener(permListener)
        val dlListener: (VoiceDownloadState) -> Unit = { dlState ->
            mainScheduler.postMain { voiceController.onDownloadStateChanged(dlState) }
        }
        voiceDownloadListener = dlListener
        voiceDownloader.addListener(dlListener)
        FeelPrefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        ClipboardPrefs.sharedPreferences(this).registerOnSharedPreferenceChangeListener(clipboardPrefsListener)
        clipboardManager = (getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager)?.also { cm ->
            runCatching { cm.addPrimaryClipChangedListener(primaryClipListener) }
        }
        RimeEngine.start(this) { refresh() }
    }

    override fun onDestroy() {
        clipboardManager?.let { cm ->
            runCatching { cm.removePrimaryClipChangedListener(primaryClipListener) }
        }
        clipboardManager = null
        ClipboardPrefs.sharedPreferences(this).unregisterOnSharedPreferenceChangeListener(clipboardPrefsListener)
        if (::quickPasteController.isInitialized) {
            quickPasteController.onKeyboardClosed()
        }
        voicePermissionListener?.let(VoicePermissionBridge::clearListener)
        voicePermissionListener = null
        voiceDownloadListener?.let { VoiceRuntime.downloader(this).removeListener(it) }
        voiceDownloadListener = null
        voiceController.onInputViewFinished()
        askSilanController.onInputViewFinished()
        rewriteController.onInputViewFinished()
        completionController.onInputViewFinished()
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        if (::typingAccumulator.isInitialized) {
            typingAccumulator.onInputFinished()
        }
        RimeEngine.syncUserData(force = true)
        FeelPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        VoiceRuntime.engineIfInitialized()?.onTrimMemory(level)
    }

    override fun onCreateInputView(): View {
        val palette = Palette.of(this)
        val density = resources.displayMetrics.density
        val spec = currentLayoutSpec(resources.configuration)
        topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
        bottomPadPx = (spec.bottomPadDp * density).toInt()
        val bar = CandidateBar(
            this, palette,
            onPick = { i ->
                if (!voiceController.state.isCapturingOrFlushing) {
                    if (!askSilanController.isInstructionTyping) {
                        voiceController.onUserTypingAction()
                        askSilanController.onHostTypingAction()
                        rewriteController.onUserTypingAction()
                        completionController.onUserKeyOrAction()
                        quickPasteController.onUserTypingOrAction()
                    }
                    if (RimeEngine.ready) Rime.selectCandidate(i)
                    sync()
                }
            },
            onExpand = ::expandCandidateGrid,
            onMark = ::onSilanMarkTapped,
            onMarkLongPress = {
                if (!voiceController.state.isCapturingOrFlushing) {
                    this.bar?.let { feedback.play(it, KeyFeedbackKind.LONG_PRESS) }
                    openSettings()
                }
            },
            onRewriteAction = { action, tone ->
                if (!voiceController.state.isCapturingOrFlushing) {
                    rewriteController.startRewrite(action, tone)
                }
            },
            onRewriteToneBack = { rewriteController.setToneExpanded(false) },
            onRewriteUndo = { rewriteController.undoReplacement() },
            onCompletionAccept = {
                if (!voiceController.state.isCapturingOrFlushing) {
                    voiceController.onUserTypingAction()
                    if (completionController.acceptSuggestion()) {
                        this.bar?.let { feedback.play(it, KeyFeedbackKind.SPACE) }
                        refresh()
                    }
                }
            },
            onCompletionDismiss = { completionController.dismissSuggestion() },
            onCompletionLongPress = {
                this.bar?.let { feedback.play(it, KeyFeedbackKind.LONG_PRESS) }
                completionController.openQuickDisable()
            },
            onCompletionQuickBack = { completionController.closeQuickDisable() },
            onCompletionPauseSession = { completionController.pauseForSession() },
            onCompletionDisable = { completionController.disablePermanently() },
            onAskSetupOpen = { askSilanController.openSetupFromPrompt() },
            onAskSetupDismiss = { askSilanController.dismissSetupPrompt() },
            onAskInstructionBack = { askSilanController.exitInstructionTyping(returnToMenu = true) },
            onAskInstructionClose = { askSilanController.closePanel() },
            onAskUndo = { askSilanController.undoBackfill() },
            onVoiceMicPressDown = { voiceController.onMicPressDown(VoiceTarget.EDITOR) },
            onVoiceMicDrag = { dyDp -> voiceController.onMicDrag(dyDp) },
            onVoiceMicRelease = { voiceController.onMicRelease() },
            onVoiceMicCancel = { voiceController.cancelActiveVoice() },
            onVoiceRequestPermission = { voiceController.onRequestPermissionClicked() },
            onVoiceConfirmModelDownload = { voiceController.onConfirmModelDownload() },
            onVoiceCancelModelDownload = { voiceController.onCancelModelDownload() },
            onVoiceDismissPrompt = { voiceController.onDismissPrompt() },
            onVoiceUseRawDuringPolish = { voiceController.useRawDuringPolish() },
            onVoiceTogglePolishedAndRaw = { voiceController.togglePolishedAndRaw() },
            onVoiceUndoRawCommit = { voiceController.undoRawCommit() },
            onToolbarItemClick = ::onIdleToolbarItemClick,
            onToolbarToggleExpanded = ::onIdleToolbarToggleExpanded,
            onQuickPasteTap = ::onQuickPasteTapped,
            onQuickPasteDismiss = { quickPasteController.dismiss() },
            onQuickPasteAiAction = ::onQuickPasteAiActionTapped,
        ).apply {
            isSplitLayout = spec.split != null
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
        val rewritePanel = RewritePreviewPanel(
            context = this,
            palette = palette,
            onReplace = { rewriteController.applyPrimaryAction() },
            onRegenerate = { rewriteController.regenerate() },
            onCopy = { rewriteController.copyCurrentDraft() },
            onCancel = { rewriteController.cancelPanel() },
            onRetry = { rewriteController.retry() },
            onOpenSettings = ::openSettings,
            onSwitchDraft = { delta -> rewriteController.switchDraft(delta) },
        ).apply {
            layoutSpec = spec
            visibility = View.GONE
        }
        val askSilanPanel = AskSilanPanel(
            context = this,
            palette = palette,
            onClose = { askSilanController.closePanel() },
            onOpenSettings = ::openSettings,
            onReturnToMenu = { askSilanController.returnToMenu() },
            onToggleClipboard = { askSilanController.toggleClipboardQuote() },
            onEnterInstructionTyping = { askSilanController.enterInstructionTyping() },
            onSelectQuickCommand = { cmd -> askSilanController.selectQuickCommand(cmd) },
            onBackfill = { askSilanController.applyBackfill() },
            onAlternative = { askSilanController.regenerateAlternative() },
            onShorter = { askSilanController.makeShorter() },
            onRetry = { askSilanController.retry() },
            onSwitchDraft = { delta -> askSilanController.switchDraft(delta) },
            onVoiceMicPressDown = { voiceController.onMicPressDown(VoiceTarget.ASK_PANEL) },
            onVoiceMicDrag = { dyDp -> voiceController.onMicDrag(dyDp) },
            onVoiceMicRelease = { voiceController.onMicRelease() },
            onVoiceMicCancel = { voiceController.cancelActiveVoice() },
            onVoiceRequestPermission = { voiceController.onRequestPermissionClicked() },
            onVoiceConfirmModelDownload = { voiceController.onConfirmModelDownload() },
            onVoiceCancelModelDownload = { voiceController.onCancelModelDownload() },
            onVoiceDismissPrompt = { voiceController.onDismissPrompt() },
        ).apply {
            layoutSpec = spec
            visibility = View.GONE
        }
        val clipboardPanel = ClipboardPanel(
            context = this,
            palette = palette,
            onClose = ::closeClipboardPanel,
            onPaste = ::pasteFromClipboardPanel,
            onTogglePin = ::togglePinFromClipboardPanel,
            onDelete = ::deleteFromClipboardPanel,
            onClearUnpinned = ::clearUnpinnedFromClipboardPanel,
        ).apply {
            layoutSpec = spec
            visibility = View.GONE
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
        clipboardPanelOpen = false
        candidatePager.clear()
        this.bar = bar
        this.keyboard = keyboard
        this.rewritePanel = rewritePanel
        this.askSilanPanel = askSilanPanel
        this.clipboardPanel = clipboardPanel
        this.candidateGrid = grid
        this.popupOverlay = overlay
        refresh()
        applyRewriteUiState(rewriteController.state)
        applyAskSilanUiState(askSilanController.state)
        bar.setCompletionBarState(completionController.state)
        bar.setQuickPasteBarState(quickPasteController.state)
        syncIdleToolbarState()
        syncVoiceViews(voiceController.state)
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
                rewritePanel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                askSilanPanel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                clipboardPanel,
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
            splitSideMarginDp = FeelPrefs.splitSideMarginDp(this),
        )

    private fun applySplitSideMargin() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(::applySplitSideMargin)
            return
        }
        val kb = keyboard ?: return
        val spec = currentLayoutSpec(resources.configuration)
        if (kb.layoutSpec == spec) return
        popupOverlay?.clearAll()
        kb.layoutSpec = spec
        clipboardPanel?.layoutSpec = spec
    }

    private fun applyLayoutSpec(config: Configuration) {
        val density = resources.displayMetrics.density
        val spec = currentLayoutSpec(config)
        bottomPadPx = (spec.bottomPadDp * density).toInt()
        popupOverlay?.clearAll()
        keyboard?.layoutSpec = spec
        rewritePanel?.layoutSpec = spec
        askSilanPanel?.layoutSpec = spec
        clipboardPanel?.layoutSpec = spec
        candidateGrid?.layoutSpec = spec
        bar?.let { b ->
            b.isSplitLayout = spec.split != null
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
        clipboardPanelOpen = false
        collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        if (RimeEngine.ready) Rime.clearComposition()
        composing = false
        val profile = resolveInputFieldProfile(info.inputType)
        symbols = profile.startInSymbols
        zh = profile.startInZh
        isPasswordField = profile.isPassword
        bottomRowVariant = profile.bottomRowVariant
        caps = false
        aiConfigured = AiBackendProvider.isConfigured(this)
        val signal = EditorSignal.from(info)
        currentEditorSignal = signal
        capturePrimaryClip(isResync = true)
        quickPasteController.onKeyboardOpened(
            newestEntry = if (clipboardPrefs.isEnabled()) clipboardStore.newestEntry() else null,
            aiConfigured = aiConfigured,
            editorAllowsAi = RewriteController.isRewriteAllowed(signal),
            uiIsZh = isUiChinese(),
            restarting = restarting,
        )
        syncIdleToolbarState()
        updateSurfaceVisibility()
        if (aiConfigured &&
            !EditorSensitivity.isAiBlocked(signal) &&
            pairingPrefs.isPaired() &&
            pairingPrefs.isIncludeAppNameInSync()
        ) {
            TypingDataRuntime.warmAppLabelAsync(this, info.packageName)
        }
        askSilanController.onEditorChanged(
            signal = signal,
            configured = aiConfigured,
            initialSelStart = info.initialSelStart,
            initialSelEnd = info.initialSelEnd,
        )
        rewriteController.onEditorChanged(signal, aiConfigured)
        completionController.onEditorChanged(
            signal = signal,
            configured = aiConfigured,
            enabled = AiPrefs.isCompletionEnabled(this),
        )
        voiceController.onEditorChanged(
            signal = signal,
            aiConfigured = aiConfigured,
            autoPolishEnabled = VoicePrefs.isAutoPolishEnabled(this),
        )
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        val typingPrefs = TypingDataRuntime.prefs(this)
        if (typingPrefs.isCaptureActive()) {
            val hostPkg = info.packageName
            typingAccumulator.onEditorStarted(
                signal = signal,
                appLabel = TypingDataRuntime.cachedAppLabel(hostPkg),
                userExcludedPackages = typingPrefs.userExcludedPackages(),
                captureActive = true,
                tier = typingPrefs.effectiveTier(),
                includeAppName = typingPrefs.isIncludeAppNameEnabled(),
            )
            if (!hostPkg.isNullOrBlank() && !EditorSensitivity.isTypingCaptureBlocked(signal, emptySet())) {
                TypingDataRuntime.recordRecentAppAsync(this, hostPkg)
            }
        } else {
            typingAccumulator.onCaptureDisabled()
        }
        askSilanController.onVoiceUiStateChanged(voiceController.state)
        syncVoiceViews(voiceController.state)
        refresh()
        if (aiConfigured &&
            info.initialSelStart >= 0 &&
            info.initialSelEnd >= 0 &&
            info.initialSelStart != info.initialSelEnd
        ) {
            val initialSelected = currentInputConnection?.getSelectedText(0)?.toString()
            rewriteController.onSelectionChanged(info.initialSelStart, info.initialSelEnd, initialSelected)
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (composing || gridExpanded) return
        when (
            VoiceBarPresentation.resolveSelectionReaction(
                phase = voiceController.state.phase,
                oldSelStart = oldSelStart,
                oldSelEnd = oldSelEnd,
                newSelStart = newSelStart,
                newSelEnd = newSelEnd,
                candidatesStart = candidatesStart,
                candidatesEnd = candidatesEnd,
            )
        ) {
            VoiceSelectionReaction.CANCEL_CAPTURE -> {
                voiceController.cancelActiveVoice()
                return
            }
            VoiceSelectionReaction.FINALIZE_POLISH -> voiceController.onUserTypingAction()
            VoiceSelectionReaction.FORWARD_TO_CONTROLLER ->
                voiceController.onSelectionChanged(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
            VoiceSelectionReaction.NONE -> Unit
        }
        if (voiceController.state.isCapturingOrFlushing) return
        val hasSelection = newSelStart != newSelEnd && newSelStart >= 0 && newSelEnd >= 0
        val selectedText = if (hasSelection && (aiConfigured || rewriteController.isPanelVisible || askSilanController.isActive)) {
            currentInputConnection?.getSelectedText(0)?.toString()
        } else {
            null
        }
        askSilanController.onSelectionChanged(newSelStart, newSelEnd, selectedText)
        if (askSilanController.isPanelVisible || askSilanController.isInstructionTyping) {
            return
        }
        completionController.onSelectionChanged(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        rewriteController.onSelectionChanged(newSelStart, newSelEnd, selectedText)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        perf.clearPending()
        popupOverlay?.clearAll()
        clipboardPanelOpen = false
        currentEditorSignal = null
        quickPasteController.onKeyboardClosed()
        voiceController.onInputViewFinished()
        askSilanController.onInputViewFinished()
        rewriteController.onInputViewFinished()
        completionController.onInputViewFinished()
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        typingAccumulator.onInputFinished()
        TypingDataRuntime.onInputViewFinishedAsync(this)
        collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        updateSurfaceVisibility()
        if (RimeEngine.ready) Rime.clearComposition()
        composing = false
        RimeEngine.syncUserData()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        currentEditorSignal = null
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        if (::typingAccumulator.isInitialized) {
            typingAccumulator.onInputFinished()
        }
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        voiceController.onInputViewFinished()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
            if (voiceController.state.isActive && voiceController.state.phase !is VoicePhase.ModelDownloading) {
                voiceController.cancelActiveVoice()
                return true
            }
            if (askSilanController.isInstructionTyping) {
                askSilanController.exitInstructionTyping(returnToMenu = true)
                return true
            }
            if (askSilanController.isPanelVisible) {
                askSilanController.closePanel()
                return true
            }
            if (askSilanController.state.bar is AskSilanBarState.SetupPrompt) {
                askSilanController.dismissSetupPrompt()
                return true
            }
            if (rewriteController.isPanelVisible) {
                rewriteController.cancelPanel()
                return true
            }
            if (clipboardPanelOpen) {
                closeClipboardPanel()
                return true
            }
            if (completionController.state is CompletionBarState.QuickDisable) {
                completionController.closeQuickDisable()
                return true
            }
            if (gridExpanded) {
                collapseCandidateGrid()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun onSilanMarkTapped() {
        if (voiceController.state.isCapturingOrFlushing) return
        voiceController.onUserTypingAction()
        FeelPrefs.dismissOnboardingHint(this)
        showOnboardingHint = false
        bar?.setOnboardingHint(null)
        aiConfigured = AiBackendProvider.isConfigured(this)
        askSilanController.onMarkTapped(configuredNow = aiConfigured)
    }

    /**
     * Returns the cached human-readable app label (never raw package name) only when paired with
     * Silan and `includeAppNameInSync` is enabled. Non-blocking; returns null on cache miss or
     * sensitive/hard-blocked packages.
     */
    private fun resolveCurrentAppNameForSilan(): String? {
        if (!pairingPrefs.isPaired() || !pairingPrefs.isIncludeAppNameInSync()) return null
        val pkg = currentInputEditorInfo?.packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (EditorSensitivity.isHardBlockedTypingPackage(pkg)) return null
        return TypingDataRuntime.cachedAppLabel(pkg)
    }

    private fun openSettings() {
        FeelPrefs.dismissOnboardingHint(this)
        showOnboardingHint = false
        bar?.setOnboardingHint(null)
        startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun applyAskSilanUiState(state: AskSilanUiState) {
        val nowInstructionTyping = state.bar is AskSilanBarState.InstructionTyping
        val instructionModeChanged = nowInstructionTyping != wasInstructionTyping
        wasInstructionTyping = nowInstructionTyping
        if (instructionModeChanged) {
            if (RimeEngine.ready) Rime.clearComposition()
            composing = false
            if (gridExpanded) {
                collapseCandidateGrid(rewindPage = false, refreshAfter = false)
            }
        }

        val panelState = state.panel
        if (panelState is AskSilanPanelState.Visible) {
            clipboardPanelOpen = false
            quickPasteController.dismiss()
            val phase = voiceController.state.phase
            if (phase is VoicePhase.Polishing ||
                phase is VoicePhase.TidiedToggle ||
                phase is VoicePhase.RawCommittedUndo
            ) {
                voiceController.onUserTypingAction()
            }
            completionController.onSuppressed()
            rewriteController.onUserTypingAction()
        } else if (state.bar != AskSilanBarState.Hidden) {
            if (!voiceController.state.isCapturingOrFlushing) {
                voiceController.onUserTypingAction()
            }
            completionController.onSuppressed()
            rewriteController.onUserTypingAction()
        }
        if (panelState is AskSilanPanelState.Visible) {
            popupOverlay?.clearAll()
            if (gridExpanded) {
                collapseCandidateGrid(rewindPage = false, refreshAfter = false)
            }
            askSilanPanel?.render(panelState)
        }
        bar?.setAskSilanBarState(state.bar)
        updateSurfaceVisibility()
        if (instructionModeChanged) {
            refresh()
        }
    }

    private fun applyRewriteUiState(state: RewriteUiState) {
        val panelState = state.panel
        if (state.bar != RewriteBarState.Hidden || panelState is RewritePanelState.Visible) {
            quickPasteController.dismiss()
            if (panelState is RewritePanelState.Visible) {
                clipboardPanelOpen = false
            }
            if (!voiceController.state.isCapturingOrFlushing) {
                voiceController.onUserTypingAction()
            }
            completionController.onSuppressed()
            if (!askSilanController.isPanelVisible && !askSilanController.isInstructionTyping) {
                askSilanController.onHostTypingAction()
            }
        }
        if (panelState is RewritePanelState.Visible) {
            popupOverlay?.clearAll()
            if (gridExpanded) {
                collapseCandidateGrid(rewindPage = false, refreshAfter = false)
            }
            rewritePanel?.render(panelState)
        }
        bar?.setRewriteBarState(state.bar)
        updateSurfaceVisibility()
    }

    private fun isActiveNetworkMetered(): Boolean = runCatching {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        cm.isActiveNetworkMetered
    }.getOrDefault(false)

    private fun onVoiceStarting() {
        popupOverlay?.clearAll()
        clipboardPanelOpen = false
        quickPasteController.dismiss()
        if (gridExpanded) {
            collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        }
        if (composing && !askSilanController.isPanelVisible) {
            commitRaw()
        }
        completionController.onSuppressed()
        rewriteController.onUserTypingAction()
        if (rewriteController.isPanelVisible) {
            rewriteController.cancelPanel()
        }
        if (!askSilanController.isPanelVisible && !askSilanController.isInstructionTyping) {
            askSilanController.onHostTypingAction()
        }
        if (!askSilanController.isPanelVisible) {
            refresh()
        }
    }

    private fun applyVoiceUiState(state: VoiceUiState) {
        val prevPhase = lastVoicePhase
        lastVoicePhase = state.phase
        val hapticAnchor: View? = (if (askSilanController.isPanelVisible) askSilanPanel else bar) ?: bar
        when {
            prevPhase !is VoicePhase.Listening && state.phase is VoicePhase.Listening -> {
                val haptic = if (prevPhase is VoicePhase.CancelPending) {
                    KeyFeedbackKind.CURSOR_STEP
                } else {
                    KeyFeedbackKind.SPACE
                }
                hapticAnchor?.let { feedback.play(it, haptic) }
            }
            prevPhase is VoicePhase.Listening &&
                !prevPhase.isLatched &&
                state.phase is VoicePhase.Listening &&
                state.phase.isLatched -> {
                hapticAnchor?.let { feedback.play(it, KeyFeedbackKind.CURSOR_STEP) }
            }
            prevPhase is VoicePhase.Listening && state.phase is VoicePhase.CancelPending -> {
                hapticAnchor?.let { feedback.play(it, KeyFeedbackKind.DELETE) }
            }
        }
        askSilanController.onVoiceUiStateChanged(state)
        if (state.isActive && state.phase !is VoicePhase.ModelDownloading) {
            completionController.onSuppressed()
            if (state.isCapturingOrFlushing ||
                state.phase is VoicePhase.PermissionRequired ||
                state.phase is VoicePhase.ModelDownloadConfirm
            ) {
                rewriteController.onUserTypingAction()
                if (!askSilanController.isPanelVisible && !askSilanController.isInstructionTyping) {
                    askSilanController.onHostTypingAction()
                }
            }
        }
        syncVoiceViews(state)
    }

    private fun syncVoiceViews(state: VoiceUiState) {
        keyboard?.inputBlocked = state.blocksKeyboardTouch
        bar?.setVoiceUiState(state)
    }

    private fun createAskSilanEditorBridge(): AskSilanEditorBridge = object : AskSilanEditorBridge {
        override fun getSelectedText(): String? =
            currentInputConnection?.getSelectedText(0)?.toString()

        override fun getTextBeforeCursor(maxChars: Int): String =
            currentInputConnection?.getTextBeforeCursor(maxChars, 0)?.toString().orEmpty()

        override fun getTextAfterCursor(maxChars: Int): String =
            currentInputConnection?.getTextAfterCursor(maxChars, 0)?.toString().orEmpty()

        override fun replaceSelection(newText: String): Boolean {
            val ic = currentInputConnection ?: return false
            ic.beginBatchEdit()
            return try {
                ic.commitText(newText, 1)
            } finally {
                ic.endBatchEdit()
            }
        }

        override fun insertAtCursor(text: String): Boolean {
            val ic = currentInputConnection ?: return false
            ic.beginBatchEdit()
            return try {
                ic.commitText(text, 1)
            } finally {
                ic.endBatchEdit()
            }
        }

        override fun undoBackfill(insertedText: String, originalText: String): Boolean {
            val ic = currentInputConnection ?: return false
            val before = ic.getTextBeforeCursor(insertedText.length, 0)?.toString()
            if (before != insertedText) return false
            ic.beginBatchEdit()
            return try {
                val deleted = ic.deleteSurroundingText(insertedText.length, 0)
                if (!deleted) return false
                if (originalText.isNotEmpty()) ic.commitText(originalText, 1) else true
            } finally {
                ic.endBatchEdit()
            }
        }
    }

    private fun createAskSilanClipboardBridge(): AskSilanClipboardBridge = object : AskSilanClipboardBridge {
        private fun isSensitiveClip(desc: ClipDescription): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                desc.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true

        private fun isTextMime(desc: ClipDescription): Boolean =
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)

        private fun isFreshOrUnknownAge(desc: ClipDescription, maxAgeMs: Long): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
            val ts = desc.timestamp
            if (ts <= 0L) return true
            return System.currentTimeMillis() - ts <= maxAgeMs
        }

        override fun hasRecentTextClip(maxAgeMs: Long): Boolean {
            val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            if (!cm.hasPrimaryClip()) return false
            val desc = cm.primaryClipDescription ?: return false
            return isTextMime(desc) && !isSensitiveClip(desc) && isFreshOrUnknownAge(desc, maxAgeMs)
        }

        override fun readRecentTextClip(maxAgeMs: Long, maxChars: Int): AskClipboardReadResult {
            val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return AskClipboardReadResult.Empty
            if (!cm.hasPrimaryClip()) return AskClipboardReadResult.Empty
            val desc = cm.primaryClipDescription ?: return AskClipboardReadResult.Empty
            if (!isTextMime(desc) || isSensitiveClip(desc)) return AskClipboardReadResult.Empty
            if (!isFreshOrUnknownAge(desc, maxAgeMs)) return AskClipboardReadResult.Expired
            val clip = cm.primaryClip ?: return AskClipboardReadResult.Empty
            if (clip.itemCount <= 0) return AskClipboardReadResult.Empty
            val text = clip.getItemAt(0)?.coerceToText(this@SilanImeService)?.toString()?.trim().orEmpty()
            if (text.isEmpty()) return AskClipboardReadResult.Empty
            return AskClipboardReadResult.Text(text.take(maxChars))
        }
    }

    private fun createRewriteEditorBridge(): RewriteEditorBridge = object : RewriteEditorBridge {
        override fun getSelectedText(): String? =
            currentInputConnection?.getSelectedText(0)?.toString()

        override fun getTextBeforeCursor(maxChars: Int): String =
            currentInputConnection?.getTextBeforeCursor(maxChars, 0)?.toString().orEmpty()

        override fun getTextAfterCursor(maxChars: Int): String =
            currentInputConnection?.getTextAfterCursor(maxChars, 0)?.toString().orEmpty()

        override fun replaceSelection(newText: String): Boolean {
            val ic = currentInputConnection ?: return false
            ic.beginBatchEdit()
            return try {
                ic.commitText(newText, 1)
            } finally {
                ic.endBatchEdit()
            }
        }

        override fun insertAtCursor(text: String): Boolean {
            val ic = currentInputConnection ?: return false
            ic.beginBatchEdit()
            return try {
                ic.commitText(text, 1)
            } finally {
                ic.endBatchEdit()
            }
        }

        override fun undoReplacement(insertedText: String, originalText: String): Boolean {
            val ic = currentInputConnection ?: return false
            val before = ic.getTextBeforeCursor(insertedText.length, 0)?.toString()
            if (before != insertedText) return false
            ic.beginBatchEdit()
            return try {
                val deleted = ic.deleteSurroundingText(insertedText.length, 0)
                if (!deleted) return false
                if (originalText.isNotEmpty()) ic.commitText(originalText, 1) else true
            } finally {
                ic.endBatchEdit()
            }
        }

        override fun copyToClipboard(text: String): Boolean {
            val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.setPrimaryClip(ClipData.newPlainText("Silan 改写", text))
            return true
        }
    }

    private fun createCompletionEditorBridge(): CompletionEditorBridge = object : CompletionEditorBridge {
        override fun getTextBeforeCursor(maxChars: Int): String =
            currentInputConnection?.getTextBeforeCursor(maxChars, 0)?.toString().orEmpty()

        override fun getTextAfterCursor(maxChars: Int): String =
            currentInputConnection?.getTextAfterCursor(maxChars, 0)?.toString().orEmpty()

        override fun commitText(text: String): Boolean {
            val ic = currentInputConnection ?: return false
            ic.beginBatchEdit()
            return try {
                ic.commitText(text, 1)
            } finally {
                ic.endBatchEdit()
            }
        }
    }

    private fun createVoiceEditorBridge(): VoiceEditorBridge = object : VoiceEditorBridge {
        override fun setComposingText(text: String): Boolean {
            val ic = currentInputConnection ?: return false
            return ic.setComposingText(text, 1)
        }

        override fun clearComposingText(): Boolean {
            val ic = currentInputConnection ?: return false
            ic.beginBatchEdit()
            return try {
                ic.setComposingText("", 1)
                ic.finishComposingText()
            } finally {
                ic.endBatchEdit()
            }
        }

        override fun finishComposingText(): Boolean {
            val ic = currentInputConnection ?: return false
            return ic.finishComposingText()
        }

        override fun commitText(text: String): Boolean {
            val ic = currentInputConnection ?: return false
            ic.beginBatchEdit()
            return try {
                ic.commitText(text, 1)
            } finally {
                ic.endBatchEdit()
            }
        }

        override fun getTextBeforeCursor(maxChars: Int): String =
            currentInputConnection?.getTextBeforeCursor(maxChars, 0)?.toString().orEmpty()

        override fun getTextAfterCursor(maxChars: Int): String =
            currentInputConnection?.getTextAfterCursor(maxChars, 0)?.toString().orEmpty()

        override fun replaceCommittedPrefix(expectedBeforeCursor: String, replacement: String): Boolean {
            val ic = currentInputConnection ?: return false
            val before = ic.getTextBeforeCursor(expectedBeforeCursor.length, 0)?.toString()
            if (before != expectedBeforeCursor) return false
            ic.beginBatchEdit()
            return try {
                val deleted = ic.deleteSurroundingText(expectedBeforeCursor.length, 0)
                if (!deleted) return false
                if (replacement.isNotEmpty()) ic.commitText(replacement, 1) else true
            } finally {
                ic.endBatchEdit()
            }
        }
    }

    private class MainHandlerScheduler(
        private val handler: Handler,
    ) : RewriteScheduler, CompletionScheduler, AskSilanScheduler, VoiceScheduler {
        override fun postMain(action: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                action()
            } else {
                handler.post(action)
            }
        }

        override fun postDelayed(delayMs: Long, action: () -> Unit): Runnable {
            val runnable = Runnable(action)
            handler.postDelayed(runnable, delayMs)
            return runnable
        }

        override fun cancel(token: Runnable) {
            handler.removeCallbacks(token)
        }
    }

    private fun expandCandidateGrid() {
        if (voiceController.state.isCapturingOrFlushing) return
        if (!composing || !RimeEngine.ready || gridExpanded) return
        if (!askSilanController.isInstructionTyping) {
            voiceController.onUserTypingAction()
            rewriteController.onUserTypingAction()
            completionController.onSuppressed()
        }
        popupOverlay?.clearAll()
        val items = candidatePager.open(rimePageSource)
        if (items.isEmpty()) return
        gridExpanded = true
        candidateGrid?.show(items, preedit = Rime.preedit(), resetScroll = true)
        updateSurfaceVisibility()
    }

    private fun loadMoreGridCandidates() {
        if (!gridExpanded || !RimeEngine.ready) return
        if (candidatePager.loadMore(rimePageSource)) {
            candidateGrid?.show(candidatePager.candidates, preedit = Rime.preedit(), resetScroll = false)
        }
    }

    private fun onPickGridCandidate(globalIndex: Int) {
        if (voiceController.state.isCapturingOrFlushing) return
        if (!RimeEngine.ready) return
        if (!askSilanController.isInstructionTyping) {
            voiceController.onUserTypingAction()
            completionController.onUserKeyOrAction()
            quickPasteController.onUserTypingOrAction()
        }
        gridExpanded = false
        candidatePager.select(rimePageSource, globalIndex)
        updateSurfaceVisibility()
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
        updateSurfaceVisibility()
        if (refreshAfter) refresh()
    }

    private fun updateSurfaceVisibility() {
        val showAskPanel = !gridExpanded && askSilanController.isPanelVisible
        val showRewritePanel = !gridExpanded && !showAskPanel && rewriteController.isPanelVisible
        val showClipboardPanel = !gridExpanded && !showAskPanel && !showRewritePanel && clipboardPanelOpen
        bar?.visibility = if (gridExpanded || showAskPanel || showClipboardPanel) View.GONE else View.VISIBLE
        keyboard?.visibility = if (gridExpanded || showAskPanel || showRewritePanel || showClipboardPanel) View.GONE else View.VISIBLE
        askSilanPanel?.visibility = if (showAskPanel) View.VISIBLE else View.GONE
        rewritePanel?.visibility = if (showRewritePanel) View.VISIBLE else View.GONE
        clipboardPanel?.visibility = if (showClipboardPanel) View.VISIBLE else View.GONE
        candidateGrid?.visibility = if (gridExpanded) View.VISIBLE else View.GONE
    }

    private fun syncIdleToolbarState() {
        bar?.setIdleToolbarState(
            IdleToolbarState.Visible(
                items = IdleToolbarItem.DEFAULT_ITEMS,
                expanded = !FeelPrefs.isToolbarCollapsed(this),
            ),
        )
    }

    private fun onIdleToolbarItemClick(itemId: IdleToolbarItemId) {
        if (voiceController.state.isCapturingOrFlushing) return
        FeelPrefs.dismissOnboardingHint(this)
        showOnboardingHint = false
        bar?.setOnboardingHint(null)
        when (itemId) {
            IdleToolbarItemId.CLIPBOARD -> openClipboardPanel()
            IdleToolbarItemId.SETTINGS -> openSettings()
        }
    }

    private fun onIdleToolbarToggleExpanded(expanded: Boolean) {
        if (voiceController.state.isCapturingOrFlushing) return
        FeelPrefs.setToolbarCollapsed(this, !expanded)
        syncIdleToolbarState()
    }

    private fun openClipboardPanel() {
        if (voiceController.state.isCapturingOrFlushing) return
        popupOverlay?.clearAll()
        if (gridExpanded) {
            collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        }
        voiceController.onUserTypingAction()
        completionController.onSuppressed()
        rewriteController.onUserTypingAction()
        quickPasteController.dismiss()
        capturePrimaryClip(isResync = true)
        clipboardPanelOpen = true
        renderClipboardPanel(resetScroll = true)
        updateSurfaceVisibility()
    }

    private fun closeClipboardPanel() {
        if (!clipboardPanelOpen) return
        clipboardPanelOpen = false
        updateSurfaceVisibility()
    }

    private fun renderClipboardPanel(resetScroll: Boolean) {
        clipboardPanel?.render(
            ClipboardPanelUiState(
                pinned = clipboardStore.pinnedEntries(),
                recent = clipboardStore.recentEntries(),
                maxUnpinned = EncryptedClipboardStore.MAX_UNPINNED,
                maxPinned = EncryptedClipboardStore.MAX_PINNED,
            ),
            resetScroll = resetScroll,
        )
    }

    private fun pasteFromClipboardPanel(entry: ClipboardEntry) {
        val ic = currentInputConnection
        if (ic != null) {
            ic.beginBatchEdit()
            try {
                ic.commitText(entry.text, 1)
            } finally {
                ic.endBatchEdit()
            }
            onHostTextCommitted(entry.text)
        }
        quickPasteController.markClipConsumed(entry.id)
        clipboardPanel?.let { feedback.play(it, KeyFeedbackKind.SPACE) }
        closeClipboardPanel()
    }

    private fun togglePinFromClipboardPanel(entry: ClipboardEntry) {
        clipboardStore.togglePin(entry.id)
        renderClipboardPanel(resetScroll = false)
    }

    private fun deleteFromClipboardPanel(entry: ClipboardEntry) {
        clipboardStore.delete(entry.id)
        quickPasteController.markClipConsumed(entry.id)
        renderClipboardPanel(resetScroll = false)
    }

    private fun clearUnpinnedFromClipboardPanel() {
        clipboardStore.clearUnpinned()
        renderClipboardPanel(resetScroll = false)
    }

    private fun onQuickPasteTapped() {
        if (voiceController.state.isCapturingOrFlushing) return
        val text = quickPasteController.consumeForPaste() ?: return
        val ic = currentInputConnection
        if (ic != null) {
            ic.beginBatchEdit()
            try {
                ic.commitText(text, 1)
            } finally {
                ic.endBatchEdit()
            }
            onHostTextCommitted(text)
        }
        bar?.let { feedback.play(it, KeyFeedbackKind.SPACE) }
    }

    private fun onQuickPasteAiActionTapped(chip: QuickPasteAiChip) {
        if (voiceController.state.isCapturingOrFlushing) return
        val text = quickPasteController.consumeForAiAction() ?: return
        aiConfigured = AiBackendProvider.isConfigured(this)
        if (!aiConfigured) return
        rewriteController.startClipboardAction(
            clipText = text,
            action = chip.rewriteAction,
            targetLanguage = chip.targetLanguage,
        )
    }

    private fun capturePrimaryClip(isResync: Boolean) {
        if (!::clipboardPrefs.isInitialized || !clipboardPrefs.isEnabled()) return
        val signal = currentEditorSignal
        if (signal != null && EditorSensitivity.isAiBlocked(signal)) return
        val snap = ClipboardCapture.readPrimaryClip(this) ?: return
        val recorded = clipboardStore.record(
            rawText = snap.text,
            copiedAtMs = snap.timestampMs,
            isSensitiveClip = snap.isSensitive,
            isSensitiveEditor = false,
            isResync = isResync,
            hasExplicitTimestamp = snap.hasExplicitTimestamp,
        )
        if (recorded != null && clipboardPanelOpen) {
            renderClipboardPanel(resetScroll = false)
        }
    }

    private fun isUiChinese(): Boolean {
        val lang = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            resources.configuration.locales.get(0)?.language
        } else {
            @Suppress("DEPRECATION")
            resources.configuration.locale?.language
        }
        return lang.equals("zh", ignoreCase = true) || zh
    }

    private fun onKey(code: String) {
        if (voiceController.finishLatchedForTyping { onKey(code) }) return
        if (voiceController.state.blocksKeyboardTouch) return
        if (askSilanController.isInstructionTyping) {
            onInstructionKey(code)
            return
        }
        voiceController.onUserTypingAction()
        askSilanController.onHostTypingAction()
        rewriteController.onUserTypingAction()
        completionController.onUserKeyOrAction()
        quickPasteController.onUserTypingOrAction()
        val ic = currentInputConnection ?: return
        val rime = zh && !isPasswordField && RimeEngine.ready
        var committedDirect = false
        when (code) {
            "shift" -> caps = !caps
            "sym" -> { commitRaw(); symbols = !symbols }
            "lang" -> { commitRaw(); if (!isPasswordField) zh = !zh; symbols = false }
            "del" -> if (composing) {
                rimeKey(Keysym.BACKSPACE)
            } else {
                typingAccumulator.onBackspace(1)
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
            "space" -> if (composing) {
                rimeKey(Keysym.SPACE)
            } else {
                ic.commitText(" ", 1)
                onHostTextCommitted(" ")
                committedDirect = true
            }
            "ret" -> if (composing) commitRaw() else enter()
            "，" -> if (rime) {
                rimeKey(','.code)
            } else {
                val comma = if (zh) "，" else ","
                ic.commitText(comma, 1)
                onHostTextCommitted(comma)
                committedDirect = true
            }
            else -> when {
                !symbols && code.length == 1 && code[0] in 'a'..'z' -> {
                    if (rime && !caps) {
                        rimeKey(code[0].code)
                    } else {
                        val direct = if (caps) code.uppercase() else code
                        ic.commitText(direct, 1)
                        onHostTextCommitted(direct)
                        committedDirect = true
                    }
                    caps = false
                }
                else -> {
                    commitRaw()
                    ic.commitText(code, 1)
                    onHostTextCommitted(code)
                    committedDirect = true
                }
            }
        }
        refresh()
        if (committedDirect && !composing) {
            completionController.onTextCommitted()
        }
    }

    /** Routes all keyboard and Rime input strictly into Ask Silan's [InstructionBuffer], never touching host IC. */
    private fun onInstructionKey(code: String) {
        val rime = zh && RimeEngine.ready
        when (code) {
            "shift" -> caps = !caps
            "sym" -> { commitRaw(); symbols = !symbols }
            "lang" -> { commitRaw(); zh = !zh; symbols = false }
            "del" -> if (composing) rimeKey(Keysym.BACKSPACE) else askSilanController.deleteInstructionBackward()
            "space" -> if (composing) {
                rimeKey(Keysym.SPACE)
            } else {
                askSilanController.commitInstructionText(" ")
            }
            "ret" -> {
                if (composing) {
                    if (RimeEngine.ready && Rime.candidates().isNotEmpty()) {
                        Rime.selectCandidate(0)
                        sync(refreshUi = false)
                    } else {
                        commitRaw()
                    }
                }
                if (askSilanController.submitInstruction()) {
                    return
                }
            }
            "，" -> if (rime) {
                rimeKey(','.code)
            } else {
                askSilanController.commitInstructionText(if (zh) "，" else ",")
            }
            else -> when {
                !symbols && code.length == 1 && code[0] in 'a'..'z' -> {
                    if (rime && !caps) {
                        rimeKey(code[0].code)
                    } else {
                        askSilanController.commitInstructionText(if (caps) code.uppercase() else code)
                    }
                    caps = false
                }
                else -> {
                    commitRaw()
                    askSilanController.commitInstructionText(code)
                }
            }
        }
        refresh()
    }

    private fun onMoveCursor(delta: Int) {
        if (delta == 0) return
        if (voiceController.finishLatchedForTyping { onMoveCursor(delta) }) return
        if (voiceController.state.blocksKeyboardTouch) {
            voiceController.cancelActiveVoice()
            return
        }
        if (askSilanController.isInstructionTyping) {
            if (composing) commitRaw()
            askSilanController.moveInstructionCursor(delta)
            refresh()
            return
        }
        voiceController.onUserTypingAction()
        askSilanController.onHostTypingAction()
        rewriteController.onUserTypingAction()
        completionController.onUserKeyOrAction()
        quickPasteController.onUserTypingOrAction()
        if (composing) {
            commitRaw()
            refresh()
        }
        sendDownUpKeyEvents(if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
    }

    private fun onClearSwipe() {
        if (voiceController.finishLatchedForTyping { onClearSwipe() }) return
        if (voiceController.state.blocksKeyboardTouch) return
        if (askSilanController.isInstructionTyping) {
            if (composing) {
                if (RimeEngine.ready) Rime.clearComposition()
                composing = false
                askSilanController.setInstructionComposing("")
            } else {
                askSilanController.clearInstruction()
            }
            refresh()
            return
        }
        voiceController.onUserTypingAction()
        askSilanController.onHostTypingAction()
        rewriteController.onUserTypingAction()
        completionController.onUserKeyOrAction()
        quickPasteController.onUserTypingOrAction()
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
            typingAccumulator.onClearDraft()
            refresh()
        }
    }

    private fun rimeKey(keysym: Int) {
        Rime.processKey(keysym, 0)
        sync(refreshUi = false)
    }

    /** Pulls Rime's committed text and composition into either [InstructionBuffer] or the host editor. */
    private fun sync(refreshUi: Boolean = true) {
        if (!RimeEngine.ready) return
        if (askSilanController.isInstructionTyping) {
            Rime.takeCommit()?.let { askSilanController.commitInstructionText(it) }
            val preedit = Rime.preedit()
            composing = preedit.isNotEmpty()
            askSilanController.setInstructionComposing(preedit)
            if (refreshUi) refresh()
            return
        }
        val ic = currentInputConnection ?: return
        var committed = false
        Rime.takeCommit()?.let {
            ic.commitText(it, 1)
            onHostTextCommitted(it)
            committed = true
        }
        val preedit = Rime.preedit()
        composing = preedit.isNotEmpty()
        if (composing) ic.setComposingText(preedit, 1) else ic.finishComposingText()
        if (refreshUi) refresh()
        if (committed && !composing) {
            completionController.onTextCommitted()
        }
    }

    private fun commitRaw() {
        if (!composing) return
        val raw = Rime.rawInput()
        Rime.clearComposition()
        composing = false
        if (askSilanController.isInstructionTyping) {
            askSilanController.commitInstructionText(raw)
        } else {
            currentInputConnection?.commitText(raw, 1)
            onHostTextCommitted(raw)
        }
    }

    private fun onHostTextCommitted(text: String) {
        if (!typingAccumulator.isCaptureActiveForCurrentEditor) return
        typingAccumulator.onCommittedText(text)
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        mainHandler.postDelayed(typingIdleFlushRunnable, TypingSessionAccumulator.IDLE_FLUSH_MS)
    }

    private fun enter() {
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        typingAccumulator.onSendOrEnter()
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
        if (askSilanController.isInstructionTyping) return "生成"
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
        val inInstructionTyping = askSilanController.isInstructionTyping
        val label = returnLabel()
        keyboard.rows = if (symbols) Layouts.symbols(zh, label) else Layouts.letters(zh, label, bottomRowVariant)
        keyboard.upperCaseLabels = false
        keyboard.zhMode = zh
        keyboard.capsOn = caps
        keyboard.returnActive = if (inInstructionTyping) {
            askSilanController.canSubmitInstruction || composing
        } else {
            !composing && label != "换行" &&
                !currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty()
        }
        keyboard.invalidate()

        askSilanPanel?.zhMode = zh

        val bar = bar ?: return
        bar.zhMode = zh
        val allowRime = !isPasswordField || inInstructionTyping
        val candidates = if (composing && allowRime && RimeEngine.ready) Rime.candidates() else emptyArray()
        val preedit = if (composing && allowRime && RimeEngine.ready) Rime.preedit() else ""
        bar.show(candidates, preedit = preedit)
        bar.setOnboardingHint(if (showOnboardingHint) getString(R.string.idle_hint_open_settings) else null)
        bar.setStatus(if (RimeEngine.ready || !zh) "" else "正在准备词库…")
        perf.markCandidatesUpdated()
    }

    private companion object {
        const val PAGE_SIZE = 9 // matches menu/page_size in default.custom.yaml
    }
}
