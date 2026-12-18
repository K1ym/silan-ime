package io.silan.ime.clipboard

import android.content.Context
import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.Executor

/**
 * Local-only AES-256-GCM encrypted clipboard history store under `noBackupFilesDir`.
 *
 * Mirrors [io.silan.ime.data.EncryptedTypingBuffer]'s Keystore + atomic temp-file pattern:
 * - No plaintext ever touches disk; each entry is encrypted as `v1:<base64(IV || ciphertext+tag)>`.
 * - Keeps the [maxUnpinned] (30) most recent unpinned items with NO time-based expiry.
 * - Pinned items are never evicted and capped at [maxPinned] (10).
 * - Deduplicates by exact trimmed text: re-copying moves the item to the top and preserves pin state.
 * - Skips empty text, sensitive clips (`IS_SENSITIVE`), and copies while a sensitive editor is active.
 * - Disabling history stops capture and wipes all stored items and files.
 */
class EncryptedClipboardStore internal constructor(
    private val file: File,
    private val cipher: SecretCipher,
    private val isEnabled: () -> Boolean = { true },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val maxUnpinned: Int = MAX_UNPINNED,
    private val maxPinned: Int = MAX_PINNED,
    private val persistExecutor: Executor = Executor { it.run() },
) {
    private data class StoredRow(
        val entry: ClipboardEntry,
        val encryptedLine: String,
    )

    private data class PersistSnapshot(
        val generation: Long,
        val encryptedLines: List<String>,
    )

    private val lock = Any()
    private val ioLock = Any()
    private var loaded = false
    private var persistGeneration = 0L
    private val rows = ArrayList<StoredRow>()

    /** Preloads and decrypts stored clipboard entries off the UI thread. */
    fun warmUp() {
        synchronized(lock) {
            if (!isEnabled()) return
            ensureLoadedLocked()
        }
    }

    /**
     * Captures plain clipboard [rawText] if allowed.
     *
     * When [isResync] is true (called on `onStartInputView`), an already-stored identical text with
     * the same or unknown timestamp is treated as already captured so its [ClipboardEntry.id] and
     * [ClipboardEntry.copiedAtMs] stay stable for the 2-minute quick-paste window.
     */
    fun record(
        rawText: String?,
        copiedAtMs: Long = clockMs(),
        isSensitiveClip: Boolean = false,
        isSensitiveEditor: Boolean = false,
        isResync: Boolean = false,
        hasExplicitTimestamp: Boolean = false,
    ): ClipboardEntry? = synchronized(lock) {
        if (!isEnabled()) return@synchronized null
        if (isSensitiveClip || isSensitiveEditor) return@synchronized null
        val trimmed = rawText?.trim().orEmpty()
        if (trimmed.isEmpty()) return@synchronized null

        ensureLoadedLocked()
        val effectiveTime = if (copiedAtMs > 0L) copiedAtMs else clockMs()
        val existingIdx = rows.indexOfFirst { it.entry.text == trimmed }
        if (existingIdx >= 0) {
            val existing = rows[existingIdx].entry
            val sameTimestamp = hasExplicitTimestamp && existing.copiedAtMs == effectiveTime
            if (sameTimestamp || (isResync && !hasExplicitTimestamp)) {
                return@synchronized null
            }
            if (isResync && effectiveTime <= existing.copiedAtMs) {
                return@synchronized null
            }
            val updated = ClipboardEntry(
                id = idGenerator(),
                text = trimmed,
                copiedAtMs = effectiveTime,
                pinned = existing.pinned,
            )
            val encrypted = encryptEntry(updated) ?: return@synchronized null
            rows.removeAt(existingIdx)
            rows.add(0, StoredRow(updated, encrypted))
            sortAndEnforceBoundsLocked()
            persistLocked()
            return@synchronized updated
        }

        val created = ClipboardEntry(
            id = idGenerator(),
            text = trimmed,
            copiedAtMs = effectiveTime,
            pinned = false,
        )
        val encrypted = encryptEntry(created) ?: return@synchronized null
        rows.add(0, StoredRow(created, encrypted))
        sortAndEnforceBoundsLocked()
        persistLocked()
        created
    }

    fun pinnedEntries(): List<ClipboardEntry> = synchronized(lock) {
        if (!isEnabled()) return@synchronized emptyList()
        ensureLoadedLocked()
        rows.asSequence()
            .map { it.entry }
            .filter { it.pinned }
            .sortedByDescending { it.copiedAtMs }
            .toList()
    }

    fun recentEntries(): List<ClipboardEntry> = synchronized(lock) {
        if (!isEnabled()) return@synchronized emptyList()
        ensureLoadedLocked()
        rows.asSequence()
            .map { it.entry }
            .filter { !it.pinned }
            .sortedByDescending { it.copiedAtMs }
            .toList()
    }

    fun allEntries(): List<ClipboardEntry> = synchronized(lock) {
        if (!isEnabled()) return@synchronized emptyList()
        ensureLoadedLocked()
        rows.map { it.entry }
    }

    fun totalCount(): Int = synchronized(lock) {
        if (!isEnabled()) return@synchronized 0
        ensureLoadedLocked()
        rows.size
    }

    fun unpinnedCount(): Int = synchronized(lock) {
        if (!isEnabled()) return@synchronized 0
        ensureLoadedLocked()
        rows.count { !it.entry.pinned }
    }

    fun newestEntry(): ClipboardEntry? = synchronized(lock) {
        if (!isEnabled()) return@synchronized null
        ensureLoadedLocked()
        rows.maxByOrNull { it.entry.copiedAtMs }?.entry
    }

    /**
     * Sets pinned status for [id]. Returns false if [id] does not exist or pinning would exceed
     * [maxPinned] (10). Unpinning enforces [maxUnpinned] (30) eviction on the oldest unpinned item.
     */
    fun setPinned(id: String, pinned: Boolean): Boolean = synchronized(lock) {
        if (!isEnabled()) return@synchronized false
        ensureLoadedLocked()
        val idx = rows.indexOfFirst { it.entry.id == id }
        if (idx < 0) return@synchronized false
        val current = rows[idx].entry
        if (current.pinned == pinned) return@synchronized true
        if (pinned && rows.count { it.entry.pinned } >= maxPinned) {
            return@synchronized false
        }
        val updated = current.copy(pinned = pinned)
        val encrypted = encryptEntry(updated) ?: return@synchronized false
        rows[idx] = StoredRow(updated, encrypted)
        sortAndEnforceBoundsLocked()
        persistLocked()
        true
    }

    fun togglePin(id: String): Boolean = synchronized(lock) {
        if (!isEnabled()) return@synchronized false
        ensureLoadedLocked()
        val current = rows.firstOrNull { it.entry.id == id }?.entry ?: return@synchronized false
        setPinned(id, !current.pinned)
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        val removed = rows.removeAll { it.entry.id == id }
        if (removed) {
            persistLocked()
        }
        removed
    }

    /** Clears all unpinned items while preserving every pinned item. */
    fun clearUnpinned(): Int = synchronized(lock) {
        ensureLoadedLocked()
        val before = rows.size
        rows.removeAll { !it.entry.pinned }
        val removed = before - rows.size
        if (removed > 0) {
            persistLocked()
        }
        removed
    }

    /** Wipes every item (pinned + unpinned) and removes encrypted files from disk. */
    fun clearAll(): Int = synchronized(lock) {
        ensureLoadedLocked()
        val removed = rows.size
        rows.clear()
        loaded = true
        persistLocked()
        removed
    }

    /** Called when user disables clipboard history in settings: wipes storage immediately. */
    fun onDisabledWipe(): Int = clearAll()

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        rows.clear()
        if (!file.exists() || !file.isFile) return

        val lines = runCatching {
            file.readLines(StandardCharsets.UTF_8)
        }.getOrElse {
            deleteFilesLocked()
            return
        }

        var dirty = false
        val seenTexts = HashSet<String>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val entry = decryptLine(line)
            if (entry == null || !seenTexts.add(entry.text)) {
                dirty = true
                continue
            }
            rows.add(StoredRow(entry, line))
        }
        if (sortAndEnforceBoundsLocked() || dirty) {
            persistLocked()
        }
    }

    private fun sortAndEnforceBoundsLocked(): Boolean {
        var changed = false
        val pinned = rows.filter { it.entry.pinned }.sortedByDescending { it.entry.copiedAtMs }
        val unpinned = rows.filter { !it.entry.pinned }.sortedByDescending { it.entry.copiedAtMs }

        val keptPinned = if (pinned.size > maxPinned) {
            changed = true
            pinned.take(maxPinned)
        } else {
            pinned
        }
        val keptUnpinned = if (unpinned.size > maxUnpinned) {
            changed = true
            unpinned.take(maxUnpinned)
        } else {
            unpinned
        }
        val combined = ArrayList<StoredRow>(keptPinned.size + keptUnpinned.size)
        combined.addAll(keptPinned)
        combined.addAll(keptUnpinned)
        if (!changed && combined.size == rows.size) {
            for (i in combined.indices) {
                if (combined[i].entry.id != rows[i].entry.id) {
                    changed = true
                    break
                }
            }
        }
        rows.clear()
        rows.addAll(combined)
        return changed
    }

    private fun encryptEntry(entry: ClipboardEntry): String? = try {
        val plaintext = ClipboardEntryJson.encode(entry).toByteArray(StandardCharsets.UTF_8)
        val envelope = cipher.encrypt(plaintext)
        SecretStore.ENVELOPE_PREFIX + SecretStore.encodeBase64(envelope)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun decryptLine(line: String): ClipboardEntry? {
        if (!line.startsWith(SecretStore.ENVELOPE_PREFIX)) return null
        return try {
            val payload = SecretStore.decodeBase64(line.substring(SecretStore.ENVELOPE_PREFIX.length))
            if (payload.size <= SecretStore.GCM_IV_LENGTH_BYTES + SecretStore.GCM_TAG_LENGTH_BYTES) {
                return null
            }
            val plaintext = cipher.decrypt(payload)
            ClipboardEntryJson.decode(String(plaintext, StandardCharsets.UTF_8))
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun persistLocked() {
        persistGeneration++
        val snapshot = PersistSnapshot(
            generation = persistGeneration,
            encryptedLines = rows.map { it.encryptedLine },
        )
        persistExecutor.execute {
            persistSnapshot(snapshot)
        }
    }

    private fun persistSnapshot(snapshot: PersistSnapshot) {
        synchronized(ioLock) {
            val latest = synchronized(lock) { persistGeneration }
            if (snapshot.generation < latest) return
            if (snapshot.encryptedLines.isEmpty()) {
                deleteFilesLocked()
                return
            }
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tmp = tempFile()
            runCatching {
                FileOutputStream(tmp).use { fos ->
                    for (line in snapshot.encryptedLines) {
                        fos.write(line.toByteArray(StandardCharsets.UTF_8))
                        fos.write('\n'.code)
                    }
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

    private fun deleteFilesLocked() {
        runCatching { if (file.exists()) file.delete() }
        runCatching {
            val tmp = tempFile()
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun tempFile(): File = File(file.parentFile, "${file.name}.tmp")

    companion object {
        const val STORE_FILE_NAME = "ime-clipboard-history.enc"
        const val MAX_UNPINNED = 30
        const val MAX_PINNED = 10

        fun create(
            context: Context,
            prefs: ClipboardPrefs,
            persistExecutor: Executor = Executor { it.run() },
        ): EncryptedClipboardStore {
            val dir = context.applicationContext.noBackupFilesDir
            return EncryptedClipboardStore(
                file = File(dir, STORE_FILE_NAME),
                cipher = SecretStore.androidKeyStoreCipher(),
                isEnabled = { prefs.isEnabled() },
                persistExecutor = persistExecutor,
            )
        }
    }
}
