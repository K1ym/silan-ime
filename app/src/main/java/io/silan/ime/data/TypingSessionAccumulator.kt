package io.silan.ime.data

import io.silan.ime.ai.AppScene
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.ai.EditorSignal
import java.util.Locale
import java.util.UUID

/**
 * Pure-Kotlin noise and sensitive-content filter applied before any event enters the local
 * encrypted buffer.
 */
object TypingTextFilter {
    const val MIN_COMMITTED_CODE_POINTS = 4
    const val MAX_EVENT_TEXT_CHARS = 4_000

    private val PEM_KEY_REGEX = Regex("-----BEGIN [A-Z0-9 ]*KEY-----")
    private val API_KEY_REGEX = Regex(
        "(?<![A-Za-z0-9_-])(" +
            "sk-[A-Za-z0-9_-]{16,}|" +
            "ghp_[A-Za-z0-9]{20,}|" +
            "github_pat_[A-Za-z0-9_]{20,}|" +
            "AIza[0-9A-Za-z_-]{20,}|" +
            "AKIA[0-9A-Z]{16}|" +
            "xox[baprs]-[A-Za-z0-9-]{10,}" +
            ")(?![A-Za-z0-9_-])",
    )
    private val CARD_CANDIDATE_REGEX = Regex("(?<!\\d)(?:\\d[ -]?){15,18}\\d(?!\\d)")

    /**
     * Normalizes and validates [rawText] for [kind]. Returns null when the text should be dropped
     * (too short, pure digits/symbols, or contains credentials/keys/card numbers).
     */
    fun sanitizeOrNull(rawText: String, kind: TypingEventKind): String? {
        val normalized = rawText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        if (normalized.isEmpty()) return null
        val bounded = truncateSafely(normalized, MAX_EVENT_TEXT_CHARS)

        if (kind == TypingEventKind.COMMITTED_TEXT) {
            val codePoints = bounded.codePointCount(0, bounded.length)
            if (codePoints < MIN_COMMITTED_CODE_POINTS) return null
            if (!containsLetterOrIdeograph(bounded)) return null
        }

        if (containsSensitiveSecret(bounded)) return null
        return bounded
    }

    fun containsSensitiveSecret(text: String): Boolean {
        if (PEM_KEY_REGEX.containsMatchIn(text)) return true
        if (API_KEY_REGEX.containsMatchIn(text)) return true
        for (match in CARD_CANDIDATE_REGEX.findAll(text)) {
            val digits = match.value.filter { it in '0'..'9' }
            if (digits.length in 16..19 && passesLuhn(digits)) {
                return true
            }
        }
        return false
    }

    internal fun passesLuhn(digits: String): Boolean {
        if (digits.length < 13 || digits.any { it !in '0'..'9' }) return false
        var sum = 0
        var doubleIt = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (doubleIt) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleIt = !doubleIt
        }
        return sum % 10 == 0
    }

    private fun containsLetterOrIdeograph(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (Character.isLetter(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun truncateSafely(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end)
    }
}

/**
 * Lightweight in-memory segment accumulator for the currently focused editor.
 *
 * - Never records keystroke streams or deleted drafts (backspace removes trailing characters from
 *   the uncommitted in-memory segment instead of recording edit history).
 * - Flushes final committed sentences on send/enter, newline, editor blur/finish, 500-char ceiling,
 *   or 60-second idle pause.
 * - Zero disk or network I/O; callers dispatch [onEventReady] asynchronously off the key path.
 */
class TypingSessionAccumulator(
    private val onEventReady: (TypingEventRecord) -> Unit,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val lock = Any()
    private val segment = StringBuilder()

    private var active: Boolean = false
    private var currentTier: TypingSyncTier = TypingSyncTier.OFF
    private var currentScene: AppScene = AppScene.GENERAL
    private var currentAppLabel: String? = null
    private var currentPackageName: String? = null
    private var lastActivityMs: Long = 0L

    /** Fast non-blocking check for the key path to skip extra work when capture is off/blocked. */
    val isCaptureActiveForCurrentEditor: Boolean
        get() = synchronized(lock) { active }

    fun onEditorStarted(
        signal: EditorSignal?,
        appLabel: String?,
        userExcludedPackages: Set<String>,
        captureActive: Boolean,
        tier: TypingSyncTier,
        includeAppName: Boolean,
    ) {
        val pendingEvent = synchronized(lock) {
            val flushed = flushLocked()
            resetSessionLocked()
            if (captureActive &&
                tier != TypingSyncTier.OFF &&
                signal != null &&
                !EditorSensitivity.isTypingCaptureBlocked(signal, userExcludedPackages)
            ) {
                active = true
                currentTier = tier
                currentPackageName = signal.packageName?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
                currentScene = EditorSensitivity.resolveAppScene(currentPackageName)
                currentAppLabel = if (includeAppName) appLabel?.trim()?.takeIf { it.isNotEmpty() } else null
            }
            flushed
        }
        if (pendingEvent != null) onEventReady(pendingEvent)
    }

    /** Appends final committed text (Rime commit, direct English/punctuation, raw voice commit). */
    fun onCommittedText(text: String) {
        if (text.isEmpty()) return
        val eventsToEmit = synchronized(lock) {
            if (!active || currentTier != TypingSyncTier.STANDARD) return@synchronized emptyList()
            val out = ArrayList<TypingEventRecord>(2)
            lastActivityMs = clockMs()
            var start = 0
            while (start < text.length) {
                val nlIdx = text.indexOf('\n', start)
                if (nlIdx < 0) {
                    segment.append(text, start, text.length)
                    if (segment.length >= MAX_SEGMENT_CHARS) {
                        flushLocked()?.let(out::add)
                    }
                    break
                } else {
                    if (nlIdx > start) {
                        segment.append(text, start, nlIdx)
                    }
                    flushLocked()?.let(out::add)
                    start = nlIdx + 1
                }
            }
            out
        }
        for (event in eventsToEmit) {
            onEventReady(event)
        }
    }

    /**
     * Reflects a user backspace on the uncommitted in-memory segment so deleted drafts are never
     * recorded.
     */
    fun onBackspace(codePoints: Int = 1) {
        if (codePoints <= 0) return
        synchronized(lock) {
            if (!active || segment.isEmpty()) return
            var remaining = codePoints
            while (remaining > 0 && segment.isNotEmpty()) {
                val lastIdx = segment.length - 1
                val cut = if (lastIdx > 0 && Character.isLowSurrogate(segment[lastIdx]) &&
                    Character.isHighSurrogate(segment[lastIdx - 1])
                ) {
                    2
                } else {
                    1
                }
                segment.setLength(segment.length - cut)
                remaining--
            }
            lastActivityMs = clockMs()
        }
    }

    /** Discards the in-memory uncommitted segment when the user clears text/selection. */
    fun onClearDraft() {
        synchronized(lock) {
            segment.setLength(0)
        }
    }

    /** Natural sentence boundary: user pressed Send / Go / Done / Enter. */
    fun onSendOrEnter() {
        val event = synchronized(lock) { flushLocked() }
        if (event != null) onEventReady(event)
    }

    /** Flushes the in-memory segment if the editor has been idle for >= [IDLE_FLUSH_MS]. */
    fun onIdleTick(nowMs: Long = clockMs()) {
        val event = synchronized(lock) {
            if (!active || segment.isEmpty()) return@synchronized null
            if (nowMs - lastActivityMs < IDLE_FLUSH_MS) return@synchronized null
            flushLocked()
        }
        if (event != null) onEventReady(event)
    }

    /** Records an accepted AI interaction (allowed in both Tier A and Tier B). */
    fun recordAiInteraction(
        kind: TypingEventKind,
        text: String,
        meta: Map<String, String> = emptyMap(),
    ) {
        require(kind != TypingEventKind.COMMITTED_TEXT) { "Use onCommittedText for committed_text" }
        val event = synchronized(lock) {
            if (!active || currentTier == TypingSyncTier.OFF) return@synchronized null
            val clean = TypingTextFilter.sanitizeOrNull(text, kind) ?: return@synchronized null
            val safeMeta = if (meta.isEmpty()) {
                emptyMap()
            } else {
                val filtered = LinkedHashMap<String, String>(meta.size)
                for ((k, v) in meta) {
                    val trimmedVal = v.trim()
                    if (trimmedVal.isNotEmpty() && !TypingTextFilter.containsSensitiveSecret(trimmedVal)) {
                        filtered[k] = trimmedVal.take(MAX_META_VALUE_CHARS)
                    }
                }
                filtered
            }
            TypingEventRecord(
                clientEventId = idGenerator(),
                kind = kind,
                scene = currentScene.metricTag,
                appLabel = currentAppLabel,
                text = clean,
                meta = safeMeta,
                occurredAtMs = clockMs(),
                localPackageName = currentPackageName,
            )
        }
        if (event != null) onEventReady(event)
    }

    /** Called on `onFinishInputView` / `onFinishInput` / `onDestroy` to flush and clear session state. */
    fun onInputFinished() {
        val event = synchronized(lock) {
            val flushed = flushLocked()
            resetSessionLocked()
            flushed
        }
        if (event != null) onEventReady(event)
    }

    /** Immediately drops in-memory state without emitting anything when capture is turned off. */
    fun onCaptureDisabled() {
        synchronized(lock) {
            resetSessionLocked()
        }
    }

    private fun flushLocked(): TypingEventRecord? {
        if (!active || currentTier != TypingSyncTier.STANDARD || segment.isEmpty()) {
            segment.setLength(0)
            return null
        }
        val raw = segment.toString()
        segment.setLength(0)
        val clean = TypingTextFilter.sanitizeOrNull(raw, TypingEventKind.COMMITTED_TEXT) ?: return null
        return TypingEventRecord(
            clientEventId = idGenerator(),
            kind = TypingEventKind.COMMITTED_TEXT,
            scene = currentScene.metricTag,
            appLabel = currentAppLabel,
            text = clean,
            meta = emptyMap(),
            occurredAtMs = clockMs(),
            localPackageName = currentPackageName,
        )
    }

    private fun resetSessionLocked() {
        segment.setLength(0)
        active = false
        currentTier = TypingSyncTier.OFF
        currentScene = AppScene.GENERAL
        currentAppLabel = null
        currentPackageName = null
        lastActivityMs = 0L
    }

    companion object {
        const val MAX_SEGMENT_CHARS = 500
        const val IDLE_FLUSH_MS = 60_000L
        private const val MAX_META_VALUE_CHARS = 200
    }
}
