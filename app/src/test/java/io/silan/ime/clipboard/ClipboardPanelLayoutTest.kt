package io.silan.ime.clipboard

import io.silan.ime.IdleToolbarItem
import io.silan.ime.IdleToolbarItemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardPanelLayoutTest {

    private fun entry(id: String, pinned: Boolean = false) = ClipboardEntry(
        id = id,
        text = "text-$id",
        copiedAtMs = 1_000L,
        pinned = pinned,
    )

    @Test
    fun splitPartitionFlowsLeftBlockThenRightBlock() {
        val empty = partitionSplitClipboardItems(emptyList(), emptyList())
        assertTrue(empty.leftPinned.isEmpty() && empty.leftRecent.isEmpty() && empty.rightPinned.isEmpty() && empty.rightRecent.isEmpty())

        val single = partitionSplitClipboardItems(emptyList(), listOf(entry("r1")))
        assertEquals(listOf("r1"), single.leftRecent.map { it.id })
        assertTrue(single.rightRecent.isEmpty())

        val five = partitionSplitClipboardItems(
            pinned = listOf(entry("p1", true), entry("p2", true)),
            recent = listOf(entry("r1"), entry("r2"), entry("r3")),
        )
        assertEquals(listOf("p1", "p2"), five.leftPinned.map { it.id })
        assertEquals(listOf("r1"), five.leftRecent.map { it.id })
        assertTrue(five.rightPinned.isEmpty())
        assertEquals(listOf("r2", "r3"), five.rightRecent.map { it.id })

        val pinnedOverflow = partitionSplitClipboardItems(
            pinned = listOf(entry("p1", true), entry("p2", true), entry("p3", true), entry("p4", true)),
            recent = listOf(entry("r1"), entry("r2")),
        )
        assertEquals(listOf("p1", "p2", "p3"), pinnedOverflow.leftPinned.map { it.id })
        assertTrue(pinnedOverflow.leftRecent.isEmpty())
        assertEquals(listOf("p4"), pinnedOverflow.rightPinned.map { it.id })
        assertEquals(listOf("r1", "r2"), pinnedOverflow.rightRecent.map { it.id })
    }

    @Test
    fun defaultIdleToolbarContainsAllFiveItemsInBoardOrder() {
        assertEquals(
            listOf(
                IdleToolbarItemId.CLIPBOARD,
                IdleToolbarItemId.EMOJI,
                IdleToolbarItemId.EDIT,
                IdleToolbarItemId.PHRASES,
                IdleToolbarItemId.SETTINGS,
            ),
            IdleToolbarItem.DEFAULT_ITEMS.map { it.id },
        )
    }
}
