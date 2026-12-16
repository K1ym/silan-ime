package io.silan.ime.ai

/**
 * Deterministic post-processing for model output to strip format drift from small/fast models:
 * - residual `<think>` / `<thought>` / `<thinking>` blocks
 * - outer Markdown code fences
 * - chatty preambles ("改写如下：", "好的，润色结果：", etc.) without harming genuine replies
 * - wrapping paired quotes not present in the source text
 * - prefix overlap and multi-line spillover for sentence completions
 */
object AiOutputSanitizer {
    private val THOUGHT_BLOCK_REGEX = Regex(
        "(?is)^\\s*<(think|thought|thinking)>.*?</\\1>\\s*",
    )
    private val UNCLOSED_THOUGHT_REGEX = Regex(
        "(?is)^\\s*<(think|thought|thinking)>.*$",
    )
    private val FENCE_REGEX = Regex(
        "^```[a-zA-Z0-9_-]*\\s*\\r?\\n([\\s\\S]*?)\\r?\\n?```\\s*$",
    )
    private val INLINE_FENCE_REGEX = Regex(
        "^```([\\s\\S]*?)```\\s*$",
    )

    // Matches explicit meta-preambles like "改写如下：", "好的，润色结果：\n", "回复如下：", "整理如下："
    private val META_PREAMBLE_REGEX = Regex(
        "^(?:(?:好的|没问题|当然|可以)[，,、！!\\s]*)?(?:以下(?:是|为您(?:提供)?的)?)?(?:改写|润色|整理|翻译|缩短|回复|草稿|续写)(?:后的内容|结果|内容|版本)?(?:如下)?[：:]\\s*\\r?\\n?",
    )

    // Matches "好的：\n..." or "没问题\n..." when clearly separated from body by colon or newline,
    // while keeping genuine inline replies such as "好的，明天见".
    private val ACK_PREAMBLE_REGEX = Regex(
        "^(?:好的|没问题|当然)(?:[：:]\\s*\\r?\\n?|[，,！!。]?\\s*\\r?\\n+)",
    )

    private val ASSIST_PREAMBLE_REGEX = Regex(
        "^(?:(?:好的|没问题|当然)[，,！!\\s]*)?(?:我来帮你|为你|帮您)(?:改写|润色|整理|翻译|缩短|起草|写)[^：:\\r\\n]*[：:]\\s*\\r?\\n?",
    )

    private val QUOTE_PAIRS: List<Pair<Char, Char>> = listOf(
        '"' to '"',
        '“' to '”',
        '「' to '」',
        '『' to '』',
    )

    /** Cleans Rewrite / AskSilan final output. */
    fun sanitize(raw: String, originalText: String? = null): String {
        var text = stripThoughtBlocks(raw).trim()
        if (text.isEmpty()) return ""

        text = stripOuterFence(text)
        text = stripPreamble(text)
        text = stripOuterFence(text)

        if (!isWrappedInPairedQuotes(originalText?.trim().orEmpty())) {
            text = stripWrappingPairedQuotes(text)
        }
        return text.trim()
    }

    /**
     * Cleans real-time sentence completion output:
     * - strips fences / preambles / wrapping quotes
     * - keeps only the first line
     * - trims any overlapping prefix (`k >= 2` chars) already present at the end of [textBeforeCursor]
     */
    fun sanitizeCompletion(raw: String, textBeforeCursor: String): String {
        val cleanedWithoutTrim = stripThoughtBlocks(raw)
        val hadLeadingSpace = cleanedWithoutTrim.startsWith(" ")
        var text = sanitize(cleanedWithoutTrim, originalText = null)
        if (text.isEmpty()) return ""

        // Keep only the first non-empty line; drop any multi-line spillover.
        val newlineIdx = text.indexOfFirst { it == '\n' || it == '\r' }
        if (newlineIdx >= 0) {
            text = text.substring(0, newlineIdx).trimEnd()
        }
        if (text.isEmpty()) return ""

        // Re-attach a single leading space for English word boundaries if the model emitted one.
        if (hadLeadingSpace &&
            textBeforeCursor.isNotEmpty() &&
            isAsciiWordChar(textBeforeCursor.last()) &&
            isAsciiWordChar(text.first())
        ) {
            text = " $text"
        }

        // Remove overlapping suffix of textBeforeCursor from the start of completion (k >= 2).
        text = stripPrefixOverlap(text, textBeforeCursor)
        if (text.isBlank()) return ""

        // If overlap stripping left only leading punctuation-less space or empty, keep single space only when needed.
        return text.trimEnd()
    }

    const val VOICE_POLISH_LENGTH_RATIO_CAP = 2.5
    const val VOICE_POLISH_LENGTH_SLACK_CHARS = 40

    /**
     * Returns true when [polished] expanded abnormally relative to [rawTranscript]
     * (`polished.length > max(raw * 2.5, raw + 40)`), indicating hallucination or answering a question.
     */
    fun isVoicePolishLengthExcessive(polished: String, rawTranscript: String): Boolean {
        val rawLen = rawTranscript.trim().length
        val cap = maxOf(rawLen * VOICE_POLISH_LENGTH_RATIO_CAP, (rawLen + VOICE_POLISH_LENGTH_SLACK_CHARS).toDouble())
        return polished.length.toDouble() > cap
    }

    /**
     * Cleans VoicePolish output using [sanitize] and applies the empty + anti-bloat guard.
     * Returns null when the output should be discarded in favor of [rawTranscript].
     */
    fun sanitizeVoicePolish(raw: String, rawTranscript: String): String? {
        val cleaned = sanitize(raw, originalText = rawTranscript)
        if (cleaned.isBlank()) return null
        if (isVoicePolishLengthExcessive(cleaned, rawTranscript)) return null
        return cleaned
    }

    internal fun stripThoughtBlocks(input: String): String {
        var text = input
        while (true) {
            val next = THOUGHT_BLOCK_REGEX.replaceFirst(text, "")
            if (next.length == text.length) break
            text = next
        }
        if (UNCLOSED_THOUGHT_REGEX.matches(text)) {
            return ""
        }
        return text
    }

    internal fun stripOuterFence(input: String): String {
        val trimmed = input.trim()
        val multiline = FENCE_REGEX.matchEntire(trimmed)
        if (multiline != null) return multiline.groupValues[1].trim()
        val inline = INLINE_FENCE_REGEX.matchEntire(trimmed)
        if (inline != null) return inline.groupValues[1].trim()
        return trimmed
    }

    internal fun stripPreamble(input: String): String {
        var text = input.trimStart()
        repeat(2) {
            val prev = text
            text = META_PREAMBLE_REGEX.replaceFirst(text, "").trimStart()
            text = ASSIST_PREAMBLE_REGEX.replaceFirst(text, "").trimStart()
            text = ACK_PREAMBLE_REGEX.replaceFirst(text, "").trimStart()
            if (text == prev) return text
        }
        return text
    }

    internal fun stripWrappingPairedQuotes(input: String): String {
        val text = input.trim()
        if (text.length < 2) return text
        for ((open, close) in QUOTE_PAIRS) {
            if (text.first() == open && text.last() == close) {
                if (isSingleEnclosingPair(text, open, close)) {
                    return text.substring(1, text.length - 1).trim()
                }
            }
        }
        return text
    }

    internal fun stripPrefixOverlap(completion: String, textBeforeCursor: String): String {
        if (completion.length < 2 || textBeforeCursor.length < 2) return completion

        // Check direct suffix-prefix overlap first (k >= 2).
        val directK = longestSuffixPrefixOverlap(textBeforeCursor, completion)
        if (directK >= 2) {
            return completion.substring(directK)
        }

        // Also catch overlap when completion starts with a leading space that is absent at the cursor.
        if (completion.startsWith(" ")) {
            val trimmedStart = completion.trimStart()
            val trimmedK = longestSuffixPrefixOverlap(textBeforeCursor, trimmedStart)
            if (trimmedK >= 2) {
                return trimmedStart.substring(trimmedK)
            }
        }
        return completion
    }

    private fun longestSuffixPrefixOverlap(before: String, after: String): Int {
        val maxK = minOf(before.length, after.length)
        for (k in maxK downTo 2) {
            if (before.regionMatches(before.length - k, after, 0, k)) {
                return k
            }
        }
        return 0
    }

    private fun isWrappedInPairedQuotes(text: String): Boolean {
        if (text.length < 2) return false
        return QUOTE_PAIRS.any { (open, close) ->
            text.first() == open && text.last() == close && isSingleEnclosingPair(text, open, close)
        }
    }

    /** Returns true only if the opening quote at index 0 is closed for the first time at the last char. */
    private fun isSingleEnclosingPair(text: String, open: Char, close: Char): Boolean {
        if (open == close) {
            // Symmetric quote ("): enclosing only if no other quote appears inside.
            return text.indexOf(close, startIndex = 1) == text.length - 1
        }
        var depth = 0
        for (i in text.indices) {
            when (text[i]) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i == text.length - 1
                }
            }
        }
        return false
    }

    private fun isAsciiWordChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
}
