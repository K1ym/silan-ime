package io.silan.ime.voice

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

data class InstalledModelPaths(
    val modelId: String,
    val directory: File,
    val encoderPath: String,
    val decoderPath: String,
    val joinerPath: String,
    val tokensPath: String,
    val totalBytes: Long,
)

/**
 * Manages on-device voice model storage under `noBackupFilesDir/voice-models/`:
 * - `staging/<modelId>/<file>.part`: in-progress resumable download
 * - `staging/<modelId>/<file>`: SHA-256 verified file awaiting atomic activation
 * - `active/<modelId>/`: atomically swapped directory containing all files + `READY.json`
 */
class VoiceModelStore(
    val rootDir: File,
    private val availableBytesProvider: (File) -> Long = DEFAULT_AVAILABLE_BYTES_PROVIDER,
) {
    fun stagingRoot(): File = File(rootDir, DIR_STAGING)

    fun activeRoot(): File = File(rootDir, DIR_ACTIVE)

    fun stagingDir(spec: VoiceModelSpec): File = File(stagingRoot(), spec.id)

    fun activeDir(spec: VoiceModelSpec): File = File(activeRoot(), spec.id)

    fun partFile(spec: VoiceModelSpec, file: VoiceModelFileSpec): File =
        File(stagingDir(spec), "${file.name}$PART_SUFFIX")

    fun stagedFile(spec: VoiceModelSpec, file: VoiceModelFileSpec): File =
        File(stagingDir(spec), file.name)

    fun readyMarkerFile(dir: File): File = File(dir, READY_MARKER_FILE)

    fun isReady(spec: VoiceModelSpec): Boolean = resolveInstalled(spec) != null

    /** Fast structural check against `active/<id>/READY.json` and exact file sizes. */
    fun resolveInstalled(spec: VoiceModelSpec): InstalledModelPaths? {
        val dir = activeDir(spec)
        val marker = readyMarkerFile(dir)
        if (!dir.isDirectory || !marker.isFile) return null

        val parsed = runCatching { parseReadyMarker(marker.readText(Charsets.UTF_8)) }.getOrNull()
            ?: return null
        if (parsed.modelId != spec.id) return null

        var totalOnDisk = 0L
        for (fileSpec in spec.files) {
            val recordedSha = parsed.fileSha256s[fileSpec.name] ?: return null
            if (!recordedSha.equals(fileSpec.sha256, ignoreCase = true)) return null
            val f = File(dir, fileSpec.name)
            if (!f.isFile || f.length() != fileSpec.sizeBytes) return null
            totalOnDisk += f.length()
        }

        return InstalledModelPaths(
            modelId = spec.id,
            directory = dir,
            encoderPath = File(dir, spec.encoderFile).absolutePath,
            decoderPath = File(dir, spec.decoderFile).absolutePath,
            joinerPath = File(dir, spec.joinerFile).absolutePath,
            tokensPath = File(dir, spec.tokensFile).absolutePath,
            totalBytes = totalOnDisk,
        )
    }

    /** Full SHA-256 verification of all active model files on disk. */
    fun verifyActiveIntegrity(spec: VoiceModelSpec): Boolean {
        val paths = resolveInstalled(spec) ?: return false
        for (fileSpec in spec.files) {
            val f = File(paths.directory, fileSpec.name)
            val actual = runCatching { computeSha256(f) }.getOrNull() ?: return false
            if (!actual.equals(fileSpec.sha256, ignoreCase = true)) return false
        }
        return true
    }

    /** Total bytes already present in staging (verified staged files + bounded `.part` files). */
    fun stagedBytes(spec: VoiceModelSpec): Long {
        val dir = stagingDir(spec)
        if (!dir.isDirectory) return 0L
        var sum = 0L
        for (fileSpec in spec.files) {
            val staged = File(dir, fileSpec.name)
            if (staged.isFile && staged.length() == fileSpec.sizeBytes) {
                sum += staged.length()
                continue
            }
            val part = File(dir, "${fileSpec.name}$PART_SUFFIX")
            if (part.isFile) {
                val len = part.length()
                if (len in 1L..fileSpec.sizeBytes) {
                    sum += len
                }
            }
        }
        return sum.coerceAtMost(spec.totalBytes)
    }

    fun hasStagingCache(spec: VoiceModelSpec): Boolean = stagedBytes(spec) > 0L

    fun remainingDownloadBytes(spec: VoiceModelSpec): Long =
        (spec.totalBytes - stagedBytes(spec)).coerceAtLeast(0L)

    fun requiredDiskBytes(
        spec: VoiceModelSpec,
        headroomBytes: Long = DEFAULT_HEADROOM_BYTES,
    ): Long = remainingDownloadBytes(spec) + headroomBytes

    fun availableBytes(): Long {
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
        val probe = if (rootDir.exists()) rootDir else (rootDir.parentFile ?: rootDir)
        return availableBytesProvider(probe)
    }

    fun hasEnoughDiskSpace(
        spec: VoiceModelSpec,
        headroomBytes: Long = DEFAULT_HEADROOM_BYTES,
    ): Boolean = availableBytes() >= requiredDiskBytes(spec, headroomBytes)

    /**
     * Verifies every file in `staging/<modelId>/`, writes `READY.json`, and atomically
     * swaps the directory into `active/<modelId>/`.
     */
    @Throws(IOException::class)
    fun activateFromStaging(spec: VoiceModelSpec): InstalledModelPaths {
        val stageDir = stagingDir(spec)
        if (!stageDir.isDirectory) {
            throw IOException("Staging directory missing: ${stageDir.absolutePath}")
        }

        val verifiedChecksums = LinkedHashMap<String, String>(spec.files.size)
        for (fileSpec in spec.files) {
            val staged = File(stageDir, fileSpec.name)
            if (!staged.isFile || staged.length() != fileSpec.sizeBytes) {
                throw IOException(
                    "Staged file incomplete: ${fileSpec.name} " +
                        "(expected=${fileSpec.sizeBytes}, actual=${if (staged.isFile) staged.length() else -1})",
                )
            }
            val actualSha = computeSha256(staged)
            if (!actualSha.equals(fileSpec.sha256, ignoreCase = true)) {
                staged.delete()
                throw IOException(
                    "Staged file SHA-256 mismatch for ${fileSpec.name}: expected=${fileSpec.sha256}, actual=$actualSha",
                )
            }
            verifiedChecksums[fileSpec.name] = actualSha
        }

        // Remove any leftover .part files inside staging before atomic directory swap.
        stageDir.listFiles()?.forEach { child ->
            if (child.name.endsWith(PART_SUFFIX)) {
                child.delete()
            }
        }

        val markerTmp = File(stageDir, "$READY_MARKER_FILE.tmp")
        val marker = readyMarkerFile(stageDir)
        markerTmp.writeText(formatReadyMarker(spec.id, verifiedChecksums), Charsets.UTF_8)
        moveAtomically(markerTmp, marker)

        val actRoot = activeRoot()
        if (!actRoot.exists() && !actRoot.mkdirs()) {
            throw IOException("Failed to create active model root: ${actRoot.absolutePath}")
        }

        val destDir = activeDir(spec)
        val backupDir = File(actRoot, "${spec.id}.prev")
        if (backupDir.exists()) {
            backupDir.deleteRecursively()
        }

        var movedOldToBackup = false
        if (destDir.exists()) {
            moveAtomically(destDir, backupDir)
            movedOldToBackup = true
        }

        try {
            moveAtomically(stageDir, destDir)
        } catch (e: IOException) {
            if (movedOldToBackup && backupDir.exists() && !destDir.exists()) {
                runCatching { moveAtomically(backupDir, destDir) }
            }
            throw e
        }

        if (movedOldToBackup && backupDir.exists()) {
            backupDir.deleteRecursively()
        }

        return resolveInstalled(spec)
            ?: throw IOException("Activated model failed post-swap validation for ${spec.id}")
    }

    fun clearStaging(spec: VoiceModelSpec) {
        val dir = stagingDir(spec)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    /** Deletes both active and staging directories for the model, releasing disk space immediately. */
    fun deleteModel(spec: VoiceModelSpec) {
        val act = activeDir(spec)
        if (act.exists()) {
            act.deleteRecursively()
        }
        val prev = File(activeRoot(), "${spec.id}.prev")
        if (prev.exists()) {
            prev.deleteRecursively()
        }
        clearStaging(spec)
    }

    companion object {
        const val VOICE_MODELS_DIR = "voice-models"
        const val DIR_STAGING = "staging"
        const val DIR_ACTIVE = "active"
        const val PART_SUFFIX = ".part"
        const val READY_MARKER_FILE = "READY.json"
        const val DEFAULT_HEADROOM_BYTES = 100L * 1024L * 1024L // 100 MiB

        private val DEFAULT_AVAILABLE_BYTES_PROVIDER: (File) -> Long = { dir ->
            try {
                StatFs(dir.absolutePath).availableBytes
            } catch (_: Throwable) {
                dir.usableSpace
            }
        }

        fun forContext(context: Context): VoiceModelStore {
            val base = File(context.applicationContext.noBackupFilesDir, VOICE_MODELS_DIR)
            return VoiceModelStore(rootDir = base)
        }

        @Throws(IOException::class)
        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            val digest = md.digest()
            val out = CharArray(digest.size * 2)
            val hex = HEX_CHARS
            for (i in digest.indices) {
                val b = digest[i].toInt() and 0xFF
                out[i * 2] = hex[b ushr 4]
                out[i * 2 + 1] = hex[b and 0x0F]
            }
            return String(out)
        }

        @Throws(IOException::class)
        internal fun moveAtomically(src: File, dst: File) {
            try {
                Files.move(
                    src.toPath(),
                    dst.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: UnsupportedOperationException) {
                if (dst.exists() && !dst.deleteRecursively()) {
                    throw IOException("Failed to clear target before move: ${dst.absolutePath}")
                }
                if (!src.renameTo(dst)) {
                    throw IOException("Failed to rename ${src.absolutePath} -> ${dst.absolutePath}")
                }
            } catch (e: IOException) {
                // Some filesystems reject ATOMIC_MOVE across subdirectories; fall back to renameTo.
                if (dst.exists()) {
                    dst.deleteRecursively()
                }
                if (!src.renameTo(dst)) {
                    throw IOException("Failed to move ${src.absolutePath} -> ${dst.absolutePath}", e)
                }
            }
        }

        internal data class ReadyMarker(
            val modelId: String,
            val fileSha256s: Map<String, String>,
        )

        internal fun formatReadyMarker(modelId: String, fileSha256s: Map<String, String>): String =
            buildString {
                append("{\n")
                append("  \"modelId\": \"").append(escapeJson(modelId)).append("\",\n")
                append("  \"files\": {\n")
                val entries = fileSha256s.entries.toList()
                entries.forEachIndexed { idx, (name, sha) ->
                    append("    \"").append(escapeJson(name)).append("\": \"")
                        .append(escapeJson(sha)).append("\"")
                    if (idx < entries.lastIndex) append(",")
                    append("\n")
                }
                append("  }\n")
                append("}\n")
            }

        internal fun parseReadyMarker(json: String): ReadyMarker? {
            val modelIdMatch = MODEL_ID_REGEX.find(json) ?: return null
            val modelId = modelIdMatch.groupValues[1]
            val filesBlockMatch = FILES_BLOCK_REGEX.find(json) ?: return null
            val filesBlock = filesBlockMatch.groupValues[1]
            val files = LinkedHashMap<String, String>()
            for (m in FILE_ENTRY_REGEX.findAll(filesBlock)) {
                files[m.groupValues[1]] = m.groupValues[2]
            }
            if (modelId.isBlank() || files.isEmpty()) return null
            return ReadyMarker(modelId = modelId, fileSha256s = files)
        }

        private fun escapeJson(s: String): String =
            s.replace("\\", "\\\\").replace("\"", "\\\"")

        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val MODEL_ID_REGEX = Regex(""""modelId"\s*:\s*"([^"]+)"""")
        private val FILES_BLOCK_REGEX = Regex(""""files"\s*:\s*\{([^}]*)\}""", RegexOption.DOT_MATCHES_ALL)
        private val FILE_ENTRY_REGEX = Regex(""""([^"]+)"\s*:\s*"([0-9a-fA-F]{64})"""")
    }
}
