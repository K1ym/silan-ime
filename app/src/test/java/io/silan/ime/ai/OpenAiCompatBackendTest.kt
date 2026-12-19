package io.silan.ime.ai

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class OpenAiCompatBackendTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun testConfig(
        preset: AiProviderPreset = AiProviderPreset.DASHSCOPE,
        model: String = "qwen-flash",
        apiKey: String = "sk-unit-test-only",
    ): AiEndpointConfig = AiEndpointConfig(
        preset = preset,
        baseUrl = server.url("/compatible-mode/v1").toString(),
        model = model,
        apiKey = apiKey,
    )

    private fun rewriteRequest(text: String = "这个方案有点复杂要不简化下"): AiTaskRequest.Rewrite =
        AiTaskRequest.Rewrite(
            context = AiEditorContext(
                scene = AppScene.CHAT,
                textBeforeCursor = "",
                textAfterCursor = "",
            ),
            clientRequestId = "req-test",
            selectedText = text,
            action = RewriteAction.POLISH,
        )

    private fun sseBody(vararg dataPayloads: String): String =
        dataPayloads.joinToString(separator = "\n\n", postfix = "\n\n") { "data: $it" }

    @Test
    fun streamsSseDeltasExtractsUsageAndRedactsMetrics() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    sseBody(
                        """{"choices":[{"index":0,"delta":{"content":"这个方案"}}]}""",
                        """{"choices":[{"index":0,"delta":{"content":"稍微简化一下？"}}]}""",
                        """{"choices":[],"usage":{"prompt_tokens":180,"completion_tokens":14,"prompt_tokens_details":{"cached_tokens":90}}}""",
                        "[DONE]",
                    ),
                ),
        )

        val logs = CopyOnWriteArrayList<String>()
        val backend = OpenAiCompatBackend(
            config = testConfig(apiKey = "sk-never-log-me-999"),
            metricsLogger = AiMetricsLogger(enabled = true) { _, msg -> logs.add(msg) },
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
        )

        val deltas = CopyOnWriteArrayList<String>()
        val completed = AtomicReference<AiCompletedResult?>()
        val errorRef = AtomicReference<AiError?>()
        val latch = CountDownLatch(1)

        backend.stream(
            rewriteRequest("秘密用户原文XYZ"),
            object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    deltas.add(textChunk)
                }

                override fun onComplete(result: AiCompletedResult) {
                    completed.set(result)
                    latch.countDown()
                }

                override fun onError(error: AiError) {
                    errorRef.set(error)
                    latch.countDown()
                }
            },
        )

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(null, errorRef.get())
        val result = completed.get()
        assertNotNull(result)
        assertEquals(listOf("这个方案", "稍微简化一下？"), deltas.toList())
        assertEquals("这个方案稍微简化一下？", result!!.fullText)
        assertEquals(emptyList<String>(), result.citations)
        assertEquals(AiTokenUsage(promptTokens = 180, completionTokens = 14, cachedPromptTokens = 90), result.usage)
        assertTrue(result.ttftMs >= 0)
        assertTrue(result.totalMs >= 0)

        val recorded = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/compatible-mode/v1/chat/completions", recorded.path)
        assertEquals("Bearer sk-never-log-me-999", recorded.getHeader("Authorization"))
        val bodyStr = recorded.body.readUtf8()
        assertTrue(bodyStr.contains("\"enable_thinking\":false"))

        // Verify metrics log contains no secret key and no user/model text.
        assertEquals(1, logs.size)
        val logLine = logs.single()
        assertFalse(logLine.contains("sk-never-log-me-999"))
        assertFalse(logLine.contains("秘密用户原文XYZ"))
        assertFalse(logLine.contains("稍微简化一下"))
        assertTrue(logLine.contains("pt=180"))
        assertTrue(logLine.contains("ct=14"))
    }

    @Test
    fun ignoresReasoningContentAndStripsSplitThinkTags() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    sseBody(
                        """{"choices":[{"index":0,"delta":{"reasoning_content":"这是模型思考过程，绝不能显示"}}]}""",
                        """{"choices":[{"index":0,"delta":{"reasoning":"更多内部推理"}}]}""",
                        """{"choices":[{"index":0,"delta":{"content":"<th"}}]}""",
                        """{"choices":[{"index":0,"delta":{"content":"ink>隐藏推理</th"}}]}""",
                        """{"choices":[{"index":0,"delta":{"content":"ink>\n最终"}}]}""",
                        """{"choices":[{"index":0,"delta":{"content":"结果"}}]}""",
                        "[DONE]",
                    ),
                ),
        )

        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.ARK, model = "doubao-seed-1-6-flash-250828"),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
        )
        val deltas = CopyOnWriteArrayList<String>()
        val completed = AtomicReference<AiCompletedResult?>()
        val latch = CountDownLatch(1)

        backend.stream(
            rewriteRequest(),
            object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    deltas.add(textChunk)
                }

                override fun onComplete(result: AiCompletedResult) {
                    completed.set(result)
                    latch.countDown()
                }

                override fun onError(error: AiError) {
                    latch.countDown()
                }
            },
        )

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals("最终结果", deltas.joinToString(""))
        assertEquals("最终结果", completed.get()?.fullText)

        val recorded = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertTrue(recorded.body.readUtf8().contains("\"thinking\":{\"type\":\"disabled\"}"))
    }

    @Test
    fun downgradesThinkingParamOn400AndCachesForSubsequentCalls() {
        // Attempt 1 fails with 400 rejecting enable_thinking -> automatic retry without it succeeds.
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"message":"Unknown field: enable_thinking"}}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    sseBody(
                        """{"choices":[{"index":0,"delta":{"content":"降级后成功"}}]}""",
                        "[DONE]",
                    ),
                ),
        )
        // Call 2 should omit enable_thinking immediately on the first request.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    sseBody(
                        """{"choices":[{"index":0,"delta":{"content":"第二次直接成功"}}]}""",
                        "[DONE]",
                    ),
                ),
        )

        val cache = ConcurrentHashMap.newKeySet<String>()
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.DASHSCOPE),
            thinkingUnsupportedCache = cache,
        )

        val firstResult = awaitStream(backend, rewriteRequest())
        assertEquals("降级后成功", firstResult.first?.fullText)

        val req1 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        val req2 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(req1.contains("\"enable_thinking\":false"))
        assertFalse(req2.contains("enable_thinking"))

        val secondResult = awaitStream(backend, rewriteRequest())
        assertEquals("第二次直接成功", secondResult.first?.fullText)
        val req3 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertFalse(req3.contains("enable_thinking"))
    }

    @Test
    fun completeDoesNotRetryInFlightOn400ButCachesDowngradeForNextCall() {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"message":"unsupported param"}}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    sseBody(
                        """{"choices":[{"index":0,"delta":{"content":"会议室见"}}]}""",
                        "[DONE]",
                    ),
                ),
        )

        val cache = ConcurrentHashMap.newKeySet<String>()
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.DASHSCOPE),
            thinkingUnsupportedCache = cache,
        )

        val completeReq = AiTaskRequest.Complete(
            context = AiEditorContext(AppScene.CHAT, "明天下午三点在", ""),
            clientRequestId = "comp-1",
            prefixBeforeCursor = "明天下午三点在",
        )
        val first = awaitStream(backend, completeReq)
        assertTrue(first.second is AiError.ModelUnsupported)
        assertEquals(1, server.requestCount)

        val second = awaitStream(backend, completeReq)
        assertEquals("会议室见", second.first?.fullText)
        val r1 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        val r2 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(r1.contains("\"enable_thinking\":false"))
        assertFalse(r2.contains("enable_thinking"))
    }

    @Test
    fun triggersTtftTimeoutWhenFirstTokenStalls() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setHeadersDelay(600, TimeUnit.MILLISECONDS)
                .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"太慢了"}}]}""", "[DONE]")),
        )

        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.CUSTOM),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
            timeoutOverrides = {
                AiTimeoutPolicy(connectMs = 2_000, ttftMs = 150, chunkReadMs = 2_000, totalMs = 3_000)
            },
            transientRetryDelayMs = 0,
        )

        val (_, err) = awaitStream(backend, rewriteRequest())
        assertTrue("Expected Timeout(ttft), got $err", err is AiError.Timeout && err.stage == "ttft")
    }

    @Test
    fun cancelMidStreamAbortsImmediatelyAndStopsFurtherCallbacks() {
        // Use a bytesPerPeriod larger than the ~1.1 KB POST request body so MockWebServer reads
        // the request with zero throttle delay, sends the first SSE delta immediately, and then
        // pauses across padded SSE comment lines before the second delta.
        val throttledBody = Buffer().writeUtf8(
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"前半段\"}}]}\n\n" +
                ": ${"p".repeat(4500)}\n\n" +
                "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"后半段不应该到达\"}}]}\n\n" +
                "data: [DONE]\n\n",
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .throttleBody(2048, 400, TimeUnit.MILLISECONDS)
                .setBody(throttledBody),
        )

        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.CUSTOM),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
        )

        val firstDeltaLatch = CountDownLatch(1)
        val terminalLatch = CountDownLatch(1)
        val deltas = CopyOnWriteArrayList<String>()
        val terminalError = AtomicReference<AiError?>()
        val completed = AtomicReference<AiCompletedResult?>()
        lateinit var handle: AiCallHandle

        handle = backend.stream(
            rewriteRequest(),
            object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    deltas.add(textChunk)
                    firstDeltaLatch.countDown()
                }

                override fun onComplete(result: AiCompletedResult) {
                    completed.set(result)
                    terminalLatch.countDown()
                }

                override fun onError(error: AiError) {
                    terminalError.set(error)
                    terminalLatch.countDown()
                }
            },
        )

        assertTrue(firstDeltaLatch.await(3, TimeUnit.SECONDS))
        handle.cancel()
        assertTrue(terminalLatch.await(2, TimeUnit.SECONDS))

        assertTrue(terminalError.get() is AiError.Cancelled)
        assertEquals(null, completed.get())
        assertFalse(deltas.joinToString("").contains("后半段"))
    }

    @Test
    fun mapsHttpErrorsAndRetriesTransient503OnceOnRewrite() {
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.CUSTOM),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
            transientRetryDelayMs = 10,
        )

        // 401 -> Unauthorized (no retry)
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid API key"}}"""))
        assertTrue(awaitStream(backend, rewriteRequest()).second is AiError.Unauthorized)
        assertEquals(1, server.requestCount)

        // 429 rate limit -> RateLimited with Retry-After
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "12")
                .setBody("""{"error":{"message":"Rate limit exceeded"}}"""),
        )
        val rateErr = awaitStream(backend, rewriteRequest()).second
        assertTrue(rateErr is AiError.RateLimited && rateErr.retryAfterSec == 12)

        // 429 quota -> QuotaExceeded
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"error":{"code":"insufficient_quota","message":"账户余额不足"}}"""),
        )
        assertTrue(awaitStream(backend, rewriteRequest()).second is AiError.QuotaExceeded)

        // 404 -> ModelUnsupported
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Model not found"}}"""))
        assertTrue(awaitStream(backend, rewriteRequest()).second is AiError.ModelUnsupported)

        // 500 -> ServerError(500) (not in 502/503/504 retryable set)
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"internal"}}"""))
        val err500 = awaitStream(backend, rewriteRequest()).second
        assertTrue(err500 is AiError.ServerError && err500.httpCode == 500)

        // 503 before first delta on Rewrite -> retries once and succeeds.
        server.enqueue(MockResponse().setResponseCode(503).setBody("temporarily unavailable"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"重试成功"}}]}""", "[DONE]")),
        )
        assertEquals("重试成功", awaitStream(backend, rewriteRequest()).first?.fullText)
    }

    @Test
    fun healthCheckReportsTtftAndAuthErrors() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"OK"}}]}""", "[DONE]")),
        )
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.DASHSCOPE, model = "qwen-flash"),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
        )

        val okLatch = CountDownLatch(1)
        val okResult = AtomicReference<Result<AiHealthStatus>>()
        backend.healthCheck {
            okResult.set(it)
            okLatch.countDown()
        }
        assertTrue(okLatch.await(5, TimeUnit.SECONDS))
        assertTrue(okResult.get().isSuccess)
        val health = okResult.get().getOrThrow()
        assertEquals("qwen-flash", health.model)
        assertTrue(health.ttftMs >= 0)

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid key"}}"""))
        val errLatch = CountDownLatch(1)
        val errResult = AtomicReference<Result<AiHealthStatus>>()
        backend.healthCheck {
            errResult.set(it)
            errLatch.countDown()
        }
        assertTrue(errLatch.await(5, TimeUnit.SECONDS))
        assertTrue(errResult.get().exceptionOrNull() is AiError.Unauthorized)
    }

    @Test
    fun networkDisconnectMapsToNetworkOffline() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.CUSTOM),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
            transientRetryDelayMs = 0,
        )
        val completeReq = AiTaskRequest.Complete(
            context = AiEditorContext(AppScene.GENERAL, "测试一下", ""),
            clientRequestId = "offline-1",
            prefixBeforeCursor = "测试一下",
        )
        val (_, err) = awaitStream(backend, completeReq)
        assertTrue("Expected NetworkOffline, got $err", err is AiError.NetworkOffline)
    }

    private fun awaitStream(
        backend: OpenAiCompatBackend,
        request: AiTaskRequest,
    ): Pair<AiCompletedResult?, AiError?> {
        val completed = AtomicReference<AiCompletedResult?>()
        val errorRef = AtomicReference<AiError?>()
        val latch = CountDownLatch(1)
        backend.stream(
            request,
            object : AiStreamListener {
                override fun onDelta(textChunk: String) = Unit
                override fun onComplete(result: AiCompletedResult) {
                    completed.set(result)
                    latch.countDown()
                }
                override fun onError(error: AiError) {
                    errorRef.set(error)
                    latch.countDown()
                }
            },
        )
        assertTrue("Timed out waiting for stream completion", latch.await(5, TimeUnit.SECONDS))
        return completed.get() to errorRef.get()
    }

    @Test
    fun parsesModelIdsFromModelsEndpoint() {
        val body = """{"object":"list","data":[{"id":"b-model","object":"model"},{"id":"a-model"},{"id":"b-model"},{"id":""}]}"""
        assertEquals(listOf("a-model", "b-model"), OpenAiCompatBackend.parseModelIds(body))
        assertEquals(emptyList<String>(), OpenAiCompatBackend.parseModelIds("not json"))
    }

    private fun voicePolishRequest(
        transcript: String = "嗯那个周四下午四点吧不对四点半以后都行",
    ): AiTaskRequest.VoicePolish = AiTaskRequest.VoicePolish(
        context = AiEditorContext(
            scene = AppScene.CHAT,
            textBeforeCursor = "你好",
            textAfterCursor = "",
        ),
        clientRequestId = "vp-test",
        rawTranscript = transcript,
    )

    @Test
    fun voicePolishPolicyMatchesSpecAndRedactsMetrics() {
        assertEquals(2_000L, AiTimeoutPolicy.VOICE_POLISH.connectMs)
        assertEquals(2_200L, AiTimeoutPolicy.VOICE_POLISH.ttftMs)
        assertEquals(2_000L, AiTimeoutPolicy.VOICE_POLISH.chunkReadMs)
        assertEquals(4_500L, AiTimeoutPolicy.VOICE_POLISH.totalMs)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    sseBody(
                        """{"choices":[{"index":0,"delta":{"content":"<think>思考</think>整理如下：周四下午四点半以后都行。"}}]}""",
                        """{"choices":[],"usage":{"prompt_tokens":120,"completion_tokens":15}}""",
                        "[DONE]",
                    ),
                ),
        )

        val logs = CopyOnWriteArrayList<String>()
        val backend = OpenAiCompatBackend(
            config = testConfig(apiKey = "sk-voice-secret-key"),
            metricsLogger = AiMetricsLogger(enabled = true) { _, msg -> logs.add(msg) },
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
        )

        val (result, err) = awaitStream(backend, voicePolishRequest("秘密语音原话ABC"))
        assertEquals(null, err)
        assertEquals("周四下午四点半以后都行。", result?.fullText)

        assertEquals(1, logs.size)
        val line = logs.single()
        assertTrue(line.contains("task=voice_polish"))
        assertTrue(line.contains("scene=chat"))
        assertFalse(line.contains("sk-voice-secret-key"))
        assertFalse(line.contains("秘密语音原话ABC"))
        assertFalse(line.contains("周四下午四点半"))
    }

    @Test
    fun voicePolishDoesNotRetryTransientErrorsOrTtftTimeout() {
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.CUSTOM),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
            timeoutOverrides = { kind ->
                assertEquals(OpenAiCompatBackend.TaskKind.VOICE_POLISH, kind)
                AiTimeoutPolicy(connectMs = 2_000, ttftMs = 150, chunkReadMs = 2_000, totalMs = 3_000)
            },
            transientRetryDelayMs = 0,
        )

        // 503 must fail immediately without retry (0 transient retries for VoicePolish).
        server.enqueue(MockResponse().setResponseCode(503).setBody("service unavailable"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"不应重试"}}]}""", "[DONE]")),
        )
        val (res503, err503) = awaitStream(backend, voicePolishRequest())
        assertEquals(null, res503)
        assertTrue("Expected ServerError(503), got $err503", err503 is AiError.ServerError && err503.httpCode == 503)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun voicePolishTriggersTtftTimeoutWithoutRetry() {
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.CUSTOM),
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
            timeoutOverrides = {
                AiTimeoutPolicy(connectMs = 2_000, ttftMs = 150, chunkReadMs = 2_000, totalMs = 3_000)
            },
            transientRetryDelayMs = 0,
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setHeadersDelay(600, TimeUnit.MILLISECONDS)
                .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"太慢"}}]}""", "[DONE]")),
        )
        val (_, timeoutErr) = awaitStream(backend, voicePolishRequest())
        assertTrue("Expected Timeout(ttft), got $timeoutErr", timeoutErr is AiError.Timeout && timeoutErr.stage == "ttft")
        assertEquals(1, server.requestCount)
    }

    @Test
    fun voicePolishDowngradesThinkingOn400AndCaches() {
        val cache = ConcurrentHashMap.newKeySet<String>()
        val backend = OpenAiCompatBackend(
            config = testConfig(preset = AiProviderPreset.DASHSCOPE),
            thinkingUnsupportedCache = cache,
            transientRetryDelayMs = 0,
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"message":"Unknown field: enable_thinking"}}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"整理完成"}}]}""", "[DONE]")),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"第二次直接成功"}}]}""", "[DONE]")),
        )

        val (downgradedRes, downgradedErr) = awaitStream(backend, voicePolishRequest())
        assertEquals(null, downgradedErr)
        assertEquals("整理完成", downgradedRes?.fullText)

        val r1 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        val r2 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(r1.contains("\"enable_thinking\":false"))
        assertFalse(r2.contains("enable_thinking"))

        val (secondRes, secondErr) = awaitStream(backend, voicePolishRequest())
        assertEquals(null, secondErr)
        assertEquals("第二次直接成功", secondRes?.fullText)
        val r3 = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertFalse(r3.contains("enable_thinking"))
    }

    @Test
    fun dualTierRoutingSelectsFastModelForLightTasksAndPrimaryModelForChatAndTone() {
        val config = testConfig(preset = AiProviderPreset.CUSTOM, model = "smart-pro-model").copy(
            fastModel = "cheap-flash-model",
        )
        val backend = OpenAiCompatBackend(
            config = config,
            thinkingUnsupportedCache = ConcurrentHashMap.newKeySet(),
            transientRetryDelayMs = 0,
        )

        repeat(4) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody("""{"choices":[{"index":0,"delta":{"content":"结果"}}]}""", "[DONE]")),
            )
        }

        // 1. Simple translation -> FAST model
        awaitStream(
            backend,
            AiTaskRequest.Rewrite(
                context = AiEditorContext(AppScene.CHAT, "", ""),
                clientRequestId = "tier-1",
                selectedText = "明天见",
                action = RewriteAction.TRANSLATE,
            ),
        )
        val translateBody = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue("Expected fast model for translate: $translateBody", translateBody.contains("\"model\":\"cheap-flash-model\""))

        // 2. Voice polish -> FAST model
        awaitStream(backend, voicePolishRequest("嗯明天见"))
        val voiceBody = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue("Expected fast model for voice polish: $voiceBody", voiceBody.contains("\"model\":\"cheap-flash-model\""))

        // 3. Tone rewrite -> SMART primary model
        awaitStream(
            backend,
            AiTaskRequest.Rewrite(
                context = AiEditorContext(AppScene.EMAIL, "", ""),
                clientRequestId = "tier-3",
                selectedText = "明天不行",
                action = RewriteAction.TONE,
                tonePreset = TonePreset.POLITE,
            ),
        )
        val toneBody = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue("Expected primary model for tone rewrite: $toneBody", toneBody.contains("\"model\":\"smart-pro-model\""))

        // 4. Multi-turn AskSilan -> SMART primary model + native messages[] history
        awaitStream(
            backend,
            AiTaskRequest.AskSilan(
                context = AiEditorContext(AppScene.CHAT, "", ""),
                clientRequestId = "tier-4",
                instruction = "改成英文",
                conversationHistory = listOf(
                    AskChatTurn(AskChatRole.USER, "帮我约周四下午"),
                    AskChatTurn(AskChatRole.ASSISTANT, "周四下午方便吗？"),
                ),
            ),
        )
        val askBody = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue("Expected primary model for ask_silan: $askBody", askBody.contains("\"model\":\"smart-pro-model\""))
        assertTrue(askBody.contains("\"role\":\"user\",\"content\":\"帮我约周四下午\""))
        assertTrue(askBody.contains("\"role\":\"assistant\",\"content\":\"周四下午方便吗？\""))
    }
}
