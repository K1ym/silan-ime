package io.silan.ime.phrases

import io.silan.ime.ai.AiJson

/**
 * Single user-authored quick phrase stored locally in encrypted storage.
 * [toString] redacts [text] so phrase content never leaks into logs or crash reports.
 */
data class QuickPhraseEntry(
    val id: String,
    val text: String,
    val createdAtMs: Long,
    val updatedAtMs: Long = createdAtMs,
) {
    override fun toString(): String =
        "QuickPhraseEntry(id=$id, chars=${text.length}, createdAtMs=$createdAtMs, updatedAtMs=$updatedAtMs)"
}

sealed interface QuickPhraseAddResult {
    data class Added(val entry: QuickPhraseEntry) : QuickPhraseAddResult
    data object Empty : QuickPhraseAddResult
    data object Full : QuickPhraseAddResult
    data class Duplicate(val existing: QuickPhraseEntry) : QuickPhraseAddResult
    data object StorageError : QuickPhraseAddResult
}

sealed interface QuickPhraseUpdateResult {
    data class Updated(val entry: QuickPhraseEntry) : QuickPhraseUpdateResult
    data object NotFound : QuickPhraseUpdateResult
    data object Empty : QuickPhraseUpdateResult
    data object Duplicate : QuickPhraseUpdateResult
    data object StorageError : QuickPhraseUpdateResult
}

data class QuickPhrasePanelUiState(
    val entries: List<QuickPhraseEntry> = emptyList(),
    val maxEntries: Int = EncryptedQuickPhraseStore.MAX_PHRASES,
    val activeActionEntryId: String? = null,
) {
    val isEmpty: Boolean
        get() = entries.isEmpty()
}

data class SplitQuickPhrasePartition(
    val left: List<QuickPhraseEntry>,
    val right: List<QuickPhraseEntry>,
)

fun partitionSplitQuickPhrases(entries: List<QuickPhraseEntry>): SplitQuickPhrasePartition {
    if (entries.isEmpty()) return SplitQuickPhrasePartition(emptyList(), emptyList())
    val leftCount = if (entries.size == 1) 1 else (entries.size + 1) / 2
    return SplitQuickPhrasePartition(
        left = entries.subList(0, leftCount),
        right = entries.subList(leftCount, entries.size),
    )
}

internal object QuickPhraseEntryJson {
    fun encode(entry: QuickPhraseEntry): String = buildString(entry.text.length + 112) {
        append('{')
        append("\"id\":").append(AiJson.quote(entry.id))
        append(",\"text\":").append(AiJson.quote(entry.text))
        append(",\"createdAtMs\":").append(entry.createdAtMs)
        append(",\"updatedAtMs\":").append(entry.updatedAtMs)
        append('}')
    }

    fun decode(json: String): QuickPhraseEntry? {
        val obj = AiJson.parseObjectOrNull(json) ?: return null
        val id = (obj["id"] as? String)?.trim().orEmpty()
        val text = obj["text"] as? String ?: return null
        val createdAtMs = (obj["createdAtMs"] as? Number)?.toLong() ?: return null
        val updatedAtMs = (obj["updatedAtMs"] as? Number)?.toLong() ?: createdAtMs
        if (id.isEmpty() || text.isEmpty()) return null
        return QuickPhraseEntry(
            id = id,
            text = text,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
        )
    }
}
