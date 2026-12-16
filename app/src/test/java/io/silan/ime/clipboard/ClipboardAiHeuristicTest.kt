package io.silan.ime.clipboard

import io.silan.ime.ai.RewriteAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardAiHeuristicTest {

    @Test
    fun returnsNoChipsWhenAiUnconfiguredOrEditorBlocked() {
        val text = "Let's move the design sync to Thursday afternoon if everyone is available."
        assertTrue(ClipboardAiHeuristic.resolveChips(text, aiConfigured = false, editorAllowsAi = true).isEmpty())
        assertTrue(ClipboardAiHeuristic.resolveChips(text, aiConfigured = true, editorAllowsAi = false).isEmpty())
    }

    @Test
    fun bareUrlsGetNoAiChipsEvenWhenLong() {
        val urls = listOf(
            "https://github.com/silan-app/silan-ime/pull/142",
            "http://example.com/docs/getting-started",
            "www.silan.io/docs/guide",
            "docs.silan.io/v2/reference/" + "segment-".repeat(25),
            "https://example.com/very/long/url/with/many/path/segments/and/query?foo=bar&baz=" + "x".repeat(120),
        )
        for (url in urls) {
            val chips = ClipboardAiHeuristic.resolveChips(url, aiConfigured = true, editorAllowsAi = true, uiIsZh = true)
            assertTrue("Expected no AI chips for bare URL: $url", chips.isEmpty())
        }
    }

    @Test
    fun offersTranslateForMostlyNonCjkWithAtLeastThreeWordsAndRespectsUiLocale() {
        val enSentence = "Let's move the design sync to Thursday 3pm."

        val zhUiChips = ClipboardAiHeuristic.resolveChips(enSentence, aiConfigured = true, uiIsZh = true)
        assertEquals(1, zhUiChips.size)
        assertEquals(RewriteAction.CLIPBOARD_TRANSLATE, zhUiChips[0].rewriteAction)
        assertEquals("翻译", zhUiChips[0].label)
        assertEquals("zh", zhUiChips[0].targetLanguage)

        val enUiChips = ClipboardAiHeuristic.resolveChips(enSentence, aiConfigured = true, uiIsZh = false)
        assertEquals(1, enUiChips.size)
        assertEquals(RewriteAction.CLIPBOARD_TRANSLATE, enUiChips[0].rewriteAction)
        assertEquals("en", enUiChips[0].targetLanguage)

        // Fewer than 3 words -> no translate.
        assertTrue(ClipboardAiHeuristic.resolveChips("hello world", aiConfigured = true).isEmpty())

        // Mostly CJK or Chinese sentence with a few English tech terms -> no translate.
        assertTrue(ClipboardAiHeuristic.resolveChips("北京市朝阳区建国路 89 号院 12 号楼", aiConfigured = true).isEmpty())
        assertTrue(ClipboardAiHeuristic.resolveChips("今天把 React PR 和 API 文档都看完了", aiConfigured = true).isEmpty())
    }

    @Test
    fun offersSummarizeAt120CharsAndCapsAtTwoChips() {
        val shortZh = "这是一段不超过一百二十字的中文消息。".repeat(6) // 108 chars
        assertTrue(shortZh.length < 120)
        assertTrue(ClipboardAiHeuristic.resolveChips(shortZh, aiConfigured = true).isEmpty())

        val longZh = "这是一段超过一百二十字的中文长文，用来测试快捷粘贴芯片在达到阈值时是否自动出现总结动作。".repeat(4)
        assertTrue(longZh.length >= 120)
        val zhChips = ClipboardAiHeuristic.resolveChips(longZh, aiConfigured = true, uiIsZh = true)
        assertEquals(1, zhChips.size)
        assertEquals(RewriteAction.CLIPBOARD_SUMMARIZE, zhChips[0].rewriteAction)
        assertEquals("总结", zhChips[0].label)

        // Long English text triggers both Translate and Summarize (max 2, never "记到 Silan").
        val longEn = "We reviewed the keyboard toolbar layout and decided to keep monochrome stroke icons on the idle bar, " +
            "store up to thirty recent clips locally with AES-GCM encryption, and surface quick-paste chips briefly."
        assertTrue(longEn.length >= 120)
        val both = ClipboardAiHeuristic.resolveChips(longEn, aiConfigured = true, uiIsZh = true)
        assertEquals(
            listOf(RewriteAction.CLIPBOARD_TRANSLATE, RewriteAction.CLIPBOARD_SUMMARIZE),
            both.map { it.rewriteAction },
        )
        assertTrue(both.size <= ClipboardAiHeuristic.MAX_CHIPS)
    }
}
