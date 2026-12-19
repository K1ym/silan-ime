package io.silan.ime.ai

import io.silan.ime.telemetry.OutboundCategory
import io.silan.ime.telemetry.OutboundTargetKind
import io.silan.ime.telemetry.TelemetryRuntime

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import io.silan.ime.pairing.SilanNetworkPolicy
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

data class AiTimeoutPolicy(
    val connectMs: Long,
    val ttftMs: Long,
    val chunkReadMs: Long,
    val totalMs: Long,
) {
    companion object {
        val REWRITE = AiTimeoutPolicy(
            connectMs = 3_000L,
            ttftMs = 5_000L,
            chunkReadMs = 4_000L,
            totalMs = 12_000L,
        )
        val COMPLETE = AiTimeoutPolicy(
            connectMs = 1_500L,
            ttftMs = 1_200L,
            chunkReadMs = 1_000L,
            totalMs = 2_000L,
        )
        val ASK_SILAN = AiTimeoutPolicy(
            connectMs = 3_000L,
            ttftMs = 6_000L,
            chunkReadMs = 5_000L,
            totalMs = 15_000L,
        )
        val VOICE_POLISH = AiTimeoutPolicy(
            connectMs = 2_000L,
            ttftMs = 2_200L,
            chunkReadMs = 2_000L,
            totalMs = 4_500L,
        )
        val HEALTH_CHECK = AiTimeoutPolicy(
            connectMs = 3_000L,
            ttftMs = 6_000L,
            chunkReadMs = 5_000L,
            totalMs = 10_000L,
        )

        // Paired Silan proxy timeout budgets: account for tunnel RTT and non-blocking async
        // execution when the user's Silan server runs a primary/strong model (real TTFT ~2.4–3.5s).
        // Complete cancels in 0ms on any keystroke; VoicePolish allows instant "用原话" fallback.
        val SILAN_REWRITE = REWRITE
        val SILAN_COMPLETE = AiTimeoutPolicy(
            connectMs = 2_500L,
            ttftMs = 4_500L,
            chunkReadMs = 1_500L,
            totalMs = 6_500L,
        )
        val SILAN_ASK_SILAN = ASK_SILAN
        val SILAN_VOICE_POLISH = AiTimeoutPolicy(
            connectMs = 2_500L,
            ttftMs = 6_500L,
            chunkReadMs = 3_000L,
            totalMs = 12_000L,
        )
        val SILAN_HEALTH_CHECK = AiTimeoutPolicy(
            connectMs = 2_500L,
            ttftMs = 2_500L,
            chunkReadMs = 2_500L,
            totalMs = 4_000L,
        )

        const val VOICE_POLISH_SCALE_BASE_CHARS = 120
        const val VOICE_POLISH_TTFT_MS_PER_EXTRA_CHAR = 3L
        const val VOICE_POLISH_CHUNK_MS_PER_EXTRA_CHAR = 2L
        const val VOICE_POLISH_TOTAL_MS_PER_EXTRA_CHAR = 18L
        const val VOICE_POLISH_MAX_TTFT_MS = 8_000L
        const val VOICE_POLISH_MAX_CHUNK_READ_MS = 5_000L
        const val VOICE_POLISH_MAX_TOTAL_MS = 35_000L
        const val SILAN_VOICE_POLISH_MAX_TTFT_MS = 14_000L
        const val SILAN_VOICE_POLISH_MAX_CHUNK_READ_MS = 6_000L
        const val SILAN_VOICE_POLISH_MAX_TOTAL_MS = 45_000L

        /**
         * Scales the voice polish timeout budget with transcript length so long 3-minute
         * dictations have enough prefill and streaming headroom while short utterances stay fast.
         */
        fun forVoicePolish(transcriptChars: Int, silanPaired: Boolean = false): AiTimeoutPolicy {
            val base = if (silanPaired) SILAN_VOICE_POLISH else VOICE_POLISH
            val extraChars = (transcriptChars.coerceAtLeast(0) - VOICE_POLISH_SCALE_BASE_CHARS)
                .coerceAtLeast(0)
                .toLong()
            if (extraChars == 0L) return base
            val maxTtft = if (silanPaired) SILAN_VOICE_POLISH_MAX_TTFT_MS else VOICE_POLISH_MAX_TTFT_MS
            val maxChunk = if (silanPaired) SILAN_VOICE_POLISH_MAX_CHUNK_READ_MS else VOICE_POLISH_MAX_CHUNK_READ_MS
            val maxTotal = if (silanPaired) SILAN_VOICE_POLISH_MAX_TOTAL_MS else VOICE_POLISH_MAX_TOTAL_MS
            return AiTimeoutPolicy(
                connectMs = base.connectMs,
                ttftMs = (base.ttftMs + extraChars * VOICE_POLISH_TTFT_MS_PER_EXTRA_CHAR)
                    .coerceAtMost(maxTtft),
                chunkReadMs = (base.chunkReadMs + extraChars * VOICE_POLISH_CHUNK_MS_PER_EXTRA_CHAR)
                    .coerceAtMost(maxChunk),
                totalMs = (base.totalMs + extraChars * VOICE_POLISH_TOTAL_MS_PER_EXTRA_CHAR)
                    .coerceAtMost(maxTotal),
            )
        }
    }
}

/**
 * OpenAI-compatible `/chat/completions` streaming backend built on OkHttp 4.12.
 *
 * Features:
 * - HTTP/2 & TLS connection reuse via shared [OkHttpClient] pool
 * - SSE streaming with `reasoning_content` ignored and `<think>`/`<thought>` tags stripped
 * - Vendor-aware thinking-disable injection with automatic 400/422 downgrade & per-endpoint cache
 * - Strict connect / TTFT / chunk-read / total timeouts and 0ms non-blocking cancellation
 * - Privacy-safe metrics logging (never logs API keys or user/model text)
 */
class OpenAiCompatBackend(
    private val config: AiEndpointConfig,
    private val baseClient: OkHttpClient = SHARED_CLIENT,
    private val metricsLogger: AiMetricsLogger = AiMetricsLogger.NOOP,
    private val executor: ExecutorService = SHARED_EXECUTOR,
    private val scheduler: ScheduledExecutorService = SHARED_SCHEDULER,
    private val thinkingUnsupportedCache: MutableSet<String> = GLOBAL_THINKING_UNSUPPORTED_CACHE,
    private val timeoutOverrides: ((TaskKind) -> AiTimeoutPolicy)? = null,
    private val transientRetryDelayMs: Long = DEFAULT_TRANSIENT_RETRY_DELAY_MS,
) : AiBackend {

    enum class TaskKind {
        REWRITE,
        COMPLETE,
        ASK_SILAN,
        VOICE_POLISH,
        HEALTH_CHECK,
    }

    override val id: String = "openai_compat:${config.preset.id}"

    override val capabilities: AiCapabilities = AiCapabilities(
        supportsStreaming = true,
        supportsPersonalMemory = false,
        supportsCitations = false,
        supportsTypingTelemetry = false,
    )

    override fun stream(
        request: AiTaskRequest,
        listener: AiStreamListener,
    ): AiCallHandle {
        val kind = when (request) {
            is AiTaskRequest.Rewrite -> TaskKind.REWRITE
            is AiTaskRequest.Complete -> TaskKind.COMPLETE
            is AiTaskRequest.AskSilan -> TaskKind.ASK_SILAN
            is AiTaskRequest.VoicePolish -> TaskKind.VOICE_POLISH
        }
        val tier = request.recommendedModelTier()
        val effectiveModel = config.modelForTier(tier)
        val prompt = PromptBuilder.build(request)
        val meta = buildMetricMeta(request, tier)
        val sanitizer: (String) -> String = when (request) {
            is AiTaskRequest.Rewrite -> { raw -> AiOutputSanitizer.sanitize(raw, request.selectedText) }
            is AiTaskRequest.Complete -> { raw -> AiOutputSanitizer.sanitizeCompletion(raw, request.prefixBeforeCursor) }
            is AiTaskRequest.AskSilan -> { raw -> AiOutputSanitizer.sanitize(raw, originalText = null) }
            is AiTaskRequest.VoicePolish -> { raw -> AiOutputSanitizer.sanitize(raw, request.rawTranscript) }
        }
        return executeStreaming(
            kind = kind,
            prompt = prompt,
            meta = meta,
            sanitizer = sanitizer,
            listener = listener,
            modelOverride = effectiveModel,
            policyOverride = if (request is AiTaskRequest.VoicePolish) {
                AiTimeoutPolicy.forVoicePolish(request.rawTranscript.length, silanPaired = false)
            } else {
                null
            },
        )
    }

    override fun healthCheck(onResult: (Result<AiHealthStatus>) -> Unit): AiCallHandle {
        val prompt = PromptBuilder.buildHealthCheck()
        val meta = MetricMeta(taskType = "health", action = null, scene = null, inputChars = 4)
        return executeStreaming(
            kind = TaskKind.HEALTH_CHECK,
            prompt = prompt,
            meta = meta,
            sanitizer = { it.trim() },
            listener = object : AiStreamListener {
                override fun onDelta(textChunk: String) = Unit

                override fun onComplete(result: AiCompletedResult) {
                    onResult(
                        Result.success(
                            AiHealthStatus(
                                ttftMs = result.ttftMs,
                                totalMs = result.totalMs,
                                model = config.model,
                            ),
                        ),
                    )
                }

                override fun onError(error: AiError) {
                    onResult(Result.failure(error))
                }
            },
        )
    }

    private fun executeStreaming(
        kind: TaskKind,
        prompt: BuiltPrompt,
        meta: MetricMeta,
        sanitizer: (String) -> String,
        listener: AiStreamListener,
        modelOverride: String? = null,
        policyOverride: AiTimeoutPolicy? = null,
    ): AiCallHandle {
        val endpointUrl = AiPrefs.normalizeChatCompletionsUrl(config.baseUrl)
        if (!AiPrefs.isValidEndpointUrl(endpointUrl)) {
            val err = AiError.NetworkOffline()
            listener.onError(err)
            return NOOP_HANDLE
        }
        val targetModel = modelOverride?.trim()?.takeIf { it.isNotEmpty() } ?: config.model
        if (targetModel.isBlank()) {
            val err = AiError.ModelUnsupported("模型名称为空")
            listener.onError(err)
            return NOOP_HANDLE
        }
        if (config.apiKey.isBlank()) {
            val err = AiError.Unauthorized()
            listener.onError(err)
            return NOOP_HANDLE
        }

        val policy = timeoutOverrides?.invoke(kind) ?: policyOverride ?: defaultTimeoutPolicy(kind)
        val cacheKey = "$endpointUrl|$targetModel"
        val allowThinkingDowngradeRetry = kind != TaskKind.COMPLETE
        val allowTransientRetry = kind == TaskKind.REWRITE || kind == TaskKind.ASK_SILAN

        val handle = ActiveCallHandle(listener)
        val startNs = System.nanoTime()

        fun dispatchAttempt(
            forceOmitThinking: Boolean,
            thinkingDowngradedOnce: Boolean,
            transientRetriedOnce: Boolean,
        ) {
            if (handle.isCancelled()) return

            val thinkingMode = if (forceOmitThinking || cacheKey in thinkingUnsupportedCache) {
                ThinkingMode.NONE
            } else {
                config.effectiveThinkingMode
            }
            val payloadJson = buildRequestJson(
                model = targetModel,
                prompt = prompt,
                thinkingMode = thinkingMode,
            )
            val httpRequest = Request.Builder()
                .url(endpointUrl)
                .header("Authorization", "Bearer ${config.apiKey}")
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json; charset=utf-8")
                .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val attemptClient = baseClient.newBuilder()
                .connectTimeout(policy.connectMs, TimeUnit.MILLISECONDS)
                .readTimeout(policy.chunkReadMs, TimeUnit.MILLISECONDS)
                .writeTimeout(policy.connectMs, TimeUnit.MILLISECONDS)
                .callTimeout(policy.totalMs, TimeUnit.MILLISECONDS)
                .build()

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

                if (!response.isSuccessful) {
                    ttftTimer.cancel(false)
                    val retryAfterSec = response.header("Retry-After")?.trim()?.toIntOrNull()
                    val errBody = readBoundedBody(response)
                    response.close()
                    response = null

                    if ((httpCode == 400 || httpCode == 422) && thinkingMode != ThinkingMode.NONE) {
                        thinkingUnsupportedCache.add(cacheKey)
                        if (allowThinkingDowngradeRetry && !thinkingDowngradedOnce && !handle.isCancelled()) {
                            dispatchAttempt(
                                forceOmitThinking = true,
                                thinkingDowngradedOnce = true,
                                transientRetriedOnce = transientRetriedOnce,
                            )
                            return
                        }
                    }

                    if (httpCode in RETRYABLE_SERVER_CODES &&
                        allowTransientRetry &&
                        !transientRetriedOnce &&
                        !handle.isCancelled()
                    ) {
                        scheduleTransientRetry(handle, transientRetryDelayMs) {
                            dispatchAttempt(
                                forceOmitThinking = forceOmitThinking,
                                thinkingDowngradedOnce = thinkingDowngradedOnce,
                                transientRetriedOnce = true,
                            )
                        }
                        return
                    }

                    val mapped = mapHttpError(httpCode, errBody, responseRetryAfter = retryAfterSec, apiKey = config.apiKey)
                    emitFailure(handle, meta, mapped, httpCode = httpCode, startNs = startNs)
                    return
                }

                val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.US)
                val body = response.body
                if (body == null) {
                    ttftTimer.cancel(false)
                    emitFailure(handle, meta, AiError.Unknown("empty_body"), httpCode = httpCode, startNs = startNs)
                    return
                }

                val thoughtFilter = ThoughtTagFilter()
                val rawOutput = StringBuilder()
                var ttftMs = -1L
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

                if (contentType.contains("application/json") && !contentType.contains("text/event-stream")) {
                    val jsonText = readBoundedBody(response)
                    val parsed = AiJson.parseObjectOrNull(jsonText)
                    if (parsed != null && parsed.containsKey("error")) {
                        ttftTimer.cancel(false)
                        val mapped = mapInBandError(parsed["error"], config.apiKey)
                        emitFailure(handle, meta, mapped, httpCode = httpCode, startNs = startNs)
                        return
                    }
                    usage = extractUsage(parsed?.get("usage"))
                    val messageContent = extractNonStreamContent(parsed)
                    if (messageContent != null) {
                        thoughtFilter.push(messageContent, ::onVisibleText)
                    }
                    thoughtFilter.flush(::onVisibleText)
                } else {
                    val source = body.source()
                    val inBandError = readSseStream(
                        source = source,
                        isCancelled = { handle.isCancelled() },
                        onContentDelta = { chunk -> thoughtFilter.push(chunk, ::onVisibleText) },
                        onUsage = { parsedUsage -> usage = parsedUsage },
                        apiKey = config.apiKey,
                    )
                    if (inBandError != null) {
                        ttftTimer.cancel(false)
                        emitFailure(handle, meta, inBandError, httpCode = httpCode, startNs = startNs)
                        return
                    }
                    thoughtFilter.flush(::onVisibleText)
                }

                ttftTimer.cancel(false)
                if (handle.isCancelled()) return

                val totalMs = elapsedMs(startNs)
                val resolvedTtftMs = if (ttftMs >= 0L) ttftMs else totalMs
                val cleaned = sanitizer(rawOutput.toString())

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
                        modelTier = meta.modelTier,
                    ),
                )
                TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                    target = OutboundTargetKind.THIRD_PARTY_OPENAI,
                    category = OutboundCategory.ASSIST,
                    payloadUnits = meta.inputChars,
                    latencyMs = totalMs,
                    httpStatus = httpCode,
                    succeeded = true,
                )

                handle.emitComplete(
                    AiCompletedResult(
                        fullText = cleaned,
                        citations = emptyList(),
                        usage = usage,
                        ttftMs = resolvedTtftMs,
                        totalMs = totalMs,
                    ),
                )
            } catch (e: IOException) {
                ttftTimer.cancel(false)
                if (handle.isCancelled()) return

                val stage = timedOutStage.get()
                if (stage != null) {
                    emitFailure(handle, meta, AiError.Timeout(stage), httpCode = null, startNs = startNs)
                    return
                }

                val mapped = mapIoException(e, callCanceledByOkHttp = call.isCanceled())
                if (mapped.retryable &&
                    !firstContentSeen.get() &&
                    allowTransientRetry &&
                    !transientRetriedOnce &&
                    !handle.isCancelled()
                ) {
                    scheduleTransientRetry(handle, transientRetryDelayMs) {
                        dispatchAttempt(
                            forceOmitThinking = forceOmitThinking,
                            thinkingDowngradedOnce = thinkingDowngradedOnce,
                            transientRetriedOnce = true,
                        )
                    }
                    return
                }

                emitFailure(handle, meta, mapped, httpCode = null, startNs = startNs)
            } catch (_: Exception) {
                ttftTimer.cancel(false)
                if (handle.isCancelled()) return
                emitFailure(handle, meta, AiError.Unknown("unexpected"), httpCode = null, startNs = startNs)
            } finally {
                runCatching { response?.close() }
            }
        }

        executor.execute {
            dispatchAttempt(
                forceOmitThinking = false,
                thinkingDowngradedOnce = false,
                transientRetriedOnce = false,
            )
        }
        return handle
    }

    private fun scheduleTransientRetry(
        handle: ActiveCallHandle,
        delayMs: Long,
        block: () -> Unit,
    ) {
        if (delayMs <= 0L) {
            executor.execute { if (!handle.isCancelled()) block() }
            return
        }
        val future = scheduler.schedule(
            {
                if (!handle.isCancelled()) {
                    executor.execute { if (!handle.isCancelled()) block() }
                }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
        handle.setRetryFuture(future)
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
                hasKey = config.apiKey.isNotBlank(),
                modelTier = meta.modelTier,
            ),
        )
        TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
            target = OutboundTargetKind.THIRD_PARTY_OPENAI,
            category = OutboundCategory.ASSIST,
            payloadUnits = meta.inputChars,
            latencyMs = elapsedMs(startNs),
            httpStatus = httpCode,
            succeeded = false,
        )
        handle.emitError(error)
    }

    private fun defaultTimeoutPolicy(kind: TaskKind): AiTimeoutPolicy = when (kind) {
        TaskKind.REWRITE -> AiTimeoutPolicy.REWRITE
        TaskKind.COMPLETE -> AiTimeoutPolicy.COMPLETE
        TaskKind.ASK_SILAN -> AiTimeoutPolicy.ASK_SILAN
        TaskKind.VOICE_POLISH -> AiTimeoutPolicy.VOICE_POLISH
        TaskKind.HEALTH_CHECK -> AiTimeoutPolicy.HEALTH_CHECK
    }

    private fun buildMetricMeta(request: AiTaskRequest, tier: AiModelTier): MetricMeta = when (request) {
        is AiTaskRequest.Rewrite -> MetricMeta(
            taskType = "rewrite",
            action = request.action.metricTag,
            scene = request.context.scene.metricTag,
            inputChars = request.selectedText.length,
            modelTier = tier.metricTag,
        )
        is AiTaskRequest.Complete -> MetricMeta(
            taskType = "complete",
            action = null,
            scene = request.context.scene.metricTag,
            inputChars = request.prefixBeforeCursor.length,
            modelTier = tier.metricTag,
        )
        is AiTaskRequest.AskSilan -> MetricMeta(
            taskType = "ask",
            action = if (request.makeShorter) "shorter" else null,
            scene = request.context.scene.metricTag,
            inputChars = request.instruction.length +
                (request.selectedText?.length ?: 0) +
                (request.quotedClipboard?.length ?: 0),
            modelTier = tier.metricTag,
        )
        is AiTaskRequest.VoicePolish -> MetricMeta(
            taskType = "voice_polish",
            action = null,
            scene = request.context.scene.metricTag,
            inputChars = request.rawTranscript.length,
            modelTier = tier.metricTag,
        )
    }

    private data class MetricMeta(
        val taskType: String,
        val action: String?,
        val scene: String?,
        val inputChars: Int,
        val modelTier: String? = null,
    )

    private class ActiveCallHandle(
        private val listener: AiStreamListener,
    ) : AiCallHandle {
        private val cancelled = AtomicBoolean(false)
        private val terminalEmitted = AtomicBoolean(false)
        private val activeCall = AtomicReference<Call?>(null)
        private val ttftTimer = AtomicReference<ScheduledFuture<*>?>(null)
        private val retryFuture = AtomicReference<ScheduledFuture<*>?>(null)

        fun isCancelled(): Boolean = cancelled.get()

        fun setActiveCall(call: Call) {
            activeCall.set(call)
        }

        fun setTtftTimer(future: ScheduledFuture<*>) {
            ttftTimer.getAndSet(future)?.cancel(false)
        }

        fun setRetryFuture(future: ScheduledFuture<*>) {
            retryFuture.getAndSet(future)?.cancel(false)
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
            retryFuture.getAndSet(null)?.cancel(false)
            activeCall.getAndSet(null)?.cancel()
            emitError(AiError.Cancelled())
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val DEFAULT_TRANSIENT_RETRY_DELAY_MS = 400L
        private const val MAX_ERROR_BODY_BYTES = 16_384L
        private val RETRYABLE_SERVER_CODES = setOf(502, 503, 504)

        private val QUOTA_PATTERN = Regex(
            "(?i)insufficient_quota|quota|insufficient\\s+(balance|credits?|funds?)|arrearage|free.?tier|余额|额度|欠费",
        )
        private val MODEL_ERROR_PATTERN = Regex(
            "(?i)model|not\\s+found|does\\s+not\\s+exist|invalid_model|unknown\\s+model|模型",
        )
        private val RATE_LIMIT_PATTERN = Regex(
            "(?i)rate.?limit|too\\s+many\\s+requests|usage.?limit|overloaded|high.?demand|resource.?exhausted",
        )

        private val NOOP_HANDLE = object : AiCallHandle {
            override fun cancel() = Unit
        }

        private val SHARED_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .addNetworkInterceptor(SilanNetworkPolicy.cleartextGuard)
                .build()
        }

        private val SHARED_EXECUTOR: ExecutorService by lazy {
            Executors.newCachedThreadPool { r ->
                Thread(r, "silan-ai-net").apply { isDaemon = true }
            }
        }

        private val SHARED_SCHEDULER: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "silan-ai-timer").apply { isDaemon = true }
            }
        }

        private val GLOBAL_THINKING_UNSUPPORTED_CACHE: MutableSet<String> =
            ConcurrentHashMap.newKeySet()

        /** Lists the model ids served at `{baseUrl}/models` (OpenAI-compatible), sorted. */
        fun listModels(baseUrl: String, apiKey: String, onResult: (Result<List<String>>) -> Unit): AiCallHandle {
            val url = baseUrl.trim().trimEnd('/').removeSuffix("/chat/completions") + "/models"
            if (!AiPrefs.isValidEndpointUrl(url) || apiKey.isBlank()) {
                onResult(Result.failure(AiError.NetworkOffline()))
                return NOOP_HANDLE
            }
            val call = SHARED_CLIENT.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").get().build())
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: Call, e: IOException) {
                    onResult(Result.failure(if (call.isCanceled()) AiError.Cancelled() else mapIoException(e, false)))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val body = it.body?.string().orEmpty()
                        if (!it.isSuccessful) {
                            onResult(Result.failure(mapHttpError(it.code, body, null, apiKey)))
                            return
                        }
                        onResult(Result.success(parseModelIds(body)))
                    }
                }
            })
            return object : AiCallHandle {
                override fun cancel() = call.cancel()
            }
        }

        internal fun parseModelIds(body: String): List<String> =
            (AiJson.parseObjectOrNull(body)?.get("data") as? List<*>).orEmpty()
                .mapNotNull { (it as? Map<*, *>)?.get("id") as? String }
                .filter { it.isNotBlank() }
                .distinct()
                .sorted()

        internal fun buildRequestJson(
            model: String,
            prompt: BuiltPrompt,
            thinkingMode: ThinkingMode,
        ): String = buildString {
            append('{')
            append("\"model\":").append(AiJson.quote(model))
            append(",\"stream\":true")
            append(",\"stream_options\":{\"include_usage\":true}")
            append(",\"temperature\":").append(prompt.temperature)
            append(",\"max_tokens\":").append(prompt.maxTokens)
            when (thinkingMode) {
                ThinkingMode.DASHSCOPE_DISABLE -> append(",\"enable_thinking\":false")
                ThinkingMode.THINKING_OBJECT_DISABLE -> append(",\"thinking\":{\"type\":\"disabled\"}")
                ThinkingMode.AUTO_DETECT, ThinkingMode.NONE -> Unit
            }
            append(",\"messages\":[")
            prompt.messages.forEachIndexed { idx, msg ->
                if (idx > 0) append(',')
                append("{\"role\":").append(AiJson.quote(msg.role))
                append(",\"content\":").append(AiJson.quote(msg.content)).append('}')
            }
            append("]}")
        }

        private fun readSseStream(
            source: BufferedSource,
            isCancelled: () -> Boolean,
            onContentDelta: (String) -> Unit,
            onUsage: (AiTokenUsage) -> Unit,
            apiKey: String,
        ): AiError? {
            while (!isCancelled()) {
                val line = source.readUtf8Line() ?: break
                val trimmed = line.trimStart()
                if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                if (!trimmed.startsWith("data:")) continue

                val data = trimmed.substring(5).trimStart()
                if (data.isEmpty()) continue
                if (data == "[DONE]") break

                val obj = AiJson.parseObjectOrNull(data) ?: continue
                if (obj.containsKey("error")) {
                    return mapInBandError(obj["error"], apiKey)
                }

                extractUsage(obj["usage"])?.let(onUsage)

                val choices = obj["choices"] as? List<*> ?: continue
                val firstChoice = choices.firstOrNull() as? Map<*, *> ?: continue
                val delta = firstChoice["delta"] as? Map<*, *> ?: continue
                // Explicitly read only delta.content; reasoning_content / reasoning / thinking are ignored.
                val content = delta["content"] as? String
                if (!content.isNullOrEmpty()) {
                    onContentDelta(content)
                }
            }
            return null
        }

        private fun extractNonStreamContent(root: Map<String, Any?>?): String? {
            val choices = root?.get("choices") as? List<*> ?: return null
            val firstChoice = choices.firstOrNull() as? Map<*, *> ?: return null
            val message = firstChoice["message"] as? Map<*, *> ?: return null
            return message["content"] as? String
        }

        private fun extractUsage(raw: Any?): AiTokenUsage? {
            val map = raw as? Map<*, *> ?: return null
            val promptTokens = (map["prompt_tokens"] as? Number)?.toInt() ?: return null
            val completionTokens = (map["completion_tokens"] as? Number)?.toInt() ?: return null
            val details = map["prompt_tokens_details"] as? Map<*, *>
            val cached = (details?.get("cached_tokens") as? Number)?.toInt() ?: 0
            return AiTokenUsage(
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                cachedPromptTokens = cached,
            )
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

        internal fun mapHttpError(
            httpCode: Int,
            body: String,
            responseRetryAfter: Int?,
            apiKey: String,
        ): AiError {
            val message = extractErrorMessage(body, apiKey)
            return when (httpCode) {
                401, 403 -> {
                    if (QUOTA_PATTERN.containsMatchIn(message)) {
                        AiError.QuotaExceeded()
                    } else {
                        AiError.Unauthorized()
                    }
                }
                402 -> AiError.QuotaExceeded()
                429 -> {
                    if (QUOTA_PATTERN.containsMatchIn(message)) {
                        AiError.QuotaExceeded()
                    } else {
                        AiError.RateLimited(responseRetryAfter)
                    }
                }
                404 -> AiError.ModelUnsupported("未找到接口或模型（404）")
                400, 422 -> {
                    when {
                        QUOTA_PATTERN.containsMatchIn(message) -> AiError.QuotaExceeded()
                        MODEL_ERROR_PATTERN.containsMatchIn(message) -> AiError.ModelUnsupported("模型名错误或不可用")
                        else -> AiError.ModelUnsupported("请求参数不被接口支持（$httpCode）")
                    }
                }
                in 500..599 -> AiError.ServerError(httpCode)
                else -> AiError.Unknown("http_$httpCode")
            }
        }

        private fun mapInBandError(errorNode: Any?, apiKey: String): AiError {
            val map = errorNode as? Map<*, *>
            val msg = redactKey((map?.get("message") as? String).orEmpty(), apiKey)
            val code = map?.get("code")?.toString().orEmpty()
            val combined = "$code $msg"
            return when {
                code == "401" || code == "403" -> AiError.Unauthorized()
                QUOTA_PATTERN.containsMatchIn(combined) -> AiError.QuotaExceeded()
                code == "429" || RATE_LIMIT_PATTERN.containsMatchIn(combined) -> AiError.RateLimited()
                MODEL_ERROR_PATTERN.containsMatchIn(combined) -> AiError.ModelUnsupported("模型名错误或不可用")
                else -> AiError.Unknown(code.ifBlank { "stream_error" })
            }
        }

        private fun mapIoException(e: IOException, callCanceledByOkHttp: Boolean): AiError = when {
            e is SocketTimeoutException -> AiError.Timeout("read")
            e is UnknownHostException || e is ConnectException || e is NoRouteToHostException || e is SSLException ->
                AiError.NetworkOffline()
            callCanceledByOkHttp -> AiError.Timeout("total")
            else -> AiError.NetworkOffline()
        }

        private fun extractErrorMessage(body: String, apiKey: String): String {
            val obj = AiJson.parseObjectOrNull(body)
            val errObj = obj?.get("error") as? Map<*, *>
            val raw = listOfNotNull(
                errObj?.get("code")?.toString(),
                errObj?.get("type")?.toString(),
                errObj?.get("message")?.toString(),
                obj?.get("message")?.toString(),
            ).joinToString(" ").ifBlank { body.take(256) }
            return redactKey(raw, apiKey)
        }

        private fun redactKey(text: String, apiKey: String): String {
            val key = apiKey.trim()
            return if (key.isEmpty()) text else text.replace(key, "[redacted]")
        }

        private fun elapsedMs(startNs: Long): Long =
            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
    }
}

/**
 * Streaming filter that strips a leading `<think>...</think>`, `<thought>...</thought>`,
 * or `<thinking>...</thinking>` block even when split across arbitrary SSE chunk boundaries.
 * Once visible body output starts, subsequent text streams straight through without buffering.
 */
internal class ThoughtTagFilter {
    private enum class Mode { INITIAL, IN_THOUGHT, BODY }

    private var mode = Mode.INITIAL
    private var closeTag = "</think>"
    private val pending = StringBuilder()

    fun push(chunk: String, emit: (String) -> Unit) {
        if (chunk.isEmpty()) return
        if (mode == Mode.BODY) {
            emit(chunk)
            return
        }
        pending.append(chunk)
        while (pending.isNotEmpty()) {
            when (mode) {
                Mode.INITIAL -> {
                    val str = pending.toString()
                    val trimmed = str.trimStart()
                    if (trimmed.isEmpty()) {
                        if (str.length >= 16) {
                            emit(str)
                            pending.setLength(0)
                            mode = Mode.BODY
                        }
                        return
                    }
                    val lower = trimmed.lowercase(Locale.US)
                    val matched = TAG_PAIRS.firstOrNull { lower.startsWith(it.first) }
                    if (matched != null) {
                        mode = Mode.IN_THOUGHT
                        closeTag = matched.second
                        pending.setLength(0)
                        pending.append(trimmed.substring(matched.first.length))
                        continue
                    }
                    if (TAG_PAIRS.any { it.first.startsWith(lower) }) {
                        // Partial opening tag such as "<th"; wait for more bytes.
                        return
                    }
                    mode = Mode.BODY
                    emit(str)
                    pending.setLength(0)
                    return
                }

                Mode.IN_THOUGHT -> {
                    val str = pending.toString()
                    val closeIdx = str.lowercase(Locale.US).indexOf(closeTag)
                    if (closeIdx >= 0) {
                        val after = str.substring(closeIdx + closeTag.length)
                            .removePrefix("\r\n")
                            .removePrefix("\n")
                        pending.setLength(0)
                        mode = Mode.BODY
                        if (after.isNotEmpty()) emit(after)
                        return
                    }
                    // Retain only a trailing prefix that might complete closeTag in the next chunk.
                    val keep = suffixTagPrefixLength(str, closeTag)
                    if (keep < str.length) {
                        pending.delete(0, str.length - keep)
                    }
                    return
                }

                Mode.BODY -> return
            }
        }
    }

    fun flush(emit: (String) -> Unit) {
        if (pending.isEmpty()) return
        if (mode != Mode.IN_THOUGHT) {
            emit(pending.toString())
        }
        pending.setLength(0)
    }

    companion object {
        private val TAG_PAIRS = listOf(
            "<think>" to "</think>",
            "<thought>" to "</thought>",
            "<thinking>" to "</thinking>",
        )

        private fun suffixTagPrefixLength(text: String, tag: String): Int {
            val lower = text.lowercase(Locale.US)
            val max = minOf(lower.length, tag.length - 1)
            for (len in max downTo 1) {
                if (lower.endsWith(tag.substring(0, len))) return len
            }
            return 0
        }
    }
}

/** Minimal zero-dependency RFC-8259 JSON encoder/parser that works identically on Android & JVM unit tests. */
internal object AiJson {
    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) {
                    append(String.format(Locale.US, "\\u%04x", c.code))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObjectOrNull(text: String): Map<String, Any?>? = try {
        val parser = Parser(text)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (parser.isAtEnd()) value as? Map<String, Any?> else null
    } catch (_: Exception) {
        null
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos] <= ' ') pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (isAtEnd()) throw IllegalArgumentException("Unexpected EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> consumeLiteral("true", true)
                'f' -> consumeLiteral("false", false)
                'n' -> consumeLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!isAtEnd() && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (isAtEnd() || src[pos] != '"') throw IllegalArgumentException("Expected key")
                val key = parseString()
                skipWhitespace()
                if (isAtEnd() || src[pos] != ':') throw IllegalArgumentException("Expected ':'")
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (isAtEnd()) throw IllegalArgumentException("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}'")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (!isAtEnd() && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                if (isAtEnd()) throw IllegalArgumentException("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (!isAtEnd()) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (isAtEnd()) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Bad unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalArgumentException("Invalid escape: $esc")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (!isAtEnd() && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (!isAtEnd() && src[pos] == '.') {
                isFloat = true
                pos++
                while (!isAtEnd() && src[pos] in '0'..'9') pos++
            }
            if (!isAtEnd() && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (!isAtEnd() && (src[pos] == '+' || src[pos] == '-')) pos++
                while (!isAtEnd() && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun <T> consumeLiteral(literal: String, value: T): T {
            if (!src.startsWith(literal, pos)) throw IllegalArgumentException("Expected $literal")
            pos += literal.length
            return value
        }
    }
}
