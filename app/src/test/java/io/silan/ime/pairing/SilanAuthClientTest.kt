package io.silan.ime.pairing

import io.silan.ime.ai.AiJson
import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStorage
import io.silan.ime.ai.SecretStore
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SilanAuthClientTest {
    private lateinit var server: MockWebServer
    private lateinit var secretStore: SecretStore
    private lateinit var prefs: SilanPairingPrefs
    private lateinit var dpopSigner: DpopSigner
    private lateinit var nowMs: AtomicLong
    private lateinit var client: SilanAuthClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        secretStore = SecretStore(TestSecretStorage(), TestAesGcmCipher())
        prefs = SilanPairingPrefs(TestKeyValueStore())
        nowMs = AtomicLong(1_765_867_200_000L)
        dpopSigner = DpopSigner(
            keyProvider = JvmDpopKeyProvider(),
            clockEpochSeconds = { nowMs.get() / 1_000L },
        )
        client = SilanAuthClient(
            secretStore = secretStore,
            prefs = prefs,
            dpopSigner = dpopSigner,
            httpClient = SilanAuthClient.defaultHttpClient(),
            clientMetadata = SilanClientMetadata(
                label = "Silan 输入法 · TestDevice",
                deviceType = "tablet",
                os = "Android 16",
            ),
            clockMs = { nowMs.get() },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun v03TokenResponseJson(
        accessToken: String,
        refreshToken: String,
        deviceId: String = "imedev_test_001",
        compartmentId: String = "cmp_ime_$deviceId",
        scopes: List<String> = listOf("ime:assist", "ime:memory:write"),
        expiresInSec: Long = 3_600L,
        authorityEpoch: Long = 1L,
        jkt: String = dpopSigner.thumbprint(),
    ): String {
        val accessExp = nowMs.get() + expiresInSec * 1_000L
        val renewalExp = nowMs.get() + 30L * 24L * 3_600L * 1_000L
        val scopesJson = scopes.joinToString(",") { "\"$it\"" }
        return """{"tokenType":"DPoP","accessToken":"$accessToken","refreshToken":"$refreshToken","expiresInSec":$expiresInSec,"accessExpiresAtMs":$accessExp,"renewalExpiresAtMs":$renewalExp,"scope":"${scopes.joinToString(" ")}","scopes":[$scopesJson],"allowedSpaceIds":[],"deviceId":"$deviceId","compartmentId":"$compartmentId","authorityEpoch":$authorityEpoch,"jkt":"$jkt"}"""
    }

    private fun v03HealthResponseJson(
        ok: Boolean = true,
        protocolVersion: String = "ime-m5",
        scopes: List<String> = listOf("ime:assist", "ime:memory:write"),
        authorityEpoch: Long = 1L,
        serverTimeMs: Long = nowMs.get(),
    ): String {
        val scopesJson = scopes.joinToString(",") { "\"$it\"" }
        return """{"ok":$ok,"protocolVersion":"$protocolVersion","scopes":[$scopesJson],"authorityEpoch":$authorityEpoch,"serverTimeMs":$serverTimeMs}"""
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

    private fun decodeJwtPayload(jwt: String): Map<String, Any?> {
        val parts = jwt.split('.')
        assertEquals(3, parts.size)
        val json = String(DpopSigner.base64UrlDecode(parts[1]), StandardCharsets.UTF_8)
        return AiJson.parseObjectOrNull(json)!!
    }

    @Test
    fun pairExchangesOneTimeTokenProbesHealthAndLeavesTypingSyncOff() {
        val accessTok = "slime_at_initial_token_000000000000000000001"
        val refreshTok = "slime_rt_initial_refresh_0000000000000000001"
        val expectedJkt = dpopSigner.thumbprint()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    v03TokenResponseJson(
                        accessToken = accessTok,
                        refreshToken = refreshTok,
                        deviceId = "imedev_mac_1",
                        scopes = listOf("ime:assist", "ime:memory:write"),
                        authorityEpoch = 2L,
                        jkt = expectedJkt,
                    ),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    v03HealthResponseJson(
                        ok = true,
                        protocolVersion = "ime-m5",
                        scopes = listOf("ime:assist", "ime:memory:write"),
                        authorityEpoch = 2L,
                    ),
                ),
        )

        val target = SilanPairingTarget(
            serverBaseUrl = baseUrl(),
            oneTimeToken = "Q8RZ3NWD5KTC_PAIRING_TOKEN_01",
            label = "MacBook Pro",
        )
        val result = client.pair(target)
        assertTrue("Expected Success, got $result", result is SilanAuthResult.Success)
        val outcome = (result as SilanAuthResult.Success).value
        assertEquals("MacBook Pro", outcome.environmentName)
        assertEquals("imedev_mac_1", outcome.deviceId)
        assertEquals("cmp_ime_imedev_mac_1", outcome.compartmentId)
        assertEquals(2L, outcome.authorityEpoch)
        assertEquals(nowMs.get() + 30L * 24L * 3_600L * 1_000L, outcome.renewalExpiresAtMs)
        assertEquals(setOf("ime:assist", "ime:memory:write"), outcome.grantedScopes)
        assertNotNull(outcome.health)
        assertTrue(outcome.health!!.ok)
        assertEquals("ime-m5", outcome.health!!.protocolVersion)
        assertEquals(2L, outcome.health!!.authorityEpoch)
        assertEquals(nowMs.get(), outcome.health!!.serverTimeMs)
        assertTrue(outcome.health!!.modelConfigured)

        // Both accessToken and refreshToken stored in SecretStore; deviceId & metadata in prefs; typing sync OFF by default.
        assertEquals(accessTok, secretStore.readSilanAccessToken())
        assertEquals(refreshTok, secretStore.readSilanRefreshToken())
        val record = prefs.load()
        assertEquals(SilanPairingStatus.PAIRED, record.status)
        assertEquals("MacBook Pro", record.environmentName)
        assertEquals("imedev_mac_1", record.deviceId)
        assertEquals("cmp_ime_imedev_mac_1", record.compartmentId)
        assertEquals(2L, record.authorityEpoch)
        assertEquals(expectedJkt, record.jkt)
        assertFalse(record.typingDataSyncEnabled)
        assertTrue(record.includeAppNameInSync)

        // Inspect /oauth/token request against Silan v0.3 contract.
        val tokenReq = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", tokenReq.method)
        assertEquals("/oauth/token", tokenReq.path)
        val tokenDpop = tokenReq.getHeader("DPoP")
        assertNotNull(tokenDpop)
        val tokenDpopPayload = decodeJwtPayload(tokenDpop!!)
        assertEquals("POST", tokenDpopPayload["htm"])
        assertEquals("${baseUrl()}/oauth/token", tokenDpopPayload["htu"])
        assertNull(tokenDpopPayload["ath"])

        val form = parseFormBody(tokenReq.body.readUtf8())
        assertEquals(SilanAuthClient.PAIRING_TOKEN_GRANT_TYPE, form["grant_type"])
        assertEquals("urn:silan:params:oauth:grant-type:pairing-token", form["grant_type"])
        assertEquals("Q8RZ3NWD5KTC_PAIRING_TOKEN_01", form["pairing_token"])
        assertEquals("ime:assist ime:memory:write ime:voice:transcribe", form["scope"])
        assertEquals("Silan 输入法 · TestDevice", form["device_label"])
        assertFalse("Legacy subject_token must be removed", form.containsKey("subject_token"))
        assertFalse("Legacy subject_token_type must be removed", form.containsKey("subject_token_type"))
        assertFalse("Legacy requested_token_type must be removed", form.containsKey("requested_token_type"))
        assertFalse("Legacy client_label must be removed", form.containsKey("client_label"))

        // Inspect /api/ime/health request.
        val healthReq = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("GET", healthReq.method)
        assertEquals("/api/ime/health", healthReq.path)
        assertEquals("DPoP $accessTok", healthReq.getHeader("Authorization"))
        val healthDpopPayload = decodeJwtPayload(healthReq.getHeader("DPoP")!!)
        assertEquals("GET", healthDpopPayload["htm"])
        assertEquals("${baseUrl()}/api/ime/health", healthDpopPayload["htu"])
        assertEquals(DpopSigner.computeAccessTokenHash(accessTok), healthDpopPayload["ath"])
    }

    @Test
    fun pairSupportsGracefulSnakeCaseOAuthFallbackResponse() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"tok_snake_1","refresh_token":"rt_snake_1","token_type":"DPoP","expires_in":1800,"scope":"ime:assist"}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(v03HealthResponseJson(scopes = listOf("ime:assist"))),
        )

        val target = SilanPairingTarget(
            serverBaseUrl = baseUrl(),
            oneTimeToken = "PAIR_SNAKE_FALLBACK_01",
            label = "Snake Server",
        )
        val result = client.pair(target)
        assertTrue(result is SilanAuthResult.Success)
        assertEquals("tok_snake_1", secretStore.readSilanAccessToken())
        assertEquals("rt_snake_1", secretStore.readSilanRefreshToken())
        assertEquals(nowMs.get() + 1_800_000L, prefs.tokenExpiresAtMs())
        assertEquals(setOf("ime:assist"), prefs.grantedScopes())
    }

    @Test
    fun pairSucceedsEvenIfHealthEndpointReturns404() {
        val accessTok = "slime_at_no_health_0000000000000000000000001"
        val refreshTok = "slime_rt_no_health_0000000000000000000000001"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    v03TokenResponseJson(
                        accessToken = accessTok,
                        refreshToken = refreshTok,
                        deviceId = "imedev_404",
                        scopes = listOf("ime:assist"),
                    ),
                ),
        )
        server.enqueue(MockResponse().setResponseCode(404))

        val target = SilanPairingTarget(
            serverBaseUrl = baseUrl(),
            oneTimeToken = "PAIR_404_CODE_123456",
            label = "My Desktop",
        )
        val result = client.pair(target)
        assertTrue(result is SilanAuthResult.Success)
        val outcome = (result as SilanAuthResult.Success).value
        assertEquals("My Desktop", outcome.environmentName)
        assertEquals("imedev_404", outcome.deviceId)
        assertNull(outcome.health)
        assertEquals(accessTok, secretStore.readSilanAccessToken())
        assertEquals(refreshTok, secretStore.readSilanRefreshToken())
        assertTrue(prefs.isPaired())
    }

    @Test
    fun pairMaps403ScopeCeilingExceededToScopeNotGranted() {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("""{"error":"ime_scope_ceiling_exceeded","message":"Requested scopes exceed ceiling","rejectedScopes":["admin:all"]}"""),
        )
        val target = SilanPairingTarget(
            serverBaseUrl = baseUrl(),
            oneTimeToken = "PAIR_SCOPE_403_12345",
        )
        val res = client.pair(target)
        assertEquals(SilanAuthResult.Failure(SilanAuthError.ScopeNotGranted), res)
    }

    @Test
    fun renewsProactivelyNearExpiryUsingRefreshTokenAndRotatesRefreshToken() {
        val oldAccess = "slime_at_expiring_00000000000000000000000001"
        val oldRefresh = "slime_rt_expiring_00000000000000000000000001"
        val nextAccess = "slime_at_renewed_000000000000000000000000002"
        val nextRefresh = "slime_rt_renewed_000000000000000000000000002"
        seedPairedSession(
            token = oldAccess,
            refreshToken = oldRefresh,
            expiresAtMs = nowMs.get() + 60_000L, // < 5m skew
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    v03TokenResponseJson(
                        accessToken = nextAccess,
                        refreshToken = nextRefresh,
                        deviceId = "imedev_seed",
                        scopes = listOf("ime:assist"),
                        authorityEpoch = 1L,
                    ),
                ),
        )

        val tokenRes = client.getValidAccessToken()
        assertTrue(tokenRes is SilanAuthResult.Success)
        assertEquals(nextAccess, (tokenRes as SilanAuthResult.Success).value)
        assertEquals(nextAccess, secretStore.readSilanAccessToken())
        assertEquals(nextRefresh, secretStore.readSilanRefreshToken())
        assertEquals(nowMs.get() + 3_600_000L, prefs.tokenExpiresAtMs())
        assertEquals(nowMs.get() + 30L * 24L * 3_600L * 1_000L, prefs.renewalExpiresAtMs())

        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", req.method)
        assertEquals("/oauth/token", req.path)
        val dpopPayload = decodeJwtPayload(req.getHeader("DPoP")!!)
        assertEquals("POST", dpopPayload["htm"])
        assertEquals("${baseUrl()}/oauth/token", dpopPayload["htu"])
        assertNull("Token renewal must not carry ath claim", dpopPayload["ath"])

        val form = parseFormBody(req.body.readUtf8())
        assertEquals(SilanAuthClient.REFRESH_TOKEN_GRANT_TYPE, form["grant_type"])
        assertEquals("refresh_token", form["grant_type"])
        assertEquals(oldRefresh, form["refresh_token"])
        assertFalse("Renewal must omit scope", form.containsKey("scope"))
        assertFalse("Renewal must omit legacy subject_token", form.containsKey("subject_token"))
    }

    @Test
    fun singleFlightRenewalCoalescesConcurrentCallersIntoOneNetworkCall() {
        val nextAccess = "slime_at_single_flight_000000000000000000001"
        val nextRefresh = "slime_rt_single_flight_000000000000000000001"
        seedPairedSession(
            token = "slime_at_stale_00000000000000000000000000001",
            refreshToken = "slime_rt_stale_00000000000000000000000000001",
            expiresAtMs = nowMs.get() + 10_000L,
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(120, TimeUnit.MILLISECONDS)
                .setBody(
                    v03TokenResponseJson(
                        accessToken = nextAccess,
                        refreshToken = nextRefresh,
                        deviceId = "imedev_seed",
                        scopes = listOf("ime:assist"),
                    ),
                ),
        )

        val workers = 8
        val pool = Executors.newFixedThreadPool(workers)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(workers)
        val results = arrayOfNulls<SilanAuthResult<String>>(workers)
        try {
            for (i in 0 until workers) {
                pool.submit {
                    startGate.await(5, TimeUnit.SECONDS)
                    results[i] = client.getValidAccessToken()
                    doneGate.countDown()
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        for (i in 0 until workers) {
            val res = results[i]
            assertTrue("Worker $i should succeed, got $res", res is SilanAuthResult.Success)
            assertEquals(nextAccess, (res as SilanAuthResult.Success).value)
        }
        assertEquals(1, server.requestCount)
        assertEquals(nextRefresh, secretStore.readSilanRefreshToken())
    }

    @Test
    fun retriesResourceRequestOnceAfter401AndSucceedsWithRenewedToken() {
        val oldAccess = "slime_at_old_valid_clock_0000000000000000001"
        val oldRefresh = "slime_rt_old_valid_clock_0000000000000000001"
        val nextAccess = "slime_at_after_401_0000000000000000000000002"
        val nextRefresh = "slime_rt_after_401_0000000000000000000000002"
        seedPairedSession(
            token = oldAccess,
            refreshToken = oldRefresh,
            expiresAtMs = nowMs.get() + 3_000_000L,
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"access_token_expired","message":"DPoP access token has expired"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    v03TokenResponseJson(
                        accessToken = nextAccess,
                        refreshToken = nextRefresh,
                        deviceId = "imedev_seed",
                        scopes = listOf("ime:assist"),
                        authorityEpoch = 3L,
                    ),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    v03HealthResponseJson(
                        ok = true,
                        protocolVersion = "ime-m5",
                        scopes = listOf("ime:assist"),
                        authorityEpoch = 3L,
                    ),
                ),
        )

        val healthRes = client.checkHealth()
        assertTrue("Expected health success, got $healthRes", healthRes is SilanAuthResult.Success)
        val health = (healthRes as SilanAuthResult.Success).value
        assertTrue(health.ok)
        assertEquals("ime-m5", health.protocolVersion)
        assertEquals(3L, health.authorityEpoch)
        assertEquals(3L, prefs.authorityEpoch())
        assertEquals(nextAccess, secretStore.readSilanAccessToken())
        assertEquals(nextRefresh, secretStore.readSilanRefreshToken())
        assertEquals(3, server.requestCount)

        val req1 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("DPoP $oldAccess", req1.getHeader("Authorization"))
        val req2 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/oauth/token", req2.path)
        val renewForm = parseFormBody(req2.body.readUtf8())
        assertEquals("refresh_token", renewForm["grant_type"])
        assertEquals(oldRefresh, renewForm["refresh_token"])
        val req3 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("DPoP $nextAccess", req3.getHeader("Authorization"))
    }

    @Test
    fun clearsTokensAndMarksRevokedWhenRenewalReturns401IncludingClockSkew() {
        seedPairedSession(
            token = "slime_at_revoked_000000000000000000000000001",
            refreshToken = "slime_rt_revoked_000000000000000000000000001",
            expiresAtMs = nowMs.get() + 3_000_000L,
        )
        // Resource returns 401 -> renewal returns 401 with Silan v0.3 clock-skew error code.
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"dpop_iat_out_of_window","message":"DPoP proof iat timestamp is outside allowed clock skew window"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"dpop_iat_out_of_window","message":"DPoP proof iat timestamp is outside allowed clock skew window"}"""),
        )

        val res = client.checkHealth()
        assertTrue(res is SilanAuthResult.Failure)
        val err = (res as SilanAuthResult.Failure).error
        assertTrue(err is SilanAuthError.Revoked)
        assertEquals("dpop_iat_out_of_window", (err as SilanAuthError.Revoked).dpopFailureReason)
        assertTrue(err.userMessage.contains("系统时间"))
        assertNull(secretStore.readSilanAccessToken())
        assertNull(secretStore.readSilanRefreshToken())
        assertFalse(secretStore.hasSilanAccessToken())
        assertFalse(secretStore.hasSilanRefreshToken())
        assertEquals(SilanPairingStatus.REVOKED, prefs.status())
        assertFalse(prefs.isTypingDataSyncEnabled())

        // Subsequent calls fail locally without hammering the server.
        val countBefore = server.requestCount
        val secondRes = client.checkHealth()
        assertTrue(secondRes is SilanAuthResult.Failure)
        assertTrue((secondRes as SilanAuthResult.Failure).error is SilanAuthError.Revoked)
        assertEquals(countBefore, server.requestCount)
    }

    @Test
    fun marksRevokedWithoutNetworkCallWhenRefreshTokenMissingOnRenewal() {
        seedPairedSession(
            token = "slime_at_only_000000000000000000000000000001",
            refreshToken = null,
            expiresAtMs = nowMs.get() + 10_000L, // triggers renewal
        )

        val res = client.getValidAccessToken()
        assertTrue(res is SilanAuthResult.Failure)
        assertTrue((res as SilanAuthResult.Failure).error is SilanAuthError.Revoked)
        assertEquals(0, server.requestCount)
        assertNull(secretStore.readSilanAccessToken())
        assertEquals(SilanPairingStatus.REVOKED, prefs.status())
    }

    @Test
    fun healthCheckRejectsInvalidProtocolVersionOrOkFalse() {
        seedPairedSession(
            token = "slime_at_health_check_0000000000000000000001",
            refreshToken = "slime_rt_health_check_0000000000000000000001",
            expiresAtMs = nowMs.get() + 3_000_000L,
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(v03HealthResponseJson(ok = false)),
        )
        val okFalseRes = client.checkHealth()
        assertTrue(okFalseRes is SilanAuthResult.Failure && okFalseRes.error is SilanAuthError.Protocol)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(v03HealthResponseJson(protocolVersion = "ime-m4")),
        )
        val wrongProtoRes = client.checkHealth()
        assertTrue(wrongProtoRes is SilanAuthResult.Failure && wrongProtoRes.error is SilanAuthError.Protocol)
    }

    @Test
    fun disconnectSendsStrictDeviceIdAndShredCompartmentAndClearsAllLocalState() {
        val tok1 = "slime_at_disconnect_000000000000000000000001"
        seedPairedSession(
            token = tok1,
            refreshToken = "slime_rt_disconnect_000000000000000000000001",
            expiresAtMs = nowMs.get() + 3_000_000L,
            deviceId = "imedev_dc_1",
        )
        assertTrue(dpopSigner.thumbprint().isNotEmpty())
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"disconnected":true,"revokedEpoch":2,"shredded":false}"""),
        )

        val outcome = client.disconnect()
        assertTrue(outcome.remoteRevoked)
        assertTrue(outcome.localCleared)
        assertEquals(2L, outcome.revokedEpoch)
        assertFalse(outcome.shredded)
        assertFalse(secretStore.hasSilanAccessToken())
        assertFalse(secretStore.hasSilanRefreshToken())
        assertFalse(dpopSigner.hasKey())
        assertEquals(SilanPairingStatus.UNPAIRED, prefs.status())
        assertEquals("", prefs.deviceId())

        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", req.method)
        assertEquals("/api/ime/disconnect", req.path)
        assertEquals("DPoP $tok1", req.getHeader("Authorization"))
        val reqBody = AiJson.parseObjectOrNull(req.body.readUtf8())!!
        assertEquals(setOf("deviceId", "shredCompartment"), reqBody.keys)
        assertEquals("imedev_dc_1", reqBody["deviceId"])
        assertEquals(false, reqBody["shredCompartment"])

        // Explicit shredCompartment = true
        val tok2 = "slime_at_disconnect_shred_000000000000000002"
        seedPairedSession(
            token = tok2,
            refreshToken = "slime_rt_disconnect_shred_000000000000000002",
            expiresAtMs = nowMs.get() + 3_000_000L,
            deviceId = "imedev_dc_2",
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"disconnected":true,"revokedEpoch":5,"shredded":true}"""),
        )
        val shredOutcome = client.disconnect(shredCompartment = true)
        assertTrue(shredOutcome.remoteRevoked)
        assertTrue(shredOutcome.localCleared)
        assertEquals(5L, shredOutcome.revokedEpoch)
        assertTrue(shredOutcome.shredded)

        val shredReq = server.takeRequest(1, TimeUnit.SECONDS)!!
        val shredBody = AiJson.parseObjectOrNull(shredReq.body.readUtf8())!!
        assertEquals(setOf("deviceId", "shredCompartment"), shredBody.keys)
        assertEquals("imedev_dc_2", shredBody["deviceId"])
        assertEquals(true, shredBody["shredCompartment"])

        // Even if server fails 500, disconnect still clears local state cleanly.
        seedPairedSession(
            token = "slime_at_offline_dc_000000000000000000000003",
            refreshToken = "slime_rt_offline_dc_000000000000000000000003",
            expiresAtMs = nowMs.get() + 3_000_000L,
            deviceId = "imedev_dc_3",
        )
        server.enqueue(MockResponse().setResponseCode(500))
        val offlineOutcome = client.disconnect()
        assertFalse(offlineOutcome.remoteRevoked)
        assertTrue(offlineOutcome.localCleared)
        assertFalse(secretStore.hasSilanAccessToken())
        assertFalse(secretStore.hasSilanRefreshToken())
        assertEquals(SilanPairingStatus.UNPAIRED, prefs.status())

        // Missing deviceId skips invalid remote POST (avoiding 400) while still clearing local state.
        val countBeforeMissingDeviceId = server.requestCount
        seedPairedSession(
            token = "slime_at_no_devid_00000000000000000000000004",
            refreshToken = "slime_rt_no_devid_00000000000000000000000004",
            expiresAtMs = nowMs.get() + 3_000_000L,
            deviceId = "",
        )
        val missingDevOutcome = client.disconnect()
        assertFalse(missingDevOutcome.remoteRevoked)
        assertTrue(missingDevOutcome.localCleared)
        assertEquals(countBeforeMissingDeviceId, server.requestCount)
        assertFalse(secretStore.hasSilanAccessToken())
        assertFalse(secretStore.hasSilanRefreshToken())
    }

    @Test
    fun pairRejectsCleartextPublicHostWithoutNetworkCall() {
        val target = SilanPairingTarget(
            serverBaseUrl = "http://public.example.com:3773",
            oneTimeToken = "TOK_PUBLIC_1234567890",
        )
        val res = client.pair(target)
        assertEquals(SilanAuthResult.Failure(SilanAuthError.CleartextBlocked), res)
        assertEquals(0, server.requestCount)
    }

    private fun seedPairedSession(
        token: String,
        refreshToken: String? = "slime_rt_seed_000000000000000000000000000001",
        expiresAtMs: Long,
        deviceId: String = "imedev_seed",
    ) {
        assertTrue(secretStore.writeSilanAccessToken(token))
        if (refreshToken != null) {
            assertTrue(secretStore.writeSilanRefreshToken(refreshToken))
        } else {
            secretStore.clearSilanRefreshToken()
        }
        prefs.savePairedSession(
            serverBaseUrl = baseUrl(),
            environmentId = "env_seed",
            environmentName = "Seed Env",
            grantedScopes = setOf("ime:assist", "ime:memory:write"),
            tokenExpiresAtMs = expiresAtMs,
            deviceId = deviceId,
            compartmentId = if (deviceId.isNotEmpty()) "cmp_ime_$deviceId" else "",
            authorityEpoch = 1L,
            renewalExpiresAtMs = nowMs.get() + 30L * 24L * 3_600L * 1_000L,
            jkt = dpopSigner.thumbprint(),
        )
    }

    @Test
    fun disconnectRefreshesExpiredAccessTokenBeforeRevokingRemote() {
        seedPairedSession(
            token = "expired_access_tok",
            refreshToken = "valid_30d_refresh_tok",
            expiresAtMs = nowMs.get() - 60_000L,
            deviceId = "imedev_exp_disc",
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                v03TokenResponseJson(
                    accessToken = "fresh_access_tok",
                    refreshToken = "rotated_refresh_tok",
                    deviceId = "imedev_exp_disc",
                ),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"disconnected":true,"revokedEpoch":2,"shredded":true}""",
            ),
        )

        val outcome = client.disconnect(shredCompartment = true)
        assertTrue(outcome.remoteRevoked)
        assertTrue(outcome.localCleared)
        assertTrue(outcome.shredded)
        assertEquals(2L, outcome.revokedEpoch)
        assertFalse(prefs.isPaired())
        assertFalse(secretStore.hasSilanAccessToken())
        assertFalse(secretStore.hasSilanRefreshToken())

        val refreshReq = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/oauth/token", refreshReq.path)
        assertTrue(refreshReq.body.readUtf8().contains("grant_type=refresh_token"))

        val discReq = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/api/ime/disconnect", discReq.path)
        assertEquals("DPoP fresh_access_tok", discReq.getHeader("Authorization"))
        val discObj = AiJson.parseObjectOrNull(discReq.body.readUtf8())!!
        assertEquals("imedev_exp_disc", discObj["deviceId"])
        assertEquals(true, discObj["shredCompartment"])
    }

    @Test
    fun pairPersistsAllowedSpaceIdsAndAutoSelectsSingleSpace() {
        val accessExp = nowMs.get() + 3_600_000L
        val renewalExp = nowMs.get() + 30L * 24L * 3_600L * 1_000L
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"tokenType":"DPoP","accessToken":"tok_sp","refreshToken":"ref_sp","expiresInSec":3600,"accessExpiresAtMs":$accessExp,"renewalExpiresAtMs":$renewalExp,"scope":"ime:assist ime:memory:write","scopes":["ime:assist","ime:memory:write"],"allowedSpaceIds":["space_work_01"],"deviceId":"imedev_sp","compartmentId":"cmp_sp","authorityEpoch":1,"jkt":"${dpopSigner.thumbprint()}"}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(v03HealthResponseJson()))

        val res = client.pair(
            SilanPairingTarget(
                serverBaseUrl = baseUrl(),
                oneTimeToken = "pair_token_space_1234567890",
                label = "Mac",
            ),
        )
        assertTrue(res is SilanAuthResult.Success)
        val record = prefs.load()
        assertEquals(setOf("space_work_01"), record.allowedSpaceIds)
        assertEquals("space_work_01", record.selectedSpaceId)
        assertEquals("space_work_01", client.selectedSpaceId())
    }

    @Test
    fun pairSupportsOmittingOrOverridingDeviceLabelAndMapsClockSkew401() {
        val accessTok = "slime_at_label_override_0000000000000000001"
        val refreshTok = "slime_rt_label_override_0000000000000000001"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                v03TokenResponseJson(accessToken = accessTok, refreshToken = refreshTok),
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(v03HealthResponseJson()))

        val target = SilanPairingTarget(
            serverBaseUrl = baseUrl(),
            oneTimeToken = "PAIR_OMIT_LABEL_1234567890",
        )
        // Passing empty deviceLabelOverride omits device_label so server-side grant.device_label wins.
        val omitRes = client.pair(target, deviceLabelOverride = "")
        assertTrue("Expected Success, got $omitRes", omitRes is SilanAuthResult.Success)
        val omitReq = server.takeRequest(1, TimeUnit.SECONDS)!!
        val omitForm = parseFormBody(omitReq.body.readUtf8())
        assertFalse("device_label must be omitted when override is empty", omitForm.containsKey("device_label"))
        server.takeRequest(1, TimeUnit.SECONDS) // drain /api/ime/health

        // Passing explicit deviceLabelOverride sends the exact label.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                v03TokenResponseJson(accessToken = accessTok, refreshToken = refreshTok),
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(v03HealthResponseJson()))
        val customRes = client.pair(target, deviceLabelOverride = "Lenovo Pad TB324ZC")
        assertTrue(customRes is SilanAuthResult.Success)
        val customReq = server.takeRequest(1, TimeUnit.SECONDS)!!
        val customForm = parseFormBody(customReq.body.readUtf8())
        assertEquals("Lenovo Pad TB324ZC", customForm["device_label"])
        server.takeRequest(1, TimeUnit.SECONDS) // drain /api/ime/health

        // HTTP 401 with dpop_iat_out_of_window during pair maps to clock-skew Revoked error.
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"dpop_iat_out_of_window","message":"Clock skew exceeded"}"""),
        )
        val skewRes = client.pair(target)
        assertTrue(skewRes is SilanAuthResult.Failure)
        val skewErr = (skewRes as SilanAuthResult.Failure).error
        assertTrue(skewErr is SilanAuthError.Revoked)
        assertEquals("dpop_iat_out_of_window", (skewErr as SilanAuthError.Revoked).dpopFailureReason)
        assertTrue(skewErr.userMessage.contains("系统时间"))
    }

    private class TestSecretStorage : SecretStorage {
        private val map = HashMap<String, String>()
        override fun getString(key: String): String? = synchronized(map) { map[key] }
        override fun putString(key: String, value: String) = synchronized(map) { map[key] = value }
        override fun remove(key: String) {
            synchronized(map) { map.remove(key) }
        }
    }

    private class TestAesGcmCipher : SecretCipher {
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

    private class TestKeyValueStore : PairingKeyValueStore {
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
