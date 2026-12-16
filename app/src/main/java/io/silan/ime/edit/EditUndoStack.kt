package io.silan.ime.edit

/**
 * Identifies the active host editor field so the undo stack clears when switching fields
 * while surviving same-field restarts (`restarting = true` with matching metadata).
 */
data class EditorSessionKey(
    val packageName: String?,
    val fieldId: Int,
    val inputType: Int,
    val imeOptions: Int,
)

data class EditUndoEntry(
    val committedText: String,
    val replacedText: String = "",
    val expectedCursorPos: Int = -1,
    val isTyping: Boolean = false,
) {
    /** Never include user text in string representations or diagnostic logs. */
    override fun toString(): String =
        "EditUndoEntry(committedLen=${committedText.length}, replacedLen=${replacedText.length}, expectedCursorPos=$expectedCursorPos)"
}

sealed interface UndoPlan {
    data class Apply(
        val deleteBeforeCursorChars: Int,
        val restoreText: String,
        val expectedCursorAfter: Int,
    ) : UndoPlan {
        override fun toString(): String =
            "UndoPlan.Apply(deleteBeforeCursorChars=$deleteBeforeCursorChars, restoreLen=${restoreText.length}, expectedCursorAfter=$expectedCursorAfter)"
    }

    data object FallbackCtrlZ : UndoPlan
}

/**
 * Bounded in-memory stack of IME-originated edits for the active editor session.
 *
 * Undo applies only when the text immediately before the cursor still equals the top entry's
 * [EditUndoEntry.committedText] (and the cursor has not moved when positions are known). On any
 * mismatch, stale entries are dropped and callers fall back to sending Ctrl+Z.
 */
class EditUndoStack(
    private val maxSize: Int = DEFAULT_MAX_SIZE,
) {
    init {
        require(maxSize > 0) { "maxSize must be positive" }
    }

    private val entries = ArrayDeque<EditUndoEntry>()
    private var activeEditor: EditorSessionKey? = null

    val size: Int
        get() = entries.size

    fun isEmpty(): Boolean = entries.isEmpty()

    fun peek(): EditUndoEntry? = entries.lastOrNull()

    fun record(
        committedText: String,
        replacedText: String = "",
        expectedCursorPos: Int = -1,
        isTyping: Boolean = false,
    ) {
        if (committedText.isEmpty() && replacedText.isEmpty()) return
        val top = entries.lastOrNull()
        if (isTyping && replacedText.isEmpty() && top != null && canExtendTypingRun(top, committedText, expectedCursorPos)) {
            entries[entries.lastIndex] = top.copy(
                committedText = top.committedText + committedText,
                expectedCursorPos = expectedCursorPos,
            )
            return
        }
        entries.addLast(
            EditUndoEntry(
                committedText = committedText,
                replacedText = replacedText,
                expectedCursorPos = expectedCursorPos,
                isTyping = isTyping,
            ),
        )
        while (entries.size > maxSize) {
            entries.removeFirst()
        }
    }

    /**
     * Evaluates whether the top entry still matches the host editor and pops it if applicable.
     * Drops stale entries and returns [UndoPlan.FallbackCtrlZ] otherwise.
     */
    fun popApplicableUndo(
        hasSelection: Boolean,
        currentCursorPos: Int,
        textBeforeCursorProvider: (chars: Int) -> String?,
    ): UndoPlan {
        val top = entries.lastOrNull() ?: return UndoPlan.FallbackCtrlZ
        if (hasSelection) {
            entries.clear()
            return UndoPlan.FallbackCtrlZ
        }

        val cursorMatches = when {
            top.committedText.isEmpty() ->
                top.expectedCursorPos >= 0 && currentCursorPos == top.expectedCursorPos
            top.expectedCursorPos >= 0 && currentCursorPos >= 0 ->
                currentCursorPos == top.expectedCursorPos
            else -> true
        }
        if (!cursorMatches) {
            entries.clear()
            return UndoPlan.FallbackCtrlZ
        }

        if (top.committedText.isNotEmpty()) {
            val before = textBeforeCursorProvider(top.committedText.length)
            if (before != top.committedText) {
                entries.clear()
                return UndoPlan.FallbackCtrlZ
            }
        }

        entries.removeLast()
        val expectedAfter = if (top.expectedCursorPos >= 0) {
            (top.expectedCursorPos - top.committedText.length + top.replacedText.length).coerceAtLeast(0)
        } else {
            -1
        }
        return UndoPlan.Apply(
            deleteBeforeCursorChars = top.committedText.length,
            restoreText = top.replacedText,
            expectedCursorAfter = expectedAfter,
        )
    }

    /** Removes the top entry when an external undo bar (Ask Silan / Rewrite) already reverted it. */
    fun popIfTopMatchesCommitted(committedText: String): Boolean {
        val top = entries.lastOrNull() ?: return false
        if (top.committedText != committedText) return false
        entries.removeLast()
        return true
    }

    fun onEditorStarted(editor: EditorSessionKey, restarting: Boolean) {
        if (!restarting || activeEditor != editor) {
            entries.clear()
        }
        activeEditor = editor
    }

    fun onInputFinished() {
        entries.clear()
        activeEditor = null
    }

    fun clear() {
        entries.clear()
    }

    // Consecutive keystrokes undo as one run, like iOS; a run ends after sentence punctuation.
    private fun canExtendTypingRun(top: EditUndoEntry, next: String, nextCursor: Int): Boolean {
        if (!top.isTyping || top.replacedText.isNotEmpty() || top.committedText.isEmpty()) return false
        if (top.expectedCursorPos < 0 || nextCursor != top.expectedCursorPos + next.length) return false
        if (top.committedText.length + next.length > MAX_TYPING_RUN_CHARS) return false
        return top.committedText.last() !in TYPING_RUN_BREAKS
    }

    companion object {
        const val DEFAULT_MAX_SIZE = 20
        const val MAX_TYPING_RUN_CHARS = 200
        private const val TYPING_RUN_BREAKS = "。！？.!?\n"
    }
}
