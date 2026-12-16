package io.silan.ime.ai

import io.silan.ime.InputTypeMasks

/** Snapshot of the host editor's selection locked at the moment the user triggers a rewrite. */
data class SelectionSnapshot(
    val selStart: Int,
    val selEnd: Int,
    val selectedText: String,
)

/** Host editor text and clipboard operations abstracted so [RewriteController] stays JVM-unit-testable. */
interface RewriteEditorBridge {
    fun getSelectedText(): String?
    fun getTextBeforeCursor(maxChars: Int): String
    fun getTextAfterCursor(maxChars: Int): String
    fun replaceSelection(newText: String): Boolean
    fun insertAtCursor(text: String): Boolean
    fun undoReplacement(insertedText: String, originalText: String): Boolean
    fun copyToClipboard(text: String): Boolean
}

/** Main-thread and delayed timer abstraction for deterministic testing without sleeps. */
interface RewriteScheduler {
    fun postMain(action: () -> Unit)
    fun postDelayed(delayMs: Long, action: () -> Unit): Runnable
    fun cancel(token: Runnable)
}

/** State of the candidate bar when Rime is idle and rewrite UI is active. */
sealed interface RewriteBarState {
    data object Hidden : RewriteBarState

    data class Actions(
        val toneExpanded: Boolean = false,
        val activeAction: RewriteAction? = null,
        val activeTone: TonePreset? = null,
    ) : RewriteBarState

    data class SelectionTooLong(
        val maxChars: Int = EditorSensitivity.MAX_SELECTED_TEXT_CHARS,
    ) : RewriteBarState

    data class UndoAvailable(
        val actionLabel: String,
    ) : RewriteBarState

    data class Notice(
        val message: String,
    ) : RewriteBarState
}

/** State of the equal-height rewrite preview panel that replaces the keyboard surface. */
sealed interface RewritePanelState {
    data object Hidden : RewritePanelState

    data class Visible(
        val action: RewriteAction,
        val tonePreset: TonePreset?,
        val actionTitle: String,
        val originalText: String,
        val originalExcerpt: String,
        val originalCharCount: Int,
        val phase: Phase,
        val streamingText: String = "",
        val drafts: List<String> = emptyList(),
        val currentDraftIndex: Int = -1,
        val error: AiError? = null,
        val selectionChanged: Boolean = false,
        val copiedNotice: Boolean = false,
        val insertOnly: Boolean = false,
        val targetLanguage: String? = null,
    ) : RewritePanelState {
        enum class Phase {
            LOADING,
            STREAMING,
            READY,
            ERROR,
        }

        val currentDraft: String?
            get() = drafts.getOrNull(currentDraftIndex)

        val canReplace: Boolean
            get() = phase == Phase.READY && !currentDraft.isNullOrEmpty()

        val canRegenerate: Boolean
            get() = phase == Phase.READY && !currentDraft.isNullOrEmpty()

        val canSwitchVersion: Boolean
            get() = drafts.size > 1 && phase != Phase.LOADING && phase != Phase.STREAMING

        val canReturnToDraftFromError: Boolean
            get() = phase == Phase.ERROR && drafts.isNotEmpty()
    }
}

data class RewriteUiState(
    val bar: RewriteBarState = RewriteBarState.Hidden,
    val panel: RewritePanelState = RewritePanelState.Hidden,
)

/**
 * Orchestrates selection-based AI rewriting:
 * - Privacy & configuration gating (completely invisible when unconfigured or sensitive)
 * - Selection snapshot locking and live verification before replacement
 * - Safe degradation to "insert at cursor / copy" if host selection shifts mid-request
 * - Monotonic [requestSeq] out-of-order guard and immediate cancellation on close/switch/typing
 * - Up to [MAX_DRAFTS] cached variants for "换一个" with version navigation
 * - 15-second / pre-keystroke undo state machine
 */
class RewriteController(
    private val backendProvider: () -> AiBackend?,
    private val editorBridge: RewriteEditorBridge,
    private val scheduler: RewriteScheduler,
    private val metricsLogger: AiMetricsLogger = AiMetricsLogger.NOOP,
    private val onDraftAccepted: (action: RewriteAction, tone: TonePreset?, draft: String) -> Unit = { _, _, _ -> },
    private val appNameProvider: () -> String? = { null },
    private val onStateChanged: (RewriteUiState) -> Unit = {},
) {
    private data class UndoRecord(
        val originalText: String,
        val insertedText: String,
        val expectedCursorEnd: Int,
        val actionLabel: String,
    )

    var state: RewriteUiState = RewriteUiState()
        private set

    val isPanelVisible: Boolean
        get() = state.panel is RewritePanelState.Visible

    private var aiConfigured: Boolean = false
    private var currentSignal: EditorSignal? = null
    private var editorAllowed: Boolean = false

    private var latestSelection: SelectionSnapshot? = null
    private var activeSnapshot: SelectionSnapshot? = null
    private var activeCall: AiCallHandle? = null
    private var requestSeq: Long = 0L
    private var lastRequestPreviousDraft: String? = null

    private var undoRecord: UndoRecord? = null
    private var undoTimerToken: Runnable? = null

    private var restoredExpectedCursor: Int? = null
    private var noticeTimerToken: Runnable? = null
    private var copiedTimerToken: Runnable? = null

    /** Updates editor sensitivity & AI configuration state on `onStartInputView`. */
    fun onEditorChanged(signal: EditorSignal?, configured: Boolean) {
        cancelInFlightCall()
        cancelAllTimers()
        undoRecord = null
        restoredExpectedCursor = null
        latestSelection = null
        activeSnapshot = null
        lastRequestPreviousDraft = null

        aiConfigured = configured
        currentSignal = signal
        editorAllowed = configured && isRewriteAllowed(signal)

        emitState(RewriteUiState())
    }

    /** Called when `onUpdateSelection` reports a selection or cursor change in the host editor. */
    fun onSelectionChanged(selStart: Int, selEnd: Int, selectedText: String?) {
        val start = if (selStart >= 0 && selEnd >= 0) minOf(selStart, selEnd) else -1
        val end = if (selStart >= 0 && selEnd >= 0) maxOf(selStart, selEnd) else -1
        val hasSelection = selStart != selEnd && start >= 0 && end >= 0

        // 1. Keep panel open if active, but flag selection drift so we never overwrite wrong text.
        val currentPanel = state.panel
        if (currentPanel is RewritePanelState.Visible) {
            if (!currentPanel.insertOnly) {
                val snap = activeSnapshot
                if (snap != null) {
                    val matches = isSelectionMatchingSnapshot(start, end, hasSelection, selectedText, snap)
                    if (currentPanel.selectionChanged != !matches) {
                        emitState(state.copy(panel = currentPanel.copy(selectionChanged = !matches)))
                    }
                }
            }
            return
        }

        // 2. Preserve undo bar when host fires the async selection callback from our own commitText.
        val activeUndo = undoRecord
        if (activeUndo != null) {
            if (!hasSelection && activeUndo.expectedCursorEnd >= 0 && start == activeUndo.expectedCursorEnd) {
                return
            }
            clearUndoInternal()
        }

        // 3. Preserve brief "已恢复原文" notice across the selection callback from our own undo commit.
        val expectedRestored = restoredExpectedCursor
        if (expectedRestored != null) {
            if (!hasSelection && start == expectedRestored) {
                return
            }
            clearNoticeInternal()
        }

        if (!editorAllowed) {
            latestSelection = null
            if (state.bar != RewriteBarState.Hidden) {
                emitState(state.copy(bar = RewriteBarState.Hidden))
            }
            return
        }

        if (!hasSelection || selectedText == null) {
            latestSelection = null
            if (state.bar != RewriteBarState.Hidden) {
                emitState(state.copy(bar = RewriteBarState.Hidden))
            }
            return
        }

        val trimmed = selectedText.trim()
        if (trimmed.length < MIN_SELECTED_CHARS) {
            latestSelection = null
            if (state.bar != RewriteBarState.Hidden) {
                emitState(state.copy(bar = RewriteBarState.Hidden))
            }
            return
        }

        if (trimmed.length > EditorSensitivity.MAX_SELECTED_TEXT_CHARS) {
            latestSelection = null
            emitState(state.copy(bar = RewriteBarState.SelectionTooLong()))
            return
        }

        val newSnapshot = SelectionSnapshot(selStart = start, selEnd = end, selectedText = selectedText)
        val sameSelection = latestSelection == newSnapshot
        latestSelection = newSnapshot

        val prevBar = state.bar
        val keepToneExpanded = sameSelection && prevBar is RewriteBarState.Actions && prevBar.toneExpanded
        emitState(state.copy(bar = RewriteBarState.Actions(toneExpanded = keepToneExpanded)))
    }

    /** Expands or collapses the secondary tone preset chips inside the candidate bar. */
    fun setToneExpanded(expanded: Boolean) {
        val bar = state.bar as? RewriteBarState.Actions ?: return
        if (bar.toneExpanded == expanded) return
        emitState(state.copy(bar = bar.copy(toneExpanded = expanded)))
    }

    /** Starts a rewrite request for [action] (and optional [tonePreset]). */
    fun startRewrite(action: RewriteAction, tonePreset: TonePreset? = null) {
        if (!editorAllowed) return
        if (action == RewriteAction.TONE && tonePreset == null) {
            setToneExpanded(true)
            return
        }

        val snapshot = activeSnapshot ?: latestSelection ?: return
        val existingPanel = state.panel as? RewritePanelState.Visible
        val preserveSelectionChanged = existingPanel?.selectionChanged ?: false

        dispatchRewrite(
            snapshot = snapshot,
            action = action,
            tonePreset = tonePreset,
            previousDraft = null,
            existingDrafts = emptyList(),
            selectionChanged = preserveSelectionChanged,
            insertOnly = false,
            targetLanguage = null,
        )
    }

    /**
     * Starts an insert-only AI action (translate / summarize) on copied clipboard text, reusing
     * the rewrite streaming preview panel and error UI without touching host selection.
     */
    fun startClipboardAction(
        clipText: String,
        action: RewriteAction,
        targetLanguage: String? = null,
    ) {
        if (!editorAllowed) return
        if (!action.isClipboardAction) return
        val trimmed = clipText.trim()
        if (trimmed.isEmpty()) return

        val snapshot = SelectionSnapshot(
            selStart = -1,
            selEnd = -1,
            selectedText = trimmed.take(EditorSensitivity.MAX_CLIPBOARD_AI_CHARS),
        )
        dispatchRewrite(
            snapshot = snapshot,
            action = action,
            tonePreset = null,
            previousDraft = null,
            existingDrafts = emptyList(),
            selectionChanged = false,
            insertOnly = true,
            targetLanguage = targetLanguage,
        )
    }

    /** Requests an alternative phrasing ("换一个") while keeping up to [MAX_DRAFTS] previous variants. */
    fun regenerate() {
        if (!editorAllowed) return
        val panel = state.panel as? RewritePanelState.Visible ?: return
        val snapshot = activeSnapshot ?: return
        val currentDraft = panel.currentDraft ?: return

        dispatchRewrite(
            snapshot = snapshot,
            action = panel.action,
            tonePreset = panel.tonePreset,
            previousDraft = currentDraft,
            existingDrafts = panel.drafts,
            selectionChanged = panel.selectionChanged,
            insertOnly = panel.insertOnly,
            targetLanguage = panel.targetLanguage,
        )
    }

    /** Retries the failed request shown in the preview panel. */
    fun retry() {
        if (!editorAllowed) return
        val panel = state.panel as? RewritePanelState.Visible ?: return
        if (panel.phase != RewritePanelState.Visible.Phase.ERROR) return
        val snapshot = activeSnapshot ?: return

        dispatchRewrite(
            snapshot = snapshot,
            action = panel.action,
            tonePreset = panel.tonePreset,
            previousDraft = lastRequestPreviousDraft,
            existingDrafts = panel.drafts,
            selectionChanged = panel.selectionChanged,
            insertOnly = panel.insertOnly,
            targetLanguage = panel.targetLanguage,
        )
    }

    /** Navigates between cached rewrite variants (`delta = -1` or `+1`), or returns from error to last draft. */
    fun switchDraft(delta: Int) {
        val panel = state.panel as? RewritePanelState.Visible ?: return
        if (panel.drafts.isEmpty()) return
        if (panel.phase == RewritePanelState.Visible.Phase.LOADING ||
            panel.phase == RewritePanelState.Visible.Phase.STREAMING
        ) {
            return
        }

        val targetIndex = if (panel.phase == RewritePanelState.Visible.Phase.ERROR) {
            panel.currentDraftIndex.coerceIn(0, panel.drafts.lastIndex)
        } else {
            (panel.currentDraftIndex + delta).coerceIn(0, panel.drafts.lastIndex)
        }
        cancelCopiedTimer()
        emitState(
            state.copy(
                panel = panel.copy(
                    phase = RewritePanelState.Visible.Phase.READY,
                    currentDraftIndex = targetIndex,
                    streamingText = panel.drafts[targetIndex],
                    error = null,
                    copiedNotice = false,
                ),
            ),
        )
    }

    /**
     * Executes the primary button:
     * - When selection still matches [activeSnapshot], atomically replaces selection and starts 15s undo window.
     * - If selection changed since snapshot (checked live before writing), degrades safely without overwriting.
     * - When already degraded (`selectionChanged == true`), inserts at current cursor position.
     */
    fun applyPrimaryAction(): Boolean {
        val panel = state.panel as? RewritePanelState.Visible ?: return false
        if (!panel.canReplace) return false
        val draft = panel.currentDraft ?: return false
        val snapshot = activeSnapshot ?: return false

        if (!panel.insertOnly && !panel.selectionChanged) {
            val liveSelected = editorBridge.getSelectedText()
            if (liveSelected != snapshot.selectedText) {
                emitState(state.copy(panel = panel.copy(selectionChanged = true)))
                return false
            }
            if (!editorBridge.replaceSelection(draft)) {
                emitState(state.copy(panel = panel.copy(selectionChanged = true)))
                return false
            }

            logAccepted(panel, draft.length)
            onDraftAccepted(panel.action, panel.tonePreset, draft)
            cancelInFlightCall()
            cancelCopiedTimer()
            activeSnapshot = null
            latestSelection = null
            lastRequestPreviousDraft = null

            val expectedEnd = if (snapshot.selStart >= 0) snapshot.selStart + draft.length else -1
            val shortLabel = actionShortLabel(panel.action)
            activateUndo(
                UndoRecord(
                    originalText = snapshot.selectedText,
                    insertedText = draft,
                    expectedCursorEnd = expectedEnd,
                    actionLabel = shortLabel,
                ),
            )
            return true
        }

        // Insert-only (clipboard AI) or degraded selection-changed path.
        if (!editorBridge.insertAtCursor(draft)) {
            return false
        }
        logAccepted(panel, draft.length)
        onDraftAccepted(panel.action, panel.tonePreset, draft)
        cancelInFlightCall()
        cancelCopiedTimer()
        activeSnapshot = null
        latestSelection = null
        lastRequestPreviousDraft = null

        activateUndo(
            UndoRecord(
                originalText = "",
                insertedText = draft,
                expectedCursorEnd = -1,
                actionLabel = if (panel.insertOnly) actionShortLabel(panel.action) else "插入",
            ),
        )
        return true
    }

    /** Copies the current draft to the system clipboard and flashes an inline badge in the panel. */
    fun copyCurrentDraft(): Boolean {
        val panel = state.panel as? RewritePanelState.Visible ?: return false
        val draft = panel.currentDraft ?: return false
        if (!editorBridge.copyToClipboard(draft)) return false

        cancelCopiedTimer()
        emitState(state.copy(panel = panel.copy(copiedNotice = true)))
        copiedTimerToken = scheduler.postDelayed(COPIED_NOTICE_MS) {
            copiedTimerToken = null
            val latestPanel = state.panel as? RewritePanelState.Visible ?: return@postDelayed
            if (latestPanel.copiedNotice) {
                emitState(state.copy(panel = latestPanel.copy(copiedNotice = false)))
            }
        }
        return true
    }

    /** Cancels any active request and closes the preview panel. */
    fun cancelPanel() {
        val wasInsertOnly = (state.panel as? RewritePanelState.Visible)?.insertOnly == true
        cancelInFlightCall()
        cancelCopiedTimer()
        val snap = activeSnapshot
        activeSnapshot = null
        lastRequestPreviousDraft = null

        val liveSelected = if (!wasInsertOnly && editorAllowed) editorBridge.getSelectedText() else null
        val restoredBar = if (!wasInsertOnly && editorAllowed && snap != null && liveSelected == snap.selectedText) {
            latestSelection = snap
            RewriteBarState.Actions()
        } else {
            latestSelection = null
            RewriteBarState.Hidden
        }
        emitState(RewriteUiState(bar = restoredBar, panel = RewritePanelState.Hidden))
    }

    /** Reverts the last replacement if the text before cursor still matches what we inserted. */
    fun undoReplacement(): Boolean {
        val record = undoRecord ?: return false
        clearUndoInternal()

        val restored = editorBridge.undoReplacement(record.insertedText, record.originalText)
        if (restored) {
            val expectedCursor = if (record.expectedCursorEnd >= 0) {
                record.expectedCursorEnd - record.insertedText.length + record.originalText.length
            } else {
                null
            }
            showTemporaryNotice("已恢复原文", expectedCursor = expectedCursor)
            return true
        }
        showTemporaryNotice("原文位置已变，无法撤销")
        return false
    }

    /**
     * Synchronous 0ms cleanup invoked on any typing key, cursor scrub, or candidate pick.
     * Ensures typing latency is never impacted and undo expires before the next keystroke.
     */
    fun onUserTypingAction() {
        val hasWork = activeCall != null ||
            undoRecord != null ||
            restoredExpectedCursor != null ||
            state.bar != RewriteBarState.Hidden ||
            state.panel != RewritePanelState.Hidden
        if (!hasWork) return

        cancelInFlightCall()
        cancelAllTimers()
        undoRecord = null
        restoredExpectedCursor = null
        latestSelection = null
        activeSnapshot = null
        lastRequestPreviousDraft = null
        emitState(RewriteUiState())
    }

    /** Called on `onFinishInputView` / `onDestroy` to abort network calls and clear timers. */
    fun onInputViewFinished() {
        onUserTypingAction()
    }

    private fun dispatchRewrite(
        snapshot: SelectionSnapshot,
        action: RewriteAction,
        tonePreset: TonePreset?,
        previousDraft: String?,
        existingDrafts: List<String>,
        selectionChanged: Boolean,
        insertOnly: Boolean,
        targetLanguage: String?,
    ) {
        cancelInFlightCall()
        cancelAllTimers()
        undoRecord = null
        restoredExpectedCursor = null
        activeSnapshot = snapshot
        lastRequestPreviousDraft = previousDraft

        val seq = ++requestSeq
        val effectiveTone = if (action == RewriteAction.TONE) (tonePreset ?: TonePreset.POLITE) else null
        val title = formatActionTitle(action, effectiveTone)
        val excerpt = buildOriginalExcerpt(snapshot.selectedText)
        val charCount = snapshot.selectedText.trim().length

        val basePanel = RewritePanelState.Visible(
            action = action,
            tonePreset = effectiveTone,
            actionTitle = title,
            originalText = snapshot.selectedText,
            originalExcerpt = excerpt,
            originalCharCount = charCount,
            phase = RewritePanelState.Visible.Phase.LOADING,
            streamingText = "",
            drafts = existingDrafts,
            currentDraftIndex = existingDrafts.lastIndex,
            error = null,
            selectionChanged = selectionChanged,
            copiedNotice = false,
            insertOnly = insertOnly,
            targetLanguage = targetLanguage,
        )
        val activeBar = if (insertOnly) {
            RewriteBarState.Hidden
        } else {
            RewriteBarState.Actions(
                toneExpanded = action == RewriteAction.TONE,
                activeAction = action,
                activeTone = effectiveTone,
            )
        }

        val backend = backendProvider()
        if (backend == null) {
            emitState(
                RewriteUiState(
                    bar = activeBar,
                    panel = basePanel.copy(
                        phase = RewritePanelState.Visible.Phase.ERROR,
                        error = AiError.Unauthorized(),
                    ),
                ),
            )
            return
        }

        emitState(RewriteUiState(bar = activeBar, panel = basePanel))

        val before = editorBridge.getTextBeforeCursor(EditorSensitivity.REWRITE_BEFORE_MAX_CHARS)
        val after = editorBridge.getTextAfterCursor(EditorSensitivity.REWRITE_AFTER_MAX_CHARS)
        val scene = EditorSensitivity.resolveAppScene(currentSignal?.packageName)
        val request = AiTaskRequest.Rewrite(
            context = AiEditorContext(
                scene = scene,
                textBeforeCursor = before,
                textAfterCursor = after,
                localPackageHint = null,
                appName = appNameProvider(),
            ),
            clientRequestId = "rw-$seq",
            selectedText = snapshot.selectedText,
            action = action,
            tonePreset = effectiveTone,
            previousDraft = previousDraft,
            targetLanguage = targetLanguage,
        )

        val streamBuffer = StringBuilder()
        activeCall = backend.stream(
            request = request,
            listener = object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    if (textChunk.isEmpty()) return
                    scheduler.postMain {
                        if (seq != requestSeq) return@postMain
                        val cur = state.panel as? RewritePanelState.Visible ?: return@postMain
                        streamBuffer.append(textChunk)
                        emitState(
                            state.copy(
                                panel = cur.copy(
                                    phase = RewritePanelState.Visible.Phase.STREAMING,
                                    streamingText = streamBuffer.toString(),
                                    error = null,
                                ),
                            ),
                        )
                    }
                }

                override fun onComplete(result: AiCompletedResult) {
                    scheduler.postMain {
                        if (seq != requestSeq) return@postMain
                        activeCall = null
                        val cur = state.panel as? RewritePanelState.Visible ?: return@postMain
                        val raw = result.fullText.ifEmpty { streamBuffer.toString() }
                        val cleaned = AiOutputSanitizer.sanitize(raw, snapshot.selectedText)
                        if (cleaned.isBlank()) {
                            emitState(
                                state.copy(
                                    panel = cur.copy(
                                        phase = RewritePanelState.Visible.Phase.ERROR,
                                        error = AiError.Unknown("empty_output"),
                                    ),
                                ),
                            )
                            return@postMain
                        }
                        val nextDrafts = (cur.drafts + cleaned).takeLast(MAX_DRAFTS)
                        emitState(
                            state.copy(
                                panel = cur.copy(
                                    phase = RewritePanelState.Visible.Phase.READY,
                                    streamingText = cleaned,
                                    drafts = nextDrafts,
                                    currentDraftIndex = nextDrafts.lastIndex,
                                    error = null,
                                ),
                            ),
                        )
                    }
                }

                override fun onError(error: AiError) {
                    scheduler.postMain {
                        if (seq != requestSeq) return@postMain
                        activeCall = null
                        if (error is AiError.Cancelled) return@postMain
                        val cur = state.panel as? RewritePanelState.Visible ?: return@postMain
                        emitState(
                            state.copy(
                                panel = cur.copy(
                                    phase = RewritePanelState.Visible.Phase.ERROR,
                                    error = error,
                                ),
                            ),
                        )
                    }
                }
            },
        )
    }

    private fun activateUndo(record: UndoRecord) {
        clearUndoInternal()
        undoRecord = record
        emitState(
            RewriteUiState(
                bar = RewriteBarState.UndoAvailable(actionLabel = record.actionLabel),
                panel = RewritePanelState.Hidden,
            ),
        )
        undoTimerToken = scheduler.postDelayed(UNDO_TIMEOUT_MS) {
            undoTimerToken = null
            if (undoRecord === record) {
                undoRecord = null
                emitState(state.copy(bar = RewriteBarState.Hidden))
            }
        }
    }

    private fun showTemporaryNotice(message: String, expectedCursor: Int? = null) {
        clearNoticeInternal()
        restoredExpectedCursor = expectedCursor
        emitState(state.copy(bar = RewriteBarState.Notice(message), panel = RewritePanelState.Hidden))
        noticeTimerToken = scheduler.postDelayed(NOTICE_TIMEOUT_MS) {
            noticeTimerToken = null
            restoredExpectedCursor = null
            if (state.bar is RewriteBarState.Notice) {
                emitState(state.copy(bar = RewriteBarState.Hidden))
            }
        }
    }

    private fun clearUndoInternal() {
        undoRecord = null
        undoTimerToken?.let(scheduler::cancel)
        undoTimerToken = null
    }

    private fun clearNoticeInternal() {
        restoredExpectedCursor = null
        noticeTimerToken?.let(scheduler::cancel)
        noticeTimerToken = null
    }

    private fun cancelCopiedTimer() {
        copiedTimerToken?.let(scheduler::cancel)
        copiedTimerToken = null
    }

    private fun cancelAllTimers() {
        undoTimerToken?.let(scheduler::cancel)
        undoTimerToken = null
        noticeTimerToken?.let(scheduler::cancel)
        noticeTimerToken = null
        copiedTimerToken?.let(scheduler::cancel)
        copiedTimerToken = null
    }

    private fun cancelInFlightCall() {
        requestSeq++
        val call = activeCall
        activeCall = null
        call?.cancel()
    }

    private fun logAccepted(panel: RewritePanelState.Visible, outputChars: Int) {
        metricsLogger.log(
            AiMetricEvent(
                taskType = "rewrite",
                action = panel.action.metricTag,
                scene = EditorSensitivity.resolveAppScene(currentSignal?.packageName).metricTag,
                inputChars = panel.originalCharCount,
                outputChars = outputChars,
                accepted = true,
                hasKey = aiConfigured,
            ),
        )
    }

    private fun emitState(newState: RewriteUiState) {
        if (state == newState) return
        state = newState
        onStateChanged(newState)
    }

    companion object {
        const val MIN_SELECTED_CHARS = 2
        const val MAX_DRAFTS = 3
        const val UNDO_TIMEOUT_MS = 15_000L
        const val NOTICE_TIMEOUT_MS = 2_000L
        const val COPIED_NOTICE_MS = 2_000L
        const val ORIGINAL_EXCERPT_MAX_CHARS = 20

        /**
         * Selection rewrite is blocked whenever [EditorSensitivity.isAiBlocked] trips, and also on
         * pure numeric/phone/datetime inputs where prose rewriting makes no sense.
         */
        fun isRewriteAllowed(signal: EditorSignal?): Boolean {
            if (signal == null) return false
            if (EditorSensitivity.isAiBlocked(signal)) return false
            val inputClass = signal.inputType and InputTypeMasks.MASK_CLASS
            if (inputClass == InputTypeMasks.CLASS_NUMBER ||
                inputClass == InputTypeMasks.CLASS_PHONE ||
                inputClass == CLASS_DATETIME
            ) {
                return false
            }
            return true
        }

        private const val CLASS_DATETIME = 0x00000004

        internal fun isSelectionMatchingSnapshot(
            start: Int,
            end: Int,
            hasSelection: Boolean,
            selectedText: String?,
            snapshot: SelectionSnapshot,
        ): Boolean {
            if (!hasSelection || selectedText == null) return false
            if (selectedText != snapshot.selectedText) return false
            if (snapshot.selStart >= 0 && snapshot.selEnd >= 0) {
                return start == snapshot.selStart && end == snapshot.selEnd
            }
            return true
        }

        internal fun buildOriginalExcerpt(
            text: String,
            maxChars: Int = ORIGINAL_EXCERPT_MAX_CHARS,
        ): String {
            val singleLine = text.trim().replace(Regex("\\s+"), " ")
            return if (singleLine.length <= maxChars) singleLine else singleLine.take(maxChars) + "…"
        }

        internal fun formatActionTitle(action: RewriteAction, tonePreset: TonePreset?): String =
            when (action) {
                RewriteAction.POLISH -> "润色"
                RewriteAction.TRANSLATE -> "翻译"
                RewriteAction.SHORTEN -> "缩短"
                RewriteAction.TONE -> "换语气 · ${(tonePreset ?: TonePreset.POLITE).label}"
                RewriteAction.CLIPBOARD_TRANSLATE -> "翻译"
                RewriteAction.CLIPBOARD_SUMMARIZE -> "总结"
            }

        internal fun actionShortLabel(action: RewriteAction): String = action.label
    }
}
