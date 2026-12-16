package io.silan.ime.voice

import okhttp3.Call
import io.silan.ime.pairing.SilanNetworkPolicy
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class VoiceDownloadFailure {
    INSUFFICIENT_STORAGE,
    NETWORK,
    HTTP_ERROR,
    CHECKSUM_MISMATCH,
    IO_ERROR,
}

sealed interface VoiceDownloadState {
    data class NotInstalled(
        val hasPartialCache: Boolean = false,
        val cachedBytes: Long = 0L,
    ) : VoiceDownloadState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val currentFileName: String,
        val fileIndex: Int,
        val fileCount: Int,
        val mirrorIndex: Int,
    ) : VoiceDownloadState {
        val progressPercent: Int
            get() = if (totalBytes <= 0L) 0 else ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }

    data class Verifying(
        val totalBytes: Long,
    ) : VoiceDownloadState

    data class Ready(
        val paths: InstalledModelPaths,
    ) : VoiceDownloadState

    data class Failed(
        val reason: VoiceDownloadFailure,
        val message: String,
        val hasPartialCache: Boolean = false,
        val cachedBytes: Long = 0L,
    ) : VoiceDownloadState
}

/**
 * Resumable, multi-mirror on-demand ASR model downloader with strict SHA-256 verification
 * and atomic directory activation.
 *
 * Concurrency: all filesystem mutations run serially on [executor], so cancelling an in-flight
 * download followed by [deleteModel] or [clearPartialCache] never races on open file handles.
 */
class VoiceModelDownloader(
    val store: VoiceModelStore,
    val spec: VoiceModelSpec = VoiceModelManifest.DEFAULT,
    private val client: OkHttpClient = DEFAULT_CLIENT,
    private val executor: ExecutorService = newSingleThreadExecutor(),
    private val headroomBytes: Long = VoiceModelStore.DEFAULT_HEADROOM_BYTES,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val listeners = CopyOnWriteArrayList<(VoiceDownloadState) -> Unit>()
    private val stateRef = AtomicReference<VoiceDownloadState>(resolveInitialState())
    private val activeJobRunning = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val activeCallRef = AtomicReference<Call?>(null)

    val state: VoiceDownloadState
        get() = stateRef.get()

    fun addListener(listener: (VoiceDownloadState) -> Unit) {
        listeners.add(listener)
        listener(stateRef.get())
    }

    fun removeListener(listener: (VoiceDownloadState) -> Unit) {
        listeners.remove(listener)
    }

    /** Re-reads disk state when idle (e.g. on Settings resume). */
    fun refreshState(): VoiceDownloadState {
        if (activeJobRunning.get()) return stateRef.get()
        val resolved = resolveInitialState()
        updateState(resolved)
        return resolved
    }

    /** Starts or resumes downloading [spec]. Returns false if already running or installed. */
    fun startDownload(): Boolean {
        val installed = store.resolveInstalled(spec)
        if (installed != null) {
            updateState(VoiceDownloadState.Ready(installed))
            return false
        }
        if (!activeJobRunning.compareAndSet(false, true)) {
            return false
        }
        cancelRequested.set(false)

        if (!store.hasEnoughDiskSpace(spec, headroomBytes)) {
            val requiredMb = (store.requiredDiskBytes(spec, headroomBytes) + BYTES_PER_MIB - 1) / BYTES_PER_MIB
            activeJobRunning.set(false)
            updateState(
                VoiceDownloadState.Failed(
                    reason = VoiceDownloadFailure.INSUFFICIENT_STORAGE,
                    message = "存储空间不足（需预留约 $requiredMb MB）",
                    hasPartialCache = store.hasStagingCache(spec),
                    cachedBytes = store.stagedBytes(spec),
                ),
            )
            return false
        }

        val initialCached = store.stagedBytes(spec)
        val firstFile = spec.files.firstOrNull()?.name.orEmpty()
        updateState(
            VoiceDownloadState.Downloading(
                downloadedBytes = initialCached,
                totalBytes = spec.totalBytes,
                currentFileName = firstFile,
                fileIndex = 0,
                fileCount = spec.files.size,
                mirrorIndex = 0,
            ),
        )

        executor.execute {
            runDownloadJob()
        }
        return true
    }

    /**
     * Cancels an in-flight download immediately, keeping `.part` files intact for resume.
     */
    fun cancel() {
        cancelRequested.set(true)
        activeCallRef.getAndSet(null)?.cancel()
        if (!activeJobRunning.get()) {
            val installed = store.resolveInstalled(spec)
            if (installed != null) {
                updateState(VoiceDownloadState.Ready(installed))
            } else {
                val cached = store.stagedBytes(spec)
                updateState(VoiceDownloadState.NotInstalled(hasPartialCache = cached > 0L, cachedBytes = cached))
            }
        }
    }

    /** Clears unfinished staging `.part` files when not actively downloading. */
    fun clearPartialCache(onComplete: (() -> Unit)? = null) {
        if (activeJobRunning.get()) {
            cancel()
        }
        executor.execute {
            store.clearStaging(spec)
            updateState(resolveInitialState())
            onComplete?.invoke()
        }
    }

    /**
     * Cancels any active download, invokes [onBeforeDelete] (e.g. to release native ASR memory),
     * deletes active + staging files on disk, and resets state to [VoiceDownloadState.NotInstalled].
     */
    fun deleteModel(
        onBeforeDelete: () -> Unit = {},
        onComplete: (() -> Unit)? = null,
    ) {
        cancelRequested.set(true)
        activeCallRef.getAndSet(null)?.cancel()
        executor.execute {
            runCatching { onBeforeDelete() }
            store.deleteModel(spec)
            updateState(VoiceDownloadState.NotInstalled(hasPartialCache = false, cachedBytes = 0L))
            onComplete?.invoke()
        }
    }

    private fun runDownloadJob() {
        try {
            val stageDir = store.stagingDir(spec)
            if (!stageDir.exists() && !stageDir.mkdirs()) {
                fail(VoiceDownloadFailure.IO_ERROR, "无法创建模型缓存目录")
                return
            }

            var completedBytes = 0L
            for ((fileIndex, fileSpec) in spec.files.withIndex()) {
                if (cancelRequested.get()) {
                    emitCancelled()
                    return
                }

                val staged = store.stagedFile(spec, fileSpec)
                if (staged.isFile && staged.length() == fileSpec.sizeBytes) {
                    val existingSha = runCatching { VoiceModelStore.computeSha256(staged) }.getOrNull()
                    if (existingSha != null && existingSha.equals(fileSpec.sha256, ignoreCase = true)) {
                        completedBytes += fileSpec.sizeBytes
                        updateState(
                            VoiceDownloadState.Downloading(
                                downloadedBytes = completedBytes,
                                totalBytes = spec.totalBytes,
                                currentFileName = fileSpec.name,
                                fileIndex = fileIndex,
                                fileCount = spec.files.size,
                                mirrorIndex = 0,
                            ),
                        )
                        continue
                    } else {
                        staged.delete()
                    }
                }

                val fileResult = downloadAndVerifyFile(
                    fileSpec = fileSpec,
                    fileIndex = fileIndex,
                    completedBytesBeforeFile = completedBytes,
                )
                if (cancelRequested.get()) {
                    emitCancelled()
                    return
                }
                if (fileResult != null) {
                    fail(fileResult.first, fileResult.second)
                    return
                }
                completedBytes += fileSpec.sizeBytes
            }

            if (cancelRequested.get()) {
                emitCancelled()
                return
            }

            updateState(VoiceDownloadState.Verifying(totalBytes = spec.totalBytes))
            val activated = store.activateFromStaging(spec)
            updateState(VoiceDownloadState.Ready(activated))
        } catch (e: IOException) {
            if (cancelRequested.get()) {
                emitCancelled()
            } else {
                fail(VoiceDownloadFailure.IO_ERROR, "模型写入或校验失败，请重试")
            }
        } catch (t: Throwable) {
            if (cancelRequested.get()) {
                emitCancelled()
            } else {
                fail(VoiceDownloadFailure.IO_ERROR, "下载异常，请重试")
            }
        } finally {
            activeCallRef.set(null)
            activeJobRunning.set(false)
        }
    }

    /**
     * Downloads a single file across mirrors with Range resume and SHA-256 verification.
     * Returns null on success, or `(failure, userMessage)` on terminal failure.
     */
    private fun downloadAndVerifyFile(
        fileSpec: VoiceModelFileSpec,
        fileIndex: Int,
        completedBytesBeforeFile: Long,
    ): Pair<VoiceDownloadFailure, String>? {
        val part = store.partFile(spec, fileSpec)
        val staged = store.stagedFile(spec, fileSpec)
        var lastFailure: Pair<VoiceDownloadFailure, String> =
            VoiceDownloadFailure.NETWORK to "网络连接失败，请稍后重试"

        for ((mirrorIndex, mirrorBase) in spec.mirrorBaseUrls.withIndex()) {
            val url = spec.urlFor(mirrorBase, fileSpec.name)
            var attemptsLeftOnMirror = MAX_ATTEMPTS_PER_MIRROR
            var retried416 = false

            while (attemptsLeftOnMirror > 0) {
                if (cancelRequested.get()) return null
                attemptsLeftOnMirror--

                if (part.isFile && part.length() > fileSpec.sizeBytes) {
                    part.delete()
                }

                val existingBytes = if (part.isFile) part.length() else 0L
                val outcome = if (existingBytes == fileSpec.sizeBytes) {
                    FileTransferOutcome.Complete
                } else {
                    transferFromMirror(
                        url = url,
                        part = part,
                        fileSpec = fileSpec,
                        existingBytes = existingBytes,
                        fileIndex = fileIndex,
                        mirrorIndex = mirrorIndex,
                        completedBytesBeforeFile = completedBytesBeforeFile,
                    )
                }

                if (cancelRequested.get()) return null

                when (outcome) {
                    FileTransferOutcome.Complete -> {
                        val actualSha = runCatching { VoiceModelStore.computeSha256(part) }.getOrNull()
                        if (actualSha != null && actualSha.equals(fileSpec.sha256, ignoreCase = true)) {
                            VoiceModelStore.moveAtomically(part, staged)
                            return null
                        }
                        // Corrupted payload from this mirror: discard .part and switch to next mirror.
                        part.delete()
                        lastFailure = VoiceDownloadFailure.CHECKSUM_MISMATCH to "文件完整性校验失败，请重试"
                        break
                    }

                    FileTransferOutcome.RangeNotSatisfiable -> {
                        part.delete()
                        if (!retried416) {
                            retried416 = true
                            attemptsLeftOnMirror++
                        } else {
                            lastFailure = VoiceDownloadFailure.HTTP_ERROR to "下载源返回范围错误，请重试"
                            break
                        }
                    }

                    is FileTransferOutcome.RetryableError -> {
                        lastFailure = outcome.reason to outcome.message
                    }
                }
            }
        }
        return lastFailure
    }

    private sealed interface FileTransferOutcome {
        data object Complete : FileTransferOutcome
        data object RangeNotSatisfiable : FileTransferOutcome
        data class RetryableError(val reason: VoiceDownloadFailure, val message: String) : FileTransferOutcome
    }

    private fun transferFromMirror(
        url: String,
        part: File,
        fileSpec: VoiceModelFileSpec,
        existingBytes: Long,
        fileIndex: Int,
        mirrorIndex: Int,
        completedBytesBeforeFile: Long,
    ): FileTransferOutcome {
        val reqBuilder = Request.Builder().url(url).get()
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }
        val call = client.newCall(reqBuilder.build())
        activeCallRef.set(call)

        return try {
            call.execute().use { response ->
                val code = response.code
                if (code == 416) {
                    return FileTransferOutcome.RangeNotSatisfiable
                }
                if (code != 200 && code != 206) {
                    return FileTransferOutcome.RetryableError(
                        VoiceDownloadFailure.HTTP_ERROR,
                        "下载源返回 HTTP $code，请稍后重试",
                    )
                }

                val startOffset: Long
                val truncate: Boolean
                if (code == 206 && existingBytes > 0L) {
                    val contentRange = response.header("Content-Range")
                    if (contentRange != null && !isExpectedContentRange(contentRange, existingBytes)) {
                        // Server returned an unexpected byte range; fall back to fresh download.
                        return FileTransferOutcome.RangeNotSatisfiable
                    }
                    startOffset = existingBytes
                    truncate = false
                } else {
                    startOffset = 0L
                    truncate = true
                }

                val body = response.body ?: return FileTransferOutcome.RetryableError(
                    VoiceDownloadFailure.NETWORK,
                    "下载响应为空，请重试",
                )

                var written = startOffset
                var lastEmitBytes = written
                var lastEmitMs = clockMs()
                emitProgress(
                    downloadedBytes = completedBytesBeforeFile + written,
                    fileName = fileSpec.name,
                    fileIndex = fileIndex,
                    mirrorIndex = mirrorIndex,
                )

                part.parentFile?.mkdirs()
                RandomAccessFile(part, "rw").use { raf ->
                    if (truncate) {
                        raf.setLength(0L)
                    }
                    raf.seek(startOffset)
                    val buffer = ByteArray(IO_BUFFER_BYTES)
                    body.byteStream().use { input ->
                        while (true) {
                            if (cancelRequested.get()) {
                                return FileTransferOutcome.RetryableError(
                                    VoiceDownloadFailure.NETWORK,
                                    "已取消",
                                )
                            }
                            val n = input.read(buffer)
                            if (n <= 0) break
                            if (written + n > fileSpec.sizeBytes) {
                                // Mirror sent more bytes than manifest allows; abort and verify/discard.
                                raf.write(buffer, 0, (fileSpec.sizeBytes - written).toInt().coerceAtLeast(0))
                                part.delete()
                                return FileTransferOutcome.RetryableError(
                                    VoiceDownloadFailure.CHECKSUM_MISMATCH,
                                    "文件大小超出清单预期，正在切换镜像",
                                )
                            }
                            raf.write(buffer, 0, n)
                            written += n
                            val now = clockMs()
                            if (written - lastEmitBytes >= PROGRESS_MIN_BYTES || now - lastEmitMs >= PROGRESS_MIN_INTERVAL_MS) {
                                lastEmitBytes = written
                                lastEmitMs = now
                                emitProgress(
                                    downloadedBytes = completedBytesBeforeFile + written,
                                    fileName = fileSpec.name,
                                    fileIndex = fileIndex,
                                    mirrorIndex = mirrorIndex,
                                )
                            }
                        }
                    }
                }

                emitProgress(
                    downloadedBytes = completedBytesBeforeFile + written,
                    fileName = fileSpec.name,
                    fileIndex = fileIndex,
                    mirrorIndex = mirrorIndex,
                )

                if (written == fileSpec.sizeBytes) {
                    FileTransferOutcome.Complete
                } else {
                    FileTransferOutcome.RetryableError(
                        VoiceDownloadFailure.NETWORK,
                        "下载中途断开，已保留断点",
                    )
                }
            }
        } catch (e: IOException) {
            FileTransferOutcome.RetryableError(
                VoiceDownloadFailure.NETWORK,
                "网络中断，已保留断点，可重试",
            )
        } finally {
            activeCallRef.compareAndSet(call, null)
        }
    }

    private fun emitProgress(
        downloadedBytes: Long,
        fileName: String,
        fileIndex: Int,
        mirrorIndex: Int,
    ) {
        updateState(
            VoiceDownloadState.Downloading(
                downloadedBytes = downloadedBytes.coerceAtMost(spec.totalBytes),
                totalBytes = spec.totalBytes,
                currentFileName = fileName,
                fileIndex = fileIndex,
                fileCount = spec.files.size,
                mirrorIndex = mirrorIndex,
            ),
        )
    }

    private fun emitCancelled() {
        val cached = store.stagedBytes(spec)
        updateState(
            VoiceDownloadState.NotInstalled(
                hasPartialCache = cached > 0L,
                cachedBytes = cached,
            ),
        )
    }

    private fun fail(reason: VoiceDownloadFailure, message: String) {
        val cached = store.stagedBytes(spec)
        updateState(
            VoiceDownloadState.Failed(
                reason = reason,
                message = message,
                hasPartialCache = cached > 0L,
                cachedBytes = cached,
            ),
        )
    }

    private fun resolveInitialState(): VoiceDownloadState {
        val installed = store.resolveInstalled(spec)
        if (installed != null) {
            return VoiceDownloadState.Ready(installed)
        }
        val cached = store.stagedBytes(spec)
        return VoiceDownloadState.NotInstalled(
            hasPartialCache = cached > 0L,
            cachedBytes = cached,
        )
    }

    private fun updateState(next: VoiceDownloadState) {
        stateRef.set(next)
        for (listener in listeners) {
            listener(next)
        }
    }

    companion object {
        private const val MAX_ATTEMPTS_PER_MIRROR = 2
        private const val IO_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_MIN_BYTES = 64 * 1024L
        private const val PROGRESS_MIN_INTERVAL_MS = 80L
        private const val BYTES_PER_MIB = 1024L * 1024L

        internal fun isExpectedContentRange(header: String, expectedStart: Long): Boolean {
            val normalized = header.trim().lowercase(Locale.US)
            if (!normalized.startsWith("bytes ")) return false
            val rangePart = normalized.removePrefix("bytes ").substringBefore('/').trim()
            val startStr = rangePart.substringBefore('-', "")
            val parsedStart = startStr.toLongOrNull() ?: return false
            return parsedStart == expectedStart
        }

        val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addNetworkInterceptor(SilanNetworkPolicy.cleartextGuard)
                .build()
        }

        private fun newSingleThreadExecutor(): ExecutorService =
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "silan-voice-download").apply { isDaemon = true }
            }
    }
}
