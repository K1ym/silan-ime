package io.silan.ime.prediction

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight, zero-network offline English word predictor & typo corrector.
 *
 * Backed by the already-bundled Rime English dictionaries (`silan_en_ext.dict.yaml` +
 * `silan_en.aosp.dict.yaml`) with:
 * - O(log N) binary-search prefix completion ranked by word weight
 * - Canonical casing preservation for proper/tech nouns (`GitHub`, `TypeScript`, `iOS`, `Silan`)
 * - User capitalization mirroring (`Hel` -> `Hello`, `HTTP` -> `HTTPS`)
 * - Fast 1-edit (adjacent transposition / single substitution / deletion) typo correction
 *   for common English slips (`teh` -> `the`, `recieve` -> `receive`, `dont` -> `don't`)
 */
class EnglishWordPredictor internal constructor(
    entries: List<WordEntry>,
) {
    data class WordEntry(
        val lowerKey: String,
        val display: String,
        val weight: Int,
        val hasCanonicalCase: Boolean = display.any { it.isUpperCase() },
    )

    private val sortedByKey: Array<WordEntry>
    private val exactByKey: HashMap<String, WordEntry>

    init {
        val dedup = HashMap<String, WordEntry>(entries.size)
        for (entry in entries) {
            val prev = dedup[entry.lowerKey]
            if (prev == null || entry.weight > prev.weight || (entry.weight == prev.weight && entry.hasCanonicalCase && !prev.hasCanonicalCase)) {
                dedup[entry.lowerKey] = entry
            }
        }
        exactByKey = dedup
        val list = dedup.values.toMutableList()
        list.sortBy { it.lowerKey }
        sortedByKey = list.toTypedArray()
    }

    val wordCount: Int
        get() = sortedByKey.size

    /**
     * Returns up to [maxResults] ranked suggestions for the currently typed English [prefix].
     * Returns an empty list for empty, overly long, or non-letter prefixes.
     */
    fun suggest(prefix: String, maxResults: Int = DEFAULT_MAX_SUGGESTIONS): List<String> {
        if (maxResults <= 0 || sortedByKey.isEmpty()) return emptyList()
        val raw = prefix.trim()
        if (raw.length < MIN_PREFIX_LEN || raw.length > MAX_PREFIX_LEN) return emptyList()
        if (!isValidEnglishToken(raw)) return emptyList()

        val lower = raw.lowercase(Locale.US)
        val userAllCaps = raw.length >= 2 && raw.all { !it.isLetter() || it.isUpperCase() }
        val userCapitalized = !userAllCaps && raw[0].isUpperCase()

        val matches = ArrayList<ScoredCandidate>(maxResults * 3)
        val seenKeys = HashSet<String>(maxResults * 4)

        // 1. Exact match first (useful for canonical casing like "github" -> "GitHub" or "dont" -> "don't").
        exactByKey[lower]?.let { exact ->
            if (seenKeys.add(exact.lowerKey)) {
                matches.add(ScoredCandidate(exact, score = exact.weight + EXACT_MATCH_BONUS))
            }
        }

        // 2. Binary-search prefix range in sortedByKey.
        val startIdx = lowerBound(lower)
        var i = startIdx
        var scanned = 0
        while (i < sortedByKey.size && scanned < MAX_PREFIX_SCAN) {
            val entry = sortedByKey[i]
            if (!entry.lowerKey.startsWith(lower)) break
            if (seenKeys.add(entry.lowerKey)) {
                val lenPenalty = (entry.lowerKey.length - lower.length) * 2
                matches.add(ScoredCandidate(entry, score = entry.weight - lenPenalty))
            }
            i++
            scanned++
        }

        // 3. Built-in contraction shortcuts (including 2-letter "im" -> "I'm", "id" -> "I'd").
        CONTRACTION_MAP[lower]?.let { target ->
            val targetKey = target.lowercase(Locale.US)
            if (seenKeys.add(targetKey)) {
                matches.add(
                    ScoredCandidate(
                        WordEntry(
                            lowerKey = targetKey,
                            display = target,
                            weight = 250,
                            hasCanonicalCase = target.any { it.isUpperCase() },
                        ),
                        score = 240,
                    ),
                )
            }
        }

        // 4. 1-edit typo fallback when prefix matches are sparse.
        if (matches.size < maxResults && lower.length >= 3) {
            collectEditDistance1Matches(lower, seenKeys, matches)
        }

        if (matches.isEmpty()) return emptyList()

        matches.sortWith(
            compareByDescending<ScoredCandidate> { it.score }
                .thenBy { it.entry.lowerKey.length }
                .thenBy { it.entry.lowerKey },
        )

        val results = ArrayList<String>(maxResults)
        val seenDisplay = HashSet<String>(maxResults * 2)
        for (item in matches) {
            if (results.size >= maxResults) break
            val formatted = formatCasing(item.entry, userCapitalized, userAllCaps)
            if (seenDisplay.add(formatted)) {
                results.add(formatted)
            }
        }
        return results
    }

    private fun collectEditDistance1Matches(
        lower: String,
        seenKeys: HashSet<String>,
        out: MutableList<ScoredCandidate>,
    ) {
        fun tryCandidate(key: String, penalty: Int) {
            val hit = exactByKey[key] ?: return
            if (seenKeys.add(hit.lowerKey)) {
                out.add(ScoredCandidate(hit, score = hit.weight - penalty))
            }
        }

        // Adjacent character transpositions (e.g., "teh" -> "the", "recieve" -> "receive").
        val chars = lower.toCharArray()
        for (i in 0 until chars.size - 1) {
            if (chars[i] == chars[i + 1]) continue
            val tmp = chars[i]
            chars[i] = chars[i + 1]
            chars[i + 1] = tmp
            tryCandidate(String(chars), penalty = 35)
            chars[i + 1] = chars[i]
            chars[i] = tmp
        }

        // Single-character deletion (accidental extra key, e.g., "thhe" -> "the").
        if (lower.length >= 4) {
            val sb = StringBuilder(lower.length - 1)
            for (i in lower.indices) {
                sb.setLength(0)
                sb.append(lower, 0, i)
                sb.append(lower, i + 1, lower.length)
                tryCandidate(sb.toString(), penalty = 45)
            }
        }
    }

    private fun formatCasing(
        entry: WordEntry,
        userCapitalized: Boolean,
        userAllCaps: Boolean,
    ): String = when {
        userAllCaps -> entry.display.uppercase(Locale.US)
        entry.hasCanonicalCase -> entry.display
        userCapitalized -> entry.display.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
        }
        else -> entry.display
    }

    private fun lowerBound(prefix: String): Int {
        var lo = 0
        var hi = sortedByKey.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sortedByKey[mid].lowerKey < prefix) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    private data class ScoredCandidate(
        val entry: WordEntry,
        val score: Int,
    )

    companion object {
        const val DEFAULT_MAX_SUGGESTIONS = 5
        const val MIN_PREFIX_LEN = 2
        const val MAX_PREFIX_LEN = 28
        private const val MAX_PREFIX_SCAN = 256
        private const val EXACT_MATCH_BONUS = 60

        val EMPTY = EnglishWordPredictor(emptyList())

        private val CONTRACTION_MAP = mapOf(
            "dont" to "don't",
            "doesnt" to "doesn't",
            "didnt" to "didn't",
            "cant" to "can't",
            "wont" to "won't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "havent" to "haven't",
            "hasnt" to "hasn't",
            "hadnt" to "hadn't",
            "im" to "I'm",
            "ive" to "I've",
            "id" to "I'd",
            "ill" to "I'll",
            "youre" to "you're",
            "youve" to "you've",
            "theyre" to "they're",
            "thats" to "that's",
            "whats" to "what's",
            "lets" to "let's",
        )

        fun isValidEnglishToken(token: String): Boolean {
            if (token.isEmpty()) return false
            var hasLetter = false
            for (ch in token) {
                when {
                    ch in 'a'..'z' || ch in 'A'..'Z' -> hasLetter = true
                    ch == '\'' -> Unit
                    else -> return false
                }
            }
            return hasLetter
        }

        /** Extracts the active English word immediately before the cursor, or null if none. */
        fun extractTrailingEnglishPrefix(textBeforeCursor: CharSequence?): String? {
            if (textBeforeCursor.isNullOrEmpty()) return null
            var start = textBeforeCursor.length
            while (start > 0) {
                val ch = textBeforeCursor[start - 1]
                if (ch in 'a'..'z' || ch in 'A'..'Z' || ch == '\'') {
                    start--
                } else {
                    break
                }
            }
            val token = textBeforeCursor.subSequence(start, textBeforeCursor.length).toString()
            return if (token.length in MIN_PREFIX_LEN..MAX_PREFIX_LEN && isValidEnglishToken(token)) token else null
        }

        /** Parses a Rime `.dict.yaml` TSV stream (`word\tcode\tweight`) up to [maxEntries]. */
        fun parseRimeDictYaml(
            input: InputStream,
            maxEntries: Int = 20_000,
            weightBoost: Int = 0,
        ): List<WordEntry> {
            val out = ArrayList<WordEntry>(minOf(maxEntries, 2048))
            var inBody = false
            BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val rawLine = reader.readLine() ?: break
                    val line = rawLine.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    if (!inBody) {
                        if (line == "...") inBody = true
                        continue
                    }
                    val parts = line.split('\t')
                    val display = parts[0].trim()
                    if (display.length < 2 || display.length > MAX_PREFIX_LEN) continue
                    if (!isValidEnglishToken(display)) continue
                    val key = if (parts.size >= 2 && parts[1].isNotBlank()) {
                        parts[1].trim().lowercase(Locale.US)
                    } else {
                        display.lowercase(Locale.US)
                    }
                    if (!isValidEnglishToken(key)) continue
                    val baseWeight = parts.getOrNull(2)?.trim()?.toIntOrNull() ?: 100
                    out.add(
                        WordEntry(
                            lowerKey = key,
                            display = display,
                            weight = baseWeight + weightBoost,
                        ),
                    )
                    if (out.size >= maxEntries) break
                }
            }
            return out
        }
    }
}

/** Process-wide background loader for [EnglishWordPredictor] from bundled Rime English dicts. */
object EnglishWordRuntime {
    private const val TAG = "SilanEnPredict"
    private const val EXT_DICT_ASSET = "rime/silan_en_ext.dict.yaml"
    private const val AOSP_DICT_ASSET = "rime/silan_en.aosp.dict.yaml"

    @Volatile
    private var predictorInstance: EnglishWordPredictor = EnglishWordPredictor.EMPTY

    private val loadQueued = AtomicBoolean(false)

    private val loaderExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "silan-en-dict").apply { isDaemon = true }
    }

    fun predictor(): EnglishWordPredictor = predictorInstance

    fun warmUpAsync(context: Context) {
        if (!loadQueued.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        loaderExecutor.execute {
            val combined = ArrayList<EnglishWordPredictor.WordEntry>(16_384)
            runCatching {
                appCtx.assets.open(EXT_DICT_ASSET).use { stream ->
                    combined.addAll(
                        EnglishWordPredictor.parseRimeDictYaml(
                            input = stream,
                            maxEntries = 4_000,
                            weightBoost = 40,
                        ),
                    )
                }
            }.onFailure {
                Log.w(TAG, "Optional ext English dict unavailable")
            }
            runCatching {
                appCtx.assets.open(AOSP_DICT_ASSET).use { stream ->
                    combined.addAll(
                        EnglishWordPredictor.parseRimeDictYaml(
                            input = stream,
                            maxEntries = 16_000,
                            weightBoost = 0,
                        ),
                    )
                }
            }.onFailure {
                Log.w(TAG, "AOSP English dict unavailable")
            }
            if (combined.isNotEmpty()) {
                predictorInstance = EnglishWordPredictor(combined)
                Log.d(TAG, "Loaded English predictor words=${predictorInstance.wordCount}")
            }
        }
    }
}
