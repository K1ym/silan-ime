package io.silan.ime.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class RoutingAiBackendTest {

    private class FakeBackend(
        override val id: String,
        override val capabilities: AiCapabilities = AiCapabilities(),
        var handler: (AiTaskRequest, AiStreamListener) -> AiCallHandle = { _, listener ->
            listener.onDelta("ok")
            listener.onComplete(
                AiCompletedResult(
                    fullText = "ok",
                    citations = emptyList(),
                    ttftMs = 10,
                    totalMs = 20,
                ),
            )
            NoopHandle
        },
    ) : AiBackend {
        val requests = mutableListOf<AiTaskRequest>()
        val callCount: Int get() = requests.size

        override fun stream(request: AiTaskRequest, listener: AiStreamListener): AiCallHandle {
            requests.add(request)
            return handler(request, listener)
        }

        override fun healthCheck(onResult: (Result<AiHealthStatus>) -> Unit): AiCallHandle {
            onResult(Result.success(AiHealthStatus(ttftMs = 5, totalMs = 10, model = id)))
            return NoopHandle
        }

        companion object {
            val NoopHandle = object : AiCallHandle {
                override fun cancel() = Unit
            }
        }
    }

    private data class StreamOutcome(
        val deltas: List<String>,
        val result: AiCompletedResult?,
        val error: AiError?,
    )

    private fun runStream(backend: AiBackend, request: AiTaskRequest): StreamOutcome {
        val deltas = mutableListOf<String>()
        val resultRef = AtomicReference<AiCompletedResult?>()
        val errorRef = AtomicReference<AiError?>()
        backend.stream(
            request = request,
            listener = object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    deltas.add(textChunk)
                }

                override fun onComplete(result: AiCompletedResult) {
                    resultRef.set(result)
                }

                override fun onError(error: AiError) {
                    errorRef.set(error)
                }
            },
        )
        return StreamOutcome(deltas, resultRef.get(), errorRef.get())
    }

    private fun askRequestWithAppName(id: String = "ask-1"): AiTaskRequest.AskSilan =
        AiTaskRequest.AskSilan(
            context = AiEditorContext(
                scene = AppScene.CHAT,
                textBeforeCursor = "周四",
                textAfterCursor = "",
                localPackageHint = "com.tencent.mm",
                appName = "微信",
            ),
            clientRequestId = id,
            instruction = "简短答应",
        )

    private fun completeRequestWithAppName(id: String = "cmp-1"): AiTaskRequest.Complete =
        AiTaskRequest.Complete(
            context = AiEditorContext(
                scene = AppScene.CHAT,
                textBeforeCursor = "明天下午",
                textAfterCursor = "",
                localPackageHint = "com.tencent.mm",
                appName = "微信",
            ),
            clientRequestId = id,
            prefixBeforeCursor = "明天下午",
        )

    @Test
    fun prefersSilanWhenPairedAndHealthyAndPreservesAppNameAndCitations() {
        val silan = FakeBackend(
            id = "silan_paired",
            capabilities = AiCapabilities(supportsPersonalMemory = true, supportsCitations = true),
        ) { _, listener ->
            listener.onDelta("周四可以")
            listener.onComplete(
                AiCompletedResult(
                    fullText = "周四可以",
                    citations = listOf("日程：周四 14:00 产品周会"),
                    ttftMs = 30,
                    totalMs = 80,
                ),
            )
            FakeBackend.NoopHandle
        }
        val fallback = FakeBackend(id = "openai_compat:custom")
        val router = RoutingAiBackend(silanBackend = silan, fallbackBackend = fallback)

        val out = runStream(router, askRequestWithAppName())
        assertNull(out.error)
        assertEquals("周四可以", out.result?.fullText)
        assertEquals(listOf("日程：周四 14:00 产品周会"), out.result?.citations)
        assertEquals(1, silan.callCount)
        assertEquals(0, fallback.callCount)
        assertEquals("微信", silan.requests.single().context.appName)
    }

    @Test
    fun fallsBackOnUnreachableOrModelUnconfiguredAndStripsAppNameAndPackageHint() {
        val nowMs = AtomicLong(100_000L)
        val breaker = SilanCircuitBreaker(cooldownMs = 60_000L, clockMs = { nowMs.get() })
        val silan = FakeBackend(id = "silan_paired") { _, listener ->
            listener.onError(AiError.ModelUnsupported(SilanPairedBackend.MODEL_UNCONFIGURED_DETAIL))
            FakeBackend.NoopHandle
        }
        val fallback = FakeBackend(id = "openai_compat:custom") { _, listener ->
            listener.onDelta("回退结果")
            listener.onComplete(AiCompletedResult(fullText = "回退结果", ttftMs = 20, totalMs = 50))
            FakeBackend.NoopHandle
        }
        val router = RoutingAiBackend(
            silanBackend = silan,
            fallbackBackend = fallback,
            circuitBreaker = breaker,
        )

        val out = runStream(router, askRequestWithAppName("ask-fb-1"))
        assertNull(out.error)
        assertEquals("回退结果", out.result?.fullText)
        assertEquals(1, silan.callCount)
        assertEquals(1, fallback.callCount)
        assertTrue(breaker.isInCooldown())

        // Fallback request MUST have both appName and localPackageHint stripped.
        val fbReq = fallback.requests.single()
        assertNull(fbReq.context.appName)
        assertNull(fbReq.context.localPackageHint)
        assertEquals(AppScene.CHAT, fbReq.context.scene)
    }

    @Test
    fun honors60SecondCooldownAndProbesSilanAgainAfterExpiry() {
        val nowMs = AtomicLong(1_000_000L)
        val breaker = SilanCircuitBreaker(cooldownMs = 60_000L, clockMs = { nowMs.get() })
        val silanHealthy = AtomicBoolean(false)

        val silan = FakeBackend(id = "silan_paired") { _, listener ->
            if (silanHealthy.get()) {
                listener.onDelta("Silan 恢复")
                listener.onComplete(AiCompletedResult(fullText = "Silan 恢复", ttftMs = 25, totalMs = 45))
            } else {
                listener.onError(AiError.NetworkOffline())
            }
            FakeBackend.NoopHandle
        }
        val fallback = FakeBackend(id = "openai_compat:custom") { _, listener ->
            listener.onDelta("自填接口")
            listener.onComplete(AiCompletedResult(fullText = "自填接口", ttftMs = 15, totalMs = 30))
            FakeBackend.NoopHandle
        }
        val router = RoutingAiBackend(
            silanBackend = silan,
            fallbackBackend = fallback,
            circuitBreaker = breaker,
        )

        // T=0: Silan fails -> trips 60s cooldown, falls back to OpenAI.
        val first = runStream(router, askRequestWithAppName("ask-1"))
        assertEquals("自填接口", first.result?.fullText)
        assertEquals(1, silan.callCount)
        assertEquals(1, fallback.callCount)

        // T=30s & T=59.999s: still inside cooldown -> straight to fallback with 0 calls to Silan & stripped appName.
        nowMs.addAndGet(30_000L)
        val second = runStream(router, askRequestWithAppName("ask-2"))
        assertEquals("自填接口", second.result?.fullText)
        assertEquals(1, silan.callCount)
        assertEquals(2, fallback.callCount)
        assertNull(fallback.requests.last().context.appName)
        assertNull(fallback.requests.last().context.localPackageHint)

        nowMs.addAndGet(29_999L)
        val third = runStream(router, completeRequestWithAppName("cmp-3"))
        assertEquals("自填接口", third.result?.fullText)
        assertEquals(1, silan.callCount)
        assertEquals(3, fallback.callCount)
        assertNull(fallback.requests.last().context.appName)

        // T=60.000s: cooldown expired -> Silan is now healthy, probes Silan and recovers.
        nowMs.addAndGet(1L)
        silanHealthy.set(true)
        val fourth = runStream(router, askRequestWithAppName("ask-4"))
        assertEquals("Silan 恢复", fourth.result?.fullText)
        assertEquals(2, silan.callCount)
        assertEquals(3, fallback.callCount)
        assertFalse(breaker.isInCooldown())

        // Subsequent request continues using Silan with appName intact.
        val fifth = runStream(router, askRequestWithAppName("ask-5"))
        assertEquals("Silan 恢复", fifth.result?.fullText)
        assertEquals(3, silan.callCount)
        assertEquals("微信", silan.requests.last().context.appName)
    }

    @Test
    fun silentDuringCooldownWhenNoFallbackConfiguredAndRecoversAfterCooldown() {
        val nowMs = AtomicLong(2_000_000L)
        val breaker = SilanCircuitBreaker(cooldownMs = 60_000L, clockMs = { nowMs.get() })
        val silanHealthy = AtomicBoolean(false)

        val silan = FakeBackend(id = "silan_paired") { _, listener ->
            if (silanHealthy.get()) {
                listener.onDelta("恢复补全")
                listener.onComplete(AiCompletedResult(fullText = "恢复补全", ttftMs = 20, totalMs = 35))
            } else {
                listener.onError(AiError.ServerError(503))
            }
            FakeBackend.NoopHandle
        }
        val router = RoutingAiBackend(
            silanBackend = silan,
            fallbackBackend = null,
            circuitBreaker = breaker,
        )

        // T=0: Silan fails -> trips cooldown; no fallback so error is returned.
        val first = runStream(router, completeRequestWithAppName("cmp-1"))
        assertTrue(first.error is AiError.ServerError)
        assertEquals(1, silan.callCount)
        assertTrue(breaker.isInCooldown())

        // T=10s: Passive Complete & VoicePolish stay completely silent (0 network calls to Silan).
        nowMs.addAndGet(10_000L)
        val silentComplete = runStream(router, completeRequestWithAppName("cmp-2"))
        assertTrue(silentComplete.error is AiError.NetworkOffline)
        assertEquals(1, silan.callCount)

        val silentVoice = runStream(
            router,
            AiTaskRequest.VoicePolish(
                context = AiEditorContext(AppScene.CHAT, "", "", appName = "微信"),
                clientRequestId = "vp-2",
                rawTranscript = "原话",
            ),
        )
        assertTrue(silentVoice.error is AiError.NetworkOffline)
        assertEquals(1, silan.callCount)

        // T=60s: Cooldown expires -> passive task probes Silan again and recovers.
        nowMs.addAndGet(50_000L)
        silanHealthy.set(true)
        val recovered = runStream(router, completeRequestWithAppName("cmp-3"))
        assertNull(recovered.error)
        assertEquals("恢复补全", recovered.result?.fullText)
        assertEquals(2, silan.callCount)
        assertFalse(breaker.isInCooldown())
    }

    @Test
    fun doesNotFallbackAfterFirstDeltaWasEmitted() {
        val silan = FakeBackend(id = "silan_paired") { _, listener ->
            listener.onDelta("已输出一半")
            listener.onError(AiError.Timeout("read"))
            FakeBackend.NoopHandle
        }
        val fallback = FakeBackend(id = "openai_compat:custom")
        val router = RoutingAiBackend(silanBackend = silan, fallbackBackend = fallback)

        val out = runStream(router, askRequestWithAppName())
        assertEquals(listOf("已输出一半"), out.deltas)
        assertTrue(out.error is AiError.Timeout)
        assertNull(out.result)
        assertEquals(1, silan.callCount)
        assertEquals(0, fallback.callCount)
    }

    @Test
    fun cancelDoesNotTripCircuitBreakerOrTriggerFallback() {
        val nowMs = AtomicLong(3_000_000L)
        val breaker = SilanCircuitBreaker(cooldownMs = 60_000L, clockMs = { nowMs.get() })
        val primaryCancelled = AtomicInteger(0)
        val fallback = FakeBackend(id = "openai_compat:custom")

        val silan = FakeBackend(id = "silan_paired") { _, listener ->
            object : AiCallHandle {
                override fun cancel() {
                    primaryCancelled.incrementAndGet()
                    listener.onError(AiError.Cancelled())
                }
            }
        }
        val router = RoutingAiBackend(
            silanBackend = silan,
            fallbackBackend = fallback,
            circuitBreaker = breaker,
        )

        val errRef = AtomicReference<AiError?>()
        val handle = router.stream(
            askRequestWithAppName(),
            object : AiStreamListener {
                override fun onDelta(textChunk: String) = Unit
                override fun onComplete(result: AiCompletedResult) = Unit
                override fun onError(error: AiError) {
                    errRef.set(error)
                }
            },
        )
        handle.cancel()

        assertEquals(1, primaryCancelled.get())
        assertTrue(errRef.get() is AiError.Cancelled)
        assertFalse(breaker.isInCooldown())
        assertEquals(0, fallback.callCount)
    }

    @Test
    fun stripsAppNameWhenPreferSilanIsFalse() {
        val silan = FakeBackend(id = "silan_paired")
        val fallback = FakeBackend(id = "openai_compat:custom") { _, listener ->
            listener.onDelta("直连")
            listener.onComplete(AiCompletedResult(fullText = "直连", ttftMs = 10, totalMs = 20))
            FakeBackend.NoopHandle
        }
        val router = RoutingAiBackend(
            silanBackend = silan,
            fallbackBackend = fallback,
            preferSilan = false,
        )

        val out = runStream(router, askRequestWithAppName())
        assertEquals("直连", out.result?.fullText)
        assertEquals(0, silan.callCount)
        assertEquals(1, fallback.callCount)
        assertNull(fallback.requests.single().context.appName)
        assertNull(fallback.requests.single().context.localPackageHint)
    }

    @Test
    fun rateLimit429DoesNotTripCircuitBreakerOrFallback() {
        val breaker = SilanCircuitBreaker(cooldownMs = 60_000L)
        val silan = FakeBackend(id = "silan_paired") { _, listener ->
            listener.onError(AiError.RateLimited(retryAfterSec = 10))
            FakeBackend.NoopHandle
        }
        val fallback = FakeBackend(id = "openai_compat:custom")
        val router = RoutingAiBackend(
            silanBackend = silan,
            fallbackBackend = fallback,
            circuitBreaker = breaker,
        )

        val out = runStream(router, askRequestWithAppName())
        assertTrue(out.error is AiError.RateLimited)
        assertFalse(breaker.isInCooldown())
        assertEquals(0, fallback.callCount)
    }
}
