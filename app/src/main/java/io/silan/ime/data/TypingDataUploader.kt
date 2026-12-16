package io.silan.ime.data

import io.silan.ime.ai.AiJson
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthError
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanPairingStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

enum class RemoteDeleteRange(val queryValue: String, val label: String) {
    LAST_24H("24h", "最近 24 小时"),
    ALL("all", "全部记录"),
}

data class TypingBatchUploadAck(
    val acceptedIds: Set<String>,
    val deduplicatedIds: Set<String>,
    val rejectedIds: Set<String> = emptySet(),
) {
    val acknowledgedIds: Set<String>
        get() = acceptedIds + deduplicatedIds + rejectedIds
}

data class RemoteDeleteAck(
    val deletedCount: Int,
    val range: String,
)

/**
 * Abstraction over Silan Task 3's typing-event HTTP endpoints (`POST /api/ime/events` and
 * `DELETE /api/ime/events`) so request/response contracts remain isolated and easy to align.
 */
interface TypingEventsEndpoint {
    val eventsPath: String
    fun encodeBatchPayload(events: List<TypingEventRecord>): String
    fun parseUploadResponse(jsonBody: String): TypingBatchUploadAck?
    fun deleteEventsPath(range: RemoteDeleteRange): String
    fun parseDeleteResponse(code: Int, jsonBody: String, requestedRange: RemoteDeleteRange): RemoteDeleteAck?
}

object DefaultTypingEventsEndpoint : TypingEventsEndpoint {
    override val eventsPath: String = "/api/ime/events"

    override fun encodeBatchPayload(events: List<TypingEventRecord>): String =
        TypingEventJson.encodeBatchPayload(events)

    override fun parseUploadResponse(jsonBody: String): TypingBatchUploadAck? {
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        val acceptedRaw = obj["acceptedIds"] as? List<*>
        val dedupRaw = obj["deduplicatedIds"] as? List<*>
        if (acceptedRaw == null && dedupRaw == null) return null
        val rejectedRaw = (obj["rejectedIds"] as? List<*>) ?: (obj["filteredIds"] as? List<*>)
        return TypingBatchUploadAck(
            acceptedIds = extractStringSet(acceptedRaw),
            deduplicatedIds = extractStringSet(dedupRaw),
            rejectedIds = extractStringSet(rejectedRaw),
        )
    }

    override fun deleteEventsPath(range: RemoteDeleteRange): String =
        "$eventsPath?range=${range.queryValue}"

    override fun parseDeleteResponse(
        code: Int,
        jsonBody: String,
        requestedRange: RemoteDeleteRange,
    ): RemoteDeleteAck? {
        if (code == 204 || jsonBody.isBlank()) {
            return RemoteDeleteAck(deletedCount = -1, range = requestedRange.queryValue)
        }
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        val deletedCount = (obj["deletedCount"] as? Number)?.toInt() ?: -1
        val range = (obj["range"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: requestedRange.queryValue
        return RemoteDeleteAck(deletedCount = deletedCount, range = range)
    }

    private fun extractStringSet(raw: List<*>?): Set<String> {
        if (raw == null || raw.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>(raw.size)
        for (item in raw) {
            val s = (item as? String)?.trim()
            if (!s.isNullOrEmpty()) out.add(s)
        }
        return out
    }
}

sealed class TypingUploadResult {
    data class Uploaded(
        val acceptedCount: Int,
        val deduplicatedCount: Int,
        val rejectedCount: Int,
        val remainingCount: Int,
    ) : TypingUploadResult()

    data object NothingToUpload : TypingUploadResult()
    data class SkippedNotReady(val reason: String) : TypingUploadResult()
    data object SkippedWifiOnly : TypingUploadResult()
    data class SkippedBackoff(val retryAtMs: Long) : TypingUploadResult()
    data object MissingScope : TypingUploadResult()
    data class Revoked(val userMessage: String) : TypingUploadResult()
    data class Failed(val userMessage: String, val backoffUntilMs: Long) : TypingUploadResult()
}

sealed class TypingRemoteDeleteResult {
    data class Deleted(val deletedCount: Int, val range: RemoteDeleteRange) : TypingRemoteDeleteResult()
    data object NotPaired : TypingRemoteDeleteResult()
    data object MissingScope : TypingRemoteDeleteResult()
    data class Revoked(val userMessage: String) : TypingRemoteDeleteResult()
    data class Failed(val userMessage: String) : TypingRemoteDeleteResult()
}

/**
 * Low-power batched gzip uploader and remote-delete client backed by [SilanAuthClient] DPoP auth
 * (`ime:memory:write` scope).
 *
 * - Auto-triggers when the local encrypted buffer reaches 20 events, or on keyboard hide when at
 *   least 5 events are queued or the oldest event is >= 15 minutes old.
 * - Sends up to 50 events per gzip-compressed POST, atomically removes server-acknowledged IDs,
 *   and backs off exponentially (1m -> 5m -> 15m -> 60m) on transient failures.
 * - Never logs user text, app names, or tokens.
 */
class TypingDataUploader internal constructor(
    private val authClient: SilanAuthClient,
    private val prefs: TypingDataPrefs,
    private val buffer: EncryptedTypingBuffer,
    private val isOnWifi: () -> Boolean,
    private val endpoints: TypingEventsEndpoint = DefaultTypingEventsEndpoint,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val uploadLock = Any()
    private var consecutiveFailures = 0
    private var nextRetryAtMs = 0L

    /** Called on IO thread after a new event is appended; uploads only once the batch threshold is reached. */
    fun maybeUploadAfterAppend(): TypingUploadResult {
        val now = clockMs()
        if (!prefs.isCaptureActive(now)) {
            return TypingUploadResult.SkippedNotReady("同步未开启或已暂停")
        }
        val stats = buffer.stats(now)
        if (stats.count < BATCH_TRIGGER_COUNT) {
            return TypingUploadResult.SkippedNotReady("未达到批量上报阈值")
        }
        return uploadInternal(manual = false)
    }

    /** Called on IO thread when the keyboard hides; flushes if >= 5 items or oldest >= 15 min. */
    fun maybeUploadOnInputFinished(): TypingUploadResult {
        val now = clockMs()
        if (!prefs.isCaptureActive(now)) {
            return TypingUploadResult.SkippedNotReady("同步未开启或已暂停")
        }
        val stats = buffer.stats(now)
        if (stats.count <= 0) return TypingUploadResult.NothingToUpload
        val oldestAgeMs = stats.oldestOccurredAtMs?.let { now - it } ?: 0L
        val shouldFlush = stats.count >= FINISH_INPUT_MIN_COUNT || oldestAgeMs >= FINISH_INPUT_MIN_AGE_MS
        if (!shouldFlush) {
            return TypingUploadResult.SkippedNotReady("等待更多内容或间隔后再上报")
        }
        return uploadInternal(manual = false)
    }

    /** Manual user-initiated sync from SetupActivity; bypasses batch thresholds and backoff timer. */
    fun syncNow(): TypingUploadResult = uploadInternal(manual = true)

    /** Requests deletion of this device's uploaded records (`DELETE /api/ime/events?range=24h|all`). */
    fun deleteRemoteRecords(range: RemoteDeleteRange): TypingRemoteDeleteResult {
        val record = prefs.pairingRecord()
        if (record.status == SilanPairingStatus.REVOKED) {
            return TypingRemoteDeleteResult.Revoked(SilanAuthError.Revoked().userMessage)
        }
        if (!record.isPaired) {
            return TypingRemoteDeleteResult.NotPaired
        }
        if (!prefs.hasMemoryWriteScope(record)) {
            return TypingRemoteDeleteResult.MissingScope
        }

        val resp = when (
            val res = authClient.executeAuthenticated(
                method = "DELETE",
                path = endpoints.deleteEventsPath(range),
            )
        ) {
            is SilanAuthResult.Success -> res.value
            is SilanAuthResult.Failure -> return mapDeleteAuthError(res.error)
        }

        return when (resp.code) {
            in 200..299 -> {
                val parsed = endpoints.parseDeleteResponse(resp.code, resp.body, range)
                    ?: return TypingRemoteDeleteResult.Failed("服务端返回异常响应")
                TypingRemoteDeleteResult.Deleted(deletedCount = parsed.deletedCount, range = range)
            }
            403 -> TypingRemoteDeleteResult.MissingScope
            404 -> TypingRemoteDeleteResult.Failed("服务端尚未启用打字数据接口（HTTP 404），请升级 Silan 服务端")
            502, 503, 504 -> TypingRemoteDeleteResult.Failed("Silan 服务端暂时不可用（HTTP ${resp.code}）")
            else -> TypingRemoteDeleteResult.Failed("删除失败（HTTP ${resp.code}）")
        }
    }

    internal fun currentBackoffUntilMs(): Long = synchronized(uploadLock) { nextRetryAtMs }

    private fun uploadInternal(manual: Boolean): TypingUploadResult = synchronized(uploadLock) {
        val now = clockMs()
        val pairing = prefs.pairingRecord()
        if (pairing.status == SilanPairingStatus.REVOKED) {
            return@synchronized TypingUploadResult.Revoked(SilanAuthError.Revoked().userMessage)
        }
        if (!pairing.isPaired) {
            return@synchronized TypingUploadResult.SkippedNotReady("尚未连接到 Silan")
        }
        if (!prefs.hasMemoryWriteScope(pairing)) {
            return@synchronized TypingUploadResult.MissingScope
        }
        if (!manual && !prefs.isCaptureActive(now)) {
            return@synchronized TypingUploadResult.SkippedNotReady("同步未开启或已暂停")
        }
        if (prefs.isWifiOnly() && !isOnWifi()) {
            return@synchronized TypingUploadResult.SkippedWifiOnly
        }
        if (!manual && now < nextRetryAtMs) {
            return@synchronized TypingUploadResult.SkippedBackoff(nextRetryAtMs)
        }

        val maxBatches = if (manual) MAX_MANUAL_DRAIN_BATCHES else 1
        var totalAccepted = 0
        var totalDedup = 0
        var totalRejected = 0

        for (batchIndex in 0 until maxBatches) {
            val batch = buffer.peekBatch(
                maxCount = MAX_BATCH_EVENTS,
                maxPayloadBytes = MAX_UNCOMPRESSED_BATCH_BYTES,
                nowMs = clockMs(),
            )
            if (batch.isEmpty()) {
                return@synchronized if (batchIndex == 0) {
                    TypingUploadResult.NothingToUpload
                } else {
                    TypingUploadResult.Uploaded(
                        acceptedCount = totalAccepted,
                        deduplicatedCount = totalDedup,
                        rejectedCount = totalRejected,
                        remainingCount = 0,
                    )
                }
            }

            val payloadJson = endpoints.encodeBatchPayload(batch)
            val gzipped = gzipUtf8(payloadJson)
            val body = gzipped.toRequestBody(JSON_MEDIA_TYPE)
            val resp = when (
                val res = authClient.executeAuthenticated(
                    method = "POST",
                    path = endpoints.eventsPath,
                    body = body,
                    extraHeaders = mapOf("Content-Encoding" to "gzip"),
                )
            ) {
                is SilanAuthResult.Success -> res.value
                is SilanAuthResult.Failure -> return@synchronized handleUploadAuthFailureLocked(res.error)
            }

            when (resp.code) {
                in 200..299 -> {
                    val ack = endpoints.parseUploadResponse(resp.body)
                    if (ack == null) {
                        val until = recordFailureLocked()
                        return@synchronized TypingUploadResult.Failed("服务端返回异常响应", until)
                    }
                    val sentIds = batch.map { it.clientEventId }.toSet()
                    val ackedFromBatch = ack.acknowledgedIds.intersect(sentIds)
                    if (ackedFromBatch.isEmpty()) {
                        val until = recordFailureLocked()
                        return@synchronized TypingUploadResult.Failed("服务端未确认任何事件", until)
                    }
                    buffer.removeByIds(ackedFromBatch)
                    consecutiveFailures = 0
                    nextRetryAtMs = 0L
                    prefs.setLastSyncedAtMs(clockMs())
                    totalAccepted += ack.acceptedIds.intersect(sentIds).size
                    totalDedup += ack.deduplicatedIds.intersect(sentIds).size
                    totalRejected += ack.rejectedIds.intersect(sentIds).size
                }
                403 -> {
                    return@synchronized TypingUploadResult.MissingScope
                }
                404 -> {
                    val until = recordFailureLocked()
                    return@synchronized TypingUploadResult.Failed(
                        "服务端尚未启用打字数据接口（HTTP 404）",
                        until,
                    )
                }
                429 -> {
                    val until = recordFailureLocked()
                    return@synchronized TypingUploadResult.Failed("请求过于频繁，稍后自动重试", until)
                }
                502, 503, 504 -> {
                    val until = recordFailureLocked()
                    return@synchronized TypingUploadResult.Failed(
                        "Silan 服务端暂时不可用（HTTP ${resp.code}）",
                        until,
                    )
                }
                else -> {
                    val until = recordFailureLocked()
                    return@synchronized TypingUploadResult.Failed("同步失败（HTTP ${resp.code}）", until)
                }
            }
        }

        val remaining = buffer.stats(clockMs()).count
        TypingUploadResult.Uploaded(
            acceptedCount = totalAccepted,
            deduplicatedCount = totalDedup,
            rejectedCount = totalRejected,
            remainingCount = remaining,
        )
    }

    private fun handleUploadAuthFailureLocked(error: SilanAuthError): TypingUploadResult =
        when (error) {
            is SilanAuthError.Revoked -> {
                consecutiveFailures = 0
                nextRetryAtMs = 0L
                TypingUploadResult.Revoked(error.userMessage)
            }
            is SilanAuthError.NotPaired -> TypingUploadResult.SkippedNotReady(error.userMessage)
            is SilanAuthError.ScopeNotGranted -> TypingUploadResult.MissingScope
            else -> {
                val until = recordFailureLocked()
                TypingUploadResult.Failed(error.userMessage, until)
            }
        }

    private fun mapDeleteAuthError(error: SilanAuthError): TypingRemoteDeleteResult =
        when (error) {
            is SilanAuthError.Revoked -> TypingRemoteDeleteResult.Revoked(error.userMessage)
            is SilanAuthError.NotPaired -> TypingRemoteDeleteResult.NotPaired
            is SilanAuthError.ScopeNotGranted -> TypingRemoteDeleteResult.MissingScope
            else -> TypingRemoteDeleteResult.Failed(error.userMessage)
        }

    private fun recordFailureLocked(): Long {
        val stepIndex = consecutiveFailures.coerceAtMost(BACKOFF_STEPS_MS.lastIndex)
        consecutiveFailures++
        val delayMs = BACKOFF_STEPS_MS[stepIndex]
        val until = clockMs() + delayMs
        nextRetryAtMs = until
        return until
    }

    companion object {
        const val BATCH_TRIGGER_COUNT = 20
        const val FINISH_INPUT_MIN_COUNT = 5
        const val FINISH_INPUT_MIN_AGE_MS = 15L * 60L * 1_000L
        const val MAX_BATCH_EVENTS = 50
        const val MAX_UNCOMPRESSED_BATCH_BYTES = 256 * 1024
        private const val MAX_MANUAL_DRAIN_BATCHES = 10

        internal val BACKOFF_STEPS_MS = longArrayOf(
            60_000L, // 1m
            5L * 60_000L, // 5m
            15L * 60_000L, // 15m
            60L * 60_000L, // 60m
        )

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun gzipUtf8(text: String): ByteArray {
            val out = ByteArrayOutputStream(text.length.coerceAtLeast(64))
            GZIPOutputStream(out).use { gzip ->
                gzip.write(text.toByteArray(StandardCharsets.UTF_8))
            }
            return out.toByteArray()
        }
    }
}
