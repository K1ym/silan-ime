package io.silan.ime.ai

import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthError
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanNetworkPolicy
import io.silan.ime.telemetry.OutboundCategory
import io.silan.ime.telemetry.OutboundTargetKind
import io.silan.ime.telemetry.TelemetryRuntime
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/** Structured personal-memory citation returned in Silan v0.3 `event: done` SSE payloads. */
data class SilanAssistCitation(
    val memoryId: String,
    val scope: String,
    val excerpt: String,
)

/**
 * Paired Silan AI proxy backend talking to `POST /api/ime/assist` (SSE) and `GET /api/ime/health`.
 *
 * Features:
 * - RFC 9449 DPoP proof headers + transparent single-flight 401 token renewal & revocation via [SilanAuthClient]
 * - Zero hardcoded models or vendors; the paired Silan server owns model selection and memory retrieval
 * - Strict flat `ImeAssistRequestSchema` request contract (`task`, `inputText`, optional `selectedText`, `appPackage`, `locale`, `spaceId`, `maxOutputTokens`)
 * - Per-task connect / TTFT / chunk-read / total timeouts and 0ms non-blocking cancellation (`Call.cancel()`)
 * - Streams `delta`, `done` (with `fullText` and structured personal-memory `citations`), and `error` SSE events
 * - Sends human-readable app label in `appPackage` only when `SilanPairingPrefs.isIncludeAppNameInSync` is enabled; never sends raw package names
 * - Privacy-safe metrics logging (never logs user text, model output, app names, or access tokens)
 */
class SilanPairedBackend(
    private val authClient: SilanAuthClient,
    private val baseClient: OkHttpClient = SHARED_CLIENT,
    private val metricsLogger: AiMetricsLogger = AiMetricsLogger.NOOP,
    private val executor: ExecutorService = SHARED_EXECUTOR,
    private val scheduler: ScheduledExecutorService = SHARED_SCHEDULER,
    private val timeoutOverrides: ((OpenAiCompatBackend.TaskKind) -> AiTimeoutPolicy)? = null,
    private val includeAppNameProvider: () -> Boolean = { authClient.isIncludeAppNameInSync() },
) : AiBackend {

    override val id: String = "silan_paired"

    override val capabilities: AiCapabilities = AiCapabilities(
        supportsStreaming = true,
        supportsPersonalMemory = true,
        supportsCitations = true,
        supportsTypingTelemetry = true,
    )

    override fun stream(
        request: AiTaskRequest,
        listener: AiStreamListener,
    ): AiCallHandle {
        val kind = when (request) {
            is AiTaskRequest.Rewrite -> OpenAiCompatBackend.TaskKind.REWRITE
            is AiTaskRequest.Complete -> OpenAiCompatBackend.TaskKind.COMPLETE
            is AiTaskRequest.AskSilan -> OpenAiCompatBackend.TaskKind.ASK_SILAN
            is AiTaskRequest.VoicePolish -> OpenAiCompatBackend.TaskKind.VOICE_POLISH
        }
        val meta = buildMetricMeta(request)
        val sanitizer: (String) -> String = when (request) {
            is AiTaskRequest.Rewrite -> { raw -> AiOutputSanitizer.sanitize(raw, request.selectedText) }
            is AiTaskRequest.Complete -> { raw -> AiOutputSanitizer.sanitizeCompletion(raw, request.prefixBeforeCursor) }
            is AiTaskRequest.AskSilan -> { raw -> AiOutputSanitizer.sanitize(raw, originalText = null) }
            is AiTaskRequest.VoicePolish -> { raw -> AiOutputSanitizer.sanitize(raw, request.rawTranscript) }
        }

        val fullUrl = when (val resolved = authClient.resolveEndpointUrl(ASSIST_PATH)) {
            is SilanAuthResult.Failure -> {
                val mapped = mapAuthError(resolved.error)
                emitImmediateFailure(listener, meta, mapped)
                return NOOP_HANDLE
            }
            is SilanAuthResult.Success -> resolved.value
        }

        val includeAppName = includeAppNameProvider()
        val payloadJson = buildAssistRequestJson(
            request = request,
            includeAppName = includeAppName,
            spaceId = authClient.selectedSpaceId(),
        )
        if (payloadJson == null) {
            emitImmediateFailure(listener, meta, AiError.Unknown("empty_input"))
            return NOOP_HANDLE
        }
        val defaultPolicy = if (request is AiTaskRequest.VoicePolish) {
            AiTimeoutPolicy.forVoicePolish(request.rawTranscript.length, silanPaired = true)
        } else {
            defaultTimeoutPolicy(kind)
        }
        val policy = timeoutOverrides?.invoke(kind) ?: defaultPolicy
        val handle = ActiveCallHandle(listener)
        val startNs = System.nanoTime()

        executor.execute {
            executeAssist(
                fullUrl = fullUrl,
                payloadJson = payloadJson,
                policy = policy,
                meta = meta,
                sanitizer = sanitizer,
                handle = handle,
                startNs = startNs,
            )
        }
        return handle
    }

    override fun healthCheck(onResult: (Result<AiHealthStatus>) -> Unit): AiCallHandle {
        val fullUrl = when (val resolved = authClient.resolveEndpointUrl(authClient.healthPath())) {
            is SilanAuthResult.Failure -> {
                onResult(Result.failure(mapAuthError(resolved.error)))
                return NOOP_HANDLE
            }
            is SilanAuthResult.Success -> resolved.value
        }

        val policy = timeoutOverrides?.invoke(OpenAiCompatBackend.TaskKind.HEALTH_CHECK)
            ?: defaultTimeoutPolicy(OpenAiCompatBackend.TaskKind.HEALTH_CHECK)
        val cancelled = AtomicBoolean(false)
        val done = AtomicBoolean(false)
        val activeCall = AtomicReference<Call?>(null)

        fun finish(result: Result<AiHealthStatus>) {
            if (done.compareAndSet(false, true)) {
                onResult(result)
            }
        }

        val handle = object : AiCallHandle {
            override fun cancel() {
                if (!cancelled.compareAndSet(false, true)) return
                activeCall.getAndSet(null)?.cancel()
                finish(Result.failure(AiError.Cancelled()))
            }
        }

        executor.execute {
            if (cancelled.get()) return@execute
            val startNs = System.nanoTime()
            val healthClient = baseClient.newBuilder()
                .connectTimeout(policy.connectMs, TimeUnit.MILLISECONDS)
                .readTimeout(policy.chunkReadMs, TimeUnit.MILLISECONDS)
                .writeTimeout(policy.connectMs, TimeUnit.MILLISECONDS)
                .callTimeout(policy.totalMs, TimeUnit.MILLISECONDS)
                .build()

            var token = when (val tokenRes = authClient.getValidAccessToken()) {
                is SilanAuthResult.Failure -> {
                    if (!cancelled.get()) finish(Result.failure(mapAuthError(tokenRes.error)))
                    return@execute
                }
                is SilanAuthResult.Success -> tokenRes.value
            }

            for (attempt in 0..1) {
                if (cancelled.get()) return@execute
                val req = when (
                    val built = authClient.buildDpopRequest(
                        method = "GET",
                        fullUrl = fullUrl,
                        accessToken = token,
                        body = null,
                        defaultAccept = "application/json",
                    )
                ) {
                    is SilanAuthResult.Failure -> {
                        if (!cancelled.get()) finish(Result.failure(mapAuthError(built.error)))
                        return@execute
                    }
                    is SilanAuthResult.Success -> built.value
                }

                val call = healthClient.newCall(req)
                activeCall.set(call)
                if (cancelled.get()) {
                    call.cancel()
                    return@execute
                }

                var response: Response? = null
                try {
                    response = call.execute()
                    val httpCode = response.code
                    val retryAfter = response.header("Retry-After")?.trim()?.toIntOrNull()
                    val bodyText = readBoundedBody(response)
                    response.close()
                    response = null

                    if (httpCode == 401) {
                        if (attempt == 0) {
                            token = when (val renewRes = authClient.getValidAccessToken(forceRefreshRejectedToken = token)) {
                                is SilanAuthResult.Failure -> {
                                    if (!cancelled.get()) finish(Result.failure(mapAuthError(renewRes.error)))
                                    return@execute
                                }
                                is SilanAuthResult.Success -> renewRes.value
                            }
                            continue
                        }
                        authClient.revokeAfterUnauthorized(bodyText)
                        if (!cancelled.get()) finish(Result.failure(AiError.Unauthorized()))
                        return@execute
                    }

                    if (!isHttpSuccess(httpCode)) {
                        val mapped = mapHttpError(httpCode, bodyText, retryAfter)
                        if (!cancelled.get()) finish(Result.failure(mapped))
                        return@execute
                    }

                    val totalMs = elapsedMs(startNs)
                    val parsed = authClient.parseHealthResponse(bodyText, totalMs)
                    if (parsed == null) {
                        if (!cancelled.get()) finish(Result.failure(AiError.Unknown("invalid_health_response")))
                        return@execute
                    }
                    if (!parsed.ok) {
                        if (!cancelled.get()) finish(Result.failure(AiError.ServerError(503)))
                        return@execute
                    }
                    authClient.recordHealthSuccess(parsed)
                    if (!parsed.modelConfigured) {
                        if (!cancelled.get()) {
                            finish(Result.failure(AiError.ModelUnsupported(MODEL_UNCONFIGURED_DETAIL)))
                        }
                        return@execute
                    }
                    if (!cancelled.get()) {
                        val modelLabel = parsed.environmentName
                            .ifBlank { authClient.environmentName() }
                            .ifBlank { "Silan" }
                        finish(
                            Result.success(
                                AiHealthStatus(
                                    ttftMs = totalMs,
                                    totalMs = totalMs,
                                    model = modelLabel,
                                ),
                            ),
                        )
                    }
                    return@execute
                } catch (e: IOException) {
                    if (cancelled.get()) return@execute
                    finish(Result.failure(mapIoException(e, callCanceledByOkHttp = call.isCanceled())))
                    return@execute
                } catch (_: Exception) {
                    if (cancelled.get()) return@execute
                    finish(Result.failure(AiError.Unknown("unexpected")))
                    return@execute
                } finally {
                    runCatching { response?.close() }
                }
            }
        }
        return handle
    }

    private fun executeAssist(
        fullUrl: String,
        payloadJson: String,
        policy: AiTimeoutPolicy,
        meta: MetricMeta,
        sanitizer: (String) -> String,
        handle: ActiveCallHandle,
        startNs: Long,
    ) {
        if (handle.isCancelled()) return

        var accessToken = when (val tokenRes = authClient.getValidAccessToken()) {
            is SilanAuthResult.Failure -> {
                emitFailure(handle, meta, mapAuthError(tokenRes.error), httpCode = null, startNs = startNs)
                return
            }
            is SilanAuthResult.Success -> tokenRes.value
        }

        val attemptClient = baseClient.newBuilder()
            .connectTimeout(policy.connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(policy.chunkReadMs, TimeUnit.MILLISECONDS)
            .writeTimeout(policy.connectMs, TimeUnit.MILLISECONDS)
            .callTimeout(policy.totalMs, TimeUnit.MILLISECONDS)
            .build()

        for (attempt in 0..1) {
            if (handle.isCancelled()) return

            val requestBody = payloadJson.toRequestBody(JSON_MEDIA_TYPE)
            val httpRequest = when (
                val built = authClient.buildDpopRequest(
                    method = "POST",
                    fullUrl = fullUrl,
                    accessToken = accessToken,
                    body = requestBody,
                    extraHeaders = mapOf("Accept" to "text/event-stream"),
                    defaultAccept = "text/event-stream",
                )
            ) {
                is SilanAuthResult.Failure -> {
                    emitFailure(handle, meta, mapAuthError(built.error), httpCode = null, startNs = startNs)
                    return
                }
                is SilanAuthResult.Success -> built.value
            }

            val call = attemptClient.newCall(httpRequest)
            handle.setActiveCall(call)
            if (handle.isCancelled()) {
                call.cancel()
                return
            }

            val timedOutStage = AtomicReference<String?>(null)
            val firstContentSeen = AtomicBoolean(false)
            val ttftTimer = scheduler.schedule(
                {
                    if (!firstContentSeen.get() && !handle.isCancelled()) {
                        timedOutStage.compareAndSet(null, "ttft")
                        call.cancel()
                    }
                },
                policy.ttftMs,
                TimeUnit.MILLISECONDS,
            )
            handle.setTtftTimer(ttftTimer)

            val attemptStartNs = System.nanoTime()
            var response: Response? = null
            try {
                response = call.execute()
                val httpCode = response.code

                if (httpCode == 401) {
                    ttftTimer.cancel(false)
                    val errBody = readBoundedBody(response)
                    response.close()
                    response = null

                    if (attempt == 0 && !handle.isCancelled()) {
                        accessToken = when (
                            val renewRes = authClient.getValidAccessToken(forceRefreshRejectedToken = accessToken)
                        ) {
                            is SilanAuthResult.Failure -> {
                                emitFailure(
                                    handle,
                                    meta,
                                    mapAuthError(renewRes.error),
                                    httpCode = 401,
                                    startNs = startNs,
                                )
                                return
                            }
                            is SilanAuthResult.Success -> renewRes.value
                        }
                        continue
                    }

                    authClient.revokeAfterUnauthorized(errBody)
                    emitFailure(handle, meta, AiError.Unauthorized(), httpCode = 401, startNs = startNs)
                    return
                }

                if (!response.isSuccessful) {
                    ttftTimer.cancel(false)
                    val retryAfterHeader = response.header("Retry-After")?.trim()?.toIntOrNull()
                    val errBody = readBoundedBody(response)
                    response.close()
                    response = null

                    val mapped = mapHttpError(httpCode, errBody, retryAfterHeader)
                    emitFailure(handle, meta, mapped, httpCode = httpCode, startNs = startNs)
                    return
                }

                val body = response.body
                if (body == null) {
                    ttftTimer.cancel(false)
                    emitFailure(handle, meta, AiError.Unknown("empty_body"), httpCode = httpCode, startNs = startNs)
                    return
                }

                val thoughtFilter = ThoughtTagFilter()
                val rawOutput = StringBuilder()
                var ttftMs = -1L
                var doneFullText: String? = null
                var citations: List<String> = emptyList()
                var usage: AiTokenUsage? = null

                fun onVisibleText(chunk: String) {
                    if (chunk.isEmpty() || handle.isCancelled()) return
                    if (firstContentSeen.compareAndSet(false, true)) {
                        ttftTimer.cancel(false)
                        ttftMs = elapsedMs(attemptStartNs)
                    }
                    rawOutput.append(chunk)
                    handle.emitDelta(chunk)
                }

                val streamError = readAssistSseStream(
                    source = body.source(),
                    isCancelled = { handle.isCancelled() },
                    onDelta = { chunk -> thoughtFilter.push(chunk, ::onVisibleText) },
                    onDone = { fullText, doneCitations, doneUsage ->
                        doneFullText = fullText
                        citations = doneCitations
                        usage = doneUsage
                        if (!fullText.isNullOrEmpty() && firstContentSeen.compareAndSet(false, true)) {
                            ttftTimer.cancel(false)
                            ttftMs = elapsedMs(attemptStartNs)
                        }
                    },
                )

                ttftTimer.cancel(false)
                if (handle.isCancelled()) return

                if (streamError != null) {
                    emitFailure(handle, meta, streamError, httpCode = httpCode, startNs = startNs)
                    return
                }

                thoughtFilter.flush(::onVisibleText)
                if (handle.isCancelled()) return

                val totalMs = elapsedMs(startNs)
                val resolvedTtftMs = if (ttftMs >= 0L) ttftMs else totalMs
                val finalRaw = if (!doneFullText.isNullOrEmpty()) {
                    stripThoughtBlock(doneFullText!!)
                } else {
                    rawOutput.toString()
                }
                val cleaned = sanitizer(finalRaw)

                metricsLogger.log(
                    AiMetricEvent(
                        taskType = meta.taskType,
                        action = meta.action,
                        scene = meta.scene,
                        inputChars = meta.inputChars,
                        outputChars = cleaned.length,
                        promptTokens = usage?.promptTokens,
                        completionTokens = usage?.completionTokens,
                        cachedTokens = usage?.cachedPromptTokens,
                        ttftMs = resolvedTtftMs,
                        totalMs = totalMs,
                        httpStatus = httpCode,
                        hasKey = true,
                    ),
                )
                TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                    target = OutboundTargetKind.SILAN_PAIRED,
                    category = OutboundCategory.ASSIST,
                    payloadUnits = meta.inputChars,
                    latencyMs = totalMs,
                    httpStatus = httpCode,
                    succeeded = true,
                )

                handle.emitComplete(
                    AiCompletedResult(
                        fullText = cleaned,
                        citations = citations,
                        usage = usage,
                        ttftMs = resolvedTtftMs,
                        totalMs = totalMs,
                    ),
                )
                return
            } catch (e: IOException) {
                ttftTimer.cancel(false)
                if (handle.isCancelled()) return

                val stage = timedOutStage.get()
                if (stage != null) {
                    emitFailure(handle, meta, AiError.Timeout(stage), httpCode = null, startNs = startNs)
                    return
                }
                emitFailure(
                    handle,
                    meta,
                    mapIoException(e, callCanceledByOkHttp = call.isCanceled()),
                    httpCode = null,
                    startNs = startNs,
                )
                return
            } catch (_: Exception) {
                ttftTimer.cancel(false)
                if (handle.isCancelled()) return
                emitFailure(handle, meta, AiError.Unknown("unexpected"), httpCode = null, startNs = startNs)
                return
            } finally {
                runCatching { response?.close() }
            }
        }
    }

    private fun emitImmediateFailure(
        listener: AiStreamListener,
        meta: MetricMeta,
        error: AiError,
    ) {
        metricsLogger.log(
            AiMetricEvent(
                taskType = meta.taskType,
                action = meta.action,
                scene = meta.scene,
                inputChars = meta.inputChars,
                outputChars = 0,
                totalMs = 0L,
                httpStatus = null,
                errorCategory = error.errorCategory,
                hasKey = false,
            ),
        )
        listener.onError(error)
    }

    private fun emitFailure(
        handle: ActiveCallHandle,
        meta: MetricMeta,
        error: AiError,
        httpCode: Int?,
        startNs: Long,
    ) {
        if (handle.isCancelled()) return
        metricsLogger.log(
            AiMetricEvent(
                taskType = meta.taskType,
                action = meta.action,
                scene = meta.scene,
                inputChars = meta.inputChars,
                outputChars = 0,
                totalMs = elapsedMs(startNs),
                httpStatus = httpCode,
                errorCategory = error.errorCategory,
                hasKey = true,
            ),
        )
        TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
            target = OutboundTargetKind.SILAN_PAIRED,
            category = OutboundCategory.ASSIST,
            payloadUnits = meta.inputChars,
            latencyMs = elapsedMs(startNs),
            httpStatus = httpCode,
            succeeded = false,
        )
        handle.emitError(error)
    }

    private fun defaultTimeoutPolicy(kind: OpenAiCompatBackend.TaskKind): AiTimeoutPolicy = when (kind) {
        OpenAiCompatBackend.TaskKind.REWRITE -> AiTimeoutPolicy.SILAN_REWRITE
        OpenAiCompatBackend.TaskKind.COMPLETE -> AiTimeoutPolicy.SILAN_COMPLETE
        OpenAiCompatBackend.TaskKind.ASK_SILAN -> AiTimeoutPolicy.SILAN_ASK_SILAN
        OpenAiCompatBackend.TaskKind.VOICE_POLISH -> AiTimeoutPolicy.SILAN_VOICE_POLISH
        OpenAiCompatBackend.TaskKind.HEALTH_CHECK -> AiTimeoutPolicy.SILAN_HEALTH_CHECK
    }

    private fun buildMetricMeta(request: AiTaskRequest): MetricMeta = when (request) {
        is AiTaskRequest.Rewrite -> MetricMeta(
            taskType = "rewrite",
            action = request.action.metricTag,
            scene = request.context.scene.metricTag,
            inputChars = request.selectedText.length,
        )
        is AiTaskRequest.Complete -> MetricMeta(
            taskType = "complete",
            action = null,
            scene = request.context.scene.metricTag,
            inputChars = request.prefixBeforeCursor.length,
        )
        is AiTaskRequest.AskSilan -> MetricMeta(
            taskType = "ask",
            action = if (request.makeShorter) "shorter" else null,
            scene = request.context.scene.metricTag,
            inputChars = request.instruction.length +
                (request.selectedText?.length ?: 0) +
                (request.quotedClipboard?.length ?: 0),
        )
        is AiTaskRequest.VoicePolish -> MetricMeta(
            taskType = "voice_polish",
            action = null,
            scene = request.context.scene.metricTag,
            inputChars = request.rawTranscript.length,
        )
    }

    private data class MetricMeta(
        val taskType: String,
        val action: String?,
        val scene: String?,
        val inputChars: Int,
    )

    private class ActiveCallHandle(
        private val listener: AiStreamListener,
    ) : AiCallHandle {
        private val cancelled = AtomicBoolean(false)
        private val terminalEmitted = AtomicBoolean(false)
        private val activeCall = AtomicReference<Call?>(null)
        private val ttftTimer = AtomicReference<ScheduledFuture<*>?>(null)

        fun isCancelled(): Boolean = cancelled.get()

        fun setActiveCall(call: Call) {
            activeCall.set(call)
        }

        fun setTtftTimer(future: ScheduledFuture<*>) {
            ttftTimer.getAndSet(future)?.cancel(false)
        }

        fun emitDelta(chunk: String) {
            if (cancelled.get() || terminalEmitted.get()) return
            listener.onDelta(chunk)
        }

        fun emitComplete(result: AiCompletedResult) {
            if (cancelled.get()) return
            if (terminalEmitted.compareAndSet(false, true)) {
                listener.onComplete(result)
            }
        }

        fun emitError(error: AiError) {
            if (terminalEmitted.compareAndSet(false, true)) {
                listener.onError(error)
            }
        }

        override fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            ttftTimer.getAndSet(null)?.cancel(false)
            activeCall.getAndSet(null)?.cancel()
            emitError(AiError.Cancelled())
        }
    }

    companion object {
        const val ASSIST_PATH = "/api/ime/assist"
        const val MODEL_UNCONFIGURED_DETAIL = "Silan 服务端未配置模型"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_ERROR_BODY_BYTES = 16_384L
        private const val MAX_ASSIST_INPUT_CHARS = 16_000
        private const val MAX_APP_PACKAGE_CHARS = 256
        private const val MIN_LOCALE_CHARS = 2
        private const val MAX_LOCALE_CHARS = 32
        private const val MIN_OUTPUT_TOKENS = 16
        private const val MAX_OUTPUT_TOKENS = 4096
        private const val REWRITE_MIN_TOKENS = 128
        private const val REWRITE_MAX_TOKENS = 1024
        private const val COMPLETE_MAX_TOKENS = 32
        private const val ASK_MAX_TOKENS = 512
        private const val ASK_HISTORY_MAX_TURNS = 10
        private const val ASK_HISTORY_MAX_CHARS = 3_200
        private const val VOICE_POLISH_MIN_TOKENS = 128
        private const val VOICE_POLISH_MAX_TOKENS = 4096

        private val NOOP_HANDLE = object : AiCallHandle {
            override fun cancel() = Unit
        }

        private val SHARED_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(SilanNetworkPolicy.cleartextGuard)
                .addNetworkInterceptor(SilanNetworkPolicy.cleartextGuard)
                .build()
        }

        private val SHARED_EXECUTOR: ExecutorService by lazy {
            Executors.newCachedThreadPool { r ->
                Thread(r, "silan-paired-ai-net").apply { isDaemon = true }
            }
        }

        private val SHARED_SCHEDULER: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "silan-paired-ai-timer").apply { isDaemon = true }
            }
        }

        private data class FlatAssistPayload(
            val task: String,
            val inputText: String,
            val selectedText: String?,
            val maxOutputTokens: Int,
        )

        /**
         * Serializes [AiTaskRequest] into the strict flat Silan v0.3 `POST /api/ime/assist` JSON
         * contract (`ImeAssistRequestSchema`).
         *
         * Only allowed keys (`task`, `inputText`, optional `selectedText`, `appPackage`, `locale`,
         * `spaceId`, `maxOutputTokens`) are ever emitted, never with `null` values, never with a
         * `model` field, and never leaking raw package names.
         */
        internal fun buildAssistRequestJson(
            request: AiTaskRequest,
            includeAppName: Boolean,
            spaceId: String? = null,
        ): String? {
            val flat = buildFlatAssistPayload(request) ?: return null
            val safeInput = truncateSafely(flat.inputText.trim(), MAX_ASSIST_INPUT_CHARS)
            if (safeInput.isEmpty()) return null
            val safeSelected = flat.selectedText
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { truncateSafely(it, MAX_ASSIST_INPUT_CHARS) }
            val safeAppPackage = if (includeAppName &&
                !EditorSensitivity.isHardBlockedTypingPackage(request.context.localPackageHint)
            ) {
                request.context.appName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { truncateSafely(it, MAX_APP_PACKAGE_CHARS) }
            } else {
                null
            }
            val safeLocale = request.context.localeHint
                .trim()
                .let { truncateSafely(it, MAX_LOCALE_CHARS) }
                .takeIf { it.length >= MIN_LOCALE_CHARS }
            val safeSpaceId = spaceId
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 128 && it.none { ch -> ch.code < 0x20 || ch.code == 0x7F } }
            val safeMaxTokens = flat.maxOutputTokens.coerceIn(MIN_OUTPUT_TOKENS, MAX_OUTPUT_TOKENS)

            return buildString(safeInput.length + (safeSelected?.length ?: 0) + 128) {
                append('{')
                append("\"task\":").append(AiJson.quote(flat.task))
                append(",\"inputText\":").append(AiJson.quote(safeInput))
                if (safeSelected != null) {
                    append(",\"selectedText\":").append(AiJson.quote(safeSelected))
                }
                if (safeAppPackage != null) {
                    append(",\"appPackage\":").append(AiJson.quote(safeAppPackage))
                }
                if (safeLocale != null) {
                    append(",\"locale\":").append(AiJson.quote(safeLocale))
                }
                if (safeSpaceId != null) {
                    append(",\"spaceId\":").append(AiJson.quote(safeSpaceId))
                }
                append(",\"maxOutputTokens\":").append(safeMaxTokens)
                append('}')
            }
        }

        private fun buildFlatAssistPayload(request: AiTaskRequest): FlatAssistPayload? {
            return when (request) {
                is AiTaskRequest.Rewrite -> {
                    val maxSelectedChars = if (request.action.isClipboardAction) {
                        EditorSensitivity.MAX_CLIPBOARD_AI_CHARS
                    } else {
                        EditorSensitivity.MAX_SELECTED_TEXT_CHARS
                    }
                    val selected = truncateSafely(request.selectedText.trim(), maxSelectedChars)
                    if (selected.isEmpty()) return null
                    val before = PromptBuilder.takeTail(
                        request.context.textBeforeCursor,
                        EditorSensitivity.REWRITE_BEFORE_MAX_CHARS,
                    ).trim()
                    val after = truncateSafely(
                        request.context.textAfterCursor,
                        EditorSensitivity.REWRITE_AFTER_MAX_CHARS,
                    ).trim()
                    val targetEn = request.targetLanguage.equals("en", ignoreCase = true)
                    val actionInstruction = when (request.action) {
                        RewriteAction.POLISH -> "润色"
                        RewriteAction.TRANSLATE -> "翻译（中英互译）"
                        RewriteAction.SHORTEN -> "缩短"
                        RewriteAction.TONE -> "换语气：${(request.tonePreset ?: TonePreset.POLITE).label}"
                        RewriteAction.CLIPBOARD_TRANSLATE ->
                            if (targetEn) "将剪贴板内容翻译为自然流畅的英文" else "将剪贴板内容翻译为自然流畅的中文"
                        RewriteAction.CLIPBOARD_SUMMARIZE ->
                            if (targetEn) "用简明扼要的英文总结剪贴板内容的核心要点" else "用简明扼要的中文总结剪贴板内容的核心要点"
                    }
                    val prev = request.previousDraft?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { truncateSafely(it, maxSelectedChars) }
                    val input = buildString {
                        append("动作：").append(actionInstruction)
                        append("\n场景：").append(request.context.scene.label)
                        if (prev != null) {
                            append("\n上一版草稿（请换一种自然表达）：").append(prev)
                        }
                        if (before.isNotEmpty()) {
                            append("\n前文：").append(before)
                        }
                        if (after.isNotEmpty()) {
                            append("\n后文：").append(after)
                        }
                        append("\n原文：\n").append(selected)
                    }
                    FlatAssistPayload(
                        task = "rewrite",
                        inputText = input,
                        selectedText = selected,
                        maxOutputTokens = (selected.length * 2).coerceIn(REWRITE_MIN_TOKENS, REWRITE_MAX_TOKENS),
                    )
                }

                is AiTaskRequest.Complete -> {
                    val source = request.prefixBeforeCursor.ifEmpty { request.context.textBeforeCursor }
                    val prefix = PromptBuilder.takeTailAtBoundary(
                        source,
                        EditorSensitivity.COMPLETE_BEFORE_MAX_CHARS,
                    ).trim()
                    if (prefix.isEmpty()) return null
                    FlatAssistPayload(
                        task = "complete",
                        inputText = prefix,
                        selectedText = null,
                        maxOutputTokens = COMPLETE_MAX_TOKENS,
                    )
                }

                is AiTaskRequest.AskSilan -> {
                    val instruction = request.instruction.trim()
                    if (instruction.isEmpty()) return null
                    val before = PromptBuilder.takeTail(
                        request.context.textBeforeCursor,
                        EditorSensitivity.ASK_BEFORE_MAX_CHARS,
                    )
                    val after = truncateSafely(
                        request.context.textAfterCursor,
                        EditorSensitivity.ASK_AFTER_MAX_CHARS,
                    )
                    val draftCombined = (before + after).trim()
                    val selected = request.selectedText
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { truncateSafely(it, EditorSensitivity.MAX_SELECTED_TEXT_CHARS) }
                    val clipboard = request.quotedClipboard
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { truncateSafely(it, EditorSensitivity.ASK_CLIPBOARD_MAX_CHARS) }
                    val previous = request.previousDraft
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { truncateSafely(it, EditorSensitivity.MAX_SELECTED_TEXT_CHARS) }
                    val history = PromptBuilder.trimConversationHistory(
                        history = request.conversationHistory,
                        maxTurns = ASK_HISTORY_MAX_TURNS,
                        maxTotalChars = ASK_HISTORY_MAX_CHARS,
                    )
                    val input = buildString {
                        if (history.isNotEmpty()) {
                            append("对话历史（请结合上下文继续回复）：\n")
                            for (turn in history) {
                                val speaker = if (turn.role == AskChatRole.USER) "用户" else "Silan"
                                append(speaker).append("：").append(turn.text).append('\n')
                            }
                            append("当前消息：\n")
                        }
                        append(instruction)
                        if (draftCombined.isNotEmpty()) {
                            append("\n当前草稿：\n").append(draftCombined)
                        }
                        if (clipboard != null) {
                            append("\n引用剪贴板：\n").append(clipboard)
                        }
                        if (previous != null) {
                            append("\n上一版草稿：\n").append(previous)
                            append("\n要求：")
                            append(
                                if (request.makeShorter) {
                                    "保留核心意思，压缩到原来一半长度以内。"
                                } else {
                                    "换一种不同的自然说法。"
                                },
                            )
                        } else if (request.makeShorter) {
                            append("\n要求：尽量简短。")
                        }
                        if (request.context.scene != AppScene.GENERAL) {
                            append("\n场景：").append(request.context.scene.label)
                        }
                    }
                    FlatAssistPayload(
                        task = "ask_silan",
                        inputText = input,
                        selectedText = selected,
                        maxOutputTokens = ASK_MAX_TOKENS,
                    )
                }

                is AiTaskRequest.VoicePolish -> {
                    val transcript = truncateSafely(
                        request.rawTranscript.trim(),
                        EditorSensitivity.VOICE_POLISH_MAX_TRANSCRIPT_CHARS,
                    )
                    if (transcript.isEmpty()) return null
                    val before = PromptBuilder.takeTail(
                        request.context.textBeforeCursor,
                        EditorSensitivity.REWRITE_BEFORE_MAX_CHARS,
                    ).trim()
                    val after = truncateSafely(
                        request.context.textAfterCursor,
                        EditorSensitivity.REWRITE_AFTER_MAX_CHARS,
                    ).trim()
                    val input = if (request.context.scene == AppScene.GENERAL && before.isEmpty() && after.isEmpty()) {
                        transcript
                    } else {
                        buildString {
                            if (request.context.scene != AppScene.GENERAL) {
                                append("场景：").append(request.context.scene.label).append('\n')
                            }
                            if (before.isNotEmpty()) {
                                append("前文：").append(before).append('\n')
                            }
                            if (after.isNotEmpty()) {
                                append("后文：").append(after).append('\n')
                            }
                            append("口述原文：\n").append(transcript)
                        }
                    }
                    FlatAssistPayload(
                        task = "voice_polish",
                        inputText = input,
                        selectedText = null,
                        maxOutputTokens = (transcript.length * 2).coerceIn(
                            VOICE_POLISH_MIN_TOKENS,
                            VOICE_POLISH_MAX_TOKENS,
                        ),
                    )
                }
            }
        }

        private fun truncateSafely(text: String, maxChars: Int): String {
            if (text.length <= maxChars) return text
            var end = maxChars
            if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
                end--
            }
            return text.substring(0, end)
        }

        private fun stripThoughtBlock(text: String): String {
            val filter = ThoughtTagFilter()
            val out = StringBuilder(text.length)
            filter.push(text) { out.append(it) }
            filter.flush { out.append(it) }
            return out.toString()
        }

        /**
         * Reads the `text/event-stream` response from `POST /api/ime/assist`.
         * Handles Silan v0.3 `event: delta`, `event: done` (`fullText` + structured `citations`),
         * and `event: error`.
         */
        internal fun readAssistSseStream(
            source: BufferedSource,
            isCancelled: () -> Boolean,
            onDelta: (String) -> Unit,
            onDone: (fullText: String?, citations: List<String>, usage: AiTokenUsage?) -> Unit,
        ): AiError? {
            var currentEvent: String? = null
            val dataLines = ArrayList<String>(2)
            var doneReceived = false

            fun dispatchEvent(): AiError? {
                if (dataLines.isEmpty()) {
                    currentEvent = null
                    return null
                }
                val eventName = currentEvent?.trim()?.lowercase(Locale.US)
                val data = dataLines.joinToString("\n").trim()
                currentEvent = null
                dataLines.clear()

                if (data.isEmpty()) return null
                val obj = AiJson.parseObjectOrNull(data) ?: return null

                val payloadEvent = (obj["event"] as? String)?.trim()?.lowercase(Locale.US)
                    ?.takeIf { it.isNotEmpty() }
                val effectiveEvent = eventName?.takeIf { it.isNotEmpty() }
                    ?: payloadEvent
                    ?: when {
                        obj.containsKey("text") -> "delta"
                        obj.containsKey("fullText") || obj.containsKey("citations") || obj.containsKey("usage") -> "done"
                        obj.containsKey("code") -> "error"
                        else -> ""
                    }

                when (effectiveEvent) {
                    "delta" -> {
                        val text = obj["text"] as? String
                        if (!text.isNullOrEmpty()) {
                            onDelta(text)
                        }
                    }
                    "done" -> {
                        val fullText = obj["fullText"] as? String
                        val citations = parseCitations(obj["citations"])
                        val usage = parseUsage(obj["usage"])
                        onDone(fullText, citations, usage)
                        doneReceived = true
                    }
                    "error" -> {
                        return mapSseError(obj)
                    }
                }
                return null
            }

            while (!isCancelled() && !doneReceived) {
                val line = source.readUtf8Line() ?: break
                if (line.isEmpty()) {
                    val err = dispatchEvent()
                    if (err != null) return err
                    continue
                }
                if (line.startsWith(":")) continue

                val colon = line.indexOf(':')
                val field = if (colon >= 0) line.substring(0, colon) else line
                val rawValue = if (colon >= 0) {
                    val after = line.substring(colon + 1)
                    if (after.startsWith(" ")) after.substring(1) else after
                } else {
                    ""
                }
                when (field) {
                    "event" -> currentEvent = rawValue.trim()
                    "data" -> dataLines.add(rawValue)
                }
            }

            if (!isCancelled() && !doneReceived && dataLines.isNotEmpty()) {
                val err = dispatchEvent()
                if (err != null) return err
            }
            return null
        }

        internal fun parseStructuredCitations(raw: Any?): List<SilanAssistCitation> {
            val list = raw as? List<*> ?: return emptyList()
            if (list.isEmpty()) return emptyList()
            val out = ArrayList<SilanAssistCitation>(list.size)
            for (item in list) {
                val map = item as? Map<*, *> ?: continue
                val memoryId = (map["memoryId"] as? String)?.trim().orEmpty()
                val scope = (map["scope"] as? String)?.trim().orEmpty()
                val excerpt = (map["excerpt"] as? String)?.trim().orEmpty()
                if (memoryId.isNotEmpty() && scope.isNotEmpty() && excerpt.isNotEmpty()) {
                    out.add(SilanAssistCitation(memoryId = memoryId, scope = scope, excerpt = excerpt))
                }
            }
            return out
        }

        internal fun parseCitations(raw: Any?): List<String> {
            val list = raw as? List<*> ?: return emptyList()
            if (list.isEmpty()) return emptyList()
            val out = ArrayList<String>(list.size)
            for (item in list) {
                when (item) {
                    is Map<*, *> -> {
                        val excerpt = (item["excerpt"] as? String)?.trim()
                        if (!excerpt.isNullOrEmpty()) {
                            out.add(excerpt)
                        }
                    }
                    is String -> {
                        val text = item.trim()
                        if (text.isNotEmpty()) {
                            out.add(text)
                        }
                    }
                }
            }
            return out
        }

        private fun parseUsage(raw: Any?): AiTokenUsage? {
            val map = raw as? Map<*, *> ?: return null
            val promptTokens = ((map["promptTokens"] ?: map["prompt_tokens"]) as? Number)?.toInt() ?: return null
            val completionTokens = ((map["completionTokens"] ?: map["completion_tokens"]) as? Number)?.toInt()
                ?: return null
            val cached = ((map["cachedPromptTokens"] ?: map["cached_prompt_tokens"]) as? Number)?.toInt() ?: 0
            return AiTokenUsage(
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                cachedPromptTokens = cached,
            )
        }

        internal fun mapSseError(obj: Map<String, Any?>): AiError {
            val code = (obj["code"] as? String)?.trim().orEmpty()
            val message = (obj["message"] as? String)?.trim().orEmpty()
            val retryAfter = (obj["retryAfterSeconds"] as? Number)?.toInt()
            return when {
                code == "model_unconfigured" -> AiError.ModelUnsupported(MODEL_UNCONFIGURED_DETAIL)
                code == "model_not_found" -> AiError.ModelUnsupported(message.ifBlank { MODEL_UNCONFIGURED_DETAIL })
                code == "rate_limited" -> AiError.RateLimited(retryAfter)
                code == "budget_exceeded" -> AiError.QuotaExceeded()
                code == "upstream_timeout" || code == "timeout" -> AiError.Timeout("upstream")
                code == "upstream_error" || code == "provider_outage" || code.startsWith("http_5") ->
                    AiError.ServerError(502)
                code == "network_offline" -> AiError.NetworkOffline()
                code == "auth_invalid" ||
                    code == "insufficient_scope" ||
                    code == "permission_denied" ||
                    code == "space_not_authorized" -> AiError.Unauthorized()
                code == "aborted" -> AiError.Cancelled()
                else -> AiError.Unknown(code.ifBlank { "stream_error" })
            }
        }

        internal fun mapHttpError(
            httpCode: Int,
            body: String,
            retryAfterHeader: Int?,
        ): AiError {
            val obj = AiJson.parseObjectOrNull(body)
            val code = (obj?.get("code") as? String)?.trim().orEmpty()
            val errorField = (obj?.get("error") as? String)?.trim().orEmpty()
            val reason = (obj?.get("reason") as? String)?.trim().orEmpty()
            val bodyRetryAfter = (obj?.get("retryAfterSeconds") as? Number)?.toInt()
            return when (httpCode) {
                401, 403 -> AiError.Unauthorized()
                400 -> AiError.Unknown(
                    errorField.ifBlank { reason.ifBlank { code.ifBlank { "invalid_request" } } },
                )
                429 -> AiError.RateLimited(bodyRetryAfter ?: retryAfterHeader)
                503 -> {
                    if (code == "model_unconfigured" || errorField == "model_unconfigured") {
                        AiError.ModelUnsupported(MODEL_UNCONFIGURED_DETAIL)
                    } else {
                        AiError.ServerError(503)
                    }
                }
                404 -> AiError.ServerError(404)
                in 500..599 -> AiError.ServerError(httpCode)
                else -> AiError.Unknown("http_$httpCode")
            }
        }

        internal fun mapAuthError(error: SilanAuthError): AiError = when (error) {
            is SilanAuthError.NotPaired,
            is SilanAuthError.Revoked,
            is SilanAuthError.PairingCredentialInvalid,
            is SilanAuthError.ScopeNotGranted,
            -> AiError.Unauthorized()
            is SilanAuthError.CleartextBlocked,
            is SilanAuthError.Network,
            -> AiError.NetworkOffline()
            is SilanAuthError.EndpointUnavailable -> AiError.ServerError(error.httpCode)
            is SilanAuthError.ServerError -> AiError.ServerError(error.httpCode)
            is SilanAuthError.KeystoreFailed -> AiError.Unknown("keystore_failed")
            is SilanAuthError.Protocol -> AiError.Unknown("protocol_error")
        }

        private fun mapIoException(e: IOException, callCanceledByOkHttp: Boolean): AiError = when {
            e is SocketTimeoutException -> AiError.Timeout("read")
            e is UnknownHostException || e is ConnectException || e is NoRouteToHostException || e is SSLException ->
                AiError.NetworkOffline()
            callCanceledByOkHttp -> AiError.Timeout("total")
            else -> AiError.NetworkOffline()
        }

        private fun readBoundedBody(response: Response): String {
            val body = response.body ?: return ""
            return try {
                val source = body.source()
                source.request(MAX_ERROR_BODY_BYTES)
                val snapshot = source.buffer.clone()
                val toRead = minOf(snapshot.size, MAX_ERROR_BODY_BYTES)
                snapshot.readUtf8(toRead)
            } catch (_: Exception) {
                ""
            }
        }

        private fun isHttpSuccess(code: Int): Boolean = code in 200..299

        private fun elapsedMs(startNs: Long): Long =
            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
    }
}
