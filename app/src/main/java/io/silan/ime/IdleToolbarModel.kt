package io.silan.ime

/**
 * Ordered entry model for the CandidateBar idle toolbar (Direction A1 "静默线标").
 * Later M6 batches append entries (e.g. edit panel, emoji, quick phrases) to [IdleToolbarItem.DEFAULT_ITEMS]
 * without shipping placeholders or dead buttons ahead of their panels.
 */
enum class IdleToolbarItemId {
    CLIPBOARD,
    EDIT,
    SETTINGS,
}

data class IdleToolbarItem(
    val id: IdleToolbarItemId,
    val contentDescription: String,
) {
    companion object {
        val DEFAULT_ITEMS: List<IdleToolbarItem> = listOf(
            IdleToolbarItem(IdleToolbarItemId.CLIPBOARD, "剪贴板"),
            IdleToolbarItem(IdleToolbarItemId.EDIT, "编辑"),
            IdleToolbarItem(IdleToolbarItemId.SETTINGS, "设置"),
        )
    }
}

sealed interface IdleToolbarState {
    data object Hidden : IdleToolbarState

    data class Visible(
        val items: List<IdleToolbarItem> = IdleToolbarItem.DEFAULT_ITEMS,
        val expanded: Boolean = true,
    ) : IdleToolbarState
}
