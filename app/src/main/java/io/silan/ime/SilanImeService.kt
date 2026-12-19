package io.silan.ime

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.function.Consumer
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
import io.silan.ime.edit.EditDirection
import io.silan.ime.edit.EditPadKeyMapper
import io.silan.ime.edit.EditPanel
import io.silan.ime.edit.EditPanelUiState
import io.silan.ime.edit.EditUndoStack
import io.silan.ime.edit.EditorSessionKey
import io.silan.ime.edit.UndoPlan
import io.silan.ime.emoji.EmojiCategory
import io.silan.ime.emoji.EmojiPanel
import io.silan.ime.emoji.EmojiPanelUiState
import io.silan.ime.emoji.EmojiRecentsStore
import io.silan.ime.emoji.EmojiRuntime
import io.silan.ime.pairing.SilanPairingPrefs
import io.silan.ime.phrases.EncryptedQuickPhraseStore
import io.silan.ime.phrases.QuickPhraseAddResult
import io.silan.ime.phrases.QuickPhraseEntry
import io.silan.ime.phrases.QuickPhrasePanel
import io.silan.ime.phrases.QuickPhrasePanelUiState
import io.silan.ime.phrases.QuickPhrasePrefs
import io.silan.ime.phrases.QuickPhraseRuntime
import io.silan.ime.prediction.CandidateDeleteController
import io.silan.ime.prediction.CandidateDeleteSource
import io.silan.ime.prediction.CandidateNoticeScheduler
import io.silan.ime.prediction.EnglishWordPredictor
import io.silan.ime.prediction.EnglishWordRuntime
import io.silan.ime.prediction.NextWordController
import io.silan.ime.prediction.PendingCandidateDelete
import io.silan.ime.prediction.PredictionRuntime
import io.silan.ime.rime.Keysym
import io.silan.ime.rime.LiveRimeCandidateApi
import io.silan.ime.rime.Rime
import io.silan.ime.rime.RimeEngine
import io.silan.ime.rime.RimeSnapshot
import io.silan.ime.telemetry.TelemetryRuntime
import io.silan.ime.telemetry.TelemetryStore
import io.silan.ime.voice.AndroidAudioCapture
import io.silan.ime.voice.VoiceCaptureFgsBridge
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
    private var panelHost: ImePanelHost? = null
    private var popupOverlay: KeyPopupOverlay? = null
    private var deletePopupOverlay: CandidateDeletePopupOverlay? = null
    private var pendingDeleteAnchor: KeyRect? = null
    private var contentColumn: LinearLayout? = null
    private var inputRootView: FrameLayout? = null
    private var activePalette: Palette? = null
    private var activeSkinId: KeyboardSkinId? = null
    private var sheetTopPadPx: Int = 0
    private var glassFallbackDrawable: LiquidGlassSheetDrawable? = null
    private var glassWindowDrawable: LiquidGlassSheetDrawable? = null
    private var crossWindowBlurEnabled: Boolean = false
    private var crossWindowBlurListener: Consumer<Boolean>? = null
    private var crossWindowBlurWindowManager: WindowManager? = null
    private var voiceKeepScreenOnActive: Boolean = false
    private var lastAppliedLayoutSpec: KeyboardLayoutSpec? = null
    private lateinit var feedback: FeedbackController
    private lateinit var telemetry: TelemetryStore
    private lateinit var perf: PerfTracker
    private lateinit var aiMetrics: AiMetricsLogger
    private lateinit var voiceMetrics: VoiceMetricsLogger
    private lateinit var rewriteController: RewriteController
    private lateinit var completionController: CompletionController
    private lateinit var askSilanController: AskSilanController
    private lateinit var voiceController: VoiceController
    private lateinit var nextWordController: NextWordController
    private lateinit var candidateDeleteController: CandidateDeleteController
    private lateinit var typingAccumulator: TypingSessionAccumulator
    private lateinit var pairingPrefs: SilanPairingPrefs
    private lateinit var clipboardPrefs: ClipboardPrefs
    private lateinit var clipboardStore: EncryptedClipboardStore
    private lateinit var quickPasteController: QuickPasteController
    private lateinit var emojiRecentsStore: EmojiRecentsStore
    private lateinit var quickPhrasePrefs: QuickPhrasePrefs
    private lateinit var quickPhraseStore: EncryptedQuickPhraseStore
    private var clipboardManager: ClipboardManager? = null
    private var voicePermissionListener: ((VoicePermissionStatus) -> Unit)? = null
    private var voiceDownloadListener: ((VoiceDownloadState) -> Unit)? = null
    private var predictionClearListener: (() -> Unit)? = null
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
        if (key == null || key == FeelPrefs.KEY_ENGLISH_AUTO_ASSIST) {
            mainHandler.post {
                englishAutoAssistEnabled = FeelPrefs.isEnglishAutoAssistEnabled(this)
                if (updateAutoCap()) refresh()
            }
        }
        if (key == null || key == FeelPrefs.KEY_SKIN_ID) {
            mainHandler.post {
                val desiredSkin = FeelPrefs.skinId(this)
                if (activeSkinId != null && activeSkinId != desiredSkin) {
                    setInputView(onCreateInputView())
                }
            }
        }
        if (key == null || key == FeelPrefs.KEY_SHOW_KEY_HINTS) {
            mainHandler.post {
                keyboard?.showKeyHints = FeelPrefs.showKeyHints(this)
            }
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
    private val quickPhrasePrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == QuickPhrasePrefs.KEY_DATA_REVISION) {
            mainHandler.post {
                if (quickPhrasePanelOpen) {
                    renderQuickPhrasePanel(resetScroll = false)
                }
            }
        }
    }
    private val primaryClipListener = ClipboardManager.OnPrimaryClipChangedListener {
        capturePrimaryClip(isResync = false)
    }

    private var zh = true
    private var board: KeyboardBoard = KeyboardBoard.LETTERS
    private var numpadVariant: NumpadVariant = NumpadVariant.NUMBER
    private val shiftStateMachine = ShiftStateMachine()
    private var lastSpaceCommitMs: Long? = null
    private var lastSpaceCursorPos: Int = -1
    private var englishAutoAssistEnabled = FeelPrefs.DEFAULT_ENGLISH_AUTO_ASSIST
    private var composing = false
    private var lastRimePreedit: String = ""
    private var lastRimeCandidates: Array<String> = emptyArray()
    private var editorHasTextBeforeCursor = false
    private var activeEnglishPrefix: String = ""
    private var activeEnglishSuggestions: List<String> = emptyList()
    private var gridExpanded = false
    private var clipboardPanelOpen = false
    private var editPanelOpen = false
    private var emojiPanelOpen = false
    private var quickPhrasePanelOpen = false
    private var clipboardNoticeClearRunnable: Runnable? = null
    private var editSelectionMode = false
    private var editSelectionAnchor = -1
    private var lastSelStart = -1
    private var lastSelEnd = -1
    private var lastComposingStart = -1
    private val editUndoStack = EditUndoStack()
    private var isPasswordField = false
    private var bottomRowVariant = BottomRowVariant.DEFAULT
    private var showOnboardingHint = false
    private var aiConfigured = false
    private var wasInstructionTyping = false
    private var lastVoicePhase: VoicePhase = VoicePhase.Idle
    private var currentEditorSignal: EditorSignal? = null

    override fun onCreate() {
        setTheme(R.style.Theme_SilanIme)
        super.onCreate()
        feedback = FeedbackController(this)
        telemetry = TelemetryRuntime.store(this)
        perf = PerfTracker.forContext(this)
        aiMetrics = AiMetricsLogger.forContext(this)
        voiceMetrics = VoiceMetricsLogger.forContext(this)
        val mainScheduler = MainHandlerScheduler(mainHandler)
        pairingPrefs = SilanPairingPrefs.create(this)
        clipboardPrefs = ClipboardRuntime.prefs(this)
        clipboardStore = ClipboardRuntime.store(this)
        ClipboardRuntime.warmUpAsync(this)
        emojiRecentsStore = EmojiRuntime.recents(this)
        EmojiRuntime.warmUpAsync(this)
        quickPhrasePrefs = QuickPhraseRuntime.prefs(this)
        quickPhraseStore = QuickPhraseRuntime.store(this)
        quickPasteController = QuickPasteController(
            prefs = clipboardPrefs,
            onStateChanged = { state -> bar?.setQuickPasteBarState(state) },
        )
        PredictionRuntime.warmUpAsync(this)
        EnglishWordRuntime.warmUpAsync(this)
        nextWordController = NextWordController(
            store = PredictionRuntime.store(this),
            onStateChanged = { state ->
                if (activeEnglishSuggestions.isEmpty()) {
                    if (state.suggestions.isNotEmpty()) {
                        telemetry.recordNextWordShown()
                    }
                    bar?.setNextWordSuggestions(state.suggestions)
                }
            },
        )
        candidateDeleteController = CandidateDeleteController(
            rimeApi = LiveRimeCandidateApi,
            onDeleteNextWord = { index -> nextWordController.removeSuggestion(index) },
            scheduler = mainScheduler,
            onPopupChanged = ::applyCandidateDeletePopupState,
            onNoticeChanged = { notice -> bar?.setCandidateNotice(notice) },
            onRimeRefreshed = ::onRimeCandidatesRefreshedAfterDelete,
        )
        val clearListener: () -> Unit = {
            mainScheduler.postMain {
                candidateDeleteController.dismissPopup()
                nextWordController.onDataCleared()
            }
        }
        predictionClearListener = clearListener
        PredictionRuntime.addClearListener(clearListener)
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
            onCopyText = { text ->
                runCatching {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return@runCatching false
                    cm.setPrimaryClip(ClipData.newPlainText("Silan", text))
                    true
                }.getOrDefault(false)
            },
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
                    editPanelOpen ||
                    emojiPanelOpen ||
                    quickPhrasePanelOpen ||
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
            onStateChanged = { state ->
                if (state != CompletionBarState.Hidden && ::nextWordController.isInitialized) {
                    candidateDeleteController.dismissPopup()
                    nextWordController.onSuppressed()
                }
                bar?.setCompletionBarState(state)
            },
        )
        val voiceDownloader = VoiceRuntime.downloader(this)
        val routingAsr = VoiceRuntime.routingEngine(this) { resolveCurrentAppNameForSilan() }
        voiceController = VoiceController(
            asrEngine = routingAsr,
            audioCapture = AndroidAudioCapture(fgsBridge = VoiceCaptureFgsBridge.forContext(this)),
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
            isRemoteAsrAvailableProvider = { VoiceRuntime.isRemoteSilanVoiceAvailable(this) },
            isRemoteAsrActiveProvider = { routingAsr.shouldUseRemote() },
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
        QuickPhrasePrefs.sharedPreferences(this).registerOnSharedPreferenceChangeListener(quickPhrasePrefsListener)
        clipboardManager = (getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager)?.also { cm ->
            runCatching { cm.addPrimaryClipChangedListener(primaryClipListener) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wm = getSystemService(WindowManager::class.java)
            if (wm != null) {
                crossWindowBlurWindowManager = wm
                crossWindowBlurEnabled = wm.isCrossWindowBlurEnabled
                val blurListener = Consumer<Boolean> { enabled ->
                    mainHandler.post {
                        if (crossWindowBlurEnabled != enabled) {
                            crossWindowBlurEnabled = enabled
                            applyWindowBackdrop()
                        }
                    }
                }
                crossWindowBlurListener = blurListener
                runCatching { wm.addCrossWindowBlurEnabledListener(mainExecutor, blurListener) }
            }
        }
        RimeEngine.start(this) { refresh() }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            crossWindowBlurListener?.let { listener ->
                runCatching { crossWindowBlurWindowManager?.removeCrossWindowBlurEnabledListener(listener) }
            }
            crossWindowBlurListener = null
            crossWindowBlurWindowManager = null
        }
        clipboardManager?.let { cm ->
            runCatching { cm.removePrimaryClipChangedListener(primaryClipListener) }
        }
        clipboardManager = null
        ClipboardPrefs.sharedPreferences(this).unregisterOnSharedPreferenceChangeListener(clipboardPrefsListener)
        QuickPhrasePrefs.sharedPreferences(this).unregisterOnSharedPreferenceChangeListener(quickPhrasePrefsListener)
        clipboardNoticeClearRunnable?.let(mainHandler::removeCallbacks)
        clipboardNoticeClearRunnable = null
        if (::quickPasteController.isInitialized) {
            quickPasteController.onKeyboardClosed()
        }
        voicePermissionListener?.let(VoicePermissionBridge::clearListener)
        voicePermissionListener = null
        voiceDownloadListener?.let { VoiceRuntime.downloader(this).removeListener(it) }
        voiceDownloadListener = null
        predictionClearListener?.let(PredictionRuntime::removeClearListener)
        predictionClearListener = null
        if (::candidateDeleteController.isInitialized) {
            candidateDeleteController.reset()
        }
        if (::nextWordController.isInitialized) {
            nextWordController.onInputViewFinished()
        }
        voiceController.onInputViewFinished()
        updateVoiceKeepScreenOn(false)
        askSilanController.onInputViewFinished()
        rewriteController.onInputViewFinished()
        completionController.onInputViewFinished()
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        if (::typingAccumulator.isInitialized) {
            typingAccumulator.onInputFinished()
        }
        RimeEngine.syncUserData(force = true)
        if (::telemetry.isInitialized) {
            telemetry.flushAsync()
        }
        FeelPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        VoiceRuntime.engineIfInitialized()?.onTrimMemory(level)
    }

    override fun onCreateInputView(): View {
        val skinId = FeelPrefs.skinId(this)
        val palette = Palette.of(this, KeyboardSkin.byId(skinId))
        activeSkinId = skinId
        activePalette = palette
        val isLiquidGlass = palette.style.isLiquidGlass
        val density = resources.displayMetrics.density
        val spec = currentLayoutSpec(resources.configuration)
        lastAppliedLayoutSpec = spec
        topOverflowPx = if (isLiquidGlass) 0 else (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
        sheetTopPadPx = if (isLiquidGlass) (LiquidGlassSheetDrawable.SHEET_TOP_PADDING_DP * density).toInt() else 0
        bottomPadPx = (spec.bottomPadDp * density).toInt()
        val bar = CandidateBar(
            this, palette,
            onPick = { i ->
                if (!voiceController.state.isCapturingOrFlushing) {
                    candidateDeleteController.reset()
                    if (!askSilanController.isInstructionTyping) {
                        voiceController.onUserTypingAction()
                        askSilanController.onHostTypingAction()
                        rewriteController.onUserTypingAction()
                        completionController.onUserKeyOrAction()
                        quickPasteController.onUserTypingOrAction()
                    }
                    if (RimeEngine.ready) {
                        telemetry.recordCandidatePick(i, fromGrid = false)
                        val t0 = System.nanoTime()
                        val snap = Rime.selectCandidateSnapshot(i)
                        telemetry.recordRimeJniNanos(System.nanoTime() - t0)
                        applyRimeSnapshot(snap, refreshUi = true)
                    } else {
                        sync()
                    }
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
                    candidateDeleteController.reset()
                    nextWordController.onDirectInputOrSpace()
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
            onCandidateLongPress = { i, word, anchorView ->
                onCandidateBarLongPressed(CandidateDeleteSource.RIME_COMPOSING, i, word, anchorView)
            },
            onNextWordPick = ::onNextWordSuggestionTapped,
            onNextWordLongPress = { i, word, anchorView ->
                onCandidateBarLongPressed(CandidateDeleteSource.NEXT_WORD_SUGGESTION, i, word, anchorView)
            },
        ).apply {
            isSplitLayout = spec.split != null
            maxWidthDp = spec.maxWidthDp
            candidateRowHeightDp = spec.candidateBarHeightDp
        }
        val overlay = KeyPopupOverlay(this, palette)
        val deleteOverlay = CandidateDeletePopupOverlay(this, palette)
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
            showKeyHints = FeelPrefs.showKeyHints(this@SilanImeService, skinId)
        }
        gridExpanded = false
        clipboardPanelOpen = false
        editPanelOpen = false
        emojiPanelOpen = false
        quickPhrasePanelOpen = false
        editSelectionMode = false
        editSelectionAnchor = -1
        candidatePager.clear()
        this.bar = bar
        this.keyboard = keyboard
        this.popupOverlay = overlay
        this.deletePopupOverlay = deleteOverlay
        val topBorder = View(this).apply {
            setBackgroundColor(palette.topBorder)
            visibility = if (isLiquidGlass) View.GONE else View.VISIBLE
        }
        glassFallbackDrawable = if (isLiquidGlass) {
            LiquidGlassSheetDrawable(palette, density, blurActive = false)
        } else {
            null
        }
        glassWindowDrawable = if (isLiquidGlass) {
            LiquidGlassSheetDrawable(palette, density, blurActive = true)
        } else {
            null
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            if (!isLiquidGlass) {
                setBackgroundColor(palette.kb)
            }
            setPadding(0, sheetTopPadPx, 0, bottomInsetPx())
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
        }
        this.contentColumn = column
        this.panelHost = ImePanelHost(
            container = column,
            initialSpec = spec,
            telemetry = telemetry,
            createRewritePanel = { s ->
                RewritePreviewPanel(
                    context = this,
                    palette = palette,
                    onReplace = { rewriteController.applyPrimaryAction() },
                    onRegenerate = { rewriteController.regenerate() },
                    onCopy = { rewriteController.copyCurrentDraft() },
                    onCancel = { rewriteController.cancelPanel() },
                    onRetry = { rewriteController.retry() },
                    onOpenSettings = ::openSettings,
                    onSwitchDraft = { delta -> rewriteController.switchDraft(delta) },
                ).apply { layoutSpec = s }
            },
            createAskSilanPanel = { s ->
                AskSilanPanel(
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
                    onNewConversation = { askSilanController.startNewConversation() },
                    onBackfillMessage = { msgId -> askSilanController.applyBackfill(messageId = msgId) },
                    onCopyMessage = { msgId -> askSilanController.copyMessage(msgId) },
                ).apply {
                    layoutSpec = s
                    zhMode = zh
                }
            },
            createClipboardPanel = { s ->
                ClipboardPanel(
                    context = this,
                    palette = palette,
                    onClose = ::closeClipboardPanel,
                    onPaste = ::pasteFromClipboardPanel,
                    onTogglePin = ::togglePinFromClipboardPanel,
                    onSaveAsPhrase = ::saveClipboardEntryAsPhrase,
                    onDelete = ::deleteFromClipboardPanel,
                    onClearUnpinned = ::clearUnpinnedFromClipboardPanel,
                ).apply { layoutSpec = s }
            },
            createEditPanel = { s ->
                EditPanel(
                    context = this,
                    palette = palette,
                    feedback = feedback,
                    onClose = ::closeEditPanel,
                    onAiRewrite = ::onEditAiRewriteTapped,
                    onDirectionStep = ::onEditDirectionStep,
                    onToggleSelectionMode = ::toggleEditSelectionMode,
                    onSelectAll = ::performEditSelectAll,
                    onCopy = ::performEditCopy,
                    onCut = ::performEditCut,
                    onPaste = ::performEditPaste,
                    onUndo = ::performEditUndo,
                    onBackspace = ::performEditBackspace,
                ).apply { layoutSpec = s }
            },
            createEmojiPanel = { s ->
                EmojiPanel(
                    context = this,
                    palette = palette,
                    feedback = feedback,
                    onClose = ::closeEmojiPanel,
                    onPickEmoji = ::onEmojiPicked,
                    onBackspace = ::performEditBackspace,
                ).apply { layoutSpec = s }
            },
            createQuickPhrasePanel = { s ->
                QuickPhrasePanel(
                    context = this,
                    palette = palette,
                    onClose = ::closeQuickPhrasePanel,
                    onManage = { openQuickPhrasesSettings(addNew = false) },
                    onAdd = { openQuickPhrasesSettings(addNew = true) },
                    onPick = ::onQuickPhrasePicked,
                    onEdit = { entry -> openQuickPhrasesSettings(editPhraseId = entry.id) },
                    onDelete = ::deleteFromQuickPhrasePanel,
                ).apply { layoutSpec = s }
            },
            createCandidateGrid = { s ->
                CandidateGridView(
                    this,
                    palette,
                    onPick = ::onPickGridCandidate,
                    onCollapse = { collapseCandidateGrid() },
                    onNeedMore = ::loadMoreGridCandidates,
                ).apply { layoutSpec = s }
            },
        )
        refresh()
        applyRewriteUiState(rewriteController.state)
        applyAskSilanUiState(askSilanController.state)
        bar.setCompletionBarState(completionController.state)
        bar.setQuickPasteBarState(quickPasteController.state)
        bar.setNextWordSuggestions(nextWordController.state.suggestions)
        bar.setCandidateNotice(candidateDeleteController.activeNotice)
        syncIdleToolbarState()
        syncVoiceViews(voiceController.state)
        val root = FrameLayout(this).apply {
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
            addView(
                deleteOverlay,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        inputRootView = root
        applyWindowBackdrop()
        updateVoiceKeepScreenOn(voiceController.state.shouldKeepScreenOn)
        return root
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val desiredSkin = FeelPrefs.skinId(this)
        val nextPalette = Palette.of(this, KeyboardSkin.byId(desiredSkin))
        if (activePalette != null && (activePalette != nextPalette || activeSkinId != desiredSkin)) {
            setInputView(onCreateInputView())
            return
        }
        applyLayoutSpec(newConfig)
    }

    private fun applyWindowBackdrop() {
        val palette = activePalette ?: return
        val column = contentColumn ?: return
        val win = window?.window
        val density = resources.displayMetrics.density
        if (!palette.style.isLiquidGlass) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                win?.setBackgroundBlurRadius(0)
            }
            win?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            column.setBackgroundColor(palette.kb)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            win?.isNavigationBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        win?.navigationBarColor = Color.TRANSPARENT
        val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            crossWindowBlurEnabled &&
            win != null &&
            palette.style.blurRadiusDp > 0f
        if (canBlur) {
            val sheet = glassWindowDrawable ?: LiquidGlassSheetDrawable(palette, density, blurActive = true).also {
                glassWindowDrawable = it
            }
            sheet.blurActive = true
            val blurPx = (palette.style.blurRadiusDp * density).toInt().coerceAtLeast(1)
            win.setBackgroundDrawable(sheet)
            win.setBackgroundBlurRadius(blurPx)
            column.background = null
            Log.i("SilanImeGlass", "backdrop=LIVE_BLUR sdk=${Build.VERSION.SDK_INT} blurPx=$blurPx")
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                win?.setBackgroundBlurRadius(0)
            }
            win?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val fallback = glassFallbackDrawable ?: LiquidGlassSheetDrawable(palette, density, blurActive = false).also {
                glassFallbackDrawable = it
            }
            fallback.blurActive = false
            column.background = fallback
            Log.i(
                "SilanImeGlass",
                "backdrop=FALLBACK_FROST sdk=${Build.VERSION.SDK_INT} crossWindowBlur=$crossWindowBlurEnabled hasWin=${win != null}",
            )
        }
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
        lastAppliedLayoutSpec = spec
        if (kb.layoutSpec == spec) return
        popupOverlay?.clearAll()
        candidateDeleteController.dismissPopup()
        kb.layoutSpec = spec
        panelHost?.applySplitSideMarginSpec(spec)
    }

    private fun applyLayoutSpec(config: Configuration) {
        val density = resources.displayMetrics.density
        val spec = currentLayoutSpec(config)
        val nextBottomPadPx = (spec.bottomPadDp * density).toInt()
        popupOverlay?.clearAll()
        candidateDeleteController.dismissPopup()
        if (spec == lastAppliedLayoutSpec && bottomPadPx == nextBottomPadPx) {
            applyBottomPadding()
            return
        }
        lastAppliedLayoutSpec = spec
        bottomPadPx = nextBottomPadPx
        keyboard?.layoutSpec = spec
        panelHost?.applyLayoutSpec(spec)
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
        contentColumn?.let {
            val targetBottom = bottomInsetPx()
            if (it.paddingTop != sheetTopPadPx || it.paddingBottom != targetBottom) {
                it.setPadding(0, sheetTopPadPx, 0, targetBottom)
            }
        }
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

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        editUndoStack.onEditorStarted(
            editor = EditorSessionKey(
                packageName = attribute.packageName,
                fieldId = attribute.fieldId,
                inputType = attribute.inputType,
                imeOptions = attribute.imeOptions,
            ),
            restarting = restarting,
        )
        lastSelStart = attribute.initialSelStart
        lastSelEnd = attribute.initialSelEnd
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        val startInputNs = System.nanoTime()
        super.onStartInputView(info, restarting)
        RimeEngine.onInputSessionActive()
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
        editPanelOpen = false
        emojiPanelOpen = false
        quickPhrasePanelOpen = false
        editSelectionMode = false
        editSelectionAnchor = -1
        panelHost?.editPanelIfCreated?.cancelPendingRepeats()
        panelHost?.emojiPanelIfCreated?.cancelPendingRepeats()
        lastSelStart = info.initialSelStart
        lastSelEnd = info.initialSelEnd
        editorHasTextBeforeCursor = when {
            info.initialSelStart > 0 -> true
            info.initialSelStart == 0 -> false
            else -> !currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty()
        }
        clearEnglishSuggestions(updateBar = false)
        collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        if (RimeEngine.ready) Rime.clearComposition()
        composing = false
        lastRimePreedit = ""
        lastRimeCandidates = emptyArray()
        val profile = resolveInputFieldProfile(info.inputType)
        numpadVariant = profile.numpadVariant ?: NumpadVariant.NUMBER
        board = when {
            profile.startInNumpad -> KeyboardBoard.NUMPAD
            profile.startInSymbols -> KeyboardBoard.SYMBOLS_PAGE_1
            else -> KeyboardBoard.LETTERS
        }
        zh = profile.startInZh
        isPasswordField = profile.isPassword
        bottomRowVariant = profile.bottomRowVariant
        shiftStateMachine.reset()
        lastSpaceCommitMs = null
        lastSpaceCursorPos = -1
        englishAutoAssistEnabled = FeelPrefs.isEnglishAutoAssistEnabled(this)
        updateAutoCap(info)
        aiConfigured = AiBackendProvider.isConfigured(this)
        val signal = EditorSignal.from(info)
        currentEditorSignal = signal
        // Defer ClipboardManager IPC resync off the onStartInputView frame to eliminate 20-50ms jank spikes.
        mainHandler.post {
            if (currentEditorSignal == signal && !composing) {
                val prevNewestId = if (clipboardPrefs.isEnabled()) clipboardStore.newestEntry()?.id else null
                capturePrimaryClip(isResync = true)
                val nextNewest = if (clipboardPrefs.isEnabled()) clipboardStore.newestEntry() else null
                if (nextNewest != null && nextNewest.id != prevNewestId) {
                    quickPasteController.onKeyboardOpened(
                        newestEntry = nextNewest,
                        aiConfigured = aiConfigured,
                        editorAllowsAi = RewriteController.isRewriteAllowed(signal),
                        uiIsZh = isUiChinese(),
                        restarting = restarting,
                    )
                }
            }
        }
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
        candidateDeleteController.reset()
        nextWordController.onEditorChanged(signal)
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
        telemetry.recordStartInputViewNanos(System.nanoTime() - startInputNs)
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
        lastSelStart = newSelStart
        lastSelEnd = newSelEnd
        lastComposingStart = candidatesStart
        if (newSelStart > 0) {
            editorHasTextBeforeCursor = true
        } else if (newSelStart == 0) {
            editorHasTextBeforeCursor = false
        }
        if (newSelStart != newSelEnd) {
            clearEnglishSuggestions(updateBar = true)
        }
        if (lastSpaceCommitMs != null &&
            (newSelStart != newSelEnd || (lastSpaceCursorPos >= 0 && newSelStart != lastSpaceCursorPos))
        ) {
            lastSpaceCommitMs = null
            lastSpaceCursorPos = -1
        }
        if (editPanelOpen) {
            if (editSelectionMode && newSelStart == newSelEnd && newSelStart >= 0 && editSelectionAnchor < 0) {
                editSelectionAnchor = newSelStart
            }
            refreshEditPanelSelectionState()
            return
        }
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
        nextWordController.onSelectionChanged(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        completionController.onSelectionChanged(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        rewriteController.onSelectionChanged(newSelStart, newSelEnd, selectedText)
        if ((oldSelStart != newSelStart || oldSelEnd != newSelEnd) && updateAutoCap()) {
            refresh()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        perf.clearPending()
        popupOverlay?.clearAll()
        clipboardPanelOpen = false
        editPanelOpen = false
        emojiPanelOpen = false
        quickPhrasePanelOpen = false
        editSelectionMode = false
        editSelectionAnchor = -1
        panelHost?.editPanelIfCreated?.cancelPendingRepeats()
        panelHost?.emojiPanelIfCreated?.cancelPendingRepeats()
        lastSpaceCommitMs = null
        lastSpaceCursorPos = -1
        shiftStateMachine.reset()
        clearEnglishSuggestions(updateBar = false)
        currentEditorSignal = null
        quickPasteController.onKeyboardClosed()
        candidateDeleteController.reset()
        nextWordController.onInputViewFinished()
        voiceController.onInputViewFinished()
        updateVoiceKeepScreenOn(false)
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
        lastRimePreedit = ""
        lastRimeCandidates = emptyArray()
        RimeEngine.syncUserData()
        telemetry.flushAsync()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        editUndoStack.onInputFinished()
        lastSelStart = -1
        lastSelEnd = -1
        lastComposingStart = -1
        currentEditorSignal = null
        mainHandler.removeCallbacks(typingIdleFlushRunnable)
        if (::typingAccumulator.isInitialized) {
            typingAccumulator.onInputFinished()
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            crossWindowBlurWindowManager?.let { wm ->
                crossWindowBlurEnabled = wm.isCrossWindowBlurEnabled
            }
        }
        applyWindowBackdrop()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        voiceController.onInputViewFinished()
        updateVoiceKeepScreenOn(false)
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
            if (editPanelOpen) {
                closeEditPanel()
                return true
            }
            if (emojiPanelOpen) {
                closeEmojiPanel()
                return true
            }
            if (quickPhrasePanelOpen) {
                closeQuickPhrasePanel()
                return true
            }
            if (completionController.state is CompletionBarState.QuickDisable) {
                completionController.closeQuickDisable()
                return true
            }
            if (candidateDeleteController.pendingDelete != null) {
                candidateDeleteController.dismissPopup()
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
            lastSpaceCommitMs = null
            lastSpaceCursorPos = -1
            if (nowInstructionTyping && board == KeyboardBoard.NUMPAD) {
                board = KeyboardBoard.LETTERS
            }
            if (gridExpanded) {
                collapseCandidateGrid(rewindPage = false, refreshAfter = false)
            }
        }

        val panelState = state.panel
        if (panelState is AskSilanPanelState.Visible) {
            clipboardPanelOpen = false
            dismissEditPanelState()
            dismissEmojiPanelState()
            quickPhrasePanelOpen = false
            quickPasteController.dismiss()
            candidateDeleteController.dismissPopup()
            nextWordController.onSuppressed()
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
            candidateDeleteController.dismissPopup()
            nextWordController.onSuppressed()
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
            panelHost?.askSilanPanel()?.render(panelState)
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
            candidateDeleteController.dismissPopup()
            nextWordController.onSuppressed()
            if (panelState is RewritePanelState.Visible) {
                clipboardPanelOpen = false
                dismissEditPanelState()
                dismissEmojiPanelState()
                quickPhrasePanelOpen = false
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
            panelHost?.rewritePanel()?.render(panelState)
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
        candidateDeleteController.dismissPopup()
        nextWordController.onSuppressed()
        clipboardPanelOpen = false
        dismissEditPanelState()
        dismissEmojiPanelState()
        quickPhrasePanelOpen = false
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
        val hapticAnchor: View? = (if (askSilanController.isPanelVisible) panelHost?.askSilanPanelIfCreated else bar) ?: bar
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
        updateVoiceKeepScreenOn(state.shouldKeepScreenOn)
    }

    private fun updateVoiceKeepScreenOn(keepOn: Boolean) {
        inputRootView?.keepScreenOn = keepOn
        val imeWindow = window?.window
        if (imeWindow != null) {
            if (keepOn) {
                imeWindow.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        voiceKeepScreenOnActive = keepOn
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
            return commitTextWithUndo(ic, newText, batchEdit = true)
        }

        override fun insertAtCursor(text: String): Boolean {
            val ic = currentInputConnection ?: return false
            return commitTextWithUndo(ic, text, batchEdit = true)
        }

        override fun undoBackfill(insertedText: String, originalText: String): Boolean {
            val ic = currentInputConnection ?: return false
            val before = ic.getTextBeforeCursor(insertedText.length, 0)?.toString()
            if (before != insertedText) return false
            ic.beginBatchEdit()
            val restored = try {
                val deleted = ic.deleteSurroundingText(insertedText.length, 0)
                if (!deleted) return false
                if (originalText.isNotEmpty()) ic.commitText(originalText, 1) else true
            } finally {
                ic.endBatchEdit()
            }
            if (restored) {
                editUndoStack.popIfTopMatchesCommitted(insertedText)
                if (lastSelStart >= 0) {
                    val nextPos = (lastSelStart - insertedText.length + originalText.length).coerceAtLeast(0)
                    lastSelStart = nextPos
                    lastSelEnd = nextPos
                }
            }
            return restored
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
            return commitTextWithUndo(ic, newText, batchEdit = true)
        }

        override fun insertAtCursor(text: String): Boolean {
            val ic = currentInputConnection ?: return false
            return commitTextWithUndo(ic, text, batchEdit = true)
        }

        override fun undoReplacement(insertedText: String, originalText: String): Boolean {
            val ic = currentInputConnection ?: return false
            val before = ic.getTextBeforeCursor(insertedText.length, 0)?.toString()
            if (before != insertedText) return false
            ic.beginBatchEdit()
            val restored = try {
                val deleted = ic.deleteSurroundingText(insertedText.length, 0)
                if (!deleted) return false
                if (originalText.isNotEmpty()) ic.commitText(originalText, 1) else true
            } finally {
                ic.endBatchEdit()
            }
            if (restored) {
                editUndoStack.popIfTopMatchesCommitted(insertedText)
                if (lastSelStart >= 0) {
                    val nextPos = (lastSelStart - insertedText.length + originalText.length).coerceAtLeast(0)
                    lastSelStart = nextPos
                    lastSelEnd = nextPos
                }
            }
            return restored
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
            return commitTextWithUndo(ic, text, batchEdit = true)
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
            return commitTextWithUndo(ic, text, batchEdit = true)
        }

        override fun getTextBeforeCursor(maxChars: Int): String =
            currentInputConnection?.getTextBeforeCursor(maxChars, 0)?.toString().orEmpty()

        override fun getTextAfterCursor(maxChars: Int): String =
            currentInputConnection?.getTextAfterCursor(maxChars, 0)?.toString().orEmpty()

        override fun replaceCommittedPrefix(expectedBeforeCursor: String, replacement: String): Boolean {
            val ic = currentInputConnection ?: return false
            val before = ic.getTextBeforeCursor(expectedBeforeCursor.length, 0)?.toString()
            if (before != expectedBeforeCursor) return false
            val baseStart = if (lastSelStart >= expectedBeforeCursor.length) {
                lastSelStart - expectedBeforeCursor.length
            } else {
                -1
            }
            ic.beginBatchEdit()
            val replaced = try {
                val deleted = ic.deleteSurroundingText(expectedBeforeCursor.length, 0)
                if (!deleted) return false
                if (replacement.isNotEmpty()) ic.commitText(replacement, 1) else true
            } finally {
                ic.endBatchEdit()
            }
            if (replaced) {
                editUndoStack.popIfTopMatchesCommitted(expectedBeforeCursor)
                if (replacement.isNotEmpty()) {
                    recordUndoCommit(
                        committedText = replacement,
                        replacedText = expectedBeforeCursor,
                        baseStart = baseStart,
                    )
                } else if (baseStart >= 0) {
                    lastSelStart = baseStart
                    lastSelEnd = baseStart
                }
            }
            return replaced
        }
    }

    private class MainHandlerScheduler(
        private val handler: Handler,
    ) : RewriteScheduler, CompletionScheduler, AskSilanScheduler, VoiceScheduler, CandidateNoticeScheduler {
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
        candidateDeleteController.dismissPopup()
        if (!askSilanController.isInstructionTyping) {
            voiceController.onUserTypingAction()
            rewriteController.onUserTypingAction()
            completionController.onSuppressed()
        }
        popupOverlay?.clearAll()
        val items = candidatePager.open(rimePageSource)
        if (items.isEmpty()) return
        gridExpanded = true
        panelHost?.candidateGrid()?.show(items, preedit = lastRimePreedit.ifEmpty { Rime.preedit() }, resetScroll = true)
        updateSurfaceVisibility()
    }

    private fun loadMoreGridCandidates() {
        if (!gridExpanded || !RimeEngine.ready) return
        if (candidatePager.loadMore(rimePageSource)) {
            panelHost?.candidateGrid()?.show(
                candidatePager.candidates,
                preedit = lastRimePreedit.ifEmpty { Rime.preedit() },
                resetScroll = false,
            )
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
        telemetry.recordCandidatePick(globalIndex, fromGrid = true)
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
        val decision = SurfaceVisibilityResolver.resolve(
            gridExpanded = gridExpanded,
            askPanelVisible = askSilanController.isPanelVisible,
            rewritePanelVisible = rewriteController.isPanelVisible,
            clipboardPanelOpen = clipboardPanelOpen,
            editPanelOpen = editPanelOpen,
            emojiPanelOpen = emojiPanelOpen,
            quickPhrasePanelOpen = quickPhrasePanelOpen,
        )
        panelHost?.applyVisibility(decision, bar, keyboard)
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
            IdleToolbarItemId.EMOJI -> openEmojiPanel()
            IdleToolbarItemId.EDIT -> openEditPanel()
            IdleToolbarItemId.PHRASES -> openQuickPhrasePanel()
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
        candidateDeleteController.dismissPopup()
        nextWordController.onSuppressed()
        dismissEditPanelState()
        dismissEmojiPanelState()
        quickPhrasePanelOpen = false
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

    private fun dismissEditPanelState() {
        editPanelOpen = false
        editSelectionMode = false
        editSelectionAnchor = -1
        panelHost?.editPanelIfCreated?.cancelPendingRepeats()
    }

    private fun dismissEmojiPanelState() {
        emojiPanelOpen = false
        panelHost?.emojiPanelIfCreated?.cancelPendingRepeats()
    }

    private fun openEmojiPanel() {
        if (voiceController.state.isCapturingOrFlushing) return
        popupOverlay?.clearAll()
        candidateDeleteController.dismissPopup()
        nextWordController.onSuppressed()
        clipboardPanelOpen = false
        dismissEditPanelState()
        quickPhrasePanelOpen = false
        if (gridExpanded) {
            collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        }
        if (composing) {
            commitRaw()
            refresh()
        }
        voiceController.onUserTypingAction()
        completionController.onSuppressed()
        rewriteController.onUserTypingAction()
        quickPasteController.dismiss()
        val recents = emojiRecentsStore.recents()
        val initialCategory = if (recents.isNotEmpty()) EmojiCategory.RECENT else EmojiCategory.SMILEYS
        emojiPanelOpen = true
        panelHost?.emojiPanel()?.render(
            EmojiPanelUiState(
                catalog = EmojiRuntime.catalog(this),
                recents = recents,
                selectedCategory = initialCategory,
            ),
            resetScroll = true,
        )
        updateSurfaceVisibility()
    }

    private fun closeEmojiPanel() {
        if (!emojiPanelOpen) return
        dismissEmojiPanelState()
        updateSurfaceVisibility()
    }

    private fun onEmojiPicked(emoji: String) {
        nextWordController.onDirectInputOrSpace()
        val ic = currentInputConnection
        if (ic != null) {
            commitTextWithUndo(ic, emoji, batchEdit = true)
            editorHasTextBeforeCursor = true
        }
        emojiRecentsStore.record(emoji)
        panelHost?.emojiPanelIfCreated?.updateRecents(emojiRecentsStore.recents(), keepCurrentTabStable = true)
        panelHost?.emojiPanelIfCreated?.let { feedback.play(it, KeyFeedbackKind.LETTER) }
    }

    private fun openQuickPhrasePanel() {
        if (voiceController.state.isCapturingOrFlushing) return
        popupOverlay?.clearAll()
        candidateDeleteController.dismissPopup()
        nextWordController.onSuppressed()
        clipboardPanelOpen = false
        dismissEditPanelState()
        dismissEmojiPanelState()
        if (gridExpanded) {
            collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        }
        if (composing) {
            commitRaw()
            refresh()
        }
        voiceController.onUserTypingAction()
        completionController.onSuppressed()
        rewriteController.onUserTypingAction()
        quickPasteController.dismiss()
        quickPhrasePanelOpen = true
        renderQuickPhrasePanel(resetScroll = true)
        updateSurfaceVisibility()
    }

    private fun closeQuickPhrasePanel() {
        if (!quickPhrasePanelOpen) return
        quickPhrasePanelOpen = false
        updateSurfaceVisibility()
    }

    private fun renderQuickPhrasePanel(resetScroll: Boolean) {
        panelHost?.quickPhrasePanel()?.render(
            QuickPhrasePanelUiState(
                entries = quickPhraseStore.allEntries(),
                maxEntries = EncryptedQuickPhraseStore.MAX_PHRASES,
            ),
            resetScroll = resetScroll,
        )
    }

    private fun onQuickPhrasePicked(entry: QuickPhraseEntry) {
        nextWordController.onDirectInputOrSpace()
        val ic = currentInputConnection
        if (ic != null) {
            commitTextWithUndo(ic, entry.text, batchEdit = true)
            editorHasTextBeforeCursor = true
        }
        panelHost?.quickPhrasePanelIfCreated?.let { feedback.play(it, KeyFeedbackKind.SPACE) }
        closeQuickPhrasePanel()
    }

    private fun deleteFromQuickPhrasePanel(entry: QuickPhraseEntry) {
        QuickPhraseRuntime.delete(this, entry.id)
        renderQuickPhrasePanel(resetScroll = false)
    }

    private fun openQuickPhrasesSettings(addNew: Boolean = false, editPhraseId: String? = null) {
        FeelPrefs.dismissOnboardingHint(this)
        showOnboardingHint = false
        bar?.setOnboardingHint(null)
        startActivity(SetupActivity.quickPhrasesIntent(this, addNew = addNew, editPhraseId = editPhraseId))
    }

    private fun openEditPanel() {
        if (voiceController.state.isCapturingOrFlushing) return
        popupOverlay?.clearAll()
        candidateDeleteController.dismissPopup()
        nextWordController.onSuppressed()
        clipboardPanelOpen = false
        dismissEmojiPanelState()
        quickPhrasePanelOpen = false
        if (gridExpanded) {
            collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        }
        if (composing) {
            commitRaw()
            refresh()
        }
        voiceController.onUserTypingAction()
        completionController.onSuppressed()
        rewriteController.onUserTypingAction()
        quickPasteController.dismiss()
        aiConfigured = AiBackendProvider.isConfigured(this)
        editPanelOpen = true
        editSelectionMode = false
        editSelectionAnchor = -1
        refreshEditPanelSelectionState()
        updateSurfaceVisibility()
    }

    private fun closeEditPanel() {
        if (!editPanelOpen) return
        dismissEditPanelState()
        updateSurfaceVisibility()
    }

    private fun refreshEditPanelSelectionState(selectedTextOverride: String? = null) {
        val ic = currentInputConnection
        val selectedText = selectedTextOverride ?: ic?.getSelectedText(0)?.toString()
        val hasTrackedSpan = lastSelStart >= 0 && lastSelEnd >= 0 && lastSelStart != lastSelEnd
        val charCount = when {
            !selectedText.isNullOrEmpty() -> selectedText.length
            hasTrackedSpan -> kotlin.math.abs(lastSelEnd - lastSelStart)
            else -> 0
        }
        val hasSelection = charCount > 0
        val showAiChip = hasSelection &&
            !selectedText.isNullOrBlank() &&
            selectedText.trim().length >= RewriteController.MIN_SELECTED_CHARS &&
            aiConfigured &&
            RewriteController.isRewriteAllowed(currentEditorSignal)
        panelHost?.editPanel()?.render(
            EditPanelUiState(
                hasSelection = hasSelection,
                selectedCharCount = charCount,
                selectionMode = editSelectionMode,
                showAiRewriteChip = showAiChip,
            ),
        )
    }

    private fun onEditAiRewriteTapped() {
        val ic = currentInputConnection
        val extracted = if (lastSelStart < 0 || lastSelEnd < 0 || lastSelStart == lastSelEnd) {
            ic?.getExtractedText(ExtractedTextRequest(), 0)
        } else {
            null
        }
        val selStart = if (lastSelStart >= 0 && lastSelEnd >= 0 && lastSelStart != lastSelEnd) {
            lastSelStart
        } else {
            extracted?.selectionStart ?: -1
        }
        val selEnd = if (lastSelStart >= 0 && lastSelEnd >= 0 && lastSelStart != lastSelEnd) {
            lastSelEnd
        } else {
            extracted?.selectionEnd ?: -1
        }
        val selectedText = ic?.getSelectedText(0)?.toString()
        aiConfigured = AiBackendProvider.isConfigured(this)
        closeEditPanel()
        if (aiConfigured &&
            RewriteController.isRewriteAllowed(currentEditorSignal) &&
            selStart >= 0 &&
            selEnd >= 0 &&
            selStart != selEnd &&
            !selectedText.isNullOrEmpty()
        ) {
            rewriteController.onSelectionChanged(selStart, selEnd, selectedText)
        }
    }

    private fun toggleEditSelectionMode() {
        editSelectionMode = !editSelectionMode
        editSelectionAnchor = if (editSelectionMode && lastSelStart >= 0) {
            lastSelStart
        } else {
            -1
        }
        refreshEditPanelSelectionState()
    }

    private fun onEditDirectionStep(direction: EditDirection) {
        val ic = currentInputConnection ?: return
        val spec = EditPadKeyMapper.mapDirection(direction, selecting = editSelectionMode)
        val sent = if (spec.metaState == EditPadKeyMapper.META_NONE) {
            sendDownUpKeyEvents(spec.keyCode)
            true
        } else {
            sendKeyEventWithMeta(ic, spec.keyCode, spec.metaState)
        }
        if (!sent) {
            applyExtractedTextSelectionFallback(ic, direction, selecting = editSelectionMode)
        }
    }

    private fun applyExtractedTextSelectionFallback(
        ic: InputConnection,
        direction: EditDirection,
        selecting: Boolean,
    ) {
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return
        val text = extracted.text?.toString() ?: return
        val selStart = if (extracted.selectionStart >= 0) extracted.selectionStart else lastSelStart
        val selEnd = if (extracted.selectionEnd >= 0) extracted.selectionEnd else lastSelEnd
        if (selStart < 0 || selEnd < 0) return
        val anchor = if (selecting && editSelectionAnchor >= 0) editSelectionAnchor else null
        val next = EditPadKeyMapper.computeFallbackSelection(
            text = text,
            selStart = selStart,
            selEnd = selEnd,
            direction = direction,
            selecting = selecting,
            anchor = anchor,
        )
        if (ic.setSelection(next.start, next.end)) {
            lastSelStart = next.start
            lastSelEnd = next.end
            if (selecting && editSelectionAnchor < 0) {
                editSelectionAnchor = next.start
            }
            refreshEditPanelSelectionState()
        }
    }

    private fun performEditSelectAll() {
        val ic = currentInputConnection ?: return
        ic.performContextMenuAction(android.R.id.selectAll)
        refreshEditPanelSelectionState()
    }

    private fun performEditCopy() {
        val ic = currentInputConnection ?: return
        val hasSel = lastSelStart >= 0 && lastSelEnd >= 0 && lastSelStart != lastSelEnd
        if (!hasSel && ic.getSelectedText(0).isNullOrEmpty()) return
        ic.performContextMenuAction(android.R.id.copy)
    }

    private fun performEditCut() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)?.toString().orEmpty()
        val hasTrackedSel = lastSelStart >= 0 && lastSelEnd >= 0 && lastSelStart != lastSelEnd
        if (selected.isEmpty() && !hasTrackedSel) return
        val cutPos = if (lastSelStart >= 0 && lastSelEnd >= 0) minOf(lastSelStart, lastSelEnd) else -1
        val ok = ic.performContextMenuAction(android.R.id.cut)
        if (ok && selected.isNotEmpty()) {
            if (cutPos >= 0) {
                lastSelStart = cutPos
                lastSelEnd = cutPos
            }
            editUndoStack.record(
                committedText = "",
                replacedText = selected,
                expectedCursorPos = cutPos,
            )
        }
        editSelectionMode = false
        editSelectionAnchor = -1
        refreshEditPanelSelectionState(selectedTextOverride = "")
    }

    private fun performEditPaste() {
        val ic = currentInputConnection ?: return
        val (replaced, baseStart) = captureSelectionForUndo(ic)
        val clipText = readSystemClipboardTextForUndo()
        val ok = ic.performContextMenuAction(android.R.id.paste)
        if (ok && !clipText.isNullOrEmpty()) {
            recordUndoCommit(
                committedText = clipText,
                replacedText = replaced,
                baseStart = baseStart,
            )
        }
        editSelectionMode = false
        editSelectionAnchor = -1
        refreshEditPanelSelectionState(selectedTextOverride = "")
    }

    private fun performEditUndo() {
        val ic = currentInputConnection ?: return
        val hasSel = lastSelStart >= 0 && lastSelEnd >= 0 && lastSelStart != lastSelEnd
        val cursorPos = if (!hasSel && lastSelStart >= 0) lastSelStart else -1
        val plan = editUndoStack.popApplicableUndo(
            hasSelection = hasSel,
            currentCursorPos = cursorPos,
            textBeforeCursorProvider = { chars ->
                ic.getTextBeforeCursor(chars, 0)?.toString()
            },
        )
        when (plan) {
            is UndoPlan.Apply -> {
                val applied = applyUndoPlan(ic, plan)
                if (applied) {
                    if (plan.expectedCursorAfter >= 0) {
                        lastSelStart = plan.expectedCursorAfter
                        lastSelEnd = plan.expectedCursorAfter
                    }
                    editSelectionMode = false
                    editSelectionAnchor = -1
                    refreshEditPanelSelectionState(selectedTextOverride = "")
                    return
                }
                sendCtrlZFallback(ic)
            }
            UndoPlan.FallbackCtrlZ -> sendCtrlZFallback(ic)
        }
    }

    private fun applyUndoPlan(ic: InputConnection, plan: UndoPlan.Apply): Boolean {
        ic.beginBatchEdit()
        return try {
            if (plan.deleteBeforeCursorChars > 0) {
                if (!ic.deleteSurroundingText(plan.deleteBeforeCursorChars, 0)) {
                    return false
                }
            }
            if (plan.restoreText.isNotEmpty()) {
                ic.commitText(plan.restoreText, 1)
            } else {
                true
            }
        } finally {
            ic.endBatchEdit()
        }
    }

    private fun sendCtrlZFallback(ic: InputConnection) {
        val spec = EditPadKeyMapper.ctrlZUndoSpec()
        sendKeyEventWithMeta(ic, spec.keyCode, spec.metaState)
    }

    private fun performEditBackspace() {
        typingAccumulator.onBackspace(1)
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun sendKeyEventWithMeta(ic: InputConnection, keyCode: Int, metaState: Int): Boolean {
        val downTime = SystemClock.uptimeMillis()
        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        val downOk = ic.sendKeyEvent(
            KeyEvent(
                downTime,
                downTime,
                KeyEvent.ACTION_DOWN,
                keyCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                flags,
            ),
        )
        val upOk = ic.sendKeyEvent(
            KeyEvent(
                downTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                flags,
            ),
        )
        return downOk && upOk
    }

    private fun captureSelectionForUndo(ic: InputConnection): Pair<String, Int> {
        // An inline Rime preedit is replaced by the commit, so the edit starts where it starts.
        if (composing && lastComposingStart >= 0) return "" to lastComposingStart
        val hasSel = lastSelStart >= 0 && lastSelEnd >= 0 && lastSelStart != lastSelEnd
        val replaced = if (hasSel) ic.getSelectedText(0)?.toString().orEmpty() else ""
        val baseStart = if (lastSelStart >= 0 && lastSelEnd >= 0) {
            minOf(lastSelStart, lastSelEnd)
        } else {
            -1
        }
        return replaced to baseStart
    }

    private fun recordUndoCommit(
        committedText: String,
        replacedText: String,
        baseStart: Int,
        isTyping: Boolean = false,
    ) {
        val expectedCursor = if (baseStart >= 0) baseStart + committedText.length else -1
        if (expectedCursor >= 0) {
            lastSelStart = expectedCursor
            lastSelEnd = expectedCursor
        }
        editUndoStack.record(
            committedText = committedText,
            replacedText = replacedText,
            expectedCursorPos = expectedCursor,
            isTyping = isTyping,
        )
    }

    private fun commitTextWithUndo(
        ic: InputConnection,
        text: String,
        batchEdit: Boolean = false,
        isTyping: Boolean = false,
    ): Boolean {
        val (replaced, baseStart) = captureSelectionForUndo(ic)
        val ok = if (batchEdit) {
            ic.beginBatchEdit()
            try {
                ic.commitText(text, 1)
            } finally {
                ic.endBatchEdit()
            }
        } else {
            ic.commitText(text, 1)
        }
        if (ok) {
            recordUndoCommit(committedText = text, replacedText = replaced, baseStart = baseStart, isTyping = isTyping)
        }
        return ok
    }

    /** Reads non-sensitive clipboard text without trimming or logging so edit-panel paste can record undo. */
    private fun readSystemClipboardTextForUndo(): String? {
        val cm = clipboardManager ?: (getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager) ?: return null
        if (!cm.hasPrimaryClip()) return null
        if (ClipboardCapture.isSensitiveDescription(cm.primaryClipDescription)) return null
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        return runCatching { clip.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull()
    }

    private fun renderClipboardPanel(resetScroll: Boolean, notice: String? = null) {
        panelHost?.clipboardPanel()?.render(
            ClipboardPanelUiState(
                pinned = clipboardStore.pinnedEntries(),
                recent = clipboardStore.recentEntries(),
                maxUnpinned = EncryptedClipboardStore.MAX_UNPINNED,
                maxPinned = EncryptedClipboardStore.MAX_PINNED,
                notice = notice,
            ),
            resetScroll = resetScroll,
        )
    }

    private fun saveClipboardEntryAsPhrase(entry: ClipboardEntry) {
        val notice = when (QuickPhraseRuntime.saveFromClipboard(this, entry)) {
            is QuickPhraseAddResult.Added -> "已存为常用语"
            is QuickPhraseAddResult.Duplicate -> "常用语中已存在"
            QuickPhraseAddResult.Full -> "常用语已满（上限 ${EncryptedQuickPhraseStore.MAX_PHRASES} 条）"
            QuickPhraseAddResult.Empty, QuickPhraseAddResult.StorageError -> "保存常用语失败"
        }
        panelHost?.clipboardPanelIfCreated?.let { feedback.play(it, KeyFeedbackKind.MODIFIER) }
        renderClipboardPanel(resetScroll = false, notice = notice)
        clipboardNoticeClearRunnable?.let(mainHandler::removeCallbacks)
        val clearTask = Runnable {
            clipboardNoticeClearRunnable = null
            if (clipboardPanelOpen) {
                renderClipboardPanel(resetScroll = false, notice = null)
            }
        }
        clipboardNoticeClearRunnable = clearTask
        mainHandler.postDelayed(clearTask, 2_000L)
    }

    private fun pasteFromClipboardPanel(entry: ClipboardEntry) {
        nextWordController.onDirectInputOrSpace()
        val ic = currentInputConnection
        if (ic != null) {
            commitTextWithUndo(ic, entry.text, batchEdit = true)
            editorHasTextBeforeCursor = true
            onHostTextCommitted(entry.text)
        }
        quickPasteController.markClipConsumed(entry.id)
        panelHost?.clipboardPanelIfCreated?.let { feedback.play(it, KeyFeedbackKind.SPACE) }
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
        candidateDeleteController.dismissPopup()
        nextWordController.onDirectInputOrSpace()
        val text = quickPasteController.consumeForPaste() ?: return
        val ic = currentInputConnection
        if (ic != null) {
            commitTextWithUndo(ic, text, batchEdit = true)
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
        candidateDeleteController.dismissPopup()
        candidateDeleteController.clearNotice()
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
        var shouldUpdateAutoCap = false
        val nowMs = SystemClock.uptimeMillis()
        if (code != "shift") {
            shiftStateMachine.onNonShiftKey()
        }
        if (code != "space") {
            lastSpaceCommitMs = null
            lastSpaceCursorPos = -1
        }
        when (code) {
            "shift" -> {
                nextWordController.onDirectInputOrSpace()
                shiftStateMachine.onShiftTap(nowMs)
            }
            "sym" -> {
                nextWordController.onDirectInputOrSpace()
                commitRaw()
                board = if (board == KeyboardBoard.LETTERS) {
                    KeyboardBoard.SYMBOLS_PAGE_1
                } else {
                    KeyboardBoard.LETTERS
                }
                shouldUpdateAutoCap = board == KeyboardBoard.LETTERS
            }
            "sym_page" -> {
                nextWordController.onDirectInputOrSpace()
                board = if (board == KeyboardBoard.SYMBOLS_PAGE_1) {
                    KeyboardBoard.SYMBOLS_PAGE_2
                } else {
                    KeyboardBoard.SYMBOLS_PAGE_1
                }
            }
            "numpad" -> {
                nextWordController.onDirectInputOrSpace()
                commitRaw()
                board = KeyboardBoard.NUMPAD
            }
            "numpad_back" -> {
                nextWordController.onDirectInputOrSpace()
                board = KeyboardBoard.LETTERS
                shouldUpdateAutoCap = true
            }
            "lang" -> {
                nextWordController.onDirectInputOrSpace()
                clearEnglishSuggestions(updateBar = true)
                commitRaw()
                if (!isPasswordField) zh = !zh
                board = KeyboardBoard.LETTERS
                if (zh) {
                    shiftStateMachine.applyAutoCap(false)
                } else {
                    shouldUpdateAutoCap = true
                }
            }
            "del" -> if (composing) {
                telemetry.recordBackspace()
                rimeKey(Keysym.BACKSPACE)
            } else {
                telemetry.recordBackspace()
                nextWordController.onDelete()
                typingAccumulator.onBackspace(1)
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                if (!zh && !isPasswordField && activeEnglishPrefix.isNotEmpty()) {
                    updateEnglishSuggestionsForPrefix(activeEnglishPrefix.dropLast(1))
                } else {
                    clearEnglishSuggestions(updateBar = true)
                }
                if (lastSelStart <= 1) {
                    editorHasTextBeforeCursor = !ic.getTextBeforeCursor(1, 0).isNullOrEmpty()
                }
            }
            "space" -> if (composing) {
                lastSpaceCommitMs = null
                lastSpaceCursorPos = -1
                if (rimeKey(Keysym.SPACE)) {
                    telemetry.recordCandidatePick(0, fromGrid = false)
                }
            } else {
                nextWordController.onDirectInputOrSpace()
                clearEnglishSuggestions(updateBar = true)
                val inputType = currentInputEditorInfo?.inputType ?: 0
                val isEnglishDirect = !zh
                val textBefore = if (isEnglishDirect && lastSpaceCommitMs != null) {
                    ic.getTextBeforeCursor(2, 0)?.toString()
                } else {
                    null
                }
                if (EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                        enabled = englishAutoAssistEnabled,
                        isEnglishDirectEntry = isEnglishDirect,
                        isComposing = false,
                        inputType = inputType,
                        lastSpaceTapMs = lastSpaceCommitMs,
                        nowMs = nowMs,
                        textBeforeCursor = textBefore,
                    )
                ) {
                    val baseStart = if (lastSelStart >= 1) lastSelStart - 1 else -1
                    ic.beginBatchEdit()
                    val replaced = try {
                        ic.deleteSurroundingText(1, 0) && ic.commitText(". ", 1)
                    } finally {
                        ic.endBatchEdit()
                    }
                    if (replaced) {
                        recordUndoCommit(committedText = ". ", replacedText = " ", baseStart = baseStart)
                        editorHasTextBeforeCursor = true
                        onHostTextCommitted(". ")
                    }
                    lastSpaceCommitMs = null
                    lastSpaceCursorPos = -1
                } else {
                    commitTextWithUndo(ic, " ", isTyping = true)
                    editorHasTextBeforeCursor = true
                    onHostTextCommitted(" ")
                    if (isEnglishDirect) {
                        lastSpaceCommitMs = nowMs
                        lastSpaceCursorPos = lastSelStart
                    } else {
                        lastSpaceCommitMs = null
                        lastSpaceCursorPos = -1
                    }
                }
                committedDirect = true
                shouldUpdateAutoCap = true
            }
            "ret" -> {
                nextWordController.onDirectInputOrSpace()
                clearEnglishSuggestions(updateBar = true)
                if (composing) commitRaw() else enter()
                shouldUpdateAutoCap = true
            }
            "，" -> if (rime) {
                rimeKey(','.code)
            } else {
                nextWordController.onDirectInputOrSpace()
                clearEnglishSuggestions(updateBar = true)
                val comma = if (zh) "，" else ","
                commitTextWithUndo(ic, comma, isTyping = true)
                editorHasTextBeforeCursor = true
                onHostTextCommitted(comma)
                committedDirect = true
                shouldUpdateAutoCap = true
            }
            else -> when {
                board == KeyboardBoard.LETTERS && code.length == 1 && code[0] in 'a'..'z' -> {
                    val shifted = shiftStateMachine.isUpperCase
                    if (rime && !shifted) {
                        clearEnglishSuggestions(updateBar = false)
                        nextWordController.onComposingStarted()
                        rimeKey(code[0].code)
                    } else {
                        nextWordController.onDirectInputOrSpace()
                        val direct = if (shifted) code.uppercase() else code
                        commitTextWithUndo(ic, direct, isTyping = true)
                        editorHasTextBeforeCursor = true
                        onHostTextCommitted(direct)
                        telemetry.recordCommit(isChinese = false, isMixedZhEn = false)
                        if (!zh && !isPasswordField) {
                            val nextPrefix = if (activeEnglishPrefix.length < EnglishWordPredictor.MAX_PREFIX_LEN) {
                                activeEnglishPrefix + direct
                            } else {
                                ""
                            }
                            updateEnglishSuggestionsForPrefix(nextPrefix)
                        } else {
                            clearEnglishSuggestions(updateBar = true)
                        }
                        committedDirect = true
                    }
                    shiftStateMachine.onLetterCommitted()
                    shouldUpdateAutoCap = !composing
                }
                else -> {
                    nextWordController.onDirectInputOrSpace()
                    commitRaw()
                    commitTextWithUndo(ic, code, isTyping = true)
                    editorHasTextBeforeCursor = true
                    onHostTextCommitted(code)
                    if (!zh && !isPasswordField && code == "'" && activeEnglishPrefix.isNotEmpty()) {
                        updateEnglishSuggestionsForPrefix(activeEnglishPrefix + "'")
                    } else {
                        clearEnglishSuggestions(updateBar = true)
                    }
                    committedDirect = true
                    shouldUpdateAutoCap = true
                }
            }
        }
        if (shouldUpdateAutoCap) {
            updateAutoCap()
        }
        refresh()
        if (committedDirect && !composing) {
            completionController.onTextCommitted()
        }
    }

    /** Routes all keyboard and Rime input strictly into Ask Silan's [InstructionBuffer], never touching host IC. */
    private fun onInstructionKey(code: String) {
        val rime = zh && RimeEngine.ready
        val nowMs = SystemClock.uptimeMillis()
        if (code != "shift") {
            shiftStateMachine.onNonShiftKey()
        }
        when (code) {
            "shift" -> shiftStateMachine.onShiftTap(nowMs)
            "sym" -> {
                commitRaw()
                board = if (board == KeyboardBoard.LETTERS) KeyboardBoard.SYMBOLS_PAGE_1 else KeyboardBoard.LETTERS
            }
            "sym_page" -> {
                board = if (board == KeyboardBoard.SYMBOLS_PAGE_1) KeyboardBoard.SYMBOLS_PAGE_2 else KeyboardBoard.SYMBOLS_PAGE_1
            }
            "numpad" -> {
                commitRaw()
                board = KeyboardBoard.NUMPAD
            }
            "numpad_back" -> {
                board = KeyboardBoard.LETTERS
            }
            "lang" -> {
                commitRaw()
                zh = !zh
                board = KeyboardBoard.LETTERS
            }
            "del" -> if (composing) rimeKey(Keysym.BACKSPACE) else askSilanController.deleteInstructionBackward()
            "space" -> if (composing) {
                rimeKey(Keysym.SPACE)
            } else {
                askSilanController.commitInstructionText(" ")
            }
            "ret" -> {
                if (composing) {
                    if (RimeEngine.ready && lastRimeCandidates.isNotEmpty()) {
                        val t0 = System.nanoTime()
                        val snap = Rime.selectCandidateSnapshot(0)
                        telemetry.recordRimeJniNanos(System.nanoTime() - t0)
                        applyRimeSnapshot(snap, refreshUi = false)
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
                board == KeyboardBoard.LETTERS && code.length == 1 && code[0] in 'a'..'z' -> {
                    val shifted = shiftStateMachine.isUpperCase
                    if (rime && !shifted) {
                        rimeKey(code[0].code)
                    } else {
                        askSilanController.commitInstructionText(if (shifted) code.uppercase() else code)
                    }
                    shiftStateMachine.onLetterCommitted()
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
        candidateDeleteController.dismissPopup()
        nextWordController.onCursorMoved()
        clearEnglishSuggestions(updateBar = true)
        if (composing) {
            commitRaw()
            refresh()
        }
        lastSpaceCommitMs = null
        lastSpaceCursorPos = -1
        sendDownUpKeyEvents(if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
    }

    private fun onClearSwipe() {
        lastSpaceCommitMs = null
        lastSpaceCursorPos = -1
        if (voiceController.finishLatchedForTyping { onClearSwipe() }) return
        if (voiceController.state.blocksKeyboardTouch) return
        if (askSilanController.isInstructionTyping) {
            if (composing) {
                if (RimeEngine.ready) Rime.clearComposition()
                composing = false
                lastRimePreedit = ""
                lastRimeCandidates = emptyArray()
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
        candidateDeleteController.dismissPopup()
        nextWordController.onDelete()
        clearEnglishSuggestions(updateBar = true)
        telemetry.recordClearSwipe()
        val ic = currentInputConnection ?: return
        if (composing) {
            if (RimeEngine.ready) Rime.clearComposition()
            composing = false
            lastRimePreedit = ""
            lastRimeCandidates = emptyArray()
            ic.setComposingText("", 1)
            ic.finishComposingText()
            refresh()
            return
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            typingAccumulator.onClearDraft()
            editorHasTextBeforeCursor = !ic.getTextBeforeCursor(1, 0).isNullOrEmpty()
            refresh()
        }
    }

    /** Sends [keysym] to Rime and returns `true` when it produced a committed text output. */
    private fun rimeKey(keysym: Int): Boolean {
        if (!RimeEngine.ready) return false
        val t0 = System.nanoTime()
        val snap = Rime.processKeySnapshot(keysym, 0)
        telemetry.recordRimeJniNanos(System.nanoTime() - t0)
        applyRimeSnapshot(snap, refreshUi = false)
        return snap.committed != null
    }

    /** Pulls Rime's committed text and composition in one atomic JNI call. */
    private fun sync(refreshUi: Boolean = true) {
        if (!RimeEngine.ready) return
        val t0 = System.nanoTime()
        val snap = Rime.querySnapshot()
        telemetry.recordRimeJniNanos(System.nanoTime() - t0)
        applyRimeSnapshot(snap, refreshUi = refreshUi)
    }

    private fun applyRimeSnapshot(snap: RimeSnapshot, refreshUi: Boolean) {
        lastRimePreedit = snap.preedit
        lastRimeCandidates = snap.candidates
        val committedText = snap.committed
        if (committedText != null) {
            RimeEngine.markUserDictDirty()
        }
        if (askSilanController.isInstructionTyping) {
            committedText?.let { askSilanController.commitInstructionText(it) }
            composing = snap.preedit.isNotEmpty()
            askSilanController.setInstructionComposing(snap.preedit)
            if (refreshUi) refresh()
            return
        }
        val ic = currentInputConnection ?: return
        if (committedText != null) {
            commitTextWithUndo(ic, committedText, isTyping = true)
            editorHasTextBeforeCursor = true
            onHostTextCommitted(committedText)
            val hasZh = committedText.any { it in '\u4e00'..'\u9fff' }
            val hasEn = committedText.any { it in 'a'..'z' || it in 'A'..'Z' }
            telemetry.recordCommit(isChinese = hasZh, isMixedZhEn = hasZh && hasEn)
        }
        composing = snap.preedit.isNotEmpty()
        if (composing) ic.setComposingText(snap.preedit, 1) else ic.finishComposingText()
        if (refreshUi) refresh()
        if (committedText != null && !composing) {
            nextWordController.onChineseWordCommitted(committedText)
            completionController.onTextCommitted()
        }
    }

    private fun clearEnglishSuggestions(updateBar: Boolean) {
        val hadSuggestions = activeEnglishSuggestions.isNotEmpty()
        activeEnglishPrefix = ""
        activeEnglishSuggestions = emptyList()
        if (updateBar && hadSuggestions) {
            bar?.setNextWordSuggestions(nextWordController.state.suggestions)
        }
    }

    private fun updateEnglishSuggestionsForPrefix(prefix: String) {
        activeEnglishPrefix = prefix
        val suggestions = if (prefix.length >= EnglishWordPredictor.MIN_PREFIX_LEN) {
            EnglishWordRuntime.predictor().suggest(prefix)
        } else {
            emptyList()
        }
        val wasEmpty = activeEnglishSuggestions.isEmpty()
        activeEnglishSuggestions = suggestions
        if (suggestions.isNotEmpty() && wasEmpty) {
            telemetry.recordNextWordShown()
        }
        if (suggestions.isNotEmpty()) {
            bar?.setNextWordSuggestions(suggestions)
        } else if (!wasEmpty) {
            bar?.setNextWordSuggestions(nextWordController.state.suggestions)
        }
    }

    private fun onNextWordSuggestionTapped(index: Int) {
        if (voiceController.state.isCapturingOrFlushing) return
        candidateDeleteController.reset()
        voiceController.onUserTypingAction()
        askSilanController.onHostTypingAction()
        rewriteController.onUserTypingAction()
        completionController.onUserKeyOrAction()
        quickPasteController.onUserTypingOrAction()
        val ic = currentInputConnection ?: return
        if (activeEnglishSuggestions.isNotEmpty()) {
            val picked = activeEnglishSuggestions.getOrNull(index) ?: return
            val prefix = activeEnglishPrefix
            val replacement = "$picked "
            val verifiedBefore = if (prefix.isNotEmpty()) {
                ic.getTextBeforeCursor(prefix.length, 0)?.toString()
            } else {
                null
            }
            ic.beginBatchEdit()
            val committed = try {
                if (prefix.isNotEmpty() && verifiedBefore == prefix) {
                    ic.deleteSurroundingText(prefix.length, 0) && ic.commitText(replacement, 1)
                } else {
                    ic.commitText(replacement, 1)
                }
            } finally {
                ic.endBatchEdit()
            }
            clearEnglishSuggestions(updateBar = true)
            if (committed) {
                val baseStart = if (prefix.isNotEmpty() && lastSelStart >= prefix.length) {
                    lastSelStart - prefix.length
                } else {
                    lastSelStart
                }
                recordUndoCommit(
                    committedText = replacement,
                    replacedText = if (verifiedBefore == prefix) prefix else "",
                    baseStart = baseStart,
                )
                editorHasTextBeforeCursor = true
                onHostTextCommitted(replacement)
                telemetry.recordNextWordAccepted()
                telemetry.recordCommit(isChinese = false, isMixedZhEn = false)
                bar?.let { feedback.play(it, KeyFeedbackKind.LETTER) }
                updateAutoCap()
                refresh()
                completionController.onTextCommitted()
            }
            return
        }
        val committed = nextWordController.onSuggestionTapped(index) { word ->
            commitTextWithUndo(ic, word, isTyping = true)
        } ?: return
        editorHasTextBeforeCursor = true
        telemetry.recordNextWordAccepted()
        onHostTextCommitted(committed)
        bar?.let { feedback.play(it, KeyFeedbackKind.LETTER) }
        refresh()
        completionController.onTextCommitted()
    }

    private fun onCandidateBarLongPressed(
        source: CandidateDeleteSource,
        index: Int,
        word: String,
        anchorView: View,
    ) {
        if (voiceController.state.isCapturingOrFlushing) return
        if (source == CandidateDeleteSource.NEXT_WORD_SUGGESTION && activeEnglishSuggestions.isNotEmpty()) {
            return
        }
        val overlay = deletePopupOverlay ?: return
        val root = overlay.parent as? View ?: overlay
        pendingDeleteAnchor = CandidateDeletePopupOverlay.anchorRelativeTo(anchorView, root)
        bar?.let { feedback.play(it, KeyFeedbackKind.LONG_PRESS) }
        candidateDeleteController.openPopup(source, index, word)
    }

    private fun applyCandidateDeletePopupState(pending: PendingCandidateDelete?) {
        val overlay = deletePopupOverlay
        if (pending == null || overlay == null) {
            pendingDeleteAnchor = null
            overlay?.dismiss()
            bar?.setHighlightedCandidate(null, -1)
            return
        }
        val root = overlay.parent as? View ?: overlay
        val anchor = pendingDeleteAnchor
            ?: bar?.candidateItemViewFor(pending.source, pending.index)?.let {
                CandidateDeletePopupOverlay.anchorRelativeTo(it, root)
            }
        if (anchor == null) {
            candidateDeleteController.dismissPopup()
            return
        }
        bar?.setHighlightedCandidate(pending.source, pending.index)
        overlay.show(
            anchorInOverlay = anchor,
            label = CandidateDeleteController.ACTION_LABEL,
            onConfirm = { candidateDeleteController.confirmDelete() },
            onDismiss = { candidateDeleteController.dismissPopup() },
        )
    }

    private fun onRimeCandidatesRefreshedAfterDelete(candidates: Array<String>, preedit: String) {
        lastRimeCandidates = candidates
        lastRimePreedit = preedit
        composing = preedit.isNotEmpty() || candidates.isNotEmpty()
        if (askSilanController.isInstructionTyping) {
            askSilanController.setInstructionComposing(preedit)
        } else {
            val ic = currentInputConnection
            if (ic != null) {
                if (preedit.isNotEmpty()) ic.setComposingText(preedit, 1) else ic.finishComposingText()
            }
        }
        refresh()
    }

    private fun commitRaw() {
        if (!composing) return
        val raw = Rime.rawInput()
        Rime.clearComposition()
        composing = false
        lastRimePreedit = ""
        lastRimeCandidates = emptyArray()
        if (askSilanController.isInstructionTyping) {
            askSilanController.commitInstructionText(raw)
        } else {
            currentInputConnection?.let {
                commitTextWithUndo(it, raw, isTyping = true)
                editorHasTextBeforeCursor = true
            }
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

    private fun updateAutoCap(editorInfo: EditorInfo? = currentInputEditorInfo): Boolean {
        if (zh || composing || board != KeyboardBoard.LETTERS || askSilanController.isInstructionTyping) {
            return shiftStateMachine.applyAutoCap(false)
        }
        val inputType = editorInfo?.inputType ?: 0
        val mask = EnglishAutoAssist.requiredCapsMask(inputType)
        val cursorCapsMode = if (englishAutoAssistEnabled && mask != 0) {
            currentInputConnection?.getCursorCapsMode(inputType) ?: 0
        } else {
            0
        }
        val shouldCap = EnglishAutoAssist.shouldAutoCapitalize(
            enabled = englishAutoAssistEnabled,
            isEnglishDirectEntry = !zh,
            inputType = inputType,
            cursorCapsMode = cursorCapsMode,
        )
        return shiftStateMachine.applyAutoCap(shouldCap)
    }

    private fun refresh() {
        if (!composing && gridExpanded) {
            collapseCandidateGrid(rewindPage = false, refreshAfter = false)
        }
        val keyboard = keyboard ?: return
        val inInstructionTyping = askSilanController.isInstructionTyping
        val label = returnLabel()
        val nextRows = when (board) {
            KeyboardBoard.LETTERS -> Layouts.letters(zh, label, bottomRowVariant)
            KeyboardBoard.SYMBOLS_PAGE_1 -> Layouts.symbols(zh, label, page = 0)
            KeyboardBoard.SYMBOLS_PAGE_2 -> Layouts.symbols(zh, label, page = 1)
            KeyboardBoard.NUMPAD -> Layouts.numpad(numpadVariant, zh, label)
        }
        val nextShiftState = shiftStateMachine.state
        val nextNumpadMode = board == KeyboardBoard.NUMPAD
        val nextReturnActive = if (inInstructionTyping) {
            askSilanController.canSubmitInstruction || composing
        } else {
            !composing && label != "换行" && editorHasTextBeforeCursor
        }
        val visualChanged = keyboard.rows !== nextRows ||
            keyboard.upperCaseLabels ||
            keyboard.zhMode != zh ||
            keyboard.shiftState != nextShiftState ||
            keyboard.numpadMode != nextNumpadMode ||
            keyboard.returnActive != nextReturnActive

        keyboard.rows = nextRows
        keyboard.upperCaseLabels = false
        keyboard.zhMode = zh
        keyboard.shiftState = nextShiftState
        keyboard.numpadMode = nextNumpadMode
        keyboard.returnActive = nextReturnActive
        if (visualChanged) {
            keyboard.invalidate()
        }

        panelHost?.askSilanPanelIfCreated?.zhMode = zh

        val bar = bar ?: return
        bar.zhMode = zh
        val allowRime = !isPasswordField || inInstructionTyping
        val candidates = if (composing && allowRime && RimeEngine.ready) lastRimeCandidates else emptyArray()
        val preedit = if (composing && allowRime && RimeEngine.ready) lastRimePreedit else ""
        bar.show(candidates, preedit = preedit)
        bar.setOnboardingHint(if (showOnboardingHint) getString(R.string.idle_hint_open_settings) else null)
        bar.setStatus(if (RimeEngine.ready || !zh) "" else "正在准备词库…")
        perf.markCandidatesUpdated()
    }

    private companion object {
        const val PAGE_SIZE = 9 // matches menu/page_size in default.custom.yaml
    }
}
