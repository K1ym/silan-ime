package io.silan.ime.phrases

import android.content.Context
import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import io.silan.ime.clipboard.ClipboardEntry
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.UUID

/**
 * Local-only AES-256-GCM encrypted quick phrases store under `noBackupFilesDir`.
 *
 * Mirrors [io.silan.ime.clipboard.EncryptedClipboardStore]:
 * - No plaintext ever touches disk; each line is `v1:<base64(IV || ciphertext+tag)>`.
 * - Empty by default (no seed phrases).
 * - Preserves explicit user order, capped at [maxPhrases] (50) and [maxPhraseChars] (500).
 * - Never logs phrase text.
 */
class EncryptedQuickPhraseStore internal constructor(
    private val file: File,
    private val cipher: SecretCipher,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val maxPhrases: Int = MAX_PHRASES,
    private val maxPhraseChars: Int = MAX_PHRASE_CHARS,
) {
    private data class StoredRow(
        val entry: QuickPhraseEntry,
        val encryptedLine: String,
    )

    private val lock = Any()
    private var loaded = false
    private val rows = ArrayList<StoredRow>()

    fun allEntries(): List<QuickPhraseEntry> = synchronized(lock) {
        ensureLoadedLocked()
        rows.map { it.entry }
    }

    fun count(): Int = synchronized(lock) {
        ensureLoadedLocked()
        rows.size
    }

    fun findById(id: String): QuickPhraseEntry? = synchronized(lock) {
        ensureLoadedLocked()
        rows.firstOrNull { it.entry.id == id }?.entry
    }

    fun add(rawText: String?): QuickPhraseAddResult = synchronized(lock) {
        val clean = normalizeText(rawText, maxPhraseChars) ?: return@synchronized QuickPhraseAddResult.Empty
        ensureLoadedLocked()
        rows.firstOrNull { it.entry.text == clean }?.let {
            return@synchronized QuickPhraseAddResult.Duplicate(it.entry)
        }
        if (rows.size >= maxPhrases) {
            return@synchronized QuickPhraseAddResult.Full
        }
        val now = clockMs()
        val created = QuickPhraseEntry(
            id = idGenerator(),
            text = clean,
            createdAtMs = now,
            updatedAtMs = now,
        )
        val encrypted = encryptEntry(created) ?: return@synchronized QuickPhraseAddResult.StorageError
        rows.add(StoredRow(created, encrypted))
        persistLocked()
        QuickPhraseAddResult.Added(created)
    }

    /** Saves a clipboard entry into quick phrases (trimming and applying the 500-char & 50-item caps). */
    fun saveFromClipboardEntry(entry: ClipboardEntry): QuickPhraseAddResult = add(entry.text)

    fun update(id: String, rawText: String?): QuickPhraseUpdateResult = synchronized(lock) {
        val clean = normalizeText(rawText, maxPhraseChars) ?: return@synchronized QuickPhraseUpdateResult.Empty
        ensureLoadedLocked()
        val idx = rows.indexOfFirst { it.entry.id == id }
        if (idx < 0) return@synchronized QuickPhraseUpdateResult.NotFound
        val dupIdx = rows.indexOfFirst { it.entry.id != id && it.entry.text == clean }
        if (dupIdx >= 0) return@synchronized QuickPhraseUpdateResult.Duplicate
        val existing = rows[idx].entry
        if (existing.text == clean) return@synchronized QuickPhraseUpdateResult.Updated(existing)
        val updated = existing.copy(text = clean, updatedAtMs = clockMs())
        val encrypted = encryptEntry(updated) ?: return@synchronized QuickPhraseUpdateResult.StorageError
        rows[idx] = StoredRow(updated, encrypted)
        persistLocked()
        QuickPhraseUpdateResult.Updated(updated)
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        val removed = rows.removeAll { it.entry.id == id }
        if (removed) {
            persistLocked()
        }
        removed
    }

    fun move(fromIndex: Int, toIndex: Int): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        if (fromIndex !in rows.indices || toIndex !in rows.indices) return@synchronized false
        if (fromIndex == toIndex) return@synchronized false
        val item = rows.removeAt(fromIndex)
        rows.add(toIndex, item)
        persistLocked()
        true
    }

    fun moveUp(id: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        val idx = rows.indexOfFirst { it.entry.id == id }
        if (idx <= 0) return@synchronized false
        move(idx, idx - 1)
    }

    fun moveDown(id: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        val idx = rows.indexOfFirst { it.entry.id == id }
        if (idx < 0 || idx >= rows.lastIndex) return@synchronized false
        move(idx, idx + 1)
    }

    fun clearAll(): Int = synchronized(lock) {
        ensureLoadedLocked()
        val removed = rows.size
        rows.clear()
        loaded = true
        deleteFilesLocked()
        removed
    }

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
            val decoded = decryptLine(line)
            val clean = normalizeText(decoded?.text, maxPhraseChars)
            if (decoded == null || clean == null || !seenTexts.add(clean)) {
                dirty = true
                continue
            }
            if (rows.size >= maxPhrases) {
                dirty = true
                break
            }
            val entry = if (clean == decoded.text) decoded else decoded.copy(text = clean)
            val storedLine = if (entry === decoded) line else (encryptEntry(entry) ?: continue)
            if (entry !== decoded) dirty = true
            rows.add(StoredRow(entry, storedLine))
        }
        if (dirty) {
            persistLocked()
        }
    }

    private fun encryptEntry(entry: QuickPhraseEntry): String? = try {
        val plaintext = QuickPhraseEntryJson.encode(entry).toByteArray(StandardCharsets.UTF_8)
        val envelope = cipher.encrypt(plaintext)
        SecretStore.ENVELOPE_PREFIX + SecretStore.encodeBase64(envelope)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun decryptLine(line: String): QuickPhraseEntry? {
        if (!line.startsWith(SecretStore.ENVELOPE_PREFIX)) return null
        return try {
            val payload = SecretStore.decodeBase64(line.substring(SecretStore.ENVELOPE_PREFIX.length))
            if (payload.size <= SecretStore.GCM_IV_LENGTH_BYTES + SecretStore.GCM_TAG_LENGTH_BYTES) {
                return null
            }
            val plaintext = cipher.decrypt(payload)
            QuickPhraseEntryJson.decode(String(plaintext, StandardCharsets.UTF_8))
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun persistLocked() {
        if (rows.isEmpty()) {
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
                for (row in rows) {
                    fos.write(row.encryptedLine.toByteArray(StandardCharsets.UTF_8))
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

    private fun deleteFilesLocked() {
        runCatching { if (file.exists()) file.delete() }
        runCatching {
            val tmp = tempFile()
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun tempFile(): File = File(file.parentFile, "${file.name}.tmp")

    companion object {
        const val STORE_FILE_NAME = "ime-quick-phrases.enc"
        const val MAX_PHRASES = 50
        const val MAX_PHRASE_CHARS = 500

        /** Trims outer whitespace, normalizes CRLF, and caps at [maxChars] without splitting surrogate pairs. */
        fun normalizeText(raw: String?, maxChars: Int = MAX_PHRASE_CHARS): String? {
            if (raw == null || maxChars <= 0) return null
            val normalized = raw
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .trim()
            if (normalized.isEmpty()) return null
            if (normalized.length <= maxChars) return normalized
            var end = maxChars
            if (end > 0 && Character.isHighSurrogate(normalized[end - 1])) {
                end--
            }
            return normalized.substring(0, end).trimEnd().takeIf { it.isNotEmpty() }
        }

        fun create(context: Context): EncryptedQuickPhraseStore {
            val dir = context.applicationContext.noBackupFilesDir
            return EncryptedQuickPhraseStore(
                file = File(dir, STORE_FILE_NAME),
                cipher = SecretStore.androidKeyStoreCipher(),
            )
        }
    }
}
