package io.silan.ime.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class AiOutputSanitizerTest {

    @Test
    fun stripsThoughtBlocksAndMarkdownFences() {
        val raw = "<think>先分析一下语气</think>\n```text\n明天下午三点会议室见。\n```"
        assertEquals("明天下午三点会议室见。", AiOutputSanitizer.sanitize(raw))

        assertEquals(
            "Hello world",
            AiOutputSanitizer.sanitize("<thought>thinking...</thought>```Hello world```"),
        )
        assertEquals("", AiOutputSanitizer.sanitize("<think>unclosed reasoning"))
    }

    @Test
    fun stripsChattyPreamblesWhileKeepingGenuineReplies() {
        assertEquals("明天下午三点开会。", AiOutputSanitizer.sanitize("改写如下：明天下午三点开会。"))
        assertEquals("明天下午三点开会。", AiOutputSanitizer.sanitize("好的，润色结果：\n明天下午三点开会。"))
        assertEquals("See you at 3 PM.", AiOutputSanitizer.sanitize("翻译结果: See you at 3 PM."))
        assertEquals("周四下午可以。", AiOutputSanitizer.sanitize("回复如下：\n周四下午可以。"))
        assertEquals("周四下午可以。", AiOutputSanitizer.sanitize("好的：\n周四下午可以。"))
        assertEquals("周四下午可以。", AiOutputSanitizer.sanitize("没问题\n周四下午可以。"))

        // Genuine Chinese chat replies starting with "好的" must not be damaged.
        assertEquals("好的，明天见。", AiOutputSanitizer.sanitize("好的，明天见。"))
        assertEquals("好的收到，辛苦了！", AiOutputSanitizer.sanitize("好的收到，辛苦了！"))
    }

    @Test
    fun stripsWrappingQuotesOnlyWhenNotPresentInOriginal() {
        assertEquals("这个方案不错。", AiOutputSanitizer.sanitize("“这个方案不错。”", originalText = "这个方案挺好的"))
        assertEquals("这个方案不错。", AiOutputSanitizer.sanitize("「这个方案不错。」", originalText = "这个方案挺好的"))
        assertEquals("Looks good.", AiOutputSanitizer.sanitize("\"Looks good.\"", originalText = "LGTM"))

        // Preserve quotes when the source itself was wrapped in quotes.
        assertEquals(
            "“这个方案不错。”",
            AiOutputSanitizer.sanitize("“这个方案不错。”", originalText = "“这个方案挺好的”"),
        )

        // Never corrupt strings containing two separate quoted segments.
        assertEquals(
            "“A”和“B”都需要修改",
            AiOutputSanitizer.sanitize("“A”和“B”都需要修改", originalText = "A和B都要改"),
        )
    }

    @Test
    fun completionTrimsOverlapMultiLineSpilloverAndPreservesEnglishSpace() {
        // Overlap >= 2 chars at cursor boundary is trimmed.
        assertEquals(
            "会议室过一下方案",
            AiOutputSanitizer.sanitizeCompletion("下午三点在会议室过一下方案", "明天下午三点在"),
        )
        assertEquals(
            "现在方便吗？",
            AiOutputSanitizer.sanitizeCompletion("没看到现在方便吗？", "不好意思刚才在开会，没看到"),
        )
        // Full echo collapses to empty string.
        assertEquals(
            "",
            AiOutputSanitizer.sanitizeCompletion("明天下午三点在", "明天下午三点在"),
        )
        // Multi-line spillover keeps only the first sentence/line.
        assertEquals(
            "会议室见吧。",
            AiOutputSanitizer.sanitizeCompletion("会议室见吧。\n顺便带上电脑。", "明天下午三点在"),
        )
        // Meaningful leading space for English word boundary is preserved.
        assertEquals(
            " this PR when you have a moment?",
            AiOutputSanitizer.sanitizeCompletion(" this PR when you have a moment?", "Could you please take a look at"),
        )
        // Already ended with space -> no duplicate leading space.
        assertEquals(
            "this PR?",
            AiOutputSanitizer.sanitizeCompletion(" this PR?", "Could you please take a look at "),
        )
    }
}
