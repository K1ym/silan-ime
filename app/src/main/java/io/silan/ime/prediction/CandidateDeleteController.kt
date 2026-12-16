package io.silan.ime.prediction

import io.silan.ime.rime.RimeCandidateApi

enum class CandidateDeleteSource {
    RIME_COMPOSING,
    NEXT_WORD_SUGGESTION,
}

data class PendingCandidateDelete(
    val source: CandidateDeleteSource,
    val index: Int,
    val label: String,
) {
    override fun toString(): String =
        "PendingCandidateDelete(source=$source, index=$index, labelLen=${label.length})"
}

/** Timer abstraction matching [io.silan.ime.ai.CompletionScheduler] for deterministic JVM tests. */
interface CandidateNoticeScheduler {
    fun postDelayed(delayMs: Long, action: () -> Unit): Runnable
    fun cancel(token: Runnable)
}

/**
 * Coordinates the inline long-press candidate delete popup and short notice (`已不再优先`).
 * Keeps Rime behind [RimeCandidateApi] so the full delete + refresh + notice flow is JVM-testable.
 */
class CandidateDeleteController(
    private val rimeApi: RimeCandidateApi,
    private val onDeleteNextWord: (Int) -> Boolean,
    private val scheduler: CandidateNoticeScheduler,
    private val onPopupChanged: (PendingCandidateDelete?) -> Unit = {},
    private val onNoticeChanged: (String?) -> Unit = {},
    private val onRimeRefreshed: (candidates: Array<String>, preedit: String) -> Unit = { _, _ -> },
) {
    var pendingDelete: PendingCandidateDelete? = null
        private set

    var activeNotice: String? = null
        private set

    private var noticeToken: Runnable? = null

    fun openPopup(source: CandidateDeleteSource, index: Int, label: String) {
        if (index < 0 || label.isEmpty()) return
        val next = PendingCandidateDelete(source = source, index = index, label = label)
        pendingDelete = next
        onPopupChanged(next)
    }

    fun dismissPopup() {
        if (pendingDelete == null) return
        pendingDelete = null
        onPopupChanged(null)
    }

    fun clearNotice() {
        cancelNoticeTimer()
        if (activeNotice != null) {
            activeNotice = null
            onNoticeChanged(null)
        }
    }

    fun reset() {
        dismissPopup()
        clearNotice()
    }

    /**
     * Executes the pending deletion:
     * - For Rime composing candidates: invokes [RimeCandidateApi.deleteCandidate], refreshes
     *   candidates/preedit, and shows the short notice `已不再优先`.
     * - For next-word suggestions: removes the pair from the local model via [onDeleteNextWord].
     */
    fun confirmDelete(): Boolean {
        val target = pendingDelete ?: return false
        pendingDelete = null
        onPopupChanged(null)

        return when (target.source) {
            CandidateDeleteSource.RIME_COMPOSING -> {
                if (!rimeApi.isReady) return false
                val deleted = rimeApi.deleteCandidate(target.index)
                val refreshedCandidates = rimeApi.candidates()
                val refreshedPreedit = rimeApi.preedit()
                onRimeRefreshed(refreshedCandidates, refreshedPreedit)
                if (deleted) {
                    showTemporaryNotice(NOTICE_DEPRIORITIZED)
                }
                deleted
            }
            CandidateDeleteSource.NEXT_WORD_SUGGESTION -> {
                onDeleteNextWord(target.index)
            }
        }
    }

    private fun showTemporaryNotice(message: String) {
        cancelNoticeTimer()
        activeNotice = message
        onNoticeChanged(message)
        noticeToken = scheduler.postDelayed(NOTICE_TIMEOUT_MS) {
            noticeToken = null
            if (activeNotice == message) {
                activeNotice = null
                onNoticeChanged(null)
            }
        }
    }

    private fun cancelNoticeTimer() {
        noticeToken?.let { scheduler.cancel(it) }
        noticeToken = null
    }

    companion object {
        const val ACTION_LABEL = "删除这个词"
        const val NOTICE_DEPRIORITIZED = "已不再优先"
        const val NOTICE_TIMEOUT_MS = 2_000L
    }
}
