package io.silan.ime.data

import io.silan.ime.ai.AiJson
import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStorage
import io.silan.ime.ai.SecretStore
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class TypingDataUploaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var secretStore: SecretStore
    private lateinit var pairingPrefs: SilanPairingPrefs
    private lateinit var typingPrefs: TypingDataPrefs
    private lateinit var buffer: EncryptedTypingBuffer
    private lateinit var authClient: SilanAuthClient
    private lateinit var uploader: TypingDataUploader
    private lateinit var nowMs: AtomicLong
    private lateinit var onWifi: AtomicBoolean

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        nowMs = AtomicLong(1_765_867_200_000L)
        onWifi = AtomicBoolean(true)

        val cipher = TestAesGcmCipher()
        secretStore = SecretStore(TestSecretStorage(), cipher)
        pairingPrefs = SilanPairingPrefs(TestPairingStore())
        typingPrefs = TypingDataPrefs(
            pairingPrefs = pairingPrefs,
            store = TestTypingStore(),
            clockMs = { nowMs.get() },
        )
        buffer = EncryptedTypingBuffer(
            file = File(tempFolder.root, EncryptedTypingBuffer.BUFFER_FILE_NAME),
            cipher = cipher,
            isWriteAllowed = { typingPrefs.isCaptureActive() },
            clockMs = { nowMs.get() },
        )
        val dpopSigner = DpopSigner(
            keyProvider = JvmDpopKeyProvider(),
            clockEpochSeconds = { nowMs.get() / 1_000L },
        )
        authClient = SilanAuthClient(
            secretStore = secretStore,
            prefs = pairingPrefs,
            dpopSigner = dpopSigner,
            httpClient = SilanAuthClient.defaultHttpClient(),
            clientMetadata = SilanClientMetadata("Silan 输入法 · Test", "mobile", "Android 16"),
            clockMs = { nowMs.get() },
        )
        uploader = TypingDataUploader(
            authClient = authClient,
            prefs = typingPrefs,
            buffer = buffer,
            isOnWifi = { onWifi.get() },
            clockMs = { nowMs.get() },
        )

        pairAndEnableSync()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun pairAndEnableSync(
        scopes: Set<String> = setOf(
            SilanAuthClient.SCOPE_IME_ASSIST,
            SilanAuthClient.SCOPE_IME_MEMORY_WRITE,
        ),
        tokenTtlMs: Long = 3_600_000L,
    ) {
        val baseUrl = server.url("/").toString().trimEnd('/')
        secretStore.writeSilanAccessToken("dpop_tok_valid")
        pairingPrefs.savePairedSession(
            serverBaseUrl = baseUrl,
            environmentId = "env_test",
            environmentName = "MacBook Pro",
            grantedScopes = scopes,
            tokenExpiresAtMs = nowMs.get() + tokenTtlMs,
        )
        pairingPrefs.setTypingDataSyncEnabled(true)
    }

    private fun sampleEvent(
        id: String,
        text: String = "测试上传的打字内容",
        occurredAtMs: Long = nowMs.get(),
    ): TypingEventRecord = TypingEventRecord(
        clientEventId = id,
        kind = TypingEventKind.COMMITTED_TEXT,
        scene = "chat",
        appLabel = "微信",
        text = text,
        meta = emptyMap(),
        occurredAtMs = occurredAtMs,
        localPackageName = "com.tencent.mm",
    )

    private fun gunzipUtf8(bytes: ByteArray): String =
        GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(StandardCharsets.UTF_8) }

    @Test
    fun syncNowSendsGzippedDpopBatchAndAtomicallyRemovesAcceptedAndDeduplicatedIds() {
        buffer.append(sampleEvent("id-1", text = "周四下午三点开会"))
        buffer.append(sampleEvent("id-2", text = "好的我提前十分钟到"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"acceptedIds":["id-1"],"deduplicatedIds":["id-2"],"rejectedIds":[]}"""),
        )

        val result = uploader.syncNow()
        assertTrue(result is TypingUploadResult.Uploaded)
        val uploaded = result as TypingUploadResult.Uploaded
        assertEquals(1, uploaded.acceptedCount)
        assertEquals(1, uploaded.deduplicatedCount)
        assertEquals(0, uploaded.remainingCount)
        assertEquals(0, buffer.stats().count)
        assertEquals(nowMs.get(), typingPrefs.lastSyncedAtMs())

        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", req.method)
        assertEquals("/api/ime/events", req.path)
        assertEquals("DPoP dpop_tok_valid", req.getHeader("Authorization"))
        assertNotNull(req.getHeader("DPoP"))
        assertEquals("gzip", req.getHeader("Content-Encoding"))

        val bodyJson = gunzipUtf8(req.body.readByteArray())
        val parsed = AiJson.parseObjectOrNull(bodyJson)!!
        val events = parsed["events"] as List<*>
        assertEquals(2, events.size)
        val first = events[0] as Map<*, *>
        assertEquals("id-1", first["clientEventId"])
        assertEquals("committed_text", first["kind"])
        assertEquals("chat", first["scene"])
        assertEquals("微信", first["appLabel"])
        assertEquals("周四下午三点开会", first["text"])
        assertNotNull(first["occurredAt"])
        assertFalse("Wire payload must never include localPackageName", first.containsKey("localPackageName"))
    }

    @Test
    fun autoTriggersAt20EventsAndOnFinishInputByCountOrAge() {
        // Below 5 and fresh: finish-input does not upload.
        for (i in 1..4) buffer.append(sampleEvent("a-$i"))
        assertTrue(uploader.maybeUploadAfterAppend() is TypingUploadResult.SkippedNotReady)
        assertTrue(uploader.maybeUploadOnInputFinished() is TypingUploadResult.SkippedNotReady)
        assertEquals(0, server.requestCount)

        // Advance 15 minutes -> finish-input triggers upload!
        nowMs.addAndGet(TypingDataUploader.FINISH_INPUT_MIN_AGE_MS)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"acceptedIds":["a-1","a-2","a-3","a-4"],"deduplicatedIds":[]}"""),
        )
        val ageRes = uploader.maybeUploadOnInputFinished()
        assertTrue(ageRes is TypingUploadResult.Uploaded)
        assertEquals(0, buffer.stats().count)

        // Queue 20 events -> maybeUploadAfterAppend triggers automatically!
        val ids = (1..20).map { "b-$it" }
        for (id in ids) buffer.append(sampleEvent(id))
        val acceptedJson = ids.joinToString(",") { "\"$it\"" }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"acceptedIds":[$acceptedJson],"deduplicatedIds":[]}"""),
        )
        val batchRes = uploader.maybeUploadAfterAppend()
        assertTrue(batchRes is TypingUploadResult.Uploaded)
        assertEquals(0, buffer.stats().count)
    }

    @Test
    fun wifiOnlyBlocksCellularWithoutStartingBackoff() {
        typingPrefs.setWifiOnly(true)
        onWifi.set(false)
        for (i in 1..5) buffer.append(sampleEvent("w-$i"))

        val skipped = uploader.maybeUploadOnInputFinished()
        assertTrue(skipped is TypingUploadResult.SkippedWifiOnly)
        assertEquals(0, server.requestCount)
        assertEquals(0L, uploader.currentBackoffUntilMs())
        assertEquals(5, buffer.stats().count)

        // Once back on Wi-Fi, uploads cleanly.
        onWifi.set(true)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"acceptedIds":["w-1","w-2","w-3","w-4","w-5"],"deduplicatedIds":[]}"""),
        )
        assertTrue(uploader.maybeUploadOnInputFinished() is TypingUploadResult.Uploaded)
    }

    @Test
    fun exponentialBackoffProgresses1m5m15m60mAndResetsOnSuccess() {
        pairAndEnableSync(tokenTtlMs = 24L * 3_600_000L)
        for (i in 1..5) buffer.append(sampleEvent("f-$i"))
        val expectedDelays = listOf(60_000L, 300_000L, 900_000L, 3_600_000L, 3_600_000L)

        for (expectedDelay in expectedDelays) {
            server.enqueue(MockResponse().setResponseCode(503))
            val res = uploader.maybeUploadOnInputFinished()
            assertTrue(res is TypingUploadResult.Failed)
            val failed = res as TypingUploadResult.Failed
            assertEquals(nowMs.get() + expectedDelay, failed.backoffUntilMs)

            // During backoff window, automatic upload is skipped without hitting network.
            val beforeRequests = server.requestCount
            assertTrue(uploader.maybeUploadOnInputFinished() is TypingUploadResult.SkippedBackoff)
            assertEquals(beforeRequests, server.requestCount)

            nowMs.addAndGet(expectedDelay)
        }

        // Recovery clears backoff and deletes acked events.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"acceptedIds":["f-1","f-2","f-3","f-4","f-5"],"deduplicatedIds":[]}"""),
        )
        assertTrue(uploader.maybeUploadOnInputFinished() is TypingUploadResult.Uploaded)
        assertEquals(0L, uploader.currentBackoffUntilMs())
        assertEquals(0, buffer.stats().count)
    }

    @Test
    fun remoteDeleteSendsDpopDeleteWithRangeAndChecksScopeAndRevocation() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"deletedCount":17,"range":"24h"}"""),
        )
        val res24h = uploader.deleteRemoteRecords(RemoteDeleteRange.LAST_24H)
        assertTrue(res24h is TypingRemoteDeleteResult.Deleted)
        assertEquals(17, (res24h as TypingRemoteDeleteResult.Deleted).deletedCount)

        val req24h = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("DELETE", req24h.method)
        assertEquals("/api/ime/events?range=24h", req24h.path)
        assertEquals("DPoP dpop_tok_valid", req24h.getHeader("Authorization"))
        val dpopPayload = decodeJwtPayload(req24h.getHeader("DPoP")!!)
        assertEquals("DELETE", dpopPayload["htm"])
        // RFC 9449: htu excludes query string.
        assertEquals("${server.url("/").toString().trimEnd('/')}/api/ime/events", dpopPayload["htu"])

        // Delete all returns 204 No Content cleanly.
        server.enqueue(MockResponse().setResponseCode(204))
        val resAll = uploader.deleteRemoteRecords(RemoteDeleteRange.ALL)
        assertTrue(resAll is TypingRemoteDeleteResult.Deleted)
        val reqAll = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/api/ime/events?range=all", reqAll.path)

        // Missing ime:memory:write scope refuses without sending HTTP request.
        pairAndEnableSync(scopes = setOf(SilanAuthClient.SCOPE_IME_ASSIST))
        val before = server.requestCount
        assertTrue(uploader.deleteRemoteRecords(RemoteDeleteRange.ALL) is TypingRemoteDeleteResult.MissingScope)
        assertEquals(before, server.requestCount)
    }

    @Test
    fun upload401RevocationPreservesLocalBufferAndMarksRevoked() {
        buffer.append(sampleEvent("keep-1"))
        // Initial POST returns 401 -> token renewal also returns 401 -> revoked.
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"auth_invalid"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"auth_invalid"}"""))

        val res = uploader.syncNow()
        assertTrue(res is TypingUploadResult.Revoked)
        assertEquals(SilanPairingStatus.REVOKED, pairingPrefs.status())
        assertFalse(pairingPrefs.isTypingDataSyncEnabled())
        // Local buffer is preserved so user can choose re-pair & resume or clear in settings.
        assertEquals(1, buffer.stats().count)
    }

    private fun decodeJwtPayload(jwt: String): Map<String, Any?> {
        val parts = jwt.split('.')
        val json = String(DpopSigner.base64UrlDecode(parts[1]), StandardCharsets.UTF_8)
        return AiJson.parseObjectOrNull(json)!!
    }

    private class TestSecretStorage : SecretStorage {
        private val map = HashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class TestAesGcmCipher : SecretCipher {
        private val rng = SecureRandom()
        private var key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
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
            key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }

    private class TestPairingStore : PairingKeyValueStore {
        private val s = HashMap<String, String>()
        private val l = HashMap<String, Long>()
        private val b = HashMap<String, Boolean>()
        private val set = HashMap<String, Set<String>>()
        override fun getString(key: String, default: String): String = s[key] ?: default
        override fun getLong(key: String, default: Long): Long = l[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = b[key] ?: default
        override fun getStringSet(key: String): Set<String> = set[key]?.toSet() ?: emptySet()
        override fun edit(block: PairingKeyValueEditor.() -> Unit) {
            object : PairingKeyValueEditor {
                override fun putString(key: String, value: String) { s[key] = value }
                override fun putLong(key: String, value: Long) { l[key] = value }
                override fun putBoolean(key: String, value: Boolean) { b[key] = value }
                override fun putStringSet(key: String, values: Set<String>) { set[key] = values.toSet() }
                override fun remove(key: String) { s.remove(key); l.remove(key); b.remove(key); set.remove(key) }
            }.block()
        }
    }

    private class TestTypingStore : TypingKeyValueStore {
        private val s = HashMap<String, String>()
        private val l = HashMap<String, Long>()
        private val b = HashMap<String, Boolean>()
        private val set = HashMap<String, Set<String>>()
        override fun getString(key: String, default: String): String = s[key] ?: default
        override fun getLong(key: String, default: Long): Long = l[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = b[key] ?: default
        override fun getStringSet(key: String): Set<String> = set[key]?.toSet() ?: emptySet()
        override fun edit(block: TypingKeyValueEditor.() -> Unit) {
            object : TypingKeyValueEditor {
                override fun putString(key: String, value: String) { s[key] = value }
                override fun putLong(key: String, value: Long) { l[key] = value }
                override fun putBoolean(key: String, value: Boolean) { b[key] = value }
                override fun putStringSet(key: String, values: Set<String>) { set[key] = values.toSet() }
                override fun remove(key: String) { s.remove(key); l.remove(key); b.remove(key); set.remove(key) }
            }.block()
        }
    }
}
