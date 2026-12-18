package io.silan.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceVisibilityAndLayoutCacheTest {

    @Test
    fun layoutsCacheReturnsIdenticalReferenceForRepeatedRequests() {
        Layouts.clearCacheForTest()

        val l1 = Layouts.letters(zh = true, returnLabel = "发送")
        val l2 = Layouts.letters(zh = true, returnLabel = "发送")
        val l3 = Layouts.letters(zh = false, returnLabel = "发送")
        assertSame("identical letters args should hit cache", l1, l2)
        assertNotSame("different zh flag should produce distinct layout", l1, l3)

        val s1 = Layouts.symbols(zh = true, returnLabel = "换行", page = 0)
        val s2 = Layouts.symbols(zh = true, returnLabel = "换行", page = 0)
        val s3 = Layouts.symbols(zh = true, returnLabel = "换行", page = 1)
        assertSame(s1, s2)
        assertNotSame(s1, s3)

        val n1 = Layouts.numpad(NumpadVariant.PHONE, zh = true, returnLabel = "完成")
        val n2 = Layouts.numpad(NumpadVariant.PHONE, zh = true, returnLabel = "完成")
        val n3 = Layouts.numpad(NumpadVariant.NUMBER, zh = true, returnLabel = "完成")
        assertSame(n1, n2)
        assertNotSame(n1, n3)
    }

    @Test
    fun surfaceVisibilityResolverEnforcesPrecedenceAndBaseVisibility() {
        val base = SurfaceVisibilityResolver.resolve(
            gridExpanded = false,
            askPanelVisible = false,
            rewritePanelVisible = false,
            clipboardPanelOpen = false,
            editPanelOpen = false,
            emojiPanelOpen = false,
            quickPhrasePanelOpen = false,
        )
        assertEquals(ActiveImeSurface.KEYBOARD, base.activeSurface)
        assertTrue(base.showCandidateBar)
        assertTrue(base.showKeyboard)

        // Rewrite preview keeps candidate bar visible while hiding keyboard.
        val rewrite = SurfaceVisibilityResolver.resolve(
            gridExpanded = false,
            askPanelVisible = false,
            rewritePanelVisible = true,
            clipboardPanelOpen = true,
            editPanelOpen = true,
            emojiPanelOpen = false,
            quickPhrasePanelOpen = false,
        )
        assertEquals(ActiveImeSurface.REWRITE, rewrite.activeSurface)
        assertTrue(rewrite.showCandidateBar)
        assertFalse(rewrite.showKeyboard)

        // Candidate grid wins over every other panel and hides both bar and keyboard.
        val grid = SurfaceVisibilityResolver.resolve(
            gridExpanded = true,
            askPanelVisible = true,
            rewritePanelVisible = true,
            clipboardPanelOpen = true,
            editPanelOpen = true,
            emojiPanelOpen = true,
            quickPhrasePanelOpen = true,
        )
        assertEquals(ActiveImeSurface.CANDIDATE_GRID, grid.activeSurface)
        assertFalse(grid.showCandidateBar)
        assertFalse(grid.showKeyboard)

        val emoji = SurfaceVisibilityResolver.resolve(
            gridExpanded = false,
            askPanelVisible = false,
            rewritePanelVisible = false,
            clipboardPanelOpen = false,
            editPanelOpen = false,
            emojiPanelOpen = true,
            quickPhrasePanelOpen = true,
        )
        assertEquals(ActiveImeSurface.EMOJI, emoji.activeSurface)
        assertFalse(emoji.showCandidateBar)
        assertFalse(emoji.showKeyboard)
    }
}
