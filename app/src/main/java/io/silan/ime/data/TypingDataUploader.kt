package io.silan.ime.data

import io.silan.ime.ai.AiJson
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthError
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanPairingStatus
import io.silan.ime.telemetry.OutboundCategory
import io.silan.ime.telemetry.OutboundTargetKind
import io.silan.ime.telemetry.TelemetryRuntime
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

enum class RemoteDeleteRange(val queryValue: String, val label: String) {
    LAST_24H("24h", "最近 24 小时"),
    ALL("all", "全部记录"),
}

data class TypingEventUploadAck(
    val eventId: String,
    val accepted: Boolean,
    val deduplicated: Boolean,
    val blocked: Boolean = false,
    val blockReason: String? = null,
    val createdAtMs: Long = 0L,
) {
    /** True when the server handled this event (accepted, deduplicated, or sensitivity-blocked) and the buffer should advance. */
    val shouldAdvanceBuffer: Boolean
        get() = accepted || deduplicated || blocked
}

data class RemoteDeleteAck(
    val deletedCount: Int,
    val range: String,
)

/**
 * Abstraction over Silan v0.3 typing-event HTTP endpoints (`POST /api/ime/events` and
 * `DELETE /api/ime/events`) so request/response contracts stay cleanly isolated.
 */
interface TypingEventsEndpoint {
    val eventsPath: String
    fun encodeEventPayload(event: TypingEventRecord, includeAppName: Boolean): String?
    fun encodeEventPayload(event: TypingEventRecord, includeAppName: Boolean, spaceId: String?): String? =
        encodeEventPayload(event, includeAppName)
    fun parseEventUploadResponse(jsonBody: String): TypingEventUploadAck?
    fun deleteEventsPath(range: RemoteDeleteRange): String
    fun parseDeleteResponse(code: Int, jsonBody: String, requestedRange: RemoteDeleteRange): RemoteDeleteAck?
}

object DefaultTypingEventsEndpoint : TypingEventsEndpoint {
    override val eventsPath: String = "/api/ime/events"

    override fun encodeEventPayload(event: TypingEventRecord, includeAppName: Boolean): String? =
        encodeEventPayload(event, includeAppName = includeAppName, spaceId = null)

    override fun encodeEventPayload(
        event: TypingEventRecord,
        includeAppName: Boolean,
        spaceId: String?,
    ): String? = TypingEventJson.encodeImeEventRequest(
        record = event,
        includeAppName = includeAppName,
        spaceId = spaceId,
    )

    override fun parseEventUploadResponse(jsonBody: String): TypingEventUploadAck? {
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        val accepted = obj["accepted"] as? Boolean ?: return null
        val deduplicated = obj["deduplicated"] as? Boolean ?: return null
        val blocked = (obj["blocked"] as? Boolean) ?: false
        val eventId = (obj["eventId"] as? String)?.trim().orEmpty()
        if (eventId.isEmpty() && !blocked) return null
        val createdAtMs = (obj["createdAtMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
        val blockReason = (obj["blockReason"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return TypingEventUploadAck(
            eventId = eventId,
            accepted = accepted,
            deduplicated = deduplicated,
            blocked = blocked,
            blockReason = blockReason,
            createdAtMs = createdAtMs,
        )
    }

    override fun deleteEventsPath(range: RemoteDeleteRange): String =
        "$eventsPath?range=${range.queryValue}"

    override fun parseDeleteResponse(
        code: Int,
        jsonBody: String,
        requestedRange: RemoteDeleteRange,
    ): RemoteDeleteAck? {
        if (code == 204 && jsonBody.isBlank()) {
            return RemoteDeleteAck(deletedCount = -1, range = requestedRange.queryValue)
        }
        val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
        val deletedCount = parseNonNegativeInt(obj["deletedCount"]) ?: return null
        val rawRange = obj["range"]
        val range = when {
            rawRange == null -> requestedRange.queryValue
            rawRange is String -> rawRange.trim().takeIf {
                it == RemoteDeleteRange.LAST_24H.queryValue || it == RemoteDeleteRange.ALL.queryValue
            } ?: return null
            else -> return null
        }
        return RemoteDeleteAck(deletedCount = deletedCount, range = range)
    }

    private fun parseNonNegativeInt(raw: Any?): Int? = when (raw) {
        is Long -> if (raw in 0L..Int.MAX_VALUE.toLong()) raw.toInt() else null
        is Int -> if (raw >= 0) raw else null
        is Double -> if (raw >= 0.0 && raw <= Int.MAX_VALUE.toDouble() && raw % 1.0 == 0.0) raw.toInt() else null
        else -> null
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
 * Low-power buffered uploader and remote-delete client backed by [SilanAuthClient] DPoP auth
 * (`ime:memory:write` scope) aligned to Silan v0.3 single-event `POST /api/ime/events` and
 * `DELETE /api/ime/events?range=24h|all`.
 *
 * - Auto-triggers when the local encrypted buffer reaches 20 events, or on keyboard hide when at
 *   least 5 events are queued or the oldest event is >= 15 minutes old.
 * - Drains up to 50 buffered events per run (each as a strict single-event JSON POST), immediately
 *   advancing the buffer on `accepted`, `deduplicated`, or server-side `blocked: true` so the queue
 *   never stalls, and backing off exponentially (1m -> 5m -> 15m -> 60m) on transient failures.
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
        val includeAppName = prefs.isIncludeAppNameEnabled()
        val selectedSpaceId = authClient.selectedSpaceId()
        var totalAccepted = 0
        var totalDedup = 0
        var totalRejected = 0
        var totalFailed = 0
        var totalBufferFlushes = 0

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
                    TelemetryRuntime.storeIfInitialized()?.recordSyncBatchResult(
                        accepted = totalAccepted,
                        deduplicated = totalDedup,
                        blocked = totalRejected,
                        failed = totalFailed,
                        bufferFlushes = totalBufferFlushes,
                        remainingCount = 0,
                    )
                    TypingUploadResult.Uploaded(
                        acceptedCount = totalAccepted,
                        deduplicatedCount = totalDedup,
                        rejectedCount = totalRejected,
                        remainingCount = 0,
                    )
                }
            }

            // Batch buffer removals per chunk so draining N events triggers 1 atomic rewrite + fsync
            // instead of N full-file rewrites, while still flushing partial progress on mid-batch errors.
            val handledIds = LinkedHashSet<String>(batch.size)
            var batchHadSuccess = false
            var batchLatencyMs = 0L
            var batchPayloadBytes = 0
            var lastHttpCode: Int? = null
            var terminalFailure: TypingUploadResult? = null

            try {
                for (event in batch) {
                    val payloadJson = endpoints.encodeEventPayload(
                        event = event,
                        includeAppName = includeAppName,
                        spaceId = selectedSpaceId,
                    )
                    if (payloadJson == null) {
                        handledIds.add(event.clientEventId)
                        totalRejected++
                        continue
                    }
                    batchPayloadBytes += payloadJson.length
                    val body = payloadJson.toRequestBody(JSON_MEDIA_TYPE)
                    val resp = when (
                        val res = authClient.executeAuthenticated(
                            method = "POST",
                            path = endpoints.eventsPath,
                            body = body,
                        )
                    ) {
                        is SilanAuthResult.Success -> res.value
                        is SilanAuthResult.Failure -> {
                            totalFailed++
                            terminalFailure = handleUploadAuthFailureLocked(res.error)
                            break
                        }
                    }
                    lastHttpCode = resp.code
                    batchLatencyMs += resp.latencyMs

                    when (resp.code) {
                        in 200..299 -> {
                            val ack = endpoints.parseEventUploadResponse(resp.body)
                            if (ack == null) {
                                totalFailed++
                                val until = recordFailureLocked()
                                terminalFailure = TypingUploadResult.Failed("服务端返回异常响应", until)
                                break
                            }
                            if (!ack.shouldAdvanceBuffer) {
                                totalFailed++
                                val until = recordFailureLocked()
                                terminalFailure = TypingUploadResult.Failed("服务端未确认任何事件", until)
                                break
                            }
                            handledIds.add(event.clientEventId)
                            batchHadSuccess = true
                            consecutiveFailures = 0
                            nextRetryAtMs = 0L
                            when {
                                ack.blocked -> totalRejected++
                                ack.deduplicated -> totalDedup++
                                ack.accepted -> totalAccepted++
                            }
                        }
                        403 -> {
                            totalFailed++
                            terminalFailure = TypingUploadResult.MissingScope
                            break
                        }
                        404 -> {
                            totalFailed++
                            val until = recordFailureLocked()
                            terminalFailure = TypingUploadResult.Failed(
                                "服务端尚未启用打字数据接口（HTTP 404）",
                                until,
                            )
                            break
                        }
                        429 -> {
                            totalFailed++
                            val until = recordFailureLocked()
                            terminalFailure = TypingUploadResult.Failed("请求过于频繁，稍后自动重试", until)
                            break
                        }
                        502, 503, 504 -> {
                            totalFailed++
                            val until = recordFailureLocked()
                            terminalFailure = TypingUploadResult.Failed(
                                "Silan 服务端暂时不可用（HTTP ${resp.code}）",
                                until,
                            )
                            break
                        }
                        else -> {
                            totalFailed++
                            val until = recordFailureLocked()
                            terminalFailure = TypingUploadResult.Failed("同步失败（HTTP ${resp.code}）", until)
                            break
                        }
                    }
                }
            } finally {
                if (handledIds.isNotEmpty()) {
                    buffer.removeByIds(handledIds)
                    totalBufferFlushes++
                }
                if (batchHadSuccess) {
                    prefs.setLastSyncedAtMs(clockMs())
                }
                if (batchPayloadBytes > 0) {
                    TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                        target = OutboundTargetKind.SILAN_PAIRED,
                        category = OutboundCategory.TYPING_EVENTS,
                        payloadUnits = handledIds.size.coerceAtLeast(1),
                        latencyMs = batchLatencyMs,
                        httpStatus = lastHttpCode,
                        succeeded = terminalFailure == null,
                    )
                }
            }

            if (terminalFailure != null) {
                val remaining = buffer.stats(clockMs()).count
                TelemetryRuntime.storeIfInitialized()?.recordSyncBatchResult(
                    accepted = totalAccepted,
                    deduplicated = totalDedup,
                    blocked = totalRejected,
                    failed = totalFailed,
                    bufferFlushes = totalBufferFlushes,
                    remainingCount = remaining,
                )
                return@synchronized terminalFailure
            }
        }

        val remaining = buffer.stats(clockMs()).count
        TelemetryRuntime.storeIfInitialized()?.recordSyncBatchResult(
            accepted = totalAccepted,
            deduplicated = totalDedup,
            blocked = totalRejected,
            failed = totalFailed,
            bufferFlushes = totalBufferFlushes,
            remainingCount = remaining,
        )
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
    }
}
