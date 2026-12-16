package io.silan.ime.ai

import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthError
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanNetworkPolicy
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

/**
 * Paired Silan AI proxy backend talking to `POST /api/ime/assist` (SSE) and `GET /api/ime/health`.
 *
 * Features:
 * - RFC 9449 DPoP proof headers + transparent single-flight 401 token renewal & revocation via [SilanAuthClient]
 * - Zero hardcoded models or vendors; the paired Silan server owns model selection and memory retrieval
 * - Per-task connect / TTFT / chunk-read / total timeouts and 0ms non-blocking cancellation (`Call.cancel()`)
 * - Streams `delta`, `done` (with personal-memory `citations` and token `usage`), and `error` SSE events
 * - Sends human-readable `appName` only when `SilanPairingPrefs.isIncludeAppNameInSync` is enabled; never sends raw package names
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
        val payloadJson = buildAssistRequestJson(request = request, includeAppName = includeAppName)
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
                    authClient.recordHealthSuccess(parsed)
                    if (!parsed.modelConfigured) {
                        if (!cancelled.get()) {
                            finish(Result.failure(AiError.ModelUnsupported(MODEL_UNCONFIGURED_DETAIL)))
                        }
                        return@execute
                    }
                    if (!cancelled.get()) {
                        finish(
                            Result.success(
                                AiHealthStatus(
                                    ttftMs = totalMs,
                                    totalMs = totalMs,
                                    model = parsed.environmentName.ifBlank { "Silan" },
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
                    onDone = { doneCitations, doneUsage ->
                        citations = doneCitations
                        usage = doneUsage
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
                    ),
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

        /**
         * Serializes [AiTaskRequest] into the finalized `POST /api/ime/assist` JSON contract.
         * Never emits a `model` field and never emits raw package names.
         */
        internal fun buildAssistRequestJson(
            request: AiTaskRequest,
            includeAppName: Boolean,
        ): String = buildString {
            val taskName = when (request) {
                is AiTaskRequest.Rewrite -> "rewrite"
                is AiTaskRequest.Complete -> "complete"
                is AiTaskRequest.AskSilan -> "ask_silan"
                is AiTaskRequest.VoicePolish -> "voice_polish"
            }
            append('{')
            append("\"clientRequestId\":").append(AiJson.quote(request.clientRequestId))
            append(",\"task\":").append(AiJson.quote(taskName))
            append(",\"context\":{")
            append("\"scene\":").append(AiJson.quote(request.context.scene.metricTag))
            append(",\"textBeforeCursor\":").append(AiJson.quote(request.context.textBeforeCursor))
            append(",\"textAfterCursor\":").append(AiJson.quote(request.context.textAfterCursor))
            val locale = request.context.localeHint.trim()
            if (locale.isNotEmpty()) {
                append(",\"localeHint\":").append(AiJson.quote(locale))
            }
            val appName = if (includeAppName) {
                request.context.appName?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            if (appName != null) {
                append(",\"appName\":").append(AiJson.quote(appName))
            }
            append('}')

            append(",\"payload\":{")
            when (request) {
                is AiTaskRequest.Rewrite -> {
                    append("\"selectedText\":").append(AiJson.quote(request.selectedText))
                    append(",\"action\":").append(AiJson.quote(request.action.metricTag))
                    append(",\"tonePreset\":")
                    appendNullableString(request.tonePreset?.metricTag)
                    append(",\"previousDraft\":")
                    appendNullableString(request.previousDraft)
                    if (request.targetLanguage != null) {
                        append(",\"targetLanguage\":").append(AiJson.quote(request.targetLanguage))
                    }
                }
                is AiTaskRequest.Complete -> {
                    append("\"prefixBeforeCursor\":").append(AiJson.quote(request.prefixBeforeCursor))
                }
                is AiTaskRequest.AskSilan -> {
                    append("\"instruction\":").append(AiJson.quote(request.instruction))
                    append(",\"selectedText\":")
                    appendNullableString(request.selectedText)
                    append(",\"quotedClipboard\":")
                    appendNullableString(request.quotedClipboard)
                    append(",\"previousDraft\":")
                    appendNullableString(request.previousDraft)
                    append(",\"makeShorter\":").append(request.makeShorter)
                }
                is AiTaskRequest.VoicePolish -> {
                    append("\"rawTranscript\":").append(AiJson.quote(request.rawTranscript))
                }
            }
            append("}}")
        }

        private fun StringBuilder.appendNullableString(value: String?) {
            if (value == null) append("null") else append(AiJson.quote(value))
        }

        /**
         * Reads the `text/event-stream` response from `POST /api/ime/assist`.
         * Handles `event: delta`, `event: done`, and `event: error`.
         */
        internal fun readAssistSseStream(
            source: BufferedSource,
            isCancelled: () -> Boolean,
            onDelta: (String) -> Unit,
            onDone: (citations: List<String>, usage: AiTokenUsage?) -> Unit,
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

                val effectiveEvent = eventName?.takeIf { it.isNotEmpty() } ?: when {
                    obj.containsKey("text") -> "delta"
                    obj.containsKey("citations") || obj.containsKey("usage") -> "done"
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
                        val citations = parseCitations(obj["citations"])
                        val usage = parseUsage(obj["usage"])
                        onDone(citations, usage)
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

        private fun parseCitations(raw: Any?): List<String> {
            val list = raw as? List<*> ?: return emptyList()
            if (list.isEmpty()) return emptyList()
            val out = ArrayList<String>(list.size)
            for (item in list) {
                val text = (item as? String)?.trim()
                if (!text.isNullOrEmpty()) {
                    out.add(text)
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
            val retryAfter = (obj["retryAfterSeconds"] as? Number)?.toInt()
            return when (code) {
                "model_unconfigured" -> AiError.ModelUnsupported(MODEL_UNCONFIGURED_DETAIL)
                "rate_limited" -> AiError.RateLimited(retryAfter)
                "upstream_timeout" -> AiError.Timeout("upstream")
                "upstream_error" -> AiError.ServerError(502)
                "auth_invalid", "insufficient_scope" -> AiError.Unauthorized()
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
            val reason = (obj?.get("reason") as? String)?.trim().orEmpty()
            val bodyRetryAfter = (obj?.get("retryAfterSeconds") as? Number)?.toInt()
            return when (httpCode) {
                401, 403 -> AiError.Unauthorized()
                400 -> AiError.Unknown(reason.ifBlank { code.ifBlank { "invalid_request" } })
                429 -> AiError.RateLimited(bodyRetryAfter ?: retryAfterHeader)
                503 -> {
                    if (code == "model_unconfigured") {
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
