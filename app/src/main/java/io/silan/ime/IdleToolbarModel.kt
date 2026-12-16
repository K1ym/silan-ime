package io.silan.ime

/**
 * Ordered entry model for the CandidateBar idle toolbar (Direction A1 "静默线标").
 * Final order per design board A1: 剪贴板 → 表情 → 编辑 → 常用语 → 设置.
 */
enum class IdleToolbarItemId {
    CLIPBOARD,
    EMOJI,
    EDIT,
    PHRASES,
    SETTINGS,
}

data class IdleToolbarItem(
    val id: IdleToolbarItemId,
    val contentDescription: String,
) {
    companion object {
        val DEFAULT_ITEMS: List<IdleToolbarItem> = listOf(
            IdleToolbarItem(IdleToolbarItemId.CLIPBOARD, "剪贴板"),
            IdleToolbarItem(IdleToolbarItemId.EMOJI, "表情"),
            IdleToolbarItem(IdleToolbarItemId.EDIT, "编辑"),
            IdleToolbarItem(IdleToolbarItemId.PHRASES, "常用语"),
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
