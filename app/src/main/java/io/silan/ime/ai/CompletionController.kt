package io.silan.ime.ai

import java.util.Calendar
import java.util.Locale

/** Host editor text read/commit operations abstracted so [CompletionController] stays JVM-unit-testable. */
interface CompletionEditorBridge {
    fun getTextBeforeCursor(maxChars: Int): String
    fun getTextAfterCursor(maxChars: Int): String
    fun commitText(text: String): Boolean
}

/** Main-thread and delayed timer abstraction for deterministic testing without sleeps. */
interface CompletionScheduler {
    fun postMain(action: () -> Unit)
    fun postDelayed(delayMs: Long, action: () -> Unit): Runnable
    fun cancel(token: Runnable)
}

/** Injectable clock for deterministic cooldown, weak-network backoff, and local-date quota tests. */
interface CompletionClock {
    fun nowMs(): Long

    fun localDateKey(): String {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs() }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    companion object {
        val SYSTEM: CompletionClock = object : CompletionClock {
            override fun nowMs(): Long = System.currentTimeMillis()
        }
    }
}

/** Persisted daily request counter that resets automatically when the local calendar date changes. */
interface CompletionDailyQuotaStore {
    fun countForDate(localDateKey: String): Int
    fun incrementForDate(localDateKey: String): Int
}

/** In-memory [CompletionDailyQuotaStore] used in unit tests and fallback defaults. */
class InMemoryCompletionDailyQuotaStore : CompletionDailyQuotaStore {
    private var storedDate: String? = null
    private var count: Int = 0

    override fun countForDate(localDateKey: String): Int =
        if (storedDate == localDateKey) count else 0

    override fun incrementForDate(localDateKey: String): Int {
        val next = countForDate(localDateKey) + 1
        storedDate = localDateKey
        count = next
        return next
    }
}

/** State rendered in [io.silan.ime.CandidateBar]'s idle middle slot when sentence completion is active. */
sealed interface CompletionBarState {
    data object Hidden : CompletionBarState

    data class Suggestion(
        /** Exact text committed to [CompletionEditorBridge.commitText] on tap (may retain a leading ASCII space). */
        val text: String,
        /** Trimmed single-line label shown inside the candidate bar capsule. */
        val displayText: String = text.trimStart(),
    ) : CompletionBarState

    /** Inline quick-disable strip revealed by long-pressing the suggestion capsule. */
    data class QuickDisable(
        val previousSuggestion: Suggestion,
    ) : CompletionBarState
}

/**
 * Orchestrates idle whole-sentence completion (整句补全) without ever touching the typing hot path:
 * - Zero Binder IPC or network work on keypress; only schedules a 600ms idle debounce after text commits
 * - Strict 5-gate local throttling: idle debounce, cursor-at-end & context length / non-terminal punctuation,
 *   3s cooldown + net incremental chars, 3 consecutive ignores session backoff, daily soft cap (default 150) +
 *   weak-network 60s backoff
 * - Monotonic [requestSeq] + live prefix verification before display so stale responses never flicker
 * - Deterministic prefix-overlap stripping via [AiOutputSanitizer.sanitizeCompletion]
 * - Silent error/timeout discard (no spinners, no toasts, no error banners)
 * - Synchronous 0ms cancellation on any keypress, cursor move, selection, panel open, or view close
 */
class CompletionController(
    private val backendProvider: () -> AiBackend?,
    private val editorBridge: CompletionEditorBridge,
    private val scheduler: CompletionScheduler,
    private val clock: CompletionClock = CompletionClock.SYSTEM,
    private val quotaStore: CompletionDailyQuotaStore = InMemoryCompletionDailyQuotaStore(),
    private val dailyLimitProvider: () -> Int = { AiPrefs.DEFAULT_COMPLETION_DAILY_LIMIT },
    private val isSuppressed: () -> Boolean = { false },
    private val onDisableCompletionPermanently: () -> Unit = {},
    private val metricsLogger: AiMetricsLogger = AiMetricsLogger.NOOP,
    private val onSuggestionAccepted: (String) -> Unit = {},
    private val appNameProvider: () -> String? = { null },
    private val onStateChanged: (CompletionBarState) -> Unit = {},
) {
    var state: CompletionBarState = CompletionBarState.Hidden
        private set

    private var aiConfigured: Boolean = false
    private var completionEnabled: Boolean = true
    private var currentSignal: EditorSignal? = null
    private var editorAllowed: Boolean = false

    private var sessionPaused: Boolean = false
    private var consecutiveIgnores: Int = 0
    private var consecutiveNetworkFailures: Int = 0
    private var networkBackoffUntilMs: Long = Long.MIN_VALUE
    private var lastRequestAtMs: Long = Long.MIN_VALUE
    private var lastTriggeredText: String? = null
    private var awaitingCommitSelectionAck: Boolean = false

    private var debounceToken: Runnable? = null
    private var activeCall: AiCallHandle? = null
    private var requestSeq: Long = 0L
    private var activeSuggestionPrefixChars: Int = 0

    /** Updates editor sensitivity, configuration, and toggle state on `onStartInputView`. */
    fun onEditorChanged(
        signal: EditorSignal?,
        configured: Boolean,
        enabled: Boolean,
    ) {
        cancelInternal(countDisplayedAsIgnore = false)
        aiConfigured = configured
        completionEnabled = enabled
        currentSignal = signal
        editorAllowed = configured &&
            enabled &&
            signal != null &&
            !EditorSensitivity.isCompletionBlocked(signal)

        sessionPaused = false
        consecutiveIgnores = 0
        lastTriggeredText = null
        awaitingCommitSelectionAck = false
        activeSuggestionPrefixChars = 0
    }

    /**
     * Synchronous 0ms cancellation invoked on any keypress, Rime candidate tap, cursor scrub, or clear swipe.
     * Performs zero IPC and zero allocations.
     */
    fun onUserKeyOrAction() {
        awaitingCommitSelectionAck = false
        if (debounceToken == null && activeCall == null && state == CompletionBarState.Hidden) return
        cancelInternal(countDisplayedAsIgnore = true)
    }

    /**
     * Schedules the 600ms idle debounce after committed text leaves the IME in non-composing idle state.
     * Must never be called while Rime is composing.
     */
    fun onTextCommitted() {
        if (!editorAllowed || sessionPaused || isSuppressed()) return
        cancelDebounceOnly()
        cancelActiveCallOnly()
        awaitingCommitSelectionAck = true
        debounceToken = scheduler.postDelayed(DEBOUNCE_MS) {
            debounceToken = null
            awaitingCommitSelectionAck = false
            onDebounceFired()
        }
    }

    /** Called from `onUpdateSelection` when the host editor reports a selection or cursor change. */
    fun onSelectionChanged(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) {
        val hasSelection = newSelStart != newSelEnd && newSelStart >= 0 && newSelEnd >= 0
        if (hasSelection) {
            awaitingCommitSelectionAck = false
            cancelInternal(countDisplayedAsIgnore = true)
            return
        }

        if (state != CompletionBarState.Hidden || activeCall != null) {
            awaitingCommitSelectionAck = false
            cancelInternal(countDisplayedAsIgnore = true)
            return
        }

        if (debounceToken != null) {
            if (awaitingCommitSelectionAck) {
                // Consume the host editor's async selection echo from our own commitText (including
                // Rime preedit replacement where cursor index can shrink from pinyin length to Hanzi length).
                awaitingCommitSelectionAck = false
                return
            }
            if (newSelStart == oldSelStart && newSelEnd == oldSelEnd) {
                return
            }
            cancelDebounceOnly()
        }
    }

    /** Called when rewrite bar/panel or candidate grid takes over the candidate bar. */
    fun onSuppressed() {
        awaitingCommitSelectionAck = false
        cancelInternal(countDisplayedAsIgnore = false)
    }

    /** Called on `onFinishInputView` / `onDestroy` to abort timers and in-flight calls without counting ignores. */
    fun onInputViewFinished() {
        awaitingCommitSelectionAck = false
        cancelInternal(countDisplayedAsIgnore = false)
    }

    /** Commits the displayed suggestion via [CompletionEditorBridge] and resets the ignore backoff counter. */
    fun acceptSuggestion(): Boolean {
        val suggestion = state as? CompletionBarState.Suggestion ?: return false
        if (!editorAllowed || isSuppressed()) {
            cancelInternal(countDisplayedAsIgnore = false)
            return false
        }
        val committed = editorBridge.commitText(suggestion.text)
        if (!committed) {
            cancelInternal(countDisplayedAsIgnore = false)
            return false
        }
        consecutiveIgnores = 0
        lastTriggeredText = lastTriggeredText?.let { it + suggestion.text }
        logDecision(
            inputChars = activeSuggestionPrefixChars,
            outputChars = suggestion.text.length,
            accepted = true,
        )
        onSuggestionAccepted(suggestion.text)
        activeSuggestionPrefixChars = 0
        awaitingCommitSelectionAck = false
        emitState(CompletionBarState.Hidden)
        return true
    }

    /** Dismisses the displayed suggestion via the `[×]` button and counts it as an ignored suggestion. */
    fun dismissSuggestion() {
        if (currentDisplayedSuggestion() == null) return
        awaitingCommitSelectionAck = false
        cancelInternal(countDisplayedAsIgnore = true)
    }

    /** Reveals the inline quick-disable strip when the user long-presses the suggestion capsule. */
    fun openQuickDisable() {
        val current = state as? CompletionBarState.Suggestion ?: return
        emitState(CompletionBarState.QuickDisable(previousSuggestion = current))
    }

    /** Collapses the inline quick-disable strip back to the active suggestion capsule. */
    fun closeQuickDisable() {
        val quick = state as? CompletionBarState.QuickDisable ?: return
        emitState(quick.previousSuggestion)
    }

    /** Pauses automatic completion for the remainder of the current editor session. */
    fun pauseForSession() {
        sessionPaused = true
        awaitingCommitSelectionAck = false
        cancelInternal(countDisplayedAsIgnore = false)
    }

    /** Disables automatic completion in preferences and immediately clears active state. */
    fun disablePermanently() {
        completionEnabled = false
        editorAllowed = false
        awaitingCommitSelectionAck = false
        cancelInternal(countDisplayedAsIgnore = false)
        onDisableCompletionPermanently()
    }

    private fun onDebounceFired() {
        if (!editorAllowed || sessionPaused || isSuppressed()) return

        val now = clock.nowMs()
        if (now < networkBackoffUntilMs) return
        if (lastRequestAtMs != Long.MIN_VALUE && now - lastRequestAtMs < COOLDOWN_MS) return

        val today = clock.localDateKey()
        val dailyLimit = dailyLimitProvider()
        if (dailyLimit > 0 && quotaStore.countForDate(today) >= dailyLimit) return

        val after = editorBridge.getTextAfterCursor(AFTER_CURSOR_PROBE_CHARS)
        if (!isAtLineOrInputEnd(after)) return

        val before = editorBridge.getTextBeforeCursor(EditorSensitivity.COMPLETE_BEFORE_MAX_CHARS)
        if (!meetsContextThreshold(before)) return
        if (!meetsIncrementalDelta(before, lastTriggeredText)) return

        val backend = backendProvider() ?: return

        lastRequestAtMs = now
        lastTriggeredText = before
        quotaStore.incrementForDate(today)

        val seq = ++requestSeq
        val scene = EditorSensitivity.resolveAppScene(currentSignal?.packageName)
        val request = AiTaskRequest.Complete(
            context = AiEditorContext(
                scene = scene,
                textBeforeCursor = before,
                textAfterCursor = "",
                localPackageHint = null,
                appName = appNameProvider(),
            ),
            clientRequestId = "cmp-$seq",
            prefixBeforeCursor = before,
        )

        val streamBuffer = StringBuilder()
        activeCall = backend.stream(
            request = request,
            listener = object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    if (textChunk.isNotEmpty()) {
                        streamBuffer.append(textChunk)
                    }
                }

                override fun onComplete(result: AiCompletedResult) {
                    scheduler.postMain {
                        if (seq != requestSeq) return@postMain
                        activeCall = null
                        consecutiveNetworkFailures = 0
                        if (!editorAllowed || sessionPaused || isSuppressed()) return@postMain

                        val liveBefore = editorBridge.getTextBeforeCursor(EditorSensitivity.COMPLETE_BEFORE_MAX_CHARS)
                        if (liveBefore != before) return@postMain

                        val raw = result.fullText.ifEmpty { streamBuffer.toString() }
                        val cleaned = AiOutputSanitizer.sanitizeCompletion(raw, before)
                        if (cleaned.isBlank()) return@postMain

                        activeSuggestionPrefixChars = before.length
                        emitState(
                            CompletionBarState.Suggestion(
                                text = cleaned,
                                displayText = cleaned.trimStart(),
                            ),
                        )
                    }
                }

                override fun onError(error: AiError) {
                    scheduler.postMain {
                        if (seq != requestSeq) return@postMain
                        activeCall = null
                        if (error is AiError.Cancelled) return@postMain
                        if (isNetworkOrTimeoutFailure(error)) {
                            consecutiveNetworkFailures++
                            if (consecutiveNetworkFailures >= MAX_CONSECUTIVE_NETWORK_FAILURES) {
                                consecutiveNetworkFailures = 0
                                networkBackoffUntilMs = clock.nowMs() + NETWORK_BACKOFF_MS
                            }
                        }
                    }
                }
            },
        )
    }

    private fun cancelInternal(countDisplayedAsIgnore: Boolean) {
        cancelDebounceOnly()
        cancelActiveCallOnly()

        val displayed = currentDisplayedSuggestion()
        val prefixChars = activeSuggestionPrefixChars
        activeSuggestionPrefixChars = 0
        if (displayed != null && countDisplayedAsIgnore) {
            logDecision(
                inputChars = prefixChars,
                outputChars = displayed.text.length,
                accepted = false,
            )
            consecutiveIgnores++
            if (consecutiveIgnores >= MAX_CONSECUTIVE_IGNORES) {
                sessionPaused = true
            }
        }
        emitState(CompletionBarState.Hidden)
    }

    private fun cancelDebounceOnly() {
        debounceToken?.let(scheduler::cancel)
        debounceToken = null
    }

    private fun cancelActiveCallOnly() {
        requestSeq++
        val call = activeCall
        activeCall = null
        call?.cancel()
    }

    private fun currentDisplayedSuggestion(): CompletionBarState.Suggestion? = when (val s = state) {
        is CompletionBarState.Suggestion -> s
        is CompletionBarState.QuickDisable -> s.previousSuggestion
        CompletionBarState.Hidden -> null
    }

    private fun logDecision(inputChars: Int, outputChars: Int, accepted: Boolean) {
        metricsLogger.log(
            AiMetricEvent(
                taskType = "complete",
                scene = EditorSensitivity.resolveAppScene(currentSignal?.packageName).metricTag,
                inputChars = inputChars,
                outputChars = outputChars,
                accepted = accepted,
                hasKey = aiConfigured,
            ),
        )
    }

    private fun emitState(newState: CompletionBarState) {
        if (state == newState) return
        state = newState
        onStateChanged(newState)
    }

    companion object {
        const val DEBOUNCE_MS = 600L
        const val COOLDOWN_MS = 3_000L
        const val MIN_CJK_CHARS = 4
        const val MIN_NON_CJK_CHARS = 12
        const val MIN_NON_CJK_ALNUM_CHARS = 8
        const val MIN_DELTA_CHARS = 2
        const val MAX_CONSECUTIVE_IGNORES = 3
        const val MAX_CONSECUTIVE_NETWORK_FAILURES = 2
        const val NETWORK_BACKOFF_MS = 60_000L
        const val AFTER_CURSOR_PROBE_CHARS = 16

        internal fun isAtLineOrInputEnd(textAfterCursor: String): Boolean {
            if (textAfterCursor.isEmpty()) return true
            return when (textAfterCursor[0]) {
                '\n', '\r', ' ', '\t',
                ')', '）', ']', '】', '}', '》', '」', '』', '”', '’', '>', '"', '\'',
                -> true
                else -> false
            }
        }

        internal fun extractUnfinishedClause(textBeforeCursor: String): String {
            var lastBoundary = -1
            for (i in textBeforeCursor.indices) {
                val c = textBeforeCursor[i]
                val isBoundary = when (c) {
                    '。', '！', '？', '!', '?', '\n', '\r' -> true
                    '.' -> !(i > 0 && i + 1 < textBeforeCursor.length &&
                        textBeforeCursor[i - 1].isDigit() &&
                        textBeforeCursor[i + 1].isDigit())
                    else -> false
                }
                if (isBoundary) lastBoundary = i
            }
            return if (lastBoundary >= 0) {
                textBeforeCursor.substring(lastBoundary + 1)
            } else {
                textBeforeCursor
            }
        }

        internal fun meetsContextThreshold(textBeforeCursor: String): Boolean {
            if (textBeforeCursor.isBlank()) return false
            val clause = extractUnfinishedClause(textBeforeCursor).trim()
            if (clause.isEmpty()) return false

            var cjkCount = 0
            var asciiAlnumCount = 0
            for (c in clause) {
                when {
                    isCjkChar(c) -> cjkCount++
                    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' -> asciiAlnumCount++
                }
            }

            if (cjkCount >= MIN_CJK_CHARS) return true
            if (cjkCount > 0 && cjkCount * 3 + asciiAlnumCount >= MIN_NON_CJK_CHARS) return true
            return cjkCount == 0 &&
                clause.length >= MIN_NON_CJK_CHARS &&
                asciiAlnumCount >= MIN_NON_CJK_ALNUM_CHARS
        }

        internal fun meetsIncrementalDelta(current: String, lastTriggered: String?): Boolean {
            if (lastTriggered == null) return true
            if (current == lastTriggered) return false
            if (lastTriggered.startsWith(current)) return false
            if (current.startsWith(lastTriggered)) {
                val added = current.substring(lastTriggered.length).count { !it.isWhitespace() }
                return added >= MIN_DELTA_CHARS
            }

            // Fallback to clause comparison so a 200-char sliding window shift still checks net growth.
            val currentClause = extractUnfinishedClause(current).trim()
            val lastClause = extractUnfinishedClause(lastTriggered).trim()
            if (currentClause == lastClause) return false
            if (lastClause.startsWith(currentClause)) return false
            if (currentClause.startsWith(lastClause)) {
                val added = currentClause.substring(lastClause.length).count { !it.isWhitespace() }
                return added >= MIN_DELTA_CHARS
            }
            return true
        }

        private fun isCjkChar(c: Char): Boolean {
            val code = c.code
            return (code in 0x4E00..0x9FFF) ||
                (code in 0x3400..0x4DBF) ||
                (code in 0xF900..0xFAFF)
        }

        private fun isNetworkOrTimeoutFailure(error: AiError): Boolean =
            error is AiError.Timeout ||
                error is AiError.NetworkOffline ||
                error is AiError.ServerError ||
                error is AiError.RateLimited
    }
}
