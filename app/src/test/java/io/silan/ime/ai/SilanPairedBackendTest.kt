package io.silan.ime.ai

import io.silan.ime.pairing.DpopSigner
import io.silan.ime.pairing.JvmDpopKeyProvider
import io.silan.ime.pairing.PairingKeyValueEditor
import io.silan.ime.pairing.PairingKeyValueStore
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanClientMetadata
import io.silan.ime.pairing.SilanPairingPrefs
import io.silan.ime.pairing.SilanPairingStatus
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SilanPairedBackendTest {
    private lateinit var server: MockWebServer
    private lateinit var secretStore: SecretStore
    private lateinit var prefs: SilanPairingPrefs
    private lateinit var dpopSigner: DpopSigner
    private lateinit var nowMs: AtomicLong
    private lateinit var authClient: SilanAuthClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        secretStore = SecretStore(InMemorySecretStorage(), InMemoryAesGcmCipher())
        prefs = SilanPairingPrefs(InMemoryPairingStore())
        nowMs = AtomicLong(1_765_867_200_000L)
        dpopSigner = DpopSigner(
            keyProvider = JvmDpopKeyProvider(),
            clockEpochSeconds = { nowMs.get() / 1_000L },
        )
        authClient = SilanAuthClient(
            secretStore = secretStore,
            prefs = prefs,
            dpopSigner = dpopSigner,
            httpClient = SilanAuthClient.defaultHttpClient(),
            clientMetadata = SilanClientMetadata(
                label = "Silan 输入法 · Test",
                deviceType = "tablet",
                os = "Android 16",
            ),
            clockMs = { nowMs.get() },
        )
        seedPairedSession(
            token = "slime_at_paired_live_00000000000000000000001",
            refreshToken = "slime_rt_paired_live_00000000000000000000001",
            expiresAtMs = nowMs.get() + 3_000_000L,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun seedPairedSession(
        token: String,
        refreshToken: String,
        expiresAtMs: Long,
    ) {
        assertTrue(secretStore.writeSilanAccessToken(token))
        assertTrue(secretStore.writeSilanRefreshToken(refreshToken))
        prefs.savePairedSession(
            serverBaseUrl = baseUrl(),
            environmentId = "env_1",
            environmentName = "MacBook Pro",
            grantedScopes = setOf("ime:assist", "ime:memory:write"),
            tokenExpiresAtMs = expiresAtMs,
            deviceId = "imedev_backend_1",
            compartmentId = "cmp_ime_imedev_backend_1",
            authorityEpoch = 1L,
            renewalExpiresAtMs = nowMs.get() + 30L * 24L * 3_600L * 1_000L,
            jkt = dpopSigner.thumbprint(),
        )
    }

    private fun sse(vararg events: Pair<String, String>): String =
        events.joinToString(separator = "\n\n", postfix = "\n\n") { (ev, data) ->
            "event: $ev\ndata: $data"
        }

    private fun decodeJwtPayload(jwt: String): Map<String, Any?> {
        val parts = jwt.split('.')
        assertEquals(3, parts.size)
        val json = String(DpopSigner.base64UrlDecode(parts[1]), StandardCharsets.UTF_8)
        return AiJson.parseObjectOrNull(json)!!
    }

    private fun parseFormBody(body: String): Map<String, String> =
        body.split('&')
            .filter { it.isNotEmpty() }
            .associate { pair ->
                val idx = pair.indexOf('=')
                val k = if (idx >= 0) pair.substring(0, idx) else pair
                val v = if (idx >= 0) pair.substring(idx + 1) else ""
                URLDecoder.decode(k, StandardCharsets.UTF_8.name()) to
                    URLDecoder.decode(v, StandardCharsets.UTF_8.name())
            }

    private fun assertStrictAssistRequestShape(json: Map<String, Any?>) {
        val unknownKeys = json.keys - ALLOWED_ASSIST_KEYS
        assertTrue("ImeAssistRequestSchema is .strict(), found unknown keys: $unknownKeys", unknownKeys.isEmpty())
        assertTrue("Optional fields must be omitted rather than null", json.values.none { it == null })
        assertFalse("Must never send model field to Silan", json.containsKey("model"))
        val inputText = json["inputText"] as? String
        assertNotNull(inputText)
        assertTrue(inputText!!.length in 1..16_000)
        val maxTokens = (json["maxOutputTokens"] as? Number)?.toInt()
        if (maxTokens != null) {
            assertTrue("maxOutputTokens must be in 16..4096, got $maxTokens", maxTokens in 16..4096)
        }
    }

    private fun awaitStream(
        backend: SilanPairedBackend,
        request: AiTaskRequest,
    ): Triple<List<String>, AiCompletedResult?, AiError?> {
        val deltas = CopyOnWriteArrayList<String>()
        val completed = AtomicReference<AiCompletedResult?>()
        val errorRef = AtomicReference<AiError?>()
        val latch = CountDownLatch(1)
        backend.stream(
            request = request,
            listener = object : AiStreamListener {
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
        assertTrue("Timed out waiting for stream completion", latch.await(5, TimeUnit.SECONDS))
        return Triple(deltas.toList(), completed.get(), errorRef.get())
    }

    @Test
    fun streamsAllFourTasksWithStrictFlatContractDpopAndV03SseEvents() {
        val logs = CopyOnWriteArrayList<String>()
        val backend = SilanPairedBackend(
            authClient = authClient,
            metricsLogger = AiMetricsLogger(enabled = true) { _, msg -> logs.add(msg) },
        )

        // 1. Rewrite
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "delta" to """{"event":"delta","text":"我们稍微"}""",
                        "delta" to """{"event":"delta","text":"简化一下方案。"}""",
                        "done" to """{"event":"done","fullText":"我们稍微简化一下方案。","citations":[]}""",
                    ),
                ),
        )
        val rwReq = AiTaskRequest.Rewrite(
            context = AiEditorContext(
                scene = AppScene.CHAT,
                textBeforeCursor = "前面：",
                textAfterCursor = "后面",
                localeHint = "zh-CN",
                localPackageHint = "com.tencent.mm",
                appName = "微信",
            ),
            clientRequestId = "rw-1",
            selectedText = "秘密原文要简化",
            action = RewriteAction.TONE,
            tonePreset = TonePreset.POLITE,
            previousDraft = "上一版草稿",
        )
        val (rwDeltas, rwRes, rwErr) = awaitStream(backend, rwReq)
        assertNull(rwErr)
        assertEquals(listOf("我们稍微", "简化一下方案。"), rwDeltas)
        assertEquals("我们稍微简化一下方案。", rwRes?.fullText)
        assertTrue(rwRes?.citations.orEmpty().isEmpty())

        val rwHttp = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", rwHttp.method)
        assertEquals("/api/ime/assist", rwHttp.path)
        assertEquals("DPoP slime_at_paired_live_00000000000000000000001", rwHttp.getHeader("Authorization"))
        assertEquals("text/event-stream", rwHttp.getHeader("Accept"))
        assertTrue(rwHttp.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        val dpopPayload = decodeJwtPayload(rwHttp.getHeader("DPoP")!!)
        assertEquals("POST", dpopPayload["htm"])
        assertEquals("${baseUrl()}/api/ime/assist", dpopPayload["htu"])
        assertEquals(
            DpopSigner.computeAccessTokenHash("slime_at_paired_live_00000000000000000000001"),
            dpopPayload["ath"],
        )
        assertNotNull(dpopPayload["jti"])
        assertNotNull(dpopPayload["iat"])

        val rwBodyStr = rwHttp.body.readUtf8()
        val rwJson = AiJson.parseObjectOrNull(rwBodyStr)!!
        assertStrictAssistRequestShape(rwJson)
        assertEquals("rewrite", rwJson["task"])
        assertEquals("秘密原文要简化", rwJson["selectedText"])
        assertEquals("微信", rwJson["appPackage"])
        assertEquals("zh-CN", rwJson["locale"])
        assertFalse("Never leak raw Android package name", rwBodyStr.contains("com.tencent.mm"))
        val rwInput = rwJson["inputText"] as String
        assertTrue(rwInput.contains("换语气：更委婉"))
        assertTrue(rwInput.contains("上一版草稿"))
        assertTrue(rwInput.contains("秘密原文要简化"))

        // 2. Complete
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "delta" to """{"event":"delta","text":"会议室见"}""",
                        "done" to """{"event":"done","fullText":"会议室见","citations":[]}""",
                    ),
                ),
        )
        val cmpReq = AiTaskRequest.Complete(
            context = AiEditorContext(scene = AppScene.EMAIL, textBeforeCursor = "明天下午三点在", textAfterCursor = ""),
            clientRequestId = "cmp-1",
            prefixBeforeCursor = "明天下午三点在",
        )
        val (_, cmpRes, cmpErr) = awaitStream(backend, cmpReq)
        assertNull(cmpErr)
        assertEquals("会议室见", cmpRes?.fullText)
        val cmpJson = AiJson.parseObjectOrNull(server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8())!!
        assertStrictAssistRequestShape(cmpJson)
        assertEquals("complete", cmpJson["task"])
        assertEquals("明天下午三点在", cmpJson["inputText"])
        assertFalse(cmpJson.containsKey("selectedText"))
        assertEquals(32L, cmpJson["maxOutputTokens"])

        // 3. AskSilan with structured v0.3 citations
        val citationsJson =
            """[{"memoryId":"mem_cal_1","scope":"global","excerpt":"日程：周四 14:00–15:30 产品周会"},{"memoryId":"mem_pref_2","scope":"space","excerpt":"偏好：平时回复简短直接"}]"""
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "delta" to """{"event":"delta","text":"周四四点半以后可以。"}""",
                        "done" to """{"event":"done","fullText":"周四四点半以后可以。","citations":$citationsJson}""",
                    ),
                ),
        )
        val askReq = AiTaskRequest.AskSilan(
            context = AiEditorContext(scene = AppScene.CHAT, textBeforeCursor = "", textAfterCursor = "", appName = "飞书"),
            clientRequestId = "ask-1",
            instruction = "回他周四可以，但要晚一点",
            selectedText = null,
            quotedClipboard = "周四下午有空吗？",
            previousDraft = null,
            makeShorter = true,
        )
        val (_, askRes, askErr) = awaitStream(backend, askReq)
        assertNull(askErr)
        assertEquals("周四四点半以后可以。", askRes?.fullText)
        assertEquals(
            listOf("日程：周四 14:00–15:30 产品周会", "偏好：平时回复简短直接"),
            askRes?.citations,
        )
        val askJson = AiJson.parseObjectOrNull(server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8())!!
        assertStrictAssistRequestShape(askJson)
        assertEquals("ask_silan", askJson["task"])
        assertEquals("飞书", askJson["appPackage"])
        assertFalse("Null selectedText must be omitted", askJson.containsKey("selectedText"))
        val askInput = askJson["inputText"] as String
        assertTrue(askInput.startsWith("回他周四可以，但要晚一点"))
        assertTrue(askInput.contains("周四下午有空吗？"))
        assertTrue(askInput.contains("简短"))

        // Also verify structured citation parser extracts memoryId/scope/excerpt intact.
        val parsedRaw = AiJson.parseObjectOrNull("""{"citations":$citationsJson}""")!!
        val structured = SilanPairedBackend.parseStructuredCitations(parsedRaw["citations"])
        assertEquals(2, structured.size)
        assertEquals(SilanAssistCitation("mem_cal_1", "global", "日程：周四 14:00–15:30 产品周会"), structured[0])
        assertEquals(SilanAssistCitation("mem_pref_2", "space", "偏好：平时回复简短直接"), structured[1])

        // 4. VoicePolish (also verifies authoritative done.fullText when no deltas precede it)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "done" to """{"event":"done","fullText":"四点半开会。","citations":[]}""",
                    ),
                ),
        )
        val vpReq = AiTaskRequest.VoicePolish(
            context = AiEditorContext(scene = AppScene.NOTE, textBeforeCursor = "", textAfterCursor = ""),
            clientRequestId = "vp-1",
            rawTranscript = "嗯那个四点吧不对四点半开会",
        )
        val (_, vpRes, vpErr) = awaitStream(backend, vpReq)
        assertNull(vpErr)
        assertEquals("四点半开会。", vpRes?.fullText)
        val vpJson = AiJson.parseObjectOrNull(server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8())!!
        assertStrictAssistRequestShape(vpJson)
        assertEquals("voice_polish", vpJson["task"])
        assertFalse(vpJson.containsKey("selectedText"))
        assertTrue((vpJson["inputText"] as String).contains("嗯那个四点吧不对四点半开会"))

        // Verify metrics never log user text, model text, app name, or token.
        assertEquals(4, logs.size)
        for (line in logs) {
            assertFalse(line.contains("slime_at_paired_live"))
            assertFalse(line.contains("秘密原文"))
            assertFalse(line.contains("微信"))
            assertFalse(line.contains("飞书"))
            assertFalse(line.contains("简化一下"))
        }
    }

    @Test
    fun omitsAppPackageWhenIncludeAppNamePrefIsOffOrPackageIsHardBlocked() {
        prefs.setIncludeAppNameInSync(false)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "delta" to """{"event":"delta","text":"好的"}""",
                        "done" to """{"event":"done","fullText":"好的","citations":[]}""",
                    ),
                ),
        )

        val backend = SilanPairedBackend(authClient = authClient)
        val req = AiTaskRequest.AskSilan(
            context = AiEditorContext(
                scene = AppScene.CHAT,
                textBeforeCursor = "",
                textAfterCursor = "",
                localPackageHint = "com.tencent.mm",
                appName = "微信",
            ),
            clientRequestId = "ask-no-app",
            instruction = "简短答应",
        )
        val (_, res, err) = awaitStream(backend, req)
        assertNull(err)
        assertEquals("好的", res?.fullText)

        val bodyStr = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        val parsed = AiJson.parseObjectOrNull(bodyStr)!!
        assertStrictAssistRequestShape(parsed)
        assertFalse(parsed.containsKey("appPackage"))
        assertFalse(bodyStr.contains("微信"))
        assertFalse(bodyStr.contains("com.tencent.mm"))

        // Even with includeAppName ON, hard-blocked sensitive/finance packages must never emit appPackage.
        prefs.setIncludeAppNameInSync(true)
        val blockedPayload = SilanPairedBackend.buildAssistRequestJson(
            request = AiTaskRequest.AskSilan(
                context = AiEditorContext(
                    scene = AppScene.GENERAL,
                    textBeforeCursor = "",
                    textAfterCursor = "",
                    localPackageHint = "com.eg.android.alipaygphone",
                    appName = "支付宝",
                ),
                clientRequestId = "ask-blocked-pkg",
                instruction = "你好",
            ),
            includeAppName = true,
        )!!
        val blockedJson = AiJson.parseObjectOrNull(blockedPayload)!!
        assertStrictAssistRequestShape(blockedJson)
        assertFalse(blockedJson.containsKey("appPackage"))
        assertFalse(blockedPayload.contains("支付宝"))
    }

    @Test
    fun triggersTtftTimeoutWhenFirstDeltaStalls() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setHeadersDelay(600, TimeUnit.MILLISECONDS)
                .setBody(
                    sse(
                        "delta" to """{"event":"delta","text":"太慢了"}""",
                        "done" to """{"event":"done","fullText":"太慢了","citations":[]}""",
                    ),
                ),
        )

        val backend = SilanPairedBackend(
            authClient = authClient,
            timeoutOverrides = {
                AiTimeoutPolicy(connectMs = 2_000, ttftMs = 150, chunkReadMs = 2_000, totalMs = 3_000)
            },
        )
        val req = AiTaskRequest.Complete(
            context = AiEditorContext(AppScene.CHAT, "明天见", ""),
            clientRequestId = "cmp-timeout",
            prefixBeforeCursor = "明天见",
        )
        val (_, res, err) = awaitStream(backend, req)
        assertNull(res)
        assertTrue("Expected Timeout(ttft), got $err", err is AiError.Timeout && err.stage == "ttft")
    }

    @Test
    fun cancelMidStreamAbortsImmediatelyAndSuppressesFurtherCallbacks() {
        val throttled = Buffer().writeUtf8(
            "event: delta\ndata: {\"event\":\"delta\",\"text\":\"前半段\"}\n\n" +
                ": ${"p".repeat(4500)}\n\n" +
                "event: delta\ndata: {\"event\":\"delta\",\"text\":\"后半段不应到达\"}\n\n" +
                "event: done\ndata: {\"event\":\"done\",\"fullText\":\"不应到达\",\"citations\":[]}\n\n",
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .throttleBody(2048, 400, TimeUnit.MILLISECONDS)
                .setBody(throttled),
        )

        val backend = SilanPairedBackend(authClient = authClient)
        val firstDeltaLatch = CountDownLatch(1)
        val terminalLatch = CountDownLatch(1)
        val deltas = CopyOnWriteArrayList<String>()
        val completed = AtomicReference<AiCompletedResult?>()
        val terminalError = AtomicReference<AiError?>()

        val handle = backend.stream(
            AiTaskRequest.AskSilan(
                context = AiEditorContext(AppScene.CHAT, "", ""),
                clientRequestId = "ask-cancel",
                instruction = "写长一点",
            ),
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
        assertEquals(listOf("前半段"), deltas.toList())
        handle.cancel()

        assertTrue(terminalLatch.await(1, TimeUnit.SECONDS))
        assertTrue(terminalError.get() is AiError.Cancelled)
        assertNull(completed.get())
        assertEquals(listOf("前半段"), deltas.toList())
    }

    @Test
    fun retriesOnceAfter401WithRefreshTokenAndDpopProof() {
        val nextAccess = "slime_at_renewed_assist_00000000000000000002"
        val nextRefresh = "slime_rt_renewed_assist_00000000000000000002"
        val accessExp = nowMs.get() + 3_600_000L
        val renewalExp = nowMs.get() + 30L * 24L * 3_600L * 1_000L

        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"access_token_expired","message":"DPoP access token has expired"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"tokenType":"DPoP","accessToken":"$nextAccess","refreshToken":"$nextRefresh","expiresInSec":3600,"accessExpiresAtMs":$accessExp,"renewalExpiresAtMs":$renewalExp,"scope":"ime:assist","scopes":["ime:assist"],"allowedSpaceIds":[],"deviceId":"imedev_backend_1","compartmentId":"cmp_ime_imedev_backend_1","authorityEpoch":1,"jkt":"${dpopSigner.thumbprint()}"}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "delta" to """{"event":"delta","text":"续期成功"}""",
                        "done" to """{"event":"done","fullText":"续期成功","citations":[{"memoryId":"mem_1","scope":"global","excerpt":"记忆：测试"}]}""",
                    ),
                ),
        )

        val backend = SilanPairedBackend(authClient = authClient)
        val req = AiTaskRequest.AskSilan(
            context = AiEditorContext(AppScene.GENERAL, "", ""),
            clientRequestId = "ask-401-renew",
            instruction = "测试续期",
        )
        val (_, res, err) = awaitStream(backend, req)
        assertNull(err)
        assertEquals("续期成功", res?.fullText)
        assertEquals(listOf("记忆：测试"), res?.citations)
        assertEquals(nextAccess, secretStore.readSilanAccessToken())
        assertEquals(nextRefresh, secretStore.readSilanRefreshToken())
        assertEquals(SilanPairingStatus.PAIRED, prefs.status())

        val req1 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/api/ime/assist", req1.path)
        assertEquals("DPoP slime_at_paired_live_00000000000000000000001", req1.getHeader("Authorization"))

        val req2 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/oauth/token", req2.path)
        val renewForm = parseFormBody(req2.body.readUtf8())
        assertEquals("refresh_token", renewForm["grant_type"])
        assertEquals("slime_rt_paired_live_00000000000000000000001", renewForm["refresh_token"])

        val req3 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/api/ime/assist", req3.path)
        assertEquals("DPoP $nextAccess", req3.getHeader("Authorization"))
        val dpop3 = decodeJwtPayload(req3.getHeader("DPoP")!!)
        assertEquals(DpopSigner.computeAccessTokenHash(nextAccess), dpop3["ath"])
    }

    @Test
    fun revokesSessionWhen401RenewalFailsWith401() {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"device_revoked","message":"Device session has been revoked"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"device_revoked","message":"Device session has been revoked; renewal denied"}"""),
        )

        val backend = SilanPairedBackend(authClient = authClient)
        val req = AiTaskRequest.Rewrite(
            context = AiEditorContext(AppScene.CHAT, "", ""),
            clientRequestId = "rw-401-revoke",
            selectedText = "原文",
            action = RewriteAction.POLISH,
        )
        val (_, res, err) = awaitStream(backend, req)
        assertNull(res)
        assertTrue("Expected Unauthorized, got $err", err is AiError.Unauthorized)
        assertNull(secretStore.readSilanAccessToken())
        assertNull(secretStore.readSilanRefreshToken())
        assertEquals(SilanPairingStatus.REVOKED, prefs.status())
    }

    @Test
    fun maps503ModelUnconfigured429RateLimited403AndV03SseErrors() {
        val backend = SilanPairedBackend(authClient = authClient)
        val baseReq = AiTaskRequest.Rewrite(
            context = AiEditorContext(AppScene.CHAT, "", ""),
            clientRequestId = "rw-err",
            selectedText = "测试",
            action = RewriteAction.POLISH,
        )

        // 503 model_unconfigured -> ModelUnsupported
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"model_unconfigured","message":"No model configured"}"""),
        )
        val (_, _, err503Unconfigured) = awaitStream(backend, baseReq)
        assertTrue(
            "Expected ModelUnsupported, got $err503Unconfigured",
            err503Unconfigured is AiError.ModelUnsupported,
        )

        // Generic 503 (e.g. tunnel down) -> ServerError(503)
        server.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))
        val (_, _, err503Generic) = awaitStream(backend, baseReq)
        assertTrue(
            "Expected ServerError(503), got $err503Generic",
            err503Generic is AiError.ServerError && err503Generic.httpCode == 503,
        )

        // 429 rate_limited with Retry-After + retryAfterSeconds
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "15")
                .setBody("""{"code":"rate_limited","retryAfterSeconds":12}"""),
        )
        val (_, _, err429) = awaitStream(backend, baseReq)
        assertTrue("Expected RateLimited(12), got $err429", err429 is AiError.RateLimited && err429.retryAfterSec == 12)

        // 403 insufficient_scope -> Unauthorized
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("""{"error":"insufficient_scope","message":"Device lacks required scope 'ime:assist'"}"""),
        )
        val (_, _, err403) = awaitStream(backend, baseReq)
        assertTrue("Expected Unauthorized, got $err403", err403 is AiError.Unauthorized)

        // In-band v0.3 SSE error: model_unconfigured
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "error" to """{"event":"error","code":"model_unconfigured","message":"No model provider is configured yet."}""",
                    ),
                ),
        )
        val (_, _, errSseModel) = awaitStream(backend, baseReq)
        assertTrue("Expected ModelUnsupported, got $errSseModel", errSseModel is AiError.ModelUnsupported)

        // In-band v0.3 SSE error: timeout
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "error" to """{"event":"error","code":"timeout","message":"Upstream timed out"}""",
                    ),
                ),
        )
        val (_, _, errSseTimeout) = awaitStream(backend, baseReq)
        assertTrue(
            "Expected Timeout(upstream), got $errSseTimeout",
            errSseTimeout is AiError.Timeout && errSseTimeout.stage == "upstream",
        )

        // In-band v0.3 SSE error: provider_outage
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "error" to """{"event":"error","code":"provider_outage","message":"Provider returned 503"}""",
                    ),
                ),
        )
        val (_, _, errSseOutage) = awaitStream(backend, baseReq)
        assertTrue(
            "Expected ServerError(502), got $errSseOutage",
            errSseOutage is AiError.ServerError && errSseOutage.httpCode == 502,
        )

        // In-band v0.3 SSE error: budget_exceeded
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "error" to """{"event":"error","code":"budget_exceeded","message":"Monthly budget exceeded"}""",
                    ),
                ),
        )
        val (_, _, errSseBudget) = awaitStream(backend, baseReq)
        assertTrue("Expected QuotaExceeded, got $errSseBudget", errSseBudget is AiError.QuotaExceeded)
    }

    @Test
    fun healthCheckParsesV03HealthAndHandlesOkFalseOrLegacyModelUnconfigured() {
        val backend = SilanPairedBackend(authClient = authClient)

        // Silan v0.3 ImeHealthResponseSchema
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":true,"protocolVersion":"ime-m5","scopes":["ime:assist","ime:memory:write"],"authorityEpoch":2,"serverTimeMs":${nowMs.get()}}""",
                ),
        )
        val okRef = AtomicReference<Result<AiHealthStatus>>()
        val latch1 = CountDownLatch(1)
        backend.healthCheck {
            okRef.set(it)
            latch1.countDown()
        }
        assertTrue(latch1.await(5, TimeUnit.SECONDS))
        assertTrue("Expected success, got ${okRef.get()}", okRef.get().isSuccess)
        assertEquals("MacBook Pro", okRef.get().getOrNull()?.model)
        assertEquals(2L, prefs.authorityEpoch())

        // Silan v0.3 ok=false -> ServerError(503)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ok":false,"protocolVersion":"ime-m5","scopes":["ime:assist"],"authorityEpoch":2,"serverTimeMs":${nowMs.get()}}""",
                ),
        )
        val okFalseRef = AtomicReference<Result<AiHealthStatus>>()
        val latch2 = CountDownLatch(1)
        backend.healthCheck {
            okFalseRef.set(it)
            latch2.countDown()
        }
        assertTrue(latch2.await(5, TimeUnit.SECONDS))
        assertTrue(okFalseRef.get().exceptionOrNull() is AiError.ServerError)

        // Legacy modelConfigured=false -> ModelUnsupported
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"environmentId":"env_mac","environmentName":"Mac Studio","serverVersion":"1.3.0","modelConfigured":false,"memoryAvailable":true,"serverAsrAvailable":false,"grantedScopes":["ime:assist"]}""",
                ),
        )
        val failRef = AtomicReference<Result<AiHealthStatus>>()
        val latch3 = CountDownLatch(1)
        backend.healthCheck {
            failRef.set(it)
            latch3.countDown()
        }
        assertTrue(latch3.await(5, TimeUnit.SECONDS))
        assertTrue(failRef.get().exceptionOrNull() is AiError.ModelUnsupported)
    }

    @Test
    fun askSilanMultiTurnPacksHistoryIntoStrictFlatAssistPayload() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse(
                        "delta" to """{"event":"delta","text":"Are you free Thursday afternoon?"}""",
                        "done" to """{"event":"done","fullText":"Are you free Thursday afternoon?","citations":[]}""",
                    ),
                ),
        )
        val backend = SilanPairedBackend(authClient = authClient)
        val req = AiTaskRequest.AskSilan(
            context = AiEditorContext(AppScene.CHAT, "", ""),
            clientRequestId = "ask-mt-1",
            instruction = "改成英文",
            conversationHistory = listOf(
                AskChatTurn(AskChatRole.USER, "帮我约周四下午"),
                AskChatTurn(AskChatRole.ASSISTANT, "周四下午方便吗？"),
            ),
        )
        val (_, res, err) = awaitStream(backend, req)
        assertNull(err)
        assertEquals("Are you free Thursday afternoon?", res?.fullText)

        val recorded = server.takeRequest(1, TimeUnit.SECONDS)!!
        val json = AiJson.parseObjectOrNull(recorded.body.readUtf8())!!
        assertTrue("Only strict ImeAssistRequestSchema keys allowed: ${json.keys}", json.keys.all { it in ALLOWED_ASSIST_KEYS })
        assertEquals("ask_silan", json["task"])
        val inputText = json["inputText"] as String
        assertTrue(inputText.contains("用户：帮我约周四下午"))
        assertTrue(inputText.contains("Silan：周四下午方便吗？"))
        assertTrue(inputText.contains("改成英文"))
    }

    private companion object {
        val ALLOWED_ASSIST_KEYS: Set<String> = setOf(
            "task",
            "inputText",
            "selectedText",
            "appPackage",
            "locale",
            "spaceId",
            "maxOutputTokens",
        )
    }

    private class InMemorySecretStorage : SecretStorage {
        private val map = HashMap<String, String>()
        override fun getString(key: String): String? = synchronized(map) { map[key] }
        override fun putString(key: String, value: String) = synchronized(map) { map[key] = value }
        override fun remove(key: String) {
            synchronized(map) { map.remove(key) }
        }
    }

    private class InMemoryAesGcmCipher : SecretCipher {
        private val rng = SecureRandom()
        private var key: SecretKey = generate()

        private fun generate(): SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun encrypt(plaintext: ByteArray): ByteArray {
            val iv = ByteArray(SecretStore.GCM_IV_LENGTH_BYTES).also { rng.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            return iv + cipher.doFinal(plaintext)
        }

        override fun decrypt(ivAndCiphertext: ByteArray): ByteArray {
            val iv = ivAndCiphertext.copyOfRange(0, SecretStore.GCM_IV_LENGTH_BYTES)
            val body = ivAndCiphertext.copyOfRange(SecretStore.GCM_IV_LENGTH_BYTES, ivAndCiphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            return cipher.doFinal(body)
        }

        override fun resetKey() {
            key = generate()
        }
    }

    private class InMemoryPairingStore : PairingKeyValueStore {
        private val strings = HashMap<String, String>()
        private val longs = HashMap<String, Long>()
        private val booleans = HashMap<String, Boolean>()
        private val sets = HashMap<String, Set<String>>()

        override fun getString(key: String, default: String): String =
            synchronized(this) { strings[key] ?: default }

        override fun getLong(key: String, default: Long): Long =
            synchronized(this) { longs[key] ?: default }

        override fun getBoolean(key: String, default: Boolean): Boolean =
            synchronized(this) { booleans[key] ?: default }

        override fun getStringSet(key: String): Set<String> =
            synchronized(this) { sets[key]?.toSet() ?: emptySet() }

        override fun edit(block: PairingKeyValueEditor.() -> Unit) = synchronized(this) {
            val editor = object : PairingKeyValueEditor {
                override fun putString(key: String, value: String) {
                    strings[key] = value
                }

                override fun putLong(key: String, value: Long) {
                    longs[key] = value
                }

                override fun putBoolean(key: String, value: Boolean) {
                    booleans[key] = value
                }

                override fun putStringSet(key: String, values: Set<String>) {
                    sets[key] = values.toSet()
                }

                override fun remove(key: String) {
                    strings.remove(key)
                    longs.remove(key)
                    booleans.remove(key)
                    sets.remove(key)
                }
            }
            editor.block()
        }
    }
}
