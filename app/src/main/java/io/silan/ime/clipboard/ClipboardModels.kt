package io.silan.ime.clipboard

import io.silan.ime.ai.AiJson
import io.silan.ime.ai.RewriteAction

/**
 * Single local-only clipboard history item.
 *
 * [toString] redacts [text] so clipboard content can never leak into logs or crash reports.
 */
data class ClipboardEntry(
    val id: String,
    val text: String,
    val copiedAtMs: Long,
    val pinned: Boolean = false,
) {
    override fun toString(): String =
        "ClipboardEntry(id=$id, chars=${text.length}, copiedAtMs=$copiedAtMs, pinned=$pinned)"
}

/** One heuristic AI action chip offered alongside the quick-paste pill. */
data class QuickPasteAiChip(
    val label: String,
    val rewriteAction: RewriteAction,
    val targetLanguage: String? = null,
)

/** State rendered in [io.silan.ime.CandidateBar]'s idle middle slot for quick-paste. */
sealed interface QuickPasteBarState {
    data object Hidden : QuickPasteBarState

    data class Visible(
        val clipId: String,
        val fullText: String,
        val previewText: String,
        val aiChips: List<QuickPasteAiChip> = emptyList(),
    ) : QuickPasteBarState {
        override fun toString(): String =
            "QuickPasteBarState.Visible(clipId=$clipId, chars=${fullText.length}, aiChips=${aiChips.size})"
    }
}

/** Immutable render snapshot for [ClipboardPanel]. */
data class ClipboardPanelUiState(
    val pinned: List<ClipboardEntry> = emptyList(),
    val recent: List<ClipboardEntry> = emptyList(),
    val maxUnpinned: Int = EncryptedClipboardStore.MAX_UNPINNED,
    val maxPinned: Int = EncryptedClipboardStore.MAX_PINNED,
    val confirmClear: Boolean = false,
    val activeActionEntryId: String? = null,
    val notice: String? = null,
) {
    val isEmpty: Boolean
        get() = pinned.isEmpty() && recent.isEmpty()

    val canPinMore: Boolean
        get() = pinned.size < maxPinned
}

/** Zero-dependency JSON codec for per-line encrypted clipboard entries. */
internal object ClipboardEntryJson {
    fun encode(entry: ClipboardEntry): String = buildString(entry.text.length + 96) {
        append('{')
        append("\"id\":").append(AiJson.quote(entry.id))
        append(",\"text\":").append(AiJson.quote(entry.text))
        append(",\"copiedAtMs\":").append(entry.copiedAtMs)
        append(",\"pinned\":").append(entry.pinned)
        append('}')
    }

    fun decode(json: String): ClipboardEntry? {
        val obj = AiJson.parseObjectOrNull(json) ?: return null
        val id = (obj["id"] as? String)?.trim().orEmpty()
        val text = obj["text"] as? String ?: return null
        val copiedAtMs = (obj["copiedAtMs"] as? Number)?.toLong() ?: return null
        val pinned = obj["pinned"] as? Boolean ?: false
        if (id.isEmpty() || text.isEmpty()) return null
        return ClipboardEntry(
            id = id,
            text = text,
            copiedAtMs = copiedAtMs,
            pinned = pinned,
        )
    }
}
