package io.silan.ime.clipboard

/**
 * Pure visibility state machine for the candidate-bar quick-paste chip:
 * - Shows when the keyboard opens and the newest clip was copied < 2 minutes ago.
 * - Shows a given clip ID at most once (remembered in memory AND persisted in [prefs]).
 * - Dismisses immediately on paste, explicit `×`, AI action tap, typing/key action, or keyboard close.
 */
class QuickPasteController(
    private val prefs: ClipboardPrefs,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val windowMs: Long = QUICK_PASTE_WINDOW_MS,
    private val onStateChanged: (QuickPasteBarState) -> Unit = {},
) {
    private val memoryConsumedIds = HashSet<String>()

    var state: QuickPasteBarState = QuickPasteBarState.Hidden
        private set

    fun onKeyboardOpened(
        newestEntry: ClipboardEntry?,
        aiConfigured: Boolean,
        editorAllowsAi: Boolean,
        uiIsZh: Boolean,
        restarting: Boolean = false,
    ) {
        if (!prefs.isEnabled() || newestEntry == null) {
            emitState(QuickPasteBarState.Hidden)
            return
        }

        // Preserve an already-displayed chip across an immediate framework input restart
        // for the same clip, while refreshing its AI chips for the new editor/locale.
        val current = state as? QuickPasteBarState.Visible
        if (restarting && current != null && current.clipId == newestEntry.id) {
            val aiChips = ClipboardAiHeuristic.resolveChips(
                rawText = newestEntry.text,
                aiConfigured = aiConfigured,
                editorAllowsAi = editorAllowsAi,
                uiIsZh = uiIsZh,
            )
            emitState(current.copy(aiChips = aiChips))
            return
        }

        if (isClipConsumed(newestEntry.id)) {
            emitState(QuickPasteBarState.Hidden)
            return
        }

        val now = clockMs()
        val ageMs = now - newestEntry.copiedAtMs
        if (ageMs < 0L || ageMs >= windowMs) {
            emitState(QuickPasteBarState.Hidden)
            return
        }

        val preview = buildSingleLinePreview(newestEntry.text)
        if (preview.isEmpty()) {
            emitState(QuickPasteBarState.Hidden)
            return
        }

        val aiChips = ClipboardAiHeuristic.resolveChips(
            rawText = newestEntry.text,
            aiConfigured = aiConfigured,
            editorAllowsAi = editorAllowsAi,
            uiIsZh = uiIsZh,
        )
        emitState(
            QuickPasteBarState.Visible(
                clipId = newestEntry.id,
                fullText = newestEntry.text,
                previewText = preview,
                aiChips = aiChips,
            ),
        )
    }

    /** Consumes the currently visible chip and returns its full text for pasting, or null. */
    fun consumeForPaste(): String? {
        val visible = state as? QuickPasteBarState.Visible ?: return null
        markClipConsumed(visible.clipId)
        emitState(QuickPasteBarState.Hidden)
        return visible.fullText
    }

    /** Consumes the currently visible chip for an AI action and returns its full text, or null. */
    fun consumeForAiAction(): String? {
        val visible = state as? QuickPasteBarState.Visible ?: return null
        markClipConsumed(visible.clipId)
        emitState(QuickPasteBarState.Hidden)
        return visible.fullText
    }

    fun dismiss() {
        val visible = state as? QuickPasteBarState.Visible ?: return
        markClipConsumed(visible.clipId)
        emitState(QuickPasteBarState.Hidden)
    }

    fun onUserTypingOrAction() {
        dismiss()
    }

    /** Once shown during a keyboard session and closed, the same clip never shows again. */
    fun onKeyboardClosed() {
        dismiss()
    }

    fun markClipConsumed(clipId: String) {
        if (clipId.isEmpty()) return
        memoryConsumedIds.add(clipId)
        prefs.markQuickPasteClipConsumed(clipId)
        val current = state as? QuickPasteBarState.Visible
        if (current != null && current.clipId == clipId) {
            emitState(QuickPasteBarState.Hidden)
        }
    }

    fun onHistoryWiped() {
        memoryConsumedIds.clear()
        emitState(QuickPasteBarState.Hidden)
    }

    private fun isClipConsumed(clipId: String): Boolean =
        clipId in memoryConsumedIds || prefs.isQuickPasteClipConsumed(clipId)

    private fun emitState(newState: QuickPasteBarState) {
        if (state == newState) return
        state = newState
        onStateChanged(newState)
    }

    companion object {
        const val QUICK_PASTE_WINDOW_MS = 2L * 60L * 1_000L

        internal fun buildSingleLinePreview(text: String): String =
            text.trim().replace(Regex("\\s+"), " ")
    }
}
