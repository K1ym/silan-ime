package io.silan.ime.ai

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe circuit breaker for paired Silan reachability / model-configuration failures.
 * Once tripped, Silan is bypassed for [cooldownMs] (default 60 seconds) before probing again.
 */
class SilanCircuitBreaker(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val cooldownUntilMs = AtomicLong(0L)

    fun isInCooldown(): Boolean {
        val until = cooldownUntilMs.get()
        return until > 0L && clockMs() < until
    }

    fun trip() {
        cooldownUntilMs.set(clockMs() + cooldownMs)
    }

    fun reset() {
        cooldownUntilMs.set(0L)
    }

    fun cooldownRemainingMs(): Long {
        val remaining = cooldownUntilMs.get() - clockMs()
        return if (remaining > 0L) remaining else 0L
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 60_000L
    }
}

/**
 * Routes AI requests through paired Silan first, with a 60-second circuit-breaker cooldown and
 * transparent fallback to the user's own OpenAI-compatible endpoint when configured.
 *
 * Security & UX invariants:
 * - Any request routed to the third-party fallback ALWAYS strips `appName` and `localPackageHint`.
 * - Fallback mid-request only occurs when Silan fails BEFORE the first visible delta.
 * - During cooldown without a fallback, passive tasks (`Complete`, `VoicePolish`) fail silently
 *   with zero network calls; explicit user actions (`Rewrite`, `AskSilan`) probe Silan once.
 * - After the 60-second cooldown expires, the next request probes Silan again and recovers
 *   immediately on success.
 */
class RoutingAiBackend(
    private val silanBackendProvider: () -> AiBackend?,
    private val fallbackBackendProvider: () -> AiBackend?,
    private val isSilanPreferred: () -> Boolean = { true },
    private val circuitBreaker: SilanCircuitBreaker = SilanCircuitBreaker(),
) : AiBackend {

    constructor(
        silanBackend: AiBackend?,
        fallbackBackend: AiBackend?,
        preferSilan: Boolean = true,
        circuitBreaker: SilanCircuitBreaker = SilanCircuitBreaker(),
    ) : this(
        silanBackendProvider = { silanBackend },
        fallbackBackendProvider = { fallbackBackend },
        isSilanPreferred = { preferSilan },
        circuitBreaker = circuitBreaker,
    )

    override val id: String
        get() = when {
            isSilanPreferred() && silanBackendProvider() != null && !circuitBreaker.isInCooldown() -> "routing:silan_paired"
            fallbackBackendProvider() != null -> "routing:openai_compat"
            else -> "routing:unavailable"
        }

    override val capabilities: AiCapabilities
        get() {
            val silan = if (isSilanPreferred()) silanBackendProvider() else null
            if (silan != null && !circuitBreaker.isInCooldown()) {
                return silan.capabilities
            }
            return fallbackBackendProvider()?.capabilities ?: AiCapabilities(
                supportsStreaming = false,
                supportsPersonalMemory = false,
                supportsCitations = false,
                supportsTypingTelemetry = false,
            )
        }

    override fun stream(
        request: AiTaskRequest,
        listener: AiStreamListener,
    ): AiCallHandle {
        val silan = if (isSilanPreferred()) silanBackendProvider() else null
        val fallback = fallbackBackendProvider()

        if (silan == null) {
            return if (fallback != null) {
                fallback.stream(request.strippedForThirdParty(), listener)
            } else {
                listener.onError(AiError.NetworkOffline())
                NOOP_HANDLE
            }
        }

        if (circuitBreaker.isInCooldown()) {
            if (fallback != null) {
                return fallback.stream(request.strippedForThirdParty(), listener)
            }
            // No fallback configured: passive tasks degrade silently without hitting the network;
            // explicit user actions (Rewrite / AskSilan) probe Silan once per spec §2.2.
            if (isPassiveBackgroundTask(request)) {
                listener.onError(AiError.NetworkOffline())
                return NOOP_HANDLE
            }
        }

        val compositeHandle = CompositeCallHandle()
        val firstDeltaSeen = AtomicBoolean(false)
        val terminalEmitted = AtomicBoolean(false)

        fun emitCompleteOnce(result: AiCompletedResult) {
            if (compositeHandle.isCancelled()) return
            if (terminalEmitted.compareAndSet(false, true)) {
                listener.onComplete(result)
            }
        }

        fun emitErrorOnce(error: AiError) {
            if (terminalEmitted.compareAndSet(false, true)) {
                listener.onError(error)
            }
        }

        val primaryHandle = silan.stream(
            request = request,
            listener = object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    if (compositeHandle.isCancelled() || terminalEmitted.get()) return
                    if (firstDeltaSeen.compareAndSet(false, true)) {
                        circuitBreaker.reset()
                    }
                    listener.onDelta(textChunk)
                }

                override fun onComplete(result: AiCompletedResult) {
                    if (compositeHandle.isCancelled()) return
                    circuitBreaker.reset()
                    emitCompleteOnce(result)
                }

                override fun onError(error: AiError) {
                    if (error is AiError.Cancelled || compositeHandle.isCancelled()) {
                        emitErrorOnce(AiError.Cancelled())
                        return
                    }

                    val tripsBreaker = shouldTripCircuitBreaker(error)
                    if (tripsBreaker) {
                        circuitBreaker.trip()
                    }

                    if (tripsBreaker && !firstDeltaSeen.get()) {
                        val activeFallback = fallback ?: fallbackBackendProvider()
                        if (activeFallback != null) {
                            val strippedRequest = request.strippedForThirdParty()
                            val fallbackHandle = activeFallback.stream(
                                request = strippedRequest,
                                listener = object : AiStreamListener {
                                    override fun onDelta(textChunk: String) {
                                        if (compositeHandle.isCancelled() || terminalEmitted.get()) return
                                        listener.onDelta(textChunk)
                                    }

                                    override fun onComplete(result: AiCompletedResult) {
                                        emitCompleteOnce(result)
                                    }

                                    override fun onError(error: AiError) {
                                        if (error is AiError.Cancelled || compositeHandle.isCancelled()) {
                                            emitErrorOnce(AiError.Cancelled())
                                        } else {
                                            emitErrorOnce(error)
                                        }
                                    }
                                },
                            )
                            compositeHandle.attachFallback(fallbackHandle)
                            return
                        }
                    }

                    emitErrorOnce(error)
                }
            },
        )
        compositeHandle.attachPrimary(primaryHandle)
        return compositeHandle
    }

    override fun healthCheck(onResult: (Result<AiHealthStatus>) -> Unit): AiCallHandle {
        val silan = if (isSilanPreferred()) silanBackendProvider() else null
        val fallback = fallbackBackendProvider()

        if (silan == null) {
            return fallback?.healthCheck(onResult) ?: run {
                onResult(Result.failure(AiError.NetworkOffline()))
                NOOP_HANDLE
            }
        }

        if (circuitBreaker.isInCooldown() && fallback != null) {
            return fallback.healthCheck(onResult)
        }

        val compositeHandle = CompositeCallHandle()
        val done = AtomicBoolean(false)
        fun finish(result: Result<AiHealthStatus>) {
            if (done.compareAndSet(false, true)) {
                onResult(result)
            }
        }

        val primaryHandle = silan.healthCheck { res ->
            if (compositeHandle.isCancelled()) {
                finish(Result.failure(AiError.Cancelled()))
                return@healthCheck
            }
            val err = res.exceptionOrNull() as? AiError
            if (res.isSuccess) {
                circuitBreaker.reset()
                finish(res)
                return@healthCheck
            }
            if (err is AiError.Cancelled) {
                finish(Result.failure(AiError.Cancelled()))
                return@healthCheck
            }
            val tripsBreaker = err != null && shouldTripCircuitBreaker(err)
            if (tripsBreaker) {
                circuitBreaker.trip()
                if (fallback != null) {
                    val fbHandle = fallback.healthCheck { fbRes -> finish(fbRes) }
                    compositeHandle.attachFallback(fbHandle)
                    return@healthCheck
                }
            }
            finish(res)
        }
        compositeHandle.attachPrimary(primaryHandle)
        return compositeHandle
    }

    private class CompositeCallHandle : AiCallHandle {
        private val cancelled = AtomicBoolean(false)
        private val current = AtomicReference<AiCallHandle?>(null)

        fun isCancelled(): Boolean = cancelled.get()

        fun attachPrimary(handle: AiCallHandle) {
            if (!current.compareAndSet(null, handle)) return
            if (cancelled.get()) {
                handle.cancel()
            }
        }

        fun attachFallback(handle: AiCallHandle) {
            current.set(handle)
            if (cancelled.get()) {
                handle.cancel()
            }
        }

        override fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            current.getAndSet(null)?.cancel()
        }
    }

    companion object {
        private val NOOP_HANDLE = object : AiCallHandle {
            override fun cancel() = Unit
        }

        internal fun shouldTripCircuitBreaker(error: AiError): Boolean = when (error) {
            is AiError.NetworkOffline,
            is AiError.Timeout,
            is AiError.ModelUnsupported,
            is AiError.Unauthorized,
            -> true
            is AiError.ServerError -> error.httpCode >= 500 || error.httpCode == 404
            is AiError.Cancelled,
            is AiError.RateLimited,
            is AiError.QuotaExceeded,
            is AiError.Unknown,
            -> false
        }

        private fun isPassiveBackgroundTask(request: AiTaskRequest): Boolean =
            request is AiTaskRequest.Complete || request is AiTaskRequest.VoicePolish
    }
}
