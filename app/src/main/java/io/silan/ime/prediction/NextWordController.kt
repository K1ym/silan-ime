package io.silan.ime.prediction

import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.ai.EditorSignal

/** Immutable candidate-bar state for post-commit local next-word suggestions. */
data class NextWordBarState(
    val anchorWord: String? = null,
    val suggestions: List<String> = emptyList(),
) {
    val isVisible: Boolean get() = anchorWord != null && suggestions.isNotEmpty()

    override fun toString(): String =
        "NextWordBarState(anchorLen=${anchorWord?.length ?: 0}, count=${suggestions.size})"

    companion object {
        val HIDDEN = NextWordBarState()
    }
}

/**
 * Pure Kotlin lifecycle controller for local post-commit next-word suggestions (上屏后联想).
 *
 * - Works completely offline with zero AI configuration.
 * - Learns bigrams across consecutive Chinese commits (even when the user types pinyin for the
 *   next word instead of tapping a suggestion).
 * - Never records in password, incognito, finance, or sensitive fields.
 * - Clears suggestions immediately on typing a letter, pressing space, deleting, moving the
 *   cursor, selecting text, switching fields, or opening another panel.
 */
class NextWordController(
    private val store: EncryptedNextWordStore,
    private val maxSuggestions: Int = EncryptedNextWordStore.DEFAULT_MAX_SUGGESTIONS,
    private val onStateChanged: (NextWordBarState) -> Unit = {},
) {
    var state: NextWordBarState = NextWordBarState.HIDDEN
        private set

    private var previousCommittedWord: String? = null
    private var editorAllowsRecording: Boolean = false
    private var editorAllowsDisplay: Boolean = false
    private var awaitingCommitSelectionAck: Boolean = false

    fun onEditorChanged(signal: EditorSignal?) {
        previousCommittedWord = null
        awaitingCommitSelectionAck = false
        editorAllowsRecording = signal != null && !EditorSensitivity.isPredictionLearningBlocked(signal)
        editorAllowsDisplay = signal != null && !EditorSensitivity.isVoiceBlocked(signal)
        emitState(NextWordBarState.HIDDEN)
    }

    /**
     * Called right after a Chinese word is committed (from Rime or from tapping a suggestion).
     * Learns `(previousCommittedWord -> word)` when allowed, then emits next-word suggestions.
     */
    fun onChineseWordCommitted(word: String) {
        val trimmed = word.trim()
        if (!EncryptedNextWordStore.isTrackableWord(trimmed)) {
            clearInternal(resetChain = true)
            return
        }
        val prev = previousCommittedWord
        if (prev != null && editorAllowsRecording) {
            store.recordPair(prevWord = prev, nextWord = trimmed, isSensitiveEditor = false)
        }
        previousCommittedWord = trimmed
        if (!editorAllowsDisplay) {
            awaitingCommitSelectionAck = false
            emitState(NextWordBarState.HIDDEN)
            return
        }
        val suggestions = store.suggest(trimmed, maxResults = maxSuggestions)
        awaitingCommitSelectionAck = suggestions.isNotEmpty()
        emitState(
            if (suggestions.isNotEmpty()) {
                NextWordBarState(anchorWord = trimmed, suggestions = suggestions)
            } else {
                NextWordBarState.HIDDEN
            },
        )
    }

    /**
     * Commits the suggestion at [index] via [commitText] and immediately advances to the next
     * round of suggestions for that committed word.
     */
    fun onSuggestionTapped(index: Int, commitText: (String) -> Boolean): String? {
        val word = state.suggestions.getOrNull(index) ?: return null
        if (!commitText(word)) {
            clearInternal(resetChain = true)
            return null
        }
        onChineseWordCommitted(word)
        return word
    }

    /** Removes the `(anchorWord, suggestion)` pair at [index] from the local model and refreshes. */
    fun removeSuggestion(index: Int): Boolean {
        val anchor = state.anchorWord ?: return false
        val word = state.suggestions.getOrNull(index) ?: return false
        val removed = store.removePair(anchor, word)
        val refreshed = store.suggest(anchor, maxResults = maxSuggestions)
        emitState(
            if (refreshed.isNotEmpty()) {
                NextWordBarState(anchorWord = anchor, suggestions = refreshed)
            } else {
                NextWordBarState.HIDDEN
            },
        )
        return removed
    }

    /**
     * Called when the user starts composing a new pinyin word: hides suggestions immediately,
     * while preserving [previousCommittedWord] so the upcoming Rime commit still trains the bigram.
     */
    fun onComposingStarted() {
        clearInternal(resetChain = false)
    }

    /** Called on direct non-Chinese text, English letter, space, symbol, punctuation, Enter, or paste. */
    fun onDirectInputOrSpace() {
        clearInternal(resetChain = true)
    }

    /** Called on Backspace / delete / clear-swipe. */
    fun onDelete() {
        clearInternal(resetChain = true)
    }

    /** Called on spacebar cursor scrub or edit-panel cursor step. */
    fun onCursorMoved() {
        clearInternal(resetChain = true)
    }

    /**
     * Called from `InputMethodService.onUpdateSelection`.
     * Consumes the single async selection echo produced by our own commit, while clearing
     * immediately on any text selection range or user cursor movement.
     */
    fun onSelectionChanged(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) {
        val hasSelection = newSelStart != newSelEnd && newSelStart >= 0 && newSelEnd >= 0
        if (hasSelection) {
            clearInternal(resetChain = true)
            return
        }
        if (awaitingCommitSelectionAck) {
            awaitingCommitSelectionAck = false
            return
        }
        if (newSelStart == oldSelStart && newSelEnd == oldSelEnd) {
            return
        }
        clearInternal(resetChain = true)
    }

    /** Called when another feature/panel (e.g. AI completion, voice, clipboard, edit, rewrite) takes over. */
    fun onSuppressed() {
        clearInternal(resetChain = true)
    }

    fun onInputViewFinished() {
        clearInternal(resetChain = true)
    }

    fun onDataCleared() {
        clearInternal(resetChain = true)
    }

    private fun clearInternal(resetChain: Boolean) {
        awaitingCommitSelectionAck = false
        if (resetChain) {
            previousCommittedWord = null
        }
        emitState(NextWordBarState.HIDDEN)
    }

    private fun emitState(next: NextWordBarState) {
        if (state == next) return
        state = next
        onStateChanged(next)
    }
}
