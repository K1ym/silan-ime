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
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"tok_initial_1","issued_token_type":"urn:ietf:params:oauth:token-type:access_token","token_type":"DPoP","expires_in":3600,"scope":"ime:assist ime:memory:write"}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"environmentId":"env_mac_1","environmentName":"MacBook Pro","serverVersion":"1.2.0","modelConfigured":true,"memoryAvailable":true,"serverAsrAvailable":false,"grantedScopes":["ime:assist","ime:memory:write"]}""",
                ),
        )

        val target = SilanPairingTarget(
            serverBaseUrl = baseUrl(),
            oneTimeToken = "Q8RZ3NWD5KTC",
            label = "FallbackLabel",
        )
        val result = client.pair(target)
        assertTrue(result is SilanAuthResult.Success)
        val outcome = (result as SilanAuthResult.Success).value
        assertEquals("MacBook Pro", outcome.environmentName)
        assertEquals(setOf("ime:assist", "ime:memory:write"), outcome.grantedScopes)
        assertNotNull(outcome.health)
        assertTrue(outcome.health!!.modelConfigured)

        // Token stored in SecretStore; non-secret prefs updated; typing sync OFF by default.
        assertEquals("tok_initial_1", secretStore.readSilanAccessToken())
        val record = prefs.load()
        assertEquals(SilanPairingStatus.PAIRED, record.status)
        assertEquals("env_mac_1", record.environmentId)
        assertEquals("MacBook Pro", record.environmentName)
        assertFalse(record.typingDataSyncEnabled)
        assertTrue(record.includeAppNameInSync)

        // Inspect /oauth/token request.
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
        assertEquals(SilanAuthClient.TOKEN_EXCHANGE_GRANT_TYPE, form["grant_type"])
        assertEquals("Q8RZ3NWD5KTC", form["subject_token"])
        assertEquals(SilanAuthClient.BOOTSTRAP_TOKEN_TYPE, form["subject_token_type"])
        assertEquals(SilanAuthClient.ACCESS_TOKEN_TYPE, form["requested_token_type"])
        assertEquals("ime:assist ime:memory:write ime:voice:transcribe", form["scope"])
        assertEquals("Silan 输入法 · TestDevice", form["client_label"])
        assertEquals("tablet", form["client_device_type"])
        assertEquals("Android 16", form["client_os"])

        // Inspect /api/ime/health request.
        val healthReq = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("GET", healthReq.method)
        assertEquals("/api/ime/health", healthReq.path)
        assertEquals("DPoP tok_initial_1", healthReq.getHeader("Authorization"))
        val healthDpopPayload = decodeJwtPayload(healthReq.getHeader("DPoP")!!)
        assertEquals("GET", healthDpopPayload["htm"])
        assertEquals("${baseUrl()}/api/ime/health", healthDpopPayload["htu"])
        assertEquals(DpopSigner.computeAccessTokenHash("tok_initial_1"), healthDpopPayload["ath"])
    }

    @Test
    fun pairSucceedsEvenIfHealthEndpointReturns404() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"tok_no_health","issued_token_type":"urn:ietf:params:oauth:token-type:access_token","token_type":"DPoP","expires_in":3600,"scope":"ime:assist"}""",
                ),
        )
        server.enqueue(MockResponse().setResponseCode(404))

        val target = SilanPairingTarget(
            serverBaseUrl = baseUrl(),
            oneTimeToken = "PAIR_404_CODE",
            label = "My Desktop",
        )
        val result = client.pair(target)
        assertTrue(result is SilanAuthResult.Success)
        val outcome = (result as SilanAuthResult.Success).value
        assertEquals("My Desktop", outcome.environmentName)
        assertNull(outcome.health)
        assertEquals("tok_no_health", secretStore.readSilanAccessToken())
        assertTrue(prefs.isPaired())
    }

    @Test
    fun renewsProactivelyNearExpiryWithoutScopeParameter() {
        seedPairedSession(token = "tok_expiring", expiresAtMs = nowMs.get() + 60_000L) // < 5m skew
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"tok_renewed_2","issued_token_type":"urn:ietf:params:oauth:token-type:access_token","token_type":"DPoP","expires_in":3600,"scope":"ime:assist"}""",
                ),
        )

        val tokenRes = client.getValidAccessToken()
        assertTrue(tokenRes is SilanAuthResult.Success)
        assertEquals("tok_renewed_2", (tokenRes as SilanAuthResult.Success).value)
        assertEquals("tok_renewed_2", secretStore.readSilanAccessToken())
        assertEquals(nowMs.get() + 3_600_000L, prefs.tokenExpiresAtMs())

        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/oauth/token", req.path)
        val form = parseFormBody(req.body.readUtf8())
        assertEquals("tok_expiring", form["subject_token"])
        assertEquals(SilanAuthClient.ACCESS_TOKEN_TYPE, form["subject_token_type"])
        assertEquals(SilanAuthClient.ACCESS_TOKEN_TYPE, form["requested_token_type"])
        assertFalse("Renewal must omit scope", form.containsKey("scope"))
    }

    @Test
    fun singleFlightRenewalCoalescesConcurrentCallersIntoOneNetworkCall() {
        seedPairedSession(token = "tok_stale", expiresAtMs = nowMs.get() + 10_000L)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(120, TimeUnit.MILLISECONDS)
                .setBody(
                    """{"access_token":"tok_single_flight","issued_token_type":"urn:ietf:params:oauth:token-type:access_token","token_type":"DPoP","expires_in":3600,"scope":"ime:assist"}""",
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
            assertEquals("tok_single_flight", (res as SilanAuthResult.Success).value)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun retriesResourceRequestOnceAfter401AndSucceedsWithRenewedToken() {
        seedPairedSession(token = "tok_old_valid_clock", expiresAtMs = nowMs.get() + 3_000_000L)
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"code":"auth_invalid","reason":"invalid_credential"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"tok_after_401","issued_token_type":"urn:ietf:params:oauth:token-type:access_token","token_type":"DPoP","expires_in":3600,"scope":"ime:assist"}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"environmentId":"env_1","environmentName":"Studio","serverVersion":"1.2.0","modelConfigured":true,"memoryAvailable":true,"serverAsrAvailable":false,"grantedScopes":["ime:assist"]}""",
                ),
        )

        val healthRes = client.checkHealth()
        assertTrue(healthRes is SilanAuthResult.Success)
        assertEquals("Studio", (healthRes as SilanAuthResult.Success).value.environmentName)
        assertEquals("tok_after_401", secretStore.readSilanAccessToken())
        assertEquals(3, server.requestCount)

        val req1 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("DPoP tok_old_valid_clock", req1.getHeader("Authorization"))
        val req2 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/oauth/token", req2.path)
        val req3 = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("DPoP tok_after_401", req3.getHeader("Authorization"))
    }

    @Test
    fun clearsTokenAndMarksRevokedWhenRenewalReturns401() {
        seedPairedSession(token = "tok_revoked_1", expiresAtMs = nowMs.get() + 3_000_000L)
        // Resource returns 401 -> renewal also returns 401.
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"code":"auth_invalid","reason":"invalid_credential"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"code":"auth_invalid","reason":"invalid_credential"}"""),
        )

        val res = client.checkHealth()
        assertTrue(res is SilanAuthResult.Failure)
        assertTrue((res as SilanAuthResult.Failure).error is SilanAuthError.Revoked)
        assertNull(secretStore.readSilanAccessToken())
        assertFalse(secretStore.hasSilanAccessToken())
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
    fun disconnectCallsRemoteEndpointAndClearsLocalStateEvenOnFailure() {
        seedPairedSession(token = "tok_to_disconnect", expiresAtMs = nowMs.get() + 3_000_000L)
        assertTrue(dpopSigner.thumbprint().isNotEmpty())
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"revoked":true}"""))

        val outcome = client.disconnect()
        assertTrue(outcome.remoteRevoked)
        assertTrue(outcome.localCleared)
        assertFalse(secretStore.hasSilanAccessToken())
        assertFalse(dpopSigner.hasKey())
        assertEquals(SilanPairingStatus.UNPAIRED, prefs.status())

        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", req.method)
        assertEquals("/api/ime/disconnect", req.path)
        assertEquals("DPoP tok_to_disconnect", req.getHeader("Authorization"))

        // Even if server fails 500, disconnect still clears local state cleanly.
        seedPairedSession(token = "tok_offline_dc", expiresAtMs = nowMs.get() + 3_000_000L)
        server.enqueue(MockResponse().setResponseCode(500))
        val offlineOutcome = client.disconnect()
        assertFalse(offlineOutcome.remoteRevoked)
        assertTrue(offlineOutcome.localCleared)
        assertFalse(secretStore.hasSilanAccessToken())
        assertEquals(SilanPairingStatus.UNPAIRED, prefs.status())
    }

    @Test
    fun pairRejectsCleartextPublicHostWithoutNetworkCall() {
        val target = SilanPairingTarget(
            serverBaseUrl = "http://public.example.com:3773",
            oneTimeToken = "TOK_PUBLIC",
        )
        val res = client.pair(target)
        assertEquals(SilanAuthResult.Failure(SilanAuthError.CleartextBlocked), res)
        assertEquals(0, server.requestCount)
    }

    private fun seedPairedSession(token: String, expiresAtMs: Long) {
        assertTrue(secretStore.writeSilanAccessToken(token))
        prefs.savePairedSession(
            serverBaseUrl = baseUrl(),
            environmentId = "env_seed",
            environmentName = "Seed Env",
            grantedScopes = setOf("ime:assist", "ime:memory:write"),
            tokenExpiresAtMs = expiresAtMs,
        )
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
