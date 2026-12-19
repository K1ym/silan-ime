package io.silan.ime.ai

import io.silan.ime.voice.VoiceBarPresentation
import io.silan.ime.voice.VoiceListeningMode
import io.silan.ime.voice.VoicePhase
import io.silan.ime.voice.VoiceTarget
import io.silan.ime.voice.VoiceUiState
import kotlin.math.abs

/** Host editor state captured when the user opens the Ask Silan panel. */
enum class AskFieldMode {
    EMPTY,
    DRAFT,
    SELECTION,
}

/** Primary bottom-button backfill behavior derived from [AskFieldMode]. */
enum class AskBackfillMode(
    val buttonLabel: String,
    val undoActionLabel: String,
    val metricTag: String,
) {
    INSERT("放进输入框", "填入", "insert"),
    REPLACE_SELECTION("替换选中", "替换", "replace"),
    APPEND("追加到光标处", "追加", "append"),
}

/** Outcome of an explicit user-triggered clipboard read. */
sealed interface AskClipboardReadResult {
    data class Text(val text: String) : AskClipboardReadResult
    data object Expired : AskClipboardReadResult
    data object Empty : AskClipboardReadResult
}

/**
 * Clipboard boundary for Ask Silan:
 * - [hasRecentTextClip] inspects metadata only (MIME type + API 26+ timestamp + sensitivity flag)
 *   and must NEVER read clipboard text content.
 * - [readRecentTextClip] is called ONLY when the user explicitly taps the clipboard chip.
 */
interface AskSilanClipboardBridge {
    fun hasRecentTextClip(maxAgeMs: Long): Boolean
    fun readRecentTextClip(maxAgeMs: Long, maxChars: Int): AskClipboardReadResult
}

/** Host editor text and backfill operations abstracted so [AskSilanController] stays JVM-testable. */
interface AskSilanEditorBridge {
    fun getSelectedText(): String?
    fun getTextBeforeCursor(maxChars: Int): String
    fun getTextAfterCursor(maxChars: Int): String
    fun replaceSelection(newText: String): Boolean
    fun insertAtCursor(text: String): Boolean
    fun undoBackfill(insertedText: String, originalText: String): Boolean
}

/** Main-thread and delayed timer abstraction for deterministic testing without sleeps. */
interface AskSilanScheduler {
    fun postMain(action: () -> Unit)
    fun postDelayed(delayMs: Long, action: () -> Unit): Runnable
    fun cancel(token: Runnable)
}

/**
 * Internal text buffer used while the user types a custom Ask Silan instruction with the
 * keyboard and Rime IME, preventing any characters or composing spans from leaking to the host field.
 */
class InstructionBuffer {
    private val builder = StringBuilder()

    var cursor: Int = 0
        private set

    var composing: String = ""
        private set

    val text: String
        get() = builder.toString()

    val isBlank: Boolean
        get() = builder.isBlank() && composing.isBlank()

    fun commitText(chunk: String) {
        if (chunk.isEmpty()) return
        composing = ""
        val pos = cursor.coerceIn(0, builder.length)
        builder.insert(pos, chunk)
        cursor = pos + chunk.length
    }

    fun setComposing(preedit: String) {
        composing = preedit
    }

    fun deleteBackward(): Boolean {
        if (composing.isNotEmpty()) {
            composing = ""
            return true
        }
        val pos = cursor.coerceIn(0, builder.length)
        if (pos <= 0) return false
        val start = Character.offsetByCodePoints(builder, pos, -1)
        builder.delete(start, pos)
        cursor = start
        return true
    }

    fun moveCursor(delta: Int) {
        if (delta == 0 || builder.isEmpty()) return
        val step = if (delta > 0) 1 else -1
        var pos = cursor.coerceIn(0, builder.length)
        repeat(abs(delta)) {
            if (step < 0 && pos > 0) {
                pos = Character.offsetByCodePoints(builder, pos, -1)
            } else if (step > 0 && pos < builder.length) {
                pos = Character.offsetByCodePoints(builder, pos, 1)
            }
        }
        cursor = pos
    }

    fun clear() {
        builder.setLength(0)
        cursor = 0
        composing = ""
    }

    fun setText(value: String) {
        builder.setLength(0)
        builder.append(value)
        cursor = builder.length
        composing = ""
    }

    fun textBeforeCursor(): String = builder.substring(0, cursor.coerceIn(0, builder.length))

    fun textAfterCursor(): String = builder.substring(cursor.coerceIn(0, builder.length))

    override fun toString(): String =
        "InstructionBuffer(chars=${builder.length}, composingChars=${composing.length})"
}

/** State rendered in [io.silan.ime.CandidateBar] when Ask Silan owns the bar. */
sealed interface AskSilanBarState {
    data object Hidden : AskSilanBarState

    /** Short prompt shown when the user taps the Silan mark before configuring AI. */
    data object SetupPrompt : AskSilanBarState

    /** Top instruction editor bar shown above Rime candidates during custom instruction typing. */
    data class InstructionTyping(
        val textBeforeCursor: String,
        val composing: String,
        val textAfterCursor: String,
        val hasClipboard: Boolean,
        val placeholder: String = AskSilanController.INSTRUCTION_PLACEHOLDER,
    ) : AskSilanBarState {
        val isEmpty: Boolean
            get() = textBeforeCursor.isEmpty() && composing.isEmpty() && textAfterCursor.isEmpty()

        val canSubmit: Boolean
            get() = textBeforeCursor.isNotBlank() || composing.isNotBlank() || textAfterCursor.isNotBlank()
    }

    /** 15-second undo strip shown in CandidateBar right after a safe backfill. */
    data class UndoAvailable(
        val actionLabel: String,
    ) : AskSilanBarState

    /** Brief 2-second status notice (e.g. privacy block or undo result). */
    data class Notice(
        val message: String,
    ) : AskSilanBarState
}

/** Action triggered from an inline voice permission or model-download prompt in [AskSilanPanel]. */
enum class AskVoiceGuidanceAction {
    REQUEST_PERMISSION,
    CONFIRM_DOWNLOAD,
    CANCEL_DOWNLOAD,
}

/** Inline voice permission, model download, or status guidance rendered inside [AskSilanPanel]. */
data class AskVoiceGuidance(
    val message: String,
    val actionLabel: String? = null,
    val action: AskVoiceGuidanceAction? = null,
    val showDismiss: Boolean = false,
    val isError: Boolean = false,
    val downloadProgressFraction: Float? = null,
) {
    val isDownloading: Boolean
        get() = downloadProgressFraction != null
}

/** One bubble inside the multi-turn Ask Silan chat thread (toString omits user/assistant text). */
data class AskChatMessage(
    val id: Long,
    val role: AskChatRole,
    val text: String,
    val citations: List<String> = emptyList(),
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val error: AiError? = null,
    val quotedClipboardExcerpt: String? = null,
) {
    val isCompletedAssistant: Boolean
        get() = role == AskChatRole.ASSISTANT && !isStreaming && !isError && text.isNotBlank()

    override fun toString(): String =
        "AskChatMessage(id=$id, role=$role, chars=${text.length}, citations=${citations.size}, streaming=$isStreaming, error=$isError)"
}

/** State of the equal-height [AskSilanPanel] that replaces CandidateBar + KeyboardView. */
sealed interface AskSilanPanelState {
    data object Hidden : AskSilanPanelState

    data class Visible(
        val stage: Stage,
        val scene: AppScene,
        val fieldMode: AskFieldMode,
        val contextPreview: String,
        val clipboardAvailable: Boolean,
        val quotedClipboard: String? = null,
        val quotedClipboardExcerpt: String? = null,
        val clipboardNotice: String? = null,
        val instructionDraft: String = "",
        val activeInstruction: String = "",
        val quickCommands: List<String> = emptyList(),
        val streamingText: String = "",
        val drafts: List<String> = emptyList(),
        val currentDraftIndex: Int = -1,
        /** Reserved for M5 personal memory/calendar citations; always empty in M3. */
        val citations: List<String> = emptyList(),
        val backfillMode: AskBackfillMode = AskBackfillMode.INSERT,
        val selectionChanged: Boolean = false,
        val isMakingShorter: Boolean = false,
        val error: AiError? = null,
        val voiceMicVisible: Boolean = true,
        val voiceGuidance: AskVoiceGuidance? = null,
        val hearingText: String = "",
        val hearingRmsLevel: Float = 0f,
        val hearingCancelPending: Boolean = false,
        val hearingFlushing: Boolean = false,
        val hearingNearingMaxDuration: Boolean = false,
        val hearingZeroAudioWarning: Boolean = false,
        val hearingSilenceWarning: Boolean = false,
        val hearingMode: VoiceListeningMode = VoiceListeningMode.HOLDING,
        /** Multi-turn chat transcript persisted within the current editor session. */
        val messages: List<AskChatMessage> = emptyList(),
        /** Message id currently displaying a transient "已复制" badge. */
        val copiedMessageId: Long? = null,
    ) : AskSilanPanelState {
        enum class Stage {
            ASK_MENU,
            HEARING,
            LOADING,
            STREAMING,
            READY,
            ERROR,
        }

        val currentDraft: String?
            get() = drafts.getOrNull(currentDraftIndex)

        val hasConversation: Boolean
            get() = messages.isNotEmpty()

        val userTurnCount: Int
            get() = messages.count { it.role == AskChatRole.USER }

        val canBackfill: Boolean
            get() = stage == Stage.READY && !currentDraft.isNullOrEmpty()

        val canRefine: Boolean
            get() = stage == Stage.READY && !currentDraft.isNullOrEmpty()

        val canSwitchVersion: Boolean
            get() = drafts.size > 1 &&
                stage != Stage.LOADING &&
                stage != Stage.STREAMING &&
                stage != Stage.HEARING

        val canReturnToDraftFromError: Boolean
            get() = stage == Stage.ERROR && drafts.isNotEmpty()

        val primaryActionLabel: String
            get() = when {
                stage == Stage.ERROR -> "重试"
                backfillMode == AskBackfillMode.REPLACE_SELECTION && selectionChanged -> "插入光标处"
                else -> backfillMode.buttonLabel
            }

        override fun toString(): String =
            "AskSilanPanelState.Visible(stage=$stage, scene=$scene, fieldMode=$fieldMode, " +
                "hasClipboard=${quotedClipboard != null}, drafts=${drafts.size}, citations=${citations.size}, " +
                "messages=${messages.size}, backfillMode=$backfillMode, selectionChanged=$selectionChanged, " +
                "hearingChars=${hearingText.length}, hearingMode=$hearingMode, " +
                "hearingCancelPending=$hearingCancelPending, " +
                "hearingFlushing=$hearingFlushing, hasVoiceGuidance=${voiceGuidance != null})"
    }
}

data class AskSilanUiState(
    val bar: AskSilanBarState = AskSilanBarState.Hidden,
    val panel: AskSilanPanelState = AskSilanPanelState.Hidden,
)

/**
 * Orchestrates the Ask Silan ("叫 Silan") panel and custom instruction typing workflow:
 * - Respects [EditorSensitivity.isAiBlocked] (hard-blocked in password/incognito/sensitive fields)
 * - Routes Silan mark tap to a short setup prompt when AI is unconfigured, or Ask Silan panel when configured
 * - Never reads clipboard text unless the user explicitly taps the clipboard chip (and enforces 2-min freshness)
 * - Generates dynamic quick commands for empty field / existing draft / selection / quoted clipboard
 * - Routes custom instruction typing into [InstructionBuffer] so nothing leaks to the host InputConnection
 * - Streams drafts with reserved `citations` slot, supports "换个说法" (up to 3 variants) & "短一点"
 * - Safe backfill strategy (insert / replace selection / append) with live selection verification & 15s undo
 * - Cancels every in-flight network request on close, escape, editor switch, or input view finish
 */
class AskSilanController(
    private val backendProvider: () -> AiBackend?,
    private val editorBridge: AskSilanEditorBridge,
    private val clipboardBridge: AskSilanClipboardBridge,
    private val scheduler: AskSilanScheduler,
    private val metricsLogger: AiMetricsLogger = AiMetricsLogger.NOOP,
    private val onOpenSettings: () -> Unit = {},
    private val onCancelVoice: () -> Unit = {},
    private val onBackfillAccepted: (instruction: String, draft: String) -> Unit = { _, _ -> },
    private val appNameProvider: () -> String? = { null },
    private val onCopyText: (String) -> Boolean = { false },
    private val onStateChanged: (AskSilanUiState) -> Unit = {},
) {
    private data class ContextSnapshot(
        val scene: AppScene,
        val fieldMode: AskFieldMode,
        val backfillMode: AskBackfillMode,
        val textBeforeCursor: String,
        val textAfterCursor: String,
        val selection: SelectionSnapshot?,
    )

    private data class UndoRecord(
        val originalText: String,
        val insertedText: String,
        val expectedCursorEnd: Int,
        val actionLabel: String,
    )

    var state: AskSilanUiState = AskSilanUiState()
        private set

    val instructionBuffer: InstructionBuffer = InstructionBuffer()

    val isPanelVisible: Boolean
        get() = state.panel is AskSilanPanelState.Visible

    val isHearing: Boolean
        get() = (state.panel as? AskSilanPanelState.Visible)?.stage == AskSilanPanelState.Visible.Stage.HEARING

    val isInstructionTyping: Boolean
        get() = state.bar is AskSilanBarState.InstructionTyping

    val isActive: Boolean
        get() = state.panel != AskSilanPanelState.Hidden || state.bar != AskSilanBarState.Hidden

    val canSubmitInstruction: Boolean
        get() = isInstructionTyping && !instructionBuffer.isBlank

    private var aiConfigured: Boolean = false
    private var currentSignal: EditorSignal? = null
    private var editorBlocked: Boolean = true
    private var latestSelStart: Int = -1
    private var latestSelEnd: Int = -1
    private var lastVoiceUiState: VoiceUiState = VoiceUiState(micVisible = true)

    private var activeContext: ContextSnapshot? = null
    private var suspendedMenuPanel: AskSilanPanelState.Visible? = null
    private var stageBeforeHearing: AskSilanPanelState.Visible.Stage = AskSilanPanelState.Visible.Stage.ASK_MENU

    private var activeCall: AiCallHandle? = null
    private var requestSeq: Long = 0L
    private var lastRequestPreviousDraft: String? = null
    private var lastRequestMakeShorter: Boolean = false
    private var lastRequestWasRefinement: Boolean = false
    private var lastRequestHistory: List<AskChatTurn> = emptyList()
    private var preRefinementAssistant: AskChatMessage? = null
    private var draftCitationsHistory: List<List<String>> = emptyList()

    private val conversationMessages = mutableListOf<AskChatMessage>()
    private var nextMessageId: Long = 1L
    private var activeSessionIdentity: String? = null

    private var undoRecord: UndoRecord? = null
    private var undoTimerToken: Runnable? = null
    private var restoredExpectedCursor: Int? = null
    private var noticeTimerToken: Runnable? = null
    private var copyFeedbackTimerToken: Runnable? = null

    /** Updates editor sensitivity & configuration state on `onStartInputView`. */
    fun onEditorChanged(
        signal: EditorSignal?,
        configured: Boolean,
        initialSelStart: Int = -1,
        initialSelEnd: Int = -1,
    ) {
        cancelInFlightCall()
        cancelAllTimers()
        instructionBuffer.clear()
        activeContext = null
        suspendedMenuPanel = null
        stageBeforeHearing = AskSilanPanelState.Visible.Stage.ASK_MENU
        lastRequestPreviousDraft = null
        lastRequestMakeShorter = false
        lastRequestWasRefinement = false
        lastRequestHistory = emptyList()
        preRefinementAssistant = null
        draftCitationsHistory = emptyList()
        undoRecord = null
        restoredExpectedCursor = null

        aiConfigured = configured
        currentSignal = signal
        editorBlocked = signal == null || EditorSensitivity.isAiBlocked(signal)
        latestSelStart = initialSelStart
        latestSelEnd = initialSelEnd
        lastVoiceUiState = VoiceUiState(micVisible = !editorBlocked)

        val nextIdentity = if (editorBlocked || signal == null) {
            null
        } else {
            "${signal.packageName.orEmpty()}|${signal.inputType}"
        }
        if (nextIdentity == null || (activeSessionIdentity != null && activeSessionIdentity != nextIdentity)) {
            conversationMessages.clear()
        } else {
            stripUnfinishedTrailingTurn()
        }
        activeSessionIdentity = nextIdentity

        emitState(AskSilanUiState())
    }

    /**
     * Handles a tap on the Silan forget-me-not mark at the left of the candidate bar.
     * - When already open, closes cleanly.
     * - When AI isn't configured, opens a short setup prompt leading to SetupActivity.
     * - When the editor is sensitive (password/incognito/etc.), blocks AI without reading context or clipboard.
     * - Otherwise captures a safe context snapshot and opens the Ask Silan panel.
     */
    fun onMarkTapped(configuredNow: Boolean = aiConfigured) {
        aiConfigured = configuredNow

        if (isPanelVisible || isInstructionTyping) {
            closePanel()
            return
        }
        if (state.bar is AskSilanBarState.SetupPrompt) {
            dismissSetupPrompt()
            return
        }

        cancelInFlightCall()
        cancelAllTimers()
        undoRecord = null
        restoredExpectedCursor = null

        if (!aiConfigured) {
            emitState(AskSilanUiState(bar = AskSilanBarState.SetupPrompt, panel = AskSilanPanelState.Hidden))
            return
        }

        if (editorBlocked) {
            showTemporaryNotice("当前输入框已开启隐私保护")
            return
        }

        val snapshot = captureContextSnapshot()
        activeContext = snapshot
        suspendedMenuPanel = null
        instructionBuffer.clear()

        // Metadata-only check: never reads clipboard text content here.
        val hasClip = clipboardBridge.hasRecentTextClip(CLIPBOARD_MAX_AGE_MS)
        val preview = buildContextPreview(snapshot)
        val quickCommands = buildQuickCommands(snapshot.fieldMode, hasClipboard = false)

        val initialGuidance = mapVoiceGuidance(lastVoiceUiState.phase)?.takeIf { it.isDownloading }
        stripUnfinishedTrailingTurn()
        val persistedMessages = conversationMessages.toList()
        val lastAssistant = persistedMessages.lastOrNull { it.isCompletedAssistant }
        val lastUser = persistedMessages.lastOrNull { it.role == AskChatRole.USER }
        val openStage = if (lastAssistant != null) {
            AskSilanPanelState.Visible.Stage.READY
        } else {
            AskSilanPanelState.Visible.Stage.ASK_MENU
        }
        val restoredDrafts = lastAssistant?.let { listOf(it.text) }.orEmpty()
        draftCitationsHistory = lastAssistant?.let { listOf(it.citations) }.orEmpty()

        emitState(
            AskSilanUiState(
                bar = AskSilanBarState.Hidden,
                panel = AskSilanPanelState.Visible(
                    stage = openStage,
                    scene = snapshot.scene,
                    fieldMode = snapshot.fieldMode,
                    contextPreview = preview,
                    clipboardAvailable = hasClip,
                    quotedClipboard = null,
                    quotedClipboardExcerpt = null,
                    clipboardNotice = null,
                    instructionDraft = "",
                    activeInstruction = lastUser?.text.orEmpty(),
                    quickCommands = quickCommands,
                    streamingText = lastAssistant?.text.orEmpty(),
                    drafts = restoredDrafts,
                    currentDraftIndex = restoredDrafts.lastIndex,
                    citations = lastAssistant?.citations.orEmpty(),
                    backfillMode = snapshot.backfillMode,
                    voiceMicVisible = lastVoiceUiState.micVisible,
                    voiceGuidance = initialGuidance,
                    messages = persistedMessages,
                ),
            ),
        )
    }

    /** Clears conversation history and resets the panel to a fresh chat session. */
    fun startNewConversation() {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        val wasHearing = panel.stage == AskSilanPanelState.Visible.Stage.HEARING
        cancelInFlightCall()
        clearCopyFeedbackTimer()
        instructionBuffer.clear()
        suspendedMenuPanel = null
        conversationMessages.clear()
        lastRequestPreviousDraft = null
        lastRequestMakeShorter = false
        lastRequestWasRefinement = false
        lastRequestHistory = emptyList()
        preRefinementAssistant = null
        draftCitationsHistory = emptyList()

        emitState(
            AskSilanUiState(
                bar = AskSilanBarState.Hidden,
                panel = clearHearingFields(panel).copy(
                    stage = AskSilanPanelState.Visible.Stage.ASK_MENU,
                    quotedClipboard = null,
                    quotedClipboardExcerpt = null,
                    clipboardNotice = null,
                    instructionDraft = "",
                    activeInstruction = "",
                    quickCommands = buildQuickCommands(panel.fieldMode, hasClipboard = false),
                    streamingText = "",
                    drafts = emptyList(),
                    currentDraftIndex = -1,
                    citations = emptyList(),
                    isMakingShorter = false,
                    error = null,
                    messages = emptyList(),
                    copiedMessageId = null,
                ),
            ),
        )
        if (wasHearing) {
            onCancelVoice()
        }
    }

    /** Triggered when the user taps "去设置" on the unconfigured setup prompt. */
    fun openSetupFromPrompt() {
        if (state.bar !is AskSilanBarState.SetupPrompt) return
        emitState(AskSilanUiState())
        onOpenSettings()
    }

    /** Dismisses the unconfigured setup prompt strip. */
    fun dismissSetupPrompt() {
        if (state.bar !is AskSilanBarState.SetupPrompt) return
        emitState(AskSilanUiState())
    }

    /**
     * Explicit user tap on the optional clipboard chip.
     * This is the ONLY code path that reads clipboard text content.
     */
    fun toggleClipboardQuote(): Boolean {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return false
        if (panel.stage == AskSilanPanelState.Visible.Stage.HEARING ||
            panel.stage == AskSilanPanelState.Visible.Stage.LOADING ||
            panel.stage == AskSilanPanelState.Visible.Stage.STREAMING
        ) {
            return false
        }

        if (panel.quotedClipboard != null) {
            emitState(
                state.copy(
                    panel = panel.copy(
                        quotedClipboard = null,
                        quotedClipboardExcerpt = null,
                        clipboardNotice = null,
                        quickCommands = buildQuickCommands(panel.fieldMode, hasClipboard = false),
                    ),
                ),
            )
            return false
        }

        return when (val result = clipboardBridge.readRecentTextClip(CLIPBOARD_MAX_AGE_MS, EditorSensitivity.ASK_CLIPBOARD_MAX_CHARS)) {
            is AskClipboardReadResult.Text -> {
                val cleaned = result.text.trim().take(EditorSensitivity.ASK_CLIPBOARD_MAX_CHARS)
                if (cleaned.isEmpty()) {
                    emitState(
                        state.copy(
                            panel = panel.copy(
                                clipboardAvailable = false,
                                quotedClipboard = null,
                                quotedClipboardExcerpt = null,
                                clipboardNotice = "剪贴板中没有可用文本",
                            ),
                        ),
                    )
                    false
                } else {
                    emitState(
                        state.copy(
                            panel = panel.copy(
                                clipboardAvailable = true,
                                quotedClipboard = cleaned,
                                quotedClipboardExcerpt = buildExcerpt(cleaned, CLIPBOARD_EXCERPT_MAX_CHARS),
                                clipboardNotice = null,
                                quickCommands = buildQuickCommands(panel.fieldMode, hasClipboard = true),
                            ),
                        ),
                    )
                    true
                }
            }
            AskClipboardReadResult.Expired -> {
                emitState(
                    state.copy(
                        panel = panel.copy(
                            clipboardAvailable = false,
                            quotedClipboard = null,
                            quotedClipboardExcerpt = null,
                            clipboardNotice = "剪贴板已超过 2 分钟，未引用",
                        ),
                    ),
                )
                false
            }
            AskClipboardReadResult.Empty -> {
                emitState(
                    state.copy(
                        panel = panel.copy(
                            clipboardAvailable = false,
                            quotedClipboard = null,
                            quotedClipboardExcerpt = null,
                            clipboardNotice = "剪贴板中没有可用文本",
                        ),
                    ),
                )
                false
            }
        }
    }

    /** Enters custom instruction typing mode, routing keyboard + Rime input into [instructionBuffer]. */
    fun enterInstructionTyping() {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        if (panel.stage == AskSilanPanelState.Visible.Stage.HEARING) return
        cancelInFlightCall()
        val dismissVoicePrompt = panel.voiceGuidance != null && !panel.voiceGuidance.isDownloading

        val initialText = panel.instructionDraft
        val restoredStage = if (panel.messages.isNotEmpty() && panel.stage != AskSilanPanelState.Visible.Stage.ASK_MENU) {
            AskSilanPanelState.Visible.Stage.READY
        } else {
            AskSilanPanelState.Visible.Stage.ASK_MENU
        }
        suspendedMenuPanel = clearHearingFields(panel).copy(
            stage = restoredStage,
            instructionDraft = initialText,
            voiceGuidance = panel.voiceGuidance?.takeIf { it.isDownloading },
            error = null,
        )
        instructionBuffer.setText(initialText)
        emitInstructionTypingBar()
        if (dismissVoicePrompt) {
            onCancelVoice()
        }
    }

    /** Routes committed text (from keyboard or Rime candidate selection) into [instructionBuffer]. */
    fun commitInstructionText(chunk: String): Boolean {
        if (!isInstructionTyping) return false
        instructionBuffer.commitText(chunk)
        emitInstructionTypingBar()
        return true
    }

    /** Routes active Rime preedit composition into [instructionBuffer] without touching host IC. */
    fun setInstructionComposing(preedit: String): Boolean {
        if (!isInstructionTyping) return false
        instructionBuffer.setComposing(preedit)
        emitInstructionTypingBar()
        return true
    }

    /** Routes Backspace into [instructionBuffer] without sending KEYCODE_DEL to the host app. */
    fun deleteInstructionBackward(): Boolean {
        if (!isInstructionTyping) return false
        val deleted = instructionBuffer.deleteBackward()
        if (deleted) emitInstructionTypingBar()
        return deleted
    }

    /** Routes spacebar cursor scrubbing into [instructionBuffer] without sending DPAD events to host. */
    fun moveInstructionCursor(delta: Int): Boolean {
        if (!isInstructionTyping) return false
        instructionBuffer.moveCursor(delta)
        emitInstructionTypingBar()
        return true
    }

    /** Clears [instructionBuffer] on delete swipe-left-up without touching host IC. */
    fun clearInstruction(): Boolean {
        if (!isInstructionTyping) return false
        instructionBuffer.clear()
        emitInstructionTypingBar()
        return true
    }

    /**
     * Exits custom instruction typing mode.
     * When [returnToMenu] is true, returns to [AskSilanPanelState.Visible.Stage.ASK_MENU] keeping the
     * typed draft; otherwise closes Ask Silan completely and restores host keyboard routing.
     */
    fun exitInstructionTyping(returnToMenu: Boolean = true) {
        if (!isInstructionTyping) return
        instructionBuffer.setComposing("")
        val menu = suspendedMenuPanel
        if (returnToMenu && menu != null) {
            val savedDraft = instructionBuffer.text
            suspendedMenuPanel = null
            val targetStage = if (menu.messages.isNotEmpty() && menu.stage == AskSilanPanelState.Visible.Stage.READY) {
                AskSilanPanelState.Visible.Stage.READY
            } else {
                AskSilanPanelState.Visible.Stage.ASK_MENU
            }
            emitState(
                AskSilanUiState(
                    bar = AskSilanBarState.Hidden,
                    panel = menu.copy(
                        stage = targetStage,
                        instructionDraft = savedDraft,
                    ),
                ),
            )
        } else {
            closePanel()
        }
    }

    /** Submits the text in [instructionBuffer] (triggered by the main 「生成」 action key). */
    fun submitInstruction(): Boolean {
        if (!isInstructionTyping) return false
        val menu = suspendedMenuPanel ?: return false
        val instruction = instructionBuffer.text.trim()
        if (instruction.isEmpty()) return false

        suspendedMenuPanel = null
        instructionBuffer.clear()
        dispatchAsk(
            basePanel = menu.copy(instructionDraft = ""),
            instruction = instruction,
            previousDraft = null,
            makeShorter = false,
            existingDrafts = emptyList(),
            isRefinement = false,
            isRetry = false,
        )
        return true
    }

    /** Runs one of the dynamic quick commands directly from the panel. */
    fun selectQuickCommand(command: String) {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        if (panel.stage == AskSilanPanelState.Visible.Stage.HEARING) return
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return
        val dismissVoicePrompt = panel.voiceGuidance != null && !panel.voiceGuidance.isDownloading
        dispatchAsk(
            basePanel = clearHearingFields(panel).copy(
                instructionDraft = "",
                voiceGuidance = panel.voiceGuidance?.takeIf { it.isDownloading },
            ),
            instruction = trimmed,
            previousDraft = null,
            makeShorter = false,
            existingDrafts = emptyList(),
            isRefinement = false,
            isRetry = false,
        )
        if (dismissVoicePrompt) {
            onCancelVoice()
        }
    }

    /**
     * Synchronizes [VoiceUiState] from [io.silan.ime.voice.VoiceController] into the Ask Silan
     * panel: drives [AskSilanPanelState.Visible.Stage.HEARING] for `ASK_PANEL` capture/cancel/flush
     * and maps permission/model-download/notice phases into inline panel guidance.
     */
    fun onVoiceUiStateChanged(voiceState: VoiceUiState) {
        lastVoiceUiState = voiceState
        suspendedMenuPanel = suspendedMenuPanel?.copy(
            voiceMicVisible = voiceState.micVisible,
            voiceGuidance = mapVoiceGuidance(voiceState.phase)?.takeIf { it.isDownloading },
        )

        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        val canAcceptHearing = panel.stage == AskSilanPanelState.Visible.Stage.ASK_MENU ||
            panel.stage == AskSilanPanelState.Visible.Stage.HEARING ||
            panel.stage == AskSilanPanelState.Visible.Stage.READY ||
            panel.stage == AskSilanPanelState.Visible.Stage.ERROR
        when (val phase = voiceState.phase) {
            is VoicePhase.Listening -> {
                if (phase.target != VoiceTarget.ASK_PANEL) return
                if (!canAcceptHearing) return
                if (panel.stage != AskSilanPanelState.Visible.Stage.HEARING) {
                    stageBeforeHearing = panel.stage
                }
                emitState(
                    state.copy(
                        panel = panel.copy(
                            stage = AskSilanPanelState.Visible.Stage.HEARING,
                            voiceMicVisible = voiceState.micVisible,
                            voiceGuidance = null,
                            clipboardNotice = null,
                            hearingText = phase.partialText,
                            hearingRmsLevel = phase.rmsLevel,
                            hearingCancelPending = false,
                            hearingFlushing = false,
                            hearingNearingMaxDuration = phase.nearingMaxDuration,
                            hearingZeroAudioWarning = phase.zeroAudioWarning,
                            hearingSilenceWarning = phase.silenceWarning,
                            hearingMode = phase.mode,
                        ),
                    ),
                )
            }
            is VoicePhase.CancelPending -> {
                if (phase.target != VoiceTarget.ASK_PANEL) return
                if (!canAcceptHearing) return
                if (panel.stage != AskSilanPanelState.Visible.Stage.HEARING) {
                    stageBeforeHearing = panel.stage
                }
                emitState(
                    state.copy(
                        panel = panel.copy(
                            stage = AskSilanPanelState.Visible.Stage.HEARING,
                            voiceMicVisible = voiceState.micVisible,
                            voiceGuidance = null,
                            hearingText = phase.partialText,
                            hearingRmsLevel = 0f,
                            hearingCancelPending = true,
                            hearingFlushing = false,
                        ),
                    ),
                )
            }
            is VoicePhase.Flushing -> {
                if (phase.target != VoiceTarget.ASK_PANEL) return
                if (!canAcceptHearing) return
                if (panel.stage != AskSilanPanelState.Visible.Stage.HEARING) {
                    stageBeforeHearing = panel.stage
                }
                emitState(
                    state.copy(
                        panel = panel.copy(
                            stage = AskSilanPanelState.Visible.Stage.HEARING,
                            voiceMicVisible = voiceState.micVisible,
                            voiceGuidance = null,
                            hearingText = phase.partialText,
                            hearingRmsLevel = 0f,
                            hearingCancelPending = false,
                            hearingFlushing = true,
                        ),
                    ),
                )
            }
            is VoicePhase.PermissionRequired,
            is VoicePhase.ModelDownloadConfirm,
            is VoicePhase.ModelDownloading,
            is VoicePhase.Notice,
            -> {
                val guidance = mapVoiceGuidance(phase)
                val base = if (panel.stage == AskSilanPanelState.Visible.Stage.HEARING) {
                    clearHearingFields(panel).copy(stage = resolveStageAfterHearing(panel))
                } else {
                    panel
                }
                emitState(
                    state.copy(
                        panel = base.copy(
                            voiceMicVisible = voiceState.micVisible,
                            voiceGuidance = guidance,
                            clipboardNotice = if (guidance != null) null else base.clipboardNotice,
                        ),
                    ),
                )
            }
            VoicePhase.Idle,
            is VoicePhase.Polishing,
            is VoicePhase.TidiedToggle,
            is VoicePhase.RawCommittedUndo,
            -> {
                val base = if (panel.stage == AskSilanPanelState.Visible.Stage.HEARING) {
                    clearHearingFields(panel).copy(stage = resolveStageAfterHearing(panel))
                } else {
                    panel
                }
                emitState(
                    state.copy(
                        panel = base.copy(
                            voiceMicVisible = voiceState.micVisible,
                            voiceGuidance = null,
                        ),
                    ),
                )
            }
        }
    }

    /**
     * Submits a raw spoken instruction captured via the panel's `pmic` button.
     * Skips cloud speech polishing and dispatches draft generation directly (Section 5.6).
     * Blank transcripts never trigger generation and cleanly return to the previous stage.
     */
    fun submitVoiceInstruction(rawInstruction: String): Boolean {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return false
        if (panel.stage == AskSilanPanelState.Visible.Stage.LOADING ||
            panel.stage == AskSilanPanelState.Visible.Stage.STREAMING
        ) {
            return false
        }
        val trimmed = rawInstruction.trim()
        if (trimmed.isEmpty()) {
            if (panel.stage == AskSilanPanelState.Visible.Stage.HEARING) {
                emitState(
                    state.copy(
                        panel = clearHearingFields(panel).copy(
                            stage = resolveStageAfterHearing(panel),
                        ),
                    ),
                )
            }
            return false
        }
        dispatchAsk(
            basePanel = clearHearingFields(panel).copy(
                instructionDraft = "",
                voiceGuidance = null,
            ),
            instruction = trimmed,
            previousDraft = null,
            makeShorter = false,
            existingDrafts = emptyList(),
            isRefinement = false,
            isRetry = false,
        )
        return true
    }

    /** Returns from draft/error view to [AskSilanPanelState.Visible.Stage.ASK_MENU], cancelling any active stream. */
    fun returnToMenu() {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        val wasHearing = panel.stage == AskSilanPanelState.Visible.Stage.HEARING
        cancelInFlightCall()
        stripUnfinishedTrailingTurn()
        emitState(
            AskSilanUiState(
                bar = AskSilanBarState.Hidden,
                panel = clearHearingFields(panel).copy(
                    stage = AskSilanPanelState.Visible.Stage.ASK_MENU,
                    streamingText = "",
                    error = null,
                    isMakingShorter = false,
                    messages = conversationMessages.toList(),
                ),
            ),
        )
        if (wasHearing) {
            onCancelVoice()
        }
    }

    /** Requests an alternative phrasing ("换个说法"), retaining up to [MAX_DRAFTS] variants. */
    fun regenerateAlternative() {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        val current = panel.currentDraft ?: return
        if (!panel.canRefine) return
        dispatchAsk(
            basePanel = panel,
            instruction = panel.activeInstruction,
            previousDraft = current,
            makeShorter = false,
            existingDrafts = panel.drafts,
            isRefinement = true,
            isRetry = false,
        )
    }

    /** Requests a shorter draft ("短一点"), retaining up to [MAX_DRAFTS] variants. */
    fun makeShorter() {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        val current = panel.currentDraft ?: return
        if (!panel.canRefine) return
        dispatchAsk(
            basePanel = panel,
            instruction = panel.activeInstruction,
            previousDraft = current,
            makeShorter = true,
            existingDrafts = panel.drafts,
            isRefinement = true,
            isRetry = false,
        )
    }

    /** Retries the last failed Ask Silan request. */
    fun retry() {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        if (panel.stage != AskSilanPanelState.Visible.Stage.ERROR) return
        val instruction = panel.activeInstruction.ifBlank { return }
        dispatchAsk(
            basePanel = panel,
            instruction = instruction,
            previousDraft = lastRequestPreviousDraft,
            makeShorter = lastRequestMakeShorter,
            existingDrafts = panel.drafts,
            isRefinement = lastRequestWasRefinement,
            isRetry = true,
        )
    }

    /** Navigates cached drafts (`delta = -1` / `+1`), or recovers the last draft from an error state. */
    fun switchDraft(delta: Int) {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return
        if (panel.drafts.isEmpty()) return
        if (panel.stage == AskSilanPanelState.Visible.Stage.LOADING ||
            panel.stage == AskSilanPanelState.Visible.Stage.STREAMING
        ) {
            return
        }
        val targetIndex = if (panel.stage == AskSilanPanelState.Visible.Stage.ERROR) {
            panel.currentDraftIndex.coerceIn(0, panel.drafts.lastIndex)
        } else {
            (panel.currentDraftIndex + delta).coerceIn(0, panel.drafts.lastIndex)
        }
        val chosenText = panel.drafts[targetIndex]
        val chosenCitations = draftCitationsHistory.getOrNull(targetIndex).orEmpty()
        updateTrailingAssistantMessage(
            text = chosenText,
            citations = chosenCitations,
            isStreaming = false,
            isError = false,
            error = null,
        )
        emitState(
            state.copy(
                panel = panel.copy(
                    stage = AskSilanPanelState.Visible.Stage.READY,
                    currentDraftIndex = targetIndex,
                    streamingText = chosenText,
                    citations = chosenCitations,
                    error = null,
                    isMakingShorter = false,
                    messages = conversationMessages.toList(),
                ),
            ),
        )
    }

    /**
     * Copies a completed assistant reply to the clipboard and briefly displays an inline badge
     * without closing the chat panel.
     */
    fun copyMessage(messageId: Long): Boolean {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return false
        val msg = panel.messages.firstOrNull { it.id == messageId && it.isCompletedAssistant }
            ?: return false
        if (!onCopyText(msg.text)) return false
        clearCopyFeedbackTimer()
        emitState(state.copy(panel = panel.copy(copiedMessageId = messageId)))
        copyFeedbackTimerToken = scheduler.postDelayed(COPY_FEEDBACK_TIMEOUT_MS) {
            copyFeedbackTimerToken = null
            val cur = state.panel as? AskSilanPanelState.Visible ?: return@postDelayed
            if (cur.copiedMessageId == messageId) {
                emitState(state.copy(panel = cur.copy(copiedMessageId = null)))
            }
        }
        return true
    }

    /**
     * Executes safe backfill according to the host field state:
     * - [AskBackfillMode.INSERT]: commits into empty field + 15s undo strip.
     * - [AskBackfillMode.REPLACE_SELECTION]: verifies live selection still matches the locked snapshot
     *   before replacing; if drifted, refuses overwrite and switches to safe cursor insert.
     * - [AskBackfillMode.APPEND]: inserts at cursor without overwriting existing draft + 15s undo strip.
     *
     * When [messageId] is provided, backfills that specific assistant turn from the chat history;
     * when null, backfills the active/latest draft.
     */
    fun applyBackfill(messageId: Long? = null): Boolean {
        val panel = state.panel as? AskSilanPanelState.Visible ?: return false
        val draft = if (messageId != null) {
            if (panel.stage == AskSilanPanelState.Visible.Stage.LOADING ||
                panel.stage == AskSilanPanelState.Visible.Stage.STREAMING ||
                panel.stage == AskSilanPanelState.Visible.Stage.HEARING
            ) {
                return false
            }
            panel.messages.firstOrNull { it.id == messageId && it.isCompletedAssistant }?.text
                ?: return false
        } else {
            if (!panel.canBackfill) return false
            panel.currentDraft ?: return false
        }
        val context = activeContext ?: return false

        if (panel.backfillMode == AskBackfillMode.REPLACE_SELECTION && !panel.selectionChanged) {
            val lockedSelection = context.selection
            val liveSelected = editorBridge.getSelectedText()
            if (lockedSelection == null || liveSelected != lockedSelection.selectedText) {
                emitState(state.copy(panel = panel.copy(selectionChanged = true)))
                return false
            }
            if (!editorBridge.replaceSelection(draft)) {
                emitState(state.copy(panel = panel.copy(selectionChanged = true)))
                return false
            }
            logAccepted(panel, AskBackfillMode.REPLACE_SELECTION, draft.length)
            onBackfillAccepted(panel.activeInstruction, draft)
            clearSessionAfterBackfill()
            val expectedEnd = if (lockedSelection.selStart >= 0) lockedSelection.selStart + draft.length else -1
            activateUndo(
                UndoRecord(
                    originalText = lockedSelection.selectedText,
                    insertedText = draft,
                    expectedCursorEnd = expectedEnd,
                    actionLabel = "叫 Silan · ${AskBackfillMode.REPLACE_SELECTION.undoActionLabel}",
                ),
            )
            return true
        }

        if (!editorBridge.insertAtCursor(draft)) {
            return false
        }
        val effectiveMode = if (panel.backfillMode == AskBackfillMode.REPLACE_SELECTION) {
            AskBackfillMode.APPEND
        } else {
            panel.backfillMode
        }
        logAccepted(panel, effectiveMode, draft.length)
        onBackfillAccepted(panel.activeInstruction, draft)
        clearSessionAfterBackfill()
        val expectedEnd = if (latestSelStart >= 0 && latestSelStart == latestSelEnd) {
            latestSelStart + draft.length
        } else {
            -1
        }
        activateUndo(
            UndoRecord(
                originalText = "",
                insertedText = draft,
                expectedCursorEnd = expectedEnd,
                actionLabel = "叫 Silan · ${effectiveMode.undoActionLabel}",
            ),
        )
        return true
    }

    /** Reverts the last Ask Silan backfill if text before cursor still matches what we inserted. */
    fun undoBackfill(): Boolean {
        val record = undoRecord ?: return false
        clearUndoInternal()

        val restored = editorBridge.undoBackfill(record.insertedText, record.originalText)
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

    /** Tracks host selection/cursor updates to detect selection drift or preserve undo/notice bars. */
    fun onSelectionChanged(selStart: Int, selEnd: Int, selectedText: String?) {
        val start = if (selStart >= 0 && selEnd >= 0) minOf(selStart, selEnd) else -1
        val end = if (selStart >= 0 && selEnd >= 0) maxOf(selStart, selEnd) else -1
        val hasSelection = selStart != selEnd && start >= 0 && end >= 0
        latestSelStart = start
        latestSelEnd = end

        val lockedSelection = activeContext?.selection
        if (lockedSelection != null && (isPanelVisible || isInstructionTyping)) {
            val matches = RewriteController.isSelectionMatchingSnapshot(
                start = start,
                end = end,
                hasSelection = hasSelection,
                selectedText = selectedText,
                snapshot = lockedSelection,
            )
            val panel = state.panel as? AskSilanPanelState.Visible
            if (panel != null && panel.selectionChanged != !matches) {
                emitState(state.copy(panel = panel.copy(selectionChanged = !matches)))
            }
            val suspended = suspendedMenuPanel
            if (suspended != null && suspended.selectionChanged != !matches) {
                suspendedMenuPanel = suspended.copy(selectionChanged = !matches)
            }
            return
        }

        val activeUndo = undoRecord
        if (activeUndo != null) {
            if (!hasSelection && activeUndo.expectedCursorEnd >= 0 && start == activeUndo.expectedCursorEnd) {
                return
            }
            clearUndoInternal()
            if (state.bar is AskSilanBarState.UndoAvailable) {
                emitState(state.copy(bar = AskSilanBarState.Hidden))
            }
            return
        }

        val expectedRestored = restoredExpectedCursor
        if (expectedRestored != null) {
            if (!hasSelection && start == expectedRestored) {
                return
            }
            clearNoticeInternal()
            if (state.bar is AskSilanBarState.Notice) {
                emitState(state.copy(bar = AskSilanBarState.Hidden))
            }
        }
    }

    /** Closes the Ask Silan panel or instruction typing mode and cancels any in-flight request or voice capture. */
    fun closePanel() {
        val panel = state.panel as? AskSilanPanelState.Visible
        val shouldCancelVoice = panel != null && (
            panel.stage == AskSilanPanelState.Visible.Stage.HEARING ||
                (panel.voiceGuidance != null && !panel.voiceGuidance.isDownloading) ||
                lastVoiceUiState.isCapturingOrFlushing
            )
        cancelInFlightCall()
        cancelAllTimers()
        stripUnfinishedTrailingTurn()
        instructionBuffer.clear()
        activeContext = null
        suspendedMenuPanel = null
        stageBeforeHearing = AskSilanPanelState.Visible.Stage.ASK_MENU
        lastRequestPreviousDraft = null
        lastRequestMakeShorter = false
        lastRequestWasRefinement = false
        lastRequestHistory = emptyList()
        preRefinementAssistant = null
        draftCitationsHistory = emptyList()
        undoRecord = null
        restoredExpectedCursor = null
        emitState(AskSilanUiState())
        if (shouldCancelVoice) {
            onCancelVoice()
        }
    }

    /**
     * Synchronous 0ms cleanup invoked on normal host typing (when NOT in instruction typing mode).
     * Clears setup prompt, undo strip, or temporary notices without blocking keystrokes.
     */
    fun onHostTypingAction() {
        if (isInstructionTyping) return
        val hasWork = activeCall != null ||
            undoRecord != null ||
            restoredExpectedCursor != null ||
            state.bar != AskSilanBarState.Hidden ||
            state.panel != AskSilanPanelState.Hidden
        if (!hasWork) return
        closePanel()
    }

    /** Called on `onFinishInputView` / `onDestroy` to abort every network call and reset state. */
    fun onInputViewFinished() {
        closePanel()
    }

    private fun dispatchAsk(
        basePanel: AskSilanPanelState.Visible,
        instruction: String,
        previousDraft: String?,
        makeShorter: Boolean,
        existingDrafts: List<String>,
        isRefinement: Boolean,
        isRetry: Boolean,
    ) {
        val context = activeContext ?: return
        cancelInFlightCall()
        cancelAllTimers()
        undoRecord = null
        restoredExpectedCursor = null
        lastRequestPreviousDraft = previousDraft
        lastRequestMakeShorter = makeShorter
        lastRequestWasRefinement = isRefinement
        if (existingDrafts.isEmpty()) {
            draftCitationsHistory = emptyList()
        }

        val historyForRequest: List<AskChatTurn> = when {
            isRetry -> {
                // Replace the failed trailing assistant bubble in-place and reuse its exact history.
                if (conversationMessages.lastOrNull()?.role == AskChatRole.ASSISTANT) {
                    val failed = conversationMessages.last()
                    conversationMessages[conversationMessages.lastIndex] = failed.copy(
                        text = "",
                        citations = emptyList(),
                        isStreaming = true,
                        isError = false,
                        error = null,
                    )
                } else {
                    conversationMessages.add(
                        AskChatMessage(
                            id = nextMessageId++,
                            role = AskChatRole.ASSISTANT,
                            text = "",
                            isStreaming = true,
                        ),
                    )
                }
                lastRequestHistory
            }
            isRefinement -> {
                // Keep prior completed turns (excluding the latest user+assistant pair being refined).
                val priorCount = (conversationMessages.size - 2).coerceAtLeast(0)
                val history = extractCompletedHistory(conversationMessages.take(priorCount))
                if (conversationMessages.lastOrNull()?.role == AskChatRole.ASSISTANT) {
                    val prevMsg = conversationMessages.last()
                    if (prevMsg.isCompletedAssistant) {
                        preRefinementAssistant = prevMsg
                    }
                    conversationMessages[conversationMessages.lastIndex] = prevMsg.copy(
                        text = "",
                        citations = emptyList(),
                        isStreaming = true,
                        isError = false,
                        error = null,
                    )
                } else {
                    preRefinementAssistant = null
                    conversationMessages.add(
                        AskChatMessage(
                            id = nextMessageId++,
                            role = AskChatRole.ASSISTANT,
                            text = "",
                            isStreaming = true,
                        ),
                    )
                }
                history
            }
            else -> {
                preRefinementAssistant = null
                stripUnfinishedTrailingTurn()
                val history = extractCompletedHistory(conversationMessages)
                conversationMessages.add(
                    AskChatMessage(
                        id = nextMessageId++,
                        role = AskChatRole.USER,
                        text = instruction,
                        quotedClipboardExcerpt = basePanel.quotedClipboardExcerpt,
                    ),
                )
                conversationMessages.add(
                    AskChatMessage(
                        id = nextMessageId++,
                        role = AskChatRole.ASSISTANT,
                        text = "",
                        isStreaming = true,
                    ),
                )
                while (conversationMessages.size > MAX_STORED_MESSAGES) {
                    conversationMessages.removeAt(0)
                }
                history
            }
        }
        lastRequestHistory = historyForRequest

        val seq = ++requestSeq
        val loadingPanel = basePanel.copy(
            stage = AskSilanPanelState.Visible.Stage.LOADING,
            activeInstruction = instruction,
            streamingText = "",
            drafts = existingDrafts,
            currentDraftIndex = existingDrafts.lastIndex,
            citations = emptyList(),
            isMakingShorter = makeShorter,
            error = null,
            clipboardNotice = null,
            copiedMessageId = null,
            messages = conversationMessages.toList(),
        )

        val backend = backendProvider()
        if (backend == null) {
            val authErr = AiError.Unauthorized()
            updateTrailingAssistantMessage(
                text = "",
                citations = emptyList(),
                isStreaming = false,
                isError = true,
                error = authErr,
            )
            emitState(
                AskSilanUiState(
                    bar = AskSilanBarState.Hidden,
                    panel = loadingPanel.copy(
                        stage = AskSilanPanelState.Visible.Stage.ERROR,
                        error = authErr,
                        messages = conversationMessages.toList(),
                    ),
                ),
            )
            return
        }

        emitState(AskSilanUiState(bar = AskSilanBarState.Hidden, panel = loadingPanel))

        val request = AiTaskRequest.AskSilan(
            context = AiEditorContext(
                scene = context.scene,
                textBeforeCursor = context.textBeforeCursor,
                textAfterCursor = context.textAfterCursor,
                localPackageHint = null,
                appName = appNameProvider(),
            ),
            clientRequestId = "ask-$seq",
            instruction = instruction,
            selectedText = context.selection?.selectedText,
            // Strict privacy guarantee: quotedClipboard is null unless the user explicitly tapped the chip.
            quotedClipboard = basePanel.quotedClipboard,
            previousDraft = previousDraft,
            makeShorter = makeShorter,
            conversationHistory = historyForRequest,
        )

        val streamBuffer = StringBuilder()
        activeCall = backend.stream(
            request = request,
            listener = object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    if (textChunk.isEmpty()) return
                    scheduler.postMain {
                        if (seq != requestSeq) return@postMain
                        val cur = state.panel as? AskSilanPanelState.Visible ?: return@postMain
                        streamBuffer.append(textChunk)
                        val live = streamBuffer.toString()
                        updateTrailingAssistantMessage(
                            text = live,
                            citations = emptyList(),
                            isStreaming = true,
                            isError = false,
                            error = null,
                        )
                        emitState(
                            state.copy(
                                panel = cur.copy(
                                    stage = AskSilanPanelState.Visible.Stage.STREAMING,
                                    streamingText = live,
                                    error = null,
                                    messages = conversationMessages.toList(),
                                ),
                            ),
                        )
                    }
                }

                override fun onComplete(result: AiCompletedResult) {
                    scheduler.postMain {
                        if (seq != requestSeq) return@postMain
                        activeCall = null
                        val cur = state.panel as? AskSilanPanelState.Visible ?: return@postMain
                        val raw = result.fullText.ifEmpty { streamBuffer.toString() }
                        val cleaned = AiOutputSanitizer.sanitize(raw, originalText = context.selection?.selectedText)
                        if (cleaned.isBlank()) {
                            val emptyErr = AiError.Unknown("empty_output")
                            updateTrailingAssistantMessage(
                                text = "",
                                citations = emptyList(),
                                isStreaming = false,
                                isError = true,
                                error = emptyErr,
                            )
                            emitState(
                                state.copy(
                                    panel = cur.copy(
                                        stage = AskSilanPanelState.Visible.Stage.ERROR,
                                        error = emptyErr,
                                        isMakingShorter = false,
                                        messages = conversationMessages.toList(),
                                    ),
                                ),
                            )
                            return@postMain
                        }
                        val nextDrafts = (cur.drafts + cleaned).takeLast(MAX_DRAFTS)
                        draftCitationsHistory = (draftCitationsHistory + listOf(result.citations)).takeLast(MAX_DRAFTS)
                        preRefinementAssistant = null
                        updateTrailingAssistantMessage(
                            text = cleaned,
                            citations = result.citations,
                            isStreaming = false,
                            isError = false,
                            error = null,
                        )
                        emitState(
                            state.copy(
                                panel = cur.copy(
                                    stage = AskSilanPanelState.Visible.Stage.READY,
                                    streamingText = cleaned,
                                    drafts = nextDrafts,
                                    currentDraftIndex = nextDrafts.lastIndex,
                                    citations = result.citations,
                                    isMakingShorter = false,
                                    error = null,
                                    messages = conversationMessages.toList(),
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
                        val cur = state.panel as? AskSilanPanelState.Visible ?: return@postMain
                        updateTrailingAssistantMessage(
                            text = "",
                            citations = emptyList(),
                            isStreaming = false,
                            isError = true,
                            error = error,
                        )
                        emitState(
                            state.copy(
                                panel = cur.copy(
                                    stage = AskSilanPanelState.Visible.Stage.ERROR,
                                    error = error,
                                    isMakingShorter = false,
                                    messages = conversationMessages.toList(),
                                ),
                            ),
                        )
                    }
                }
            },
        )
    }

    private fun extractCompletedHistory(messages: List<AskChatMessage>): List<AskChatTurn> {
        val turns = ArrayList<AskChatTurn>(messages.size)
        var i = 0
        while (i + 1 < messages.size) {
            val u = messages[i]
            val a = messages[i + 1]
            if (u.role == AskChatRole.USER && u.text.isNotBlank() && a.isCompletedAssistant) {
                turns.add(AskChatTurn(AskChatRole.USER, u.text.trim()))
                turns.add(AskChatTurn(AskChatRole.ASSISTANT, a.text.trim()))
                i += 2
            } else {
                i += 1
            }
        }
        return turns.takeLast(MAX_HISTORY_TURNS)
    }

    private fun updateTrailingAssistantMessage(
        text: String,
        citations: List<String>,
        isStreaming: Boolean,
        isError: Boolean,
        error: AiError?,
    ) {
        val lastIdx = conversationMessages.lastIndex
        if (lastIdx < 0) return
        val last = conversationMessages[lastIdx]
        if (last.role != AskChatRole.ASSISTANT) return
        conversationMessages[lastIdx] = last.copy(
            text = text,
            citations = citations,
            isStreaming = isStreaming,
            isError = isError,
            error = error,
        )
    }

    private fun stripUnfinishedTrailingTurn() {
        val savedPrev = preRefinementAssistant
        if (savedPrev != null && conversationMessages.lastOrNull()?.role == AskChatRole.ASSISTANT) {
            val last = conversationMessages.last()
            if (last.isStreaming || last.isError || last.text.isBlank()) {
                conversationMessages[conversationMessages.lastIndex] = savedPrev
                preRefinementAssistant = null
                return
            }
        }
        preRefinementAssistant = null
        while (conversationMessages.isNotEmpty()) {
            val last = conversationMessages.last()
            if (last.role == AskChatRole.ASSISTANT && (last.isStreaming || last.isError || last.text.isBlank())) {
                conversationMessages.removeAt(conversationMessages.lastIndex)
                if (conversationMessages.lastOrNull()?.role == AskChatRole.USER) {
                    conversationMessages.removeAt(conversationMessages.lastIndex)
                }
            } else if (last.role == AskChatRole.USER) {
                conversationMessages.removeAt(conversationMessages.lastIndex)
            } else {
                break
            }
        }
    }

    private fun resolveStageAfterHearing(panel: AskSilanPanelState.Visible): AskSilanPanelState.Visible.Stage =
        if (panel.messages.isNotEmpty() && stageBeforeHearing == AskSilanPanelState.Visible.Stage.READY) {
            AskSilanPanelState.Visible.Stage.READY
        } else {
            AskSilanPanelState.Visible.Stage.ASK_MENU
        }

    private fun captureContextSnapshot(): ContextSnapshot {
        val scene = EditorSensitivity.resolveAppScene(currentSignal?.packageName)
        val rawSelected = editorBridge.getSelectedText()
        val hasSelection = !rawSelected.isNullOrBlank()
        val selectedCapped = rawSelected?.take(EditorSensitivity.MAX_SELECTED_TEXT_CHARS)
        val before = editorBridge.getTextBeforeCursor(EditorSensitivity.ASK_BEFORE_MAX_CHARS)
        val after = editorBridge.getTextAfterCursor(EditorSensitivity.ASK_AFTER_MAX_CHARS)

        val fieldMode = when {
            hasSelection -> AskFieldMode.SELECTION
            before.isNotBlank() || after.isNotBlank() -> AskFieldMode.DRAFT
            else -> AskFieldMode.EMPTY
        }
        val backfillMode = when (fieldMode) {
            AskFieldMode.EMPTY -> AskBackfillMode.INSERT
            AskFieldMode.SELECTION -> AskBackfillMode.REPLACE_SELECTION
            AskFieldMode.DRAFT -> AskBackfillMode.APPEND
        }
        val selection = if (hasSelection && selectedCapped != null) {
            SelectionSnapshot(
                selStart = latestSelStart,
                selEnd = latestSelEnd,
                selectedText = selectedCapped,
            )
        } else {
            null
        }
        return ContextSnapshot(
            scene = scene,
            fieldMode = fieldMode,
            backfillMode = backfillMode,
            textBeforeCursor = before,
            textAfterCursor = after,
            selection = selection,
        )
    }

    private fun emitInstructionTypingBar() {
        val hasClip = suspendedMenuPanel?.quotedClipboard != null
        val isFollowUp = suspendedMenuPanel?.messages?.isNotEmpty() == true
        emitState(
            AskSilanUiState(
                bar = AskSilanBarState.InstructionTyping(
                    textBeforeCursor = instructionBuffer.textBeforeCursor(),
                    composing = instructionBuffer.composing,
                    textAfterCursor = instructionBuffer.textAfterCursor(),
                    hasClipboard = hasClip,
                    placeholder = if (isFollowUp) FOLLOWUP_PLACEHOLDER else INSTRUCTION_PLACEHOLDER,
                ),
                panel = AskSilanPanelState.Hidden,
            ),
        )
    }

    private fun clearSessionAfterBackfill() {
        cancelInFlightCall()
        instructionBuffer.clear()
        activeContext = null
        suspendedMenuPanel = null
        lastRequestPreviousDraft = null
        lastRequestMakeShorter = false
        draftCitationsHistory = emptyList()
    }

    private fun activateUndo(record: UndoRecord) {
        clearUndoInternal()
        clearNoticeInternal()
        undoRecord = record
        emitState(
            AskSilanUiState(
                bar = AskSilanBarState.UndoAvailable(actionLabel = record.actionLabel),
                panel = AskSilanPanelState.Hidden,
            ),
        )
        undoTimerToken = scheduler.postDelayed(UNDO_TIMEOUT_MS) {
            undoTimerToken = null
            if (undoRecord === record) {
                undoRecord = null
                emitState(state.copy(bar = AskSilanBarState.Hidden))
            }
        }
    }

    private fun showTemporaryNotice(message: String, expectedCursor: Int? = null) {
        clearNoticeInternal()
        restoredExpectedCursor = expectedCursor
        emitState(AskSilanUiState(bar = AskSilanBarState.Notice(message), panel = AskSilanPanelState.Hidden))
        noticeTimerToken = scheduler.postDelayed(NOTICE_TIMEOUT_MS) {
            noticeTimerToken = null
            restoredExpectedCursor = null
            if (state.bar is AskSilanBarState.Notice) {
                emitState(state.copy(bar = AskSilanBarState.Hidden))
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

    private fun clearCopyFeedbackTimer() {
        copyFeedbackTimerToken?.let(scheduler::cancel)
        copyFeedbackTimerToken = null
    }

    private fun cancelAllTimers() {
        clearUndoInternal()
        clearNoticeInternal()
        clearCopyFeedbackTimer()
    }

    private fun cancelInFlightCall() {
        requestSeq++
        val call = activeCall
        activeCall = null
        call?.cancel()
    }

    private fun logAccepted(panel: AskSilanPanelState.Visible, mode: AskBackfillMode, outputChars: Int) {
        metricsLogger.log(
            AiMetricEvent(
                taskType = "ask",
                action = mode.metricTag,
                scene = panel.scene.metricTag,
                inputChars = panel.activeInstruction.length + (panel.quotedClipboard?.length ?: 0),
                outputChars = outputChars,
                accepted = true,
                hasKey = aiConfigured,
            ),
        )
    }

    private fun clearHearingFields(panel: AskSilanPanelState.Visible): AskSilanPanelState.Visible =
        panel.copy(
            hearingText = "",
            hearingRmsLevel = 0f,
            hearingCancelPending = false,
            hearingFlushing = false,
            hearingNearingMaxDuration = false,
            hearingZeroAudioWarning = false,
            hearingSilenceWarning = false,
            hearingMode = VoiceListeningMode.HOLDING,
        )

    private fun mapVoiceGuidance(phase: VoicePhase): AskVoiceGuidance? = when (phase) {
        is VoicePhase.PermissionRequired -> {
            val strip = VoiceBarPresentation.resolveStrip(phase) ?: return null
            AskVoiceGuidance(
                message = strip.primaryText,
                actionLabel = strip.actionLabel,
                action = AskVoiceGuidanceAction.REQUEST_PERMISSION,
                showDismiss = strip.showDismiss,
            )
        }
        is VoicePhase.ModelDownloadConfirm -> {
            val totalMb = VoiceBarPresentation.formatWholeMiB(phase.modelBytes, allowZero = false)
            val (msg, btn) = when {
                phase.isMeteredNetwork -> "当前为流量，模型约 $totalMb MB" to "仍要下载"
                phase.hasPartialCache && phase.cachedBytes > 0L -> {
                    val cachedMb = VoiceBarPresentation.formatWholeMiB(phase.cachedBytes, allowZero = true)
                        .coerceAtMost(totalMb)
                    "语音离线模型（已下 $cachedMb/$totalMb MB）" to "继续下载"
                }
                else -> "语音需下载离线模型（$totalMb MB）" to "去下载"
            }
            AskVoiceGuidance(
                message = msg,
                actionLabel = btn,
                action = AskVoiceGuidanceAction.CONFIRM_DOWNLOAD,
                showDismiss = true,
            )
        }
        is VoicePhase.ModelDownloading -> {
            val strip = VoiceBarPresentation.resolveStrip(phase) ?: return null
            AskVoiceGuidance(
                message = strip.primaryText,
                actionLabel = strip.actionLabel,
                action = AskVoiceGuidanceAction.CANCEL_DOWNLOAD,
                showDismiss = false,
                downloadProgressFraction = strip.downloadProgressFraction,
            )
        }
        is VoicePhase.Notice -> AskVoiceGuidance(
            message = phase.message,
            showDismiss = phase.isError,
            isError = phase.isError,
        )
        else -> null
    }

    private fun emitState(newState: AskSilanUiState) {
        if (state == newState) return
        state = newState
        onStateChanged(newState)
    }

    companion object {
        const val CLIPBOARD_MAX_AGE_MS = 120_000L
        const val MAX_DRAFTS = 3
        const val MAX_HISTORY_TURNS = 10
        const val MAX_STORED_MESSAGES = 20
        const val UNDO_TIMEOUT_MS = 15_000L
        const val NOTICE_TIMEOUT_MS = 2_000L
        const val COPY_FEEDBACK_TIMEOUT_MS = 1_500L
        const val CONTEXT_EXCERPT_MAX_CHARS = 18
        const val CLIPBOARD_EXCERPT_MAX_CHARS = 16
        const val INSTRUCTION_PLACEHOLDER = "告诉 Silan 想写什么…"
        const val INSTRUCTION_VOICE_PLACEHOLDER = "告诉 Silan 想写什么，或按住说话…"
        const val FOLLOWUP_PLACEHOLDER = "继续追问或调整语气…"
        const val FOLLOWUP_VOICE_PLACEHOLDER = "继续追问，或按住说话…"

        private val CLIPBOARD_QUICK_COMMANDS = listOf(
            "帮我礼貌回复",
            "简短答应下来",
            "委婉推迟时间",
            "用英文回复",
        )

        private val SELECTION_QUICK_COMMANDS = listOf(
            "帮我润色得更自然",
            "整理成清晰要点",
            "语气更礼貌一点",
            "翻译成英文",
        )

        private val DRAFT_QUICK_COMMANDS = listOf(
            "帮我把这段写完整",
            "整理成清晰要点",
            "语气更礼貌一点",
            "翻译成英文",
        )

        private val EMPTY_QUICK_COMMANDS = listOf(
            "写一段约时间的消息",
            "请假或晚点到的说明",
            "礼貌催一下进度",
            "写一段感谢回复",
        )

        fun buildQuickCommands(fieldMode: AskFieldMode, hasClipboard: Boolean): List<String> = when {
            hasClipboard -> CLIPBOARD_QUICK_COMMANDS
            fieldMode == AskFieldMode.SELECTION -> SELECTION_QUICK_COMMANDS
            fieldMode == AskFieldMode.DRAFT -> DRAFT_QUICK_COMMANDS
            else -> EMPTY_QUICK_COMMANDS
        }

        private fun buildContextPreview(snapshot: ContextSnapshot): String {
            val prefix = "当前：${snapshot.scene.label}"
            return when (snapshot.fieldMode) {
                AskFieldMode.SELECTION -> {
                    val selected = snapshot.selection?.selectedText.orEmpty()
                    "$prefix · 已选「${buildExcerpt(selected, CONTEXT_EXCERPT_MAX_CHARS)}」"
                }
                AskFieldMode.DRAFT -> {
                    val source = snapshot.textBeforeCursor.ifBlank { snapshot.textAfterCursor }
                    val tail = buildTailExcerpt(source, CONTEXT_EXCERPT_MAX_CHARS)
                    "$prefix · 草稿「$tail」"
                }
                AskFieldMode.EMPTY -> "$prefix · 空白输入框"
            }
        }

        internal fun buildExcerpt(text: String, maxChars: Int): String {
            val singleLine = text.trim().replace(Regex("\\s+"), " ")
            return if (singleLine.length <= maxChars) singleLine else singleLine.take(maxChars) + "…"
        }

        internal fun buildTailExcerpt(text: String, maxChars: Int): String {
            val singleLine = text.trim().replace(Regex("\\s+"), " ")
            return if (singleLine.length <= maxChars) singleLine else "…" + singleLine.takeLast(maxChars)
        }
    }
}
