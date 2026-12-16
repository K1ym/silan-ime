package io.silan.ime.clipboard

import io.silan.ime.ai.RewriteAction

/**
 * Pure heuristic selecting up to 2 AI action chips for a recently copied clip:
 * - Only offered when AI is configured and allowed for the current editor.
 * - A bare URL gets NO AI chip.
 * - Mostly non-CJK letters and >= 3 words -> 「翻译」 (to Chinese when UI is zh, else English).
 * - Length >= 120 chars -> 「总结」.
 */
object ClipboardAiHeuristic {
    const val MIN_TRANSLATE_WORDS = 3
    const val MIN_SUMMARIZE_CHARS = 120
    const val MAX_CHIPS = 2
    private const val MIN_NON_CJK_LETTER_RATIO = 0.65f

    private val SCHEME_URL_REGEX = Regex(
        "^(https?|ftp)://[^\\s]+$",
        RegexOption.IGNORE_CASE,
    )
    private val BARE_DOMAIN_URL_REGEX = Regex(
        "^(www\\.)?[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+(?::\\d{1,5})?(?:/[^\\s]*)?$",
        RegexOption.IGNORE_CASE,
    )
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun resolveChips(
        rawText: String,
        aiConfigured: Boolean,
        editorAllowsAi: Boolean = true,
        uiIsZh: Boolean = true,
    ): List<QuickPasteAiChip> {
        if (!aiConfigured || !editorAllowsAi) return emptyList()
        val text = rawText.trim()
        if (text.isEmpty()) return emptyList()
        if (isBareUrl(text)) return emptyList()

        val chips = ArrayList<QuickPasteAiChip>(MAX_CHIPS)
        val targetLang = if (uiIsZh) "zh" else "en"

        if (shouldOfferTranslate(text)) {
            chips.add(
                QuickPasteAiChip(
                    label = RewriteAction.CLIPBOARD_TRANSLATE.label,
                    rewriteAction = RewriteAction.CLIPBOARD_TRANSLATE,
                    targetLanguage = targetLang,
                ),
            )
        }
        if (text.length >= MIN_SUMMARIZE_CHARS && chips.size < MAX_CHIPS) {
            chips.add(
                QuickPasteAiChip(
                    label = RewriteAction.CLIPBOARD_SUMMARIZE.label,
                    rewriteAction = RewriteAction.CLIPBOARD_SUMMARIZE,
                    targetLanguage = targetLang,
                ),
            )
        }
        return chips
    }

    internal fun isBareUrl(trimmed: String): Boolean {
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it.isWhitespace() }) return false
        if (SCHEME_URL_REGEX.matches(trimmed)) return true
        return BARE_DOMAIN_URL_REGEX.matches(trimmed)
    }

    internal fun shouldOfferTranslate(trimmed: String): Boolean {
        var cjkLetters = 0
        var nonCjkLetters = 0
        for (c in trimmed) {
            if (isCjkChar(c)) {
                cjkLetters++
            } else if (c.isLetter()) {
                nonCjkLetters++
            }
        }
        val totalLetters = cjkLetters + nonCjkLetters
        if (totalLetters == 0 || nonCjkLetters == 0) return false
        val nonCjkRatio = nonCjkLetters.toFloat() / totalLetters.toFloat()
        if (nonCjkRatio < MIN_NON_CJK_LETTER_RATIO) return false

        val words = trimmed.split(WHITESPACE_REGEX).count { token ->
            token.any { it.isLetter() && !isCjkChar(it) }
        }
        return words >= MIN_TRANSLATE_WORDS
    }

    private fun isCjkChar(c: Char): Boolean {
        val code = c.code
        return code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0xF900..0xFAFF ||
            code in 0x3040..0x30FF ||
            code in 0xAC00..0xD7AF
    }
}
