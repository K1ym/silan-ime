package io.silan.ime.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class QuickPasteControllerTest {

    @Test
    fun enforcesTwoMinuteWindowStrictly() {
        val kv = InMemoryClipboardKeyValueStore()
        val prefs = ClipboardPrefs(kv)
        val now = AtomicLong(1_000_000L)
        val controller = QuickPasteController(prefs = prefs, clockMs = { now.get() })

        val clip = ClipboardEntry(id = "c1", text = "北京市朝阳区建国路 89 号", copiedAtMs = 1_000_000L)

        // Exactly at 1m59.999s -> visible.
        now.set(1_000_000L + QuickPasteController.QUICK_PASTE_WINDOW_MS - 1L)
        controller.onKeyboardOpened(clip, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertTrue(controller.state is QuickPasteBarState.Visible)

        // Exactly at 2m00.000s -> hidden.
        val clip2 = ClipboardEntry(id = "c2", text = "older text", copiedAtMs = 1_000_000L)
        now.set(1_000_000L + QuickPasteController.QUICK_PASTE_WINDOW_MS)
        controller.onKeyboardOpened(clip2, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertEquals(QuickPasteBarState.Hidden, controller.state)

        // Future timestamp (clock skew) -> hidden.
        val futureClip = ClipboardEntry(id = "c3", text = "future", copiedAtMs = now.get() + 5_000L)
        controller.onKeyboardOpened(futureClip, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertEquals(QuickPasteBarState.Hidden, controller.state)
    }

    @Test
    fun showsEachClipAtMostOnceAcrossMemoryAndPrefs() {
        val kv = InMemoryClipboardKeyValueStore()
        val now = AtomicLong(500_000L)
        val clip = ClipboardEntry(id = "clip-once", text = "Let's move the sync to Thursday", copiedAtMs = 490_000L)

        val controller1 = QuickPasteController(prefs = ClipboardPrefs(kv), clockMs = { now.get() })
        controller1.onKeyboardOpened(clip, aiConfigured = true, editorAllowsAi = true, uiIsZh = true)
        val visible = controller1.state as QuickPasteBarState.Visible
        assertEquals("clip-once", visible.clipId)
        assertEquals(1, visible.aiChips.size)
        assertFalse(visible.toString().contains("Thursday"))

        // Paste consumes the clip.
        assertEquals(clip.text, controller1.consumeForPaste())
        assertEquals(QuickPasteBarState.Hidden, controller1.state)

        // Reopening even in a fresh controller instance backed by the same prefs never shows it again.
        val controller2 = QuickPasteController(prefs = ClipboardPrefs(kv), clockMs = { now.get() })
        controller2.onKeyboardOpened(clip, aiConfigured = true, editorAllowsAi = true, uiIsZh = true)
        assertEquals(QuickPasteBarState.Hidden, controller2.state)

        // A dismissed clip also never shows again.
        val clipDismiss = ClipboardEntry(id = "clip-dismiss", text = "dismiss me", copiedAtMs = 495_000L)
        controller2.onKeyboardOpened(clipDismiss, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertTrue(controller2.state is QuickPasteBarState.Visible)
        controller2.dismiss()
        assertEquals(QuickPasteBarState.Hidden, controller2.state)

        val controller3 = QuickPasteController(prefs = ClipboardPrefs(kv), clockMs = { now.get() })
        controller3.onKeyboardOpened(clipDismiss, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertEquals(QuickPasteBarState.Hidden, controller3.state)

        // Closing the keyboard after showing consumes the clip so it shows at most once.
        val clipClose = ClipboardEntry(id = "clip-close", text = "close me", copiedAtMs = 498_000L)
        controller3.onKeyboardOpened(clipClose, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertTrue(controller3.state is QuickPasteBarState.Visible)
        controller3.onKeyboardClosed()
        assertEquals(QuickPasteBarState.Hidden, controller3.state)
        controller3.onKeyboardOpened(clipClose, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertEquals(QuickPasteBarState.Hidden, controller3.state)
    }

    @Test
    fun dismissesImmediatelyOnTypingAndRespectsDisabledHistory() {
        val kv = InMemoryClipboardKeyValueStore()
        val prefs = ClipboardPrefs(kv)
        val now = AtomicLong(200_000L)
        val controller = QuickPasteController(prefs = prefs, clockMs = { now.get() })

        val clip = ClipboardEntry(id = "clip-type", text = "line 1\nline 2", copiedAtMs = 195_000L)
        controller.onKeyboardOpened(clip, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        val visible = controller.state as QuickPasteBarState.Visible
        assertEquals("line 1 line 2", visible.previewText)

        // Restarting input for the same clip keeps it visible.
        controller.onKeyboardOpened(clip, aiConfigured = false, editorAllowsAi = true, uiIsZh = true, restarting = true)
        assertTrue(controller.state is QuickPasteBarState.Visible)

        // Any typing action dismisses and consumes it.
        controller.onUserTypingOrAction()
        assertEquals(QuickPasteBarState.Hidden, controller.state)
        assertNull(controller.consumeForPaste())
        controller.onKeyboardOpened(clip, aiConfigured = false, editorAllowsAi = true, uiIsZh = true)
        assertEquals(QuickPasteBarState.Hidden, controller.state)

        // When clipboard history is disabled, fresh clips never show.
        prefs.setEnabled(false)
        val freshClip = ClipboardEntry(id = "clip-disabled", text = "hello", copiedAtMs = 199_000L)
        controller.onKeyboardOpened(freshClip, aiConfigured = true, editorAllowsAi = true, uiIsZh = true)
        assertEquals(QuickPasteBarState.Hidden, controller.state)
    }
}
