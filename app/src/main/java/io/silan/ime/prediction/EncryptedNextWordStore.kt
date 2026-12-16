package io.silan.ime.prediction

import android.content.Context
import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.Executor

/**
 * Local-only AES-256-GCM encrypted Chinese bigram model stored under `noBackupFilesDir`.
 *
 * Follows [io.silan.ime.clipboard.EncryptedClipboardStore]'s Keystore + atomic temp-file pattern:
 * - Zero plaintext ever touches disk; the entire table is encrypted as `v1:<base64(IV || ct+tag)>`.
 * - Learns `(prevWord, nextWord)` pairs from non-sensitive Chinese commits only.
 * - Ranks user-learned continuations by descending frequency then recency, ahead of optional
 *   openly licensed seed continuations from [seedTableProvider].
 * - Long-press removal deletes a learned pair and records a bounded tombstone so suppressed seed
 *   pairs stay hidden unless explicitly typed again later.
 * - Strictly bounds distinct prefixes, continuations per prefix, total learned pairs, and tombstones.
 */
class EncryptedNextWordStore internal constructor(
    private val file: File,
    private val cipher: SecretCipher,
    private val seedTableProvider: () -> NextWordSeedTable = { NextWordSeedTable.EMPTY },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val persistExecutor: Executor = Executor { it.run() },
    private val maxPrefixes: Int = MAX_PREFIXES,
    private val maxNextPerPrefix: Int = MAX_NEXT_PER_PREFIX,
    private val maxTotalPairs: Int = MAX_TOTAL_PAIRS,
    private val maxSuppressedTotal: Int = MAX_SUPPRESSED_TOTAL,
) {
    private data class BigramStat(
        var count: Int,
        var lastUsedMs: Long,
    )

    private data class PersistSnapshot(
        val generation: Long,
        val payload: String?,
    )

    private val lock = Any()
    private val ioLock = Any()
    private var loaded = false
    private var persistGeneration = 0L

    private val learned = HashMap<String, LinkedHashMap<String, BigramStat>>()
    private val suppressed = LinkedHashMap<String, LinkedHashSet<String>>()

    /** Preloads the encrypted store from disk so subsequent typing lookups stay lock-free of I/O. */
    fun warmUp() {
        synchronized(lock) {
            ensureLoadedLocked()
        }
    }

    /** Records a committed Chinese word transition `(prevWord -> nextWord)` unless sensitive/invalid. */
    fun recordPair(
        prevWord: String?,
        nextWord: String?,
        isSensitiveEditor: Boolean = false,
        nowMs: Long = clockMs(),
    ): Boolean = synchronized(lock) {
        if (isSensitiveEditor) return@synchronized false
        val prev = prevWord?.trim().orEmpty()
        val next = nextWord?.trim().orEmpty()
        if (!isTrackableWord(prev) || !isTrackableWord(next)) return@synchronized false

        ensureLoadedLocked()

        // Explicitly typing a previously suppressed pair re-enables it.
        suppressed[prev]?.let { blocked ->
            blocked.remove(next)
            if (blocked.isEmpty()) suppressed.remove(prev)
        }

        val bucket = learned.getOrPut(prev) { LinkedHashMap() }
        val existing = bucket[next]
        if (existing != null) {
            existing.count = (existing.count + 1).coerceAtMost(MAX_PAIR_COUNT)
            existing.lastUsedMs = nowMs
        } else {
            bucket[next] = BigramStat(count = 1, lastUsedMs = nowMs)
        }

        enforceBoundsLocked()
        schedulePersistLocked()
        true
    }

    /**
     * Returns up to [maxResults] ranked next-word suggestions for [prevWord]:
     * user-learned continuations first (by count desc, recency desc), then non-suppressed seed pairs.
     */
    fun suggest(
        prevWord: String?,
        maxResults: Int = DEFAULT_MAX_SUGGESTIONS,
    ): List<String> = synchronized(lock) {
        if (maxResults <= 0) return@synchronized emptyList()
        val prev = prevWord?.trim().orEmpty()
        if (!isTrackableWord(prev)) return@synchronized emptyList()

        ensureLoadedLocked()

        val blocked = suppressed[prev].orEmpty()
        val result = ArrayList<String>(maxResults)
        val seen = HashSet<String>(maxResults * 2)

        val userBucket = learned[prev]
        if (!userBucket.isNullOrEmpty()) {
            val rankedUser = userBucket.entries
                .asSequence()
                .filter { it.key !in blocked }
                .sortedWith(
                    compareByDescending<Map.Entry<String, BigramStat>> { it.value.count }
                        .thenByDescending { it.value.lastUsedMs }
                        .thenBy { it.key },
                )
            for (entry in rankedUser) {
                if (result.size >= maxResults) break
                if (seen.add(entry.key)) {
                    result.add(entry.key)
                }
            }
        }

        if (result.size < maxResults) {
            val seeded = seedTableProvider().lookup(prev)
            for (word in seeded) {
                if (result.size >= maxResults) break
                if (word !in blocked && seen.add(word)) {
                    result.add(word)
                }
            }
        }

        result
    }

    /**
     * Removes `(prevWord, nextWord)` from learned bigrams and suppresses it if present in the seed.
     * Returns true if any learned entry was removed or a new suppression tombstone was recorded.
     */
    fun removePair(prevWord: String?, nextWord: String?): Boolean = synchronized(lock) {
        val prev = prevWord?.trim().orEmpty()
        val next = nextWord?.trim().orEmpty()
        if (!isTrackableWord(prev) || !isTrackableWord(next)) return@synchronized false

        ensureLoadedLocked()

        var changed = false
        learned[prev]?.let { bucket ->
            if (bucket.remove(next) != null) {
                changed = true
                if (bucket.isEmpty()) learned.remove(prev)
            }
        }

        val inSeed = next in seedTableProvider().lookup(prev)
        if (inSeed) {
            val blocked = suppressed.getOrPut(prev) { LinkedHashSet() }
            if (blocked.add(next)) {
                changed = true
            }
        }

        if (changed) {
            enforceBoundsLocked()
            schedulePersistLocked()
        }
        changed
    }

    /** Wipes every learned pair and suppression tombstone in memory and on disk. */
    fun clear(): Int = synchronized(lock) {
        ensureLoadedLocked()
        val removed = learnedPairCountLocked() + suppressedPairCountLocked()
        learned.clear()
        suppressed.clear()
        loaded = true
        schedulePersistLocked()
        removed
    }

    fun learnedPairCount(): Int = synchronized(lock) {
        ensureLoadedLocked()
        learnedPairCountLocked()
    }

    fun suppressedPairCount(): Int = synchronized(lock) {
        ensureLoadedLocked()
        suppressedPairCountLocked()
    }

    fun prefixCount(): Int = synchronized(lock) {
        ensureLoadedLocked()
        learned.size
    }

    override fun toString(): String = synchronized(lock) {
        "EncryptedNextWordStore(prefixes=${learned.size}, learnedPairs=${learnedPairCountLocked()}, suppressed=${suppressedPairCountLocked()})"
    }

    private fun learnedPairCountLocked(): Int {
        var total = 0
        for (bucket in learned.values) total += bucket.size
        return total
    }

    private fun suppressedPairCountLocked(): Int {
        var total = 0
        for (set in suppressed.values) total += set.size
        return total
    }

    private fun enforceBoundsLocked(): Boolean {
        var changed = false

        // 1. Cap continuations per prefix (keep highest count, then most recent).
        val prefixIter = learned.entries.iterator()
        while (prefixIter.hasNext()) {
            val (_, bucket) = prefixIter.next()
            if (bucket.isEmpty()) {
                prefixIter.remove()
                changed = true
                continue
            }
            if (bucket.size > maxNextPerPrefix) {
                val kept = bucket.entries
                    .sortedWith(
                        compareByDescending<Map.Entry<String, BigramStat>> { it.value.count }
                            .thenByDescending { it.value.lastUsedMs }
                            .thenBy { it.key },
                    )
                    .take(maxNextPerPrefix)
                bucket.clear()
                for (entry in kept) {
                    bucket[entry.key] = entry.value
                }
                changed = true
            }
        }

        // 2. Cap distinct prefixes (evict least-recently-used prefix).
        if (learned.size > maxPrefixes) {
            val rankedPrefixes = learned.entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, LinkedHashMap<String, BigramStat>>> { entry ->
                        entry.value.values.maxOfOrNull { it.lastUsedMs } ?: Long.MIN_VALUE
                    }.thenByDescending { entry ->
                        entry.value.values.sumOf { it.count }
                    }.thenBy { it.key },
                )
                .take(maxPrefixes)
            learned.clear()
            for (entry in rankedPrefixes) {
                learned[entry.key] = entry.value
            }
            changed = true
        }

        // 3. Cap total learned pairs across all prefixes (evict lowest count, then oldest).
        val totalPairs = learnedPairCountLocked()
        if (totalPairs > maxTotalPairs) {
            data class FlatPair(val prev: String, val next: String, val stat: BigramStat)
            val all = ArrayList<FlatPair>(totalPairs)
            for ((prev, bucket) in learned) {
                for ((next, stat) in bucket) {
                    all.add(FlatPair(prev, next, stat))
                }
            }
            val kept = all
                .sortedWith(
                    compareByDescending<FlatPair> { it.stat.count }
                        .thenByDescending { it.stat.lastUsedMs }
                        .thenBy { it.prev }
                        .thenBy { it.next },
                )
                .take(maxTotalPairs)
            learned.clear()
            for (item in kept) {
                learned.getOrPut(item.prev) { LinkedHashMap() }[item.next] = item.stat
            }
            changed = true
        }

        // 4. Cap suppression tombstones (FIFO eviction of oldest).
        var totalSuppressed = suppressedPairCountLocked()
        if (totalSuppressed > maxSuppressedTotal) {
            var toDrop = totalSuppressed - maxSuppressedTotal
            val supIter = suppressed.entries.iterator()
            while (supIter.hasNext() && toDrop > 0) {
                val (_, set) = supIter.next()
                val itemIter = set.iterator()
                while (itemIter.hasNext() && toDrop > 0) {
                    itemIter.next()
                    itemIter.remove()
                    toDrop--
                }
                if (set.isEmpty()) supIter.remove()
            }
            changed = true
        }

        return changed
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        learned.clear()
        suppressed.clear()
        if (!file.exists() || !file.isFile) return

        val rawEnvelope = runCatching {
            file.readText(StandardCharsets.UTF_8).trim()
        }.getOrElse {
            deleteFilesLocked()
            return
        }
        if (rawEnvelope.isEmpty()) return

        val plaintext = decryptEnvelope(rawEnvelope)
        if (plaintext == null) {
            deleteFilesLocked()
            return
        }

        var dirty = false
        for (rawLine in plaintext.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val cols = line.split('\t')
            when (cols.firstOrNull()) {
                "L" -> {
                    if (cols.size != 5) {
                        dirty = true
                        continue
                    }
                    val prev = cols[1]
                    val next = cols[2]
                    val count = cols[3].toIntOrNull()
                    val lastUsed = cols[4].toLongOrNull()
                    if (!isTrackableWord(prev) || !isTrackableWord(next) || count == null || count <= 0 || lastUsed == null) {
                        dirty = true
                        continue
                    }
                    learned.getOrPut(prev) { LinkedHashMap() }[next] = BigramStat(
                        count = count.coerceAtMost(MAX_PAIR_COUNT),
                        lastUsedMs = lastUsed,
                    )
                }
                "S" -> {
                    if (cols.size != 3) {
                        dirty = true
                        continue
                    }
                    val prev = cols[1]
                    val next = cols[2]
                    if (!isTrackableWord(prev) || !isTrackableWord(next)) {
                        dirty = true
                        continue
                    }
                    suppressed.getOrPut(prev) { LinkedHashSet() }.add(next)
                }
                else -> dirty = true
            }
        }
        if (enforceBoundsLocked() || dirty) {
            schedulePersistLocked()
        }
    }

    private fun serializeLocked(): String? {
        if (learned.isEmpty() && suppressed.isEmpty()) return null
        val sb = StringBuilder()
        for ((prev, bucket) in learned) {
            for ((next, stat) in bucket) {
                sb.append("L\t")
                    .append(prev).append('\t')
                    .append(next).append('\t')
                    .append(stat.count).append('\t')
                    .append(stat.lastUsedMs).append('\n')
            }
        }
        for ((prev, set) in suppressed) {
            for (next in set) {
                sb.append("S\t")
                    .append(prev).append('\t')
                    .append(next).append('\n')
            }
        }
        return sb.toString()
    }

    private fun schedulePersistLocked() {
        persistGeneration++
        val snapshot = PersistSnapshot(
            generation = persistGeneration,
            payload = serializeLocked(),
        )
        persistExecutor.execute {
            persistSnapshot(snapshot)
        }
    }

    private fun persistSnapshot(snapshot: PersistSnapshot) {
        synchronized(ioLock) {
            val latest = synchronized(lock) { persistGeneration }
            if (snapshot.generation < latest) return
            val payload = snapshot.payload
            if (payload == null) {
                deleteFilesLocked()
                return
            }
            val envelope = encryptPayload(payload) ?: return
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tmp = tempFile()
            runCatching {
                FileOutputStream(tmp).use { fos ->
                    fos.write(envelope.toByteArray(StandardCharsets.UTF_8))
                    fos.write('\n'.code)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }.onFailure {
                runCatching { tmp.delete() }
            }
        }
    }

    private fun encryptPayload(plaintext: String): String? = try {
        val bytes = plaintext.toByteArray(StandardCharsets.UTF_8)
        val envelope = cipher.encrypt(bytes)
        SecretStore.ENVELOPE_PREFIX + SecretStore.encodeBase64(envelope)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun decryptEnvelope(envelope: String): String? {
        if (!envelope.startsWith(SecretStore.ENVELOPE_PREFIX)) return null
        return try {
            val payload = SecretStore.decodeBase64(envelope.substring(SecretStore.ENVELOPE_PREFIX.length))
            if (payload.size <= SecretStore.GCM_IV_LENGTH_BYTES + SecretStore.GCM_TAG_LENGTH_BYTES) {
                return null
            }
            String(cipher.decrypt(payload), StandardCharsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun deleteFilesLocked() {
        runCatching { if (file.exists()) file.delete() }
        runCatching {
            val tmp = tempFile()
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun tempFile(): File = File(file.parentFile, "${file.name}.tmp")

    companion object {
        const val STORE_FILE_NAME = "ime-next-word-model.enc"
        const val DEFAULT_MAX_SUGGESTIONS = 10
        const val MAX_WORD_LENGTH = 12
        const val MAX_PREFIXES = 512
        const val MAX_NEXT_PER_PREFIX = 12
        const val MAX_TOTAL_PAIRS = 2048
        const val MAX_SUPPRESSED_TOTAL = 512
        const val MAX_PAIR_COUNT = 1_000_000

        /** True when [word] is a non-empty pure Chinese word within the safe length bound. */
        fun isTrackableWord(word: String): Boolean {
            if (word.isEmpty() || word.length > MAX_WORD_LENGTH) return false
            for (ch in word) {
                if (ch !in '\u4e00'..'\u9fff') return false
            }
            return true
        }

        fun create(
            context: Context,
            seedTableProvider: () -> NextWordSeedTable,
            persistExecutor: Executor,
        ): EncryptedNextWordStore {
            val dir = context.applicationContext.noBackupFilesDir
            return EncryptedNextWordStore(
                file = File(dir, STORE_FILE_NAME),
                cipher = SecretStore.androidKeyStoreCipher(),
                seedTableProvider = seedTableProvider,
                persistExecutor = persistExecutor,
            )
        }
    }
}
