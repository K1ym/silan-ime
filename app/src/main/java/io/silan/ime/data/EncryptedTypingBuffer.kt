package io.silan.ime.data

import android.content.Context
import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.Locale

/**
 * Bounded, hardware-backed AES-256-GCM encrypted local queue stored under `noBackupFilesDir`.
 *
 * - Every record is individually encrypted as `v1:<base64(12-byte IV || ciphertext+16-byte tag)>`
 *   using the same Android Keystore master key as [SecretStore]. No plaintext ever touches disk.
 * - Strictly bounded to [maxEntries] (default 500), [maxTotalBytes] (default 2 MiB), and
 *   [maxAgeMs] (default 7 days), evicting oldest records FIFO.
 * - Never creates a file on disk until an allowed event is appended, and deletes the file when
 *   empty. When [isWriteAllowed] returns false (unpaired or sync off), [append] does zero disk I/O.
 */
class EncryptedTypingBuffer internal constructor(
    private val file: File,
    private val cipher: SecretCipher,
    private val isWriteAllowed: () -> Boolean = { true },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
) {
    private data class StoredEntry(
        val record: TypingEventRecord,
        val encryptedLine: String,
        val lineBytes: Long,
    )

    private val lock = Any()
    private var loaded = false
    private val entries = ArrayList<StoredEntry>()
    private var totalBytes = 0L

    fun append(record: TypingEventRecord): Boolean = synchronized(lock) {
        if (!isWriteAllowed()) return@synchronized false
        ensureLoadedLocked()
        val now = clockMs()
        pruneExpiredLocked(now)
        if (entries.any { it.record.clientEventId == record.clientEventId }) {
            return@synchronized false
        }
        val encryptedLine = encryptRecord(record) ?: return@synchronized false
        val lineBytes = encryptedLine.toByteArray(StandardCharsets.UTF_8).size.toLong() + 1L
        if (lineBytes > maxTotalBytes) {
            return@synchronized false
        }
        entries.add(StoredEntry(record = record, encryptedLine = encryptedLine, lineBytes = lineBytes))
        totalBytes += lineBytes
        enforceBoundsLocked()
        persistLocked()
        true
    }

    fun stats(nowMs: Long = clockMs()): TypingBufferStats = synchronized(lock) {
        ensureLoadedLocked()
        if (pruneExpiredLocked(nowMs)) {
            persistLocked()
        }
        TypingBufferStats(
            count = entries.size,
            totalBytes = totalBytes,
            oldestOccurredAtMs = entries.firstOrNull()?.record?.occurredAtMs,
        )
    }

    fun peekBatch(
        maxCount: Int = DEFAULT_BATCH_SIZE,
        maxPayloadBytes: Int = DEFAULT_MAX_BATCH_PAYLOAD_BYTES,
        nowMs: Long = clockMs(),
    ): List<TypingEventRecord> = synchronized(lock) {
        if (maxCount <= 0) return@synchronized emptyList()
        ensureLoadedLocked()
        if (pruneExpiredLocked(nowMs)) {
            persistLocked()
        }
        if (entries.isEmpty()) return@synchronized emptyList()
        val out = ArrayList<TypingEventRecord>(minOf(maxCount, entries.size))
        var wireBytes = 16 // {"events":[]}
        for (entry in entries) {
            if (out.size >= maxCount) break
            val itemBytes = TypingEventJson.encodeWireEvent(entry.record)
                .toByteArray(StandardCharsets.UTF_8).size + 1
            if (out.isNotEmpty() && wireBytes + itemBytes > maxPayloadBytes) {
                break
            }
            out.add(entry.record)
            wireBytes += itemBytes
        }
        out
    }

    fun removeByIds(ids: Set<String>): Int = synchronized(lock) {
        if (ids.isEmpty()) return@synchronized 0
        ensureLoadedLocked()
        var removed = 0
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (item.record.clientEventId in ids) {
                iter.remove()
                totalBytes = (totalBytes - item.lineBytes).coerceAtLeast(0L)
                removed++
            }
        }
        if (removed > 0) {
            persistLocked()
        }
        removed
    }

    /** Immediately removes all pending events originating from [packageName]. */
    fun removeByPackage(packageName: String): Int = synchronized(lock) {
        val normalized = packageName.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return@synchronized 0
        ensureLoadedLocked()
        var removed = 0
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            val itemPkg = item.record.localPackageName?.trim()?.lowercase(Locale.US)
            if (itemPkg == normalized) {
                iter.remove()
                totalBytes = (totalBytes - item.lineBytes).coerceAtLeast(0L)
                removed++
            }
        }
        if (removed > 0) {
            persistLocked()
        }
        removed
    }

    fun snapshotAll(nowMs: Long = clockMs()): List<TypingEventRecord> = synchronized(lock) {
        ensureLoadedLocked()
        if (pruneExpiredLocked(nowMs)) {
            persistLocked()
        }
        entries.map { it.record }
    }

    fun exportJson(nowMs: Long = clockMs()): String {
        val records = snapshotAll(nowMs)
        return TypingEventJson.encodeExportDocument(records, exportedAtMs = nowMs)
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        totalBytes = 0L
        loaded = true
        deleteFilesLocked()
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        entries.clear()
        totalBytes = 0L
        if (!file.exists() || !file.isFile) return

        val lines = runCatching {
            file.readLines(StandardCharsets.UTF_8)
        }.getOrElse {
            deleteFilesLocked()
            return
        }

        var sawCorruptLine = false
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val record = decryptLine(line)
            if (record == null) {
                sawCorruptLine = true
                continue
            }
            val lineBytes = line.toByteArray(StandardCharsets.UTF_8).size.toLong() + 1L
            entries.add(StoredEntry(record = record, encryptedLine = line, lineBytes = lineBytes))
            totalBytes += lineBytes
        }

        val now = clockMs()
        val pruned = pruneExpiredLocked(now)
        val trimmed = enforceBoundsLocked()
        if (sawCorruptLine || pruned || trimmed) {
            persistLocked()
        }
    }

    private fun pruneExpiredLocked(nowMs: Long): Boolean {
        if (entries.isEmpty()) return false
        val cutoff = nowMs - maxAgeMs
        var removedAny = false
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (item.record.occurredAtMs < cutoff) {
                iter.remove()
                totalBytes = (totalBytes - item.lineBytes).coerceAtLeast(0L)
                removedAny = true
            }
        }
        return removedAny
    }

    private fun enforceBoundsLocked(): Boolean {
        var evictedAny = false
        while (entries.size > maxEntries || (totalBytes > maxTotalBytes && entries.size > 1)) {
            val oldest = entries.removeAt(0)
            totalBytes = (totalBytes - oldest.lineBytes).coerceAtLeast(0L)
            evictedAny = true
        }
        return evictedAny
    }

    private fun encryptRecord(record: TypingEventRecord): String? = try {
        val plaintext = TypingEventJson.encodeLocalRecord(record).toByteArray(StandardCharsets.UTF_8)
        val envelope = cipher.encrypt(plaintext)
        SecretStore.ENVELOPE_PREFIX + SecretStore.encodeBase64(envelope)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun decryptLine(line: String): TypingEventRecord? {
        if (!line.startsWith(SecretStore.ENVELOPE_PREFIX)) return null
        return try {
            val payload = SecretStore.decodeBase64(line.substring(SecretStore.ENVELOPE_PREFIX.length))
            if (payload.size <= SecretStore.GCM_IV_LENGTH_BYTES + SecretStore.GCM_TAG_LENGTH_BYTES) {
                return null
            }
            val plaintext = cipher.decrypt(payload)
            val json = String(plaintext, StandardCharsets.UTF_8)
            TypingEventJson.decodeLocalRecord(json)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun persistLocked() {
        if (entries.isEmpty()) {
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
                for (entry in entries) {
                    fos.write(entry.encryptedLine.toByteArray(StandardCharsets.UTF_8))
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
        const val BUFFER_FILE_NAME = "ime-typing-buffer.enc"
        const val DEFAULT_MAX_ENTRIES = 500
        const val DEFAULT_MAX_TOTAL_BYTES = 2L * 1024L * 1024L
        const val DEFAULT_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1_000L
        const val DEFAULT_BATCH_SIZE = 50
        const val DEFAULT_MAX_BATCH_PAYLOAD_BYTES = 256 * 1024

        fun create(
            context: Context,
            prefs: TypingDataPrefs,
        ): EncryptedTypingBuffer {
            val dir = context.applicationContext.noBackupFilesDir
            return EncryptedTypingBuffer(
                file = File(dir, BUFFER_FILE_NAME),
                cipher = SecretStore.androidKeyStoreCipher(),
                isWriteAllowed = { prefs.isCaptureActive() },
            )
        }
    }
}
