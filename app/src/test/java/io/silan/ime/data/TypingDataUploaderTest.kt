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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
        secretStore.writeSilanAccessToken("slime_at_valid_events_000000000000000000001")
        secretStore.writeSilanRefreshToken("slime_rt_valid_events_000000000000000000001")
        pairingPrefs.savePairedSession(
            serverBaseUrl = baseUrl,
            environmentId = "env_test",
            environmentName = "MacBook Pro",
            grantedScopes = scopes,
            tokenExpiresAtMs = nowMs.get() + tokenTtlMs,
            deviceId = "imedev_uploader_1",
            compartmentId = "cmp_ime_imedev_uploader_1",
            authorityEpoch = 1L,
            renewalExpiresAtMs = nowMs.get() + 30L * 24L * 3_600L * 1_000L,
        )
        pairingPrefs.setTypingDataSyncEnabled(true)
    }

    private fun sampleEvent(
        id: String,
        text: String = "测试上传的打字内容",
        occurredAtMs: Long = nowMs.get(),
        kind: TypingEventKind = TypingEventKind.COMMITTED_TEXT,
        appLabel: String? = "微信",
        localPackageName: String? = "com.tencent.mm",
    ): TypingEventRecord = TypingEventRecord(
        clientEventId = id,
        kind = kind,
        scene = "chat",
        appLabel = appLabel,
        text = text,
        meta = emptyMap(),
        occurredAtMs = occurredAtMs,
        localPackageName = localPackageName,
    )

    private fun enqueueAcceptedEvent(eventId: String = "imeev_1") {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """{"eventId":"$eventId","accepted":true,"deduplicated":false,"createdAtMs":${nowMs.get()},"blocked":false,"commitmentCandidate":null}""",
                ),
        )
    }

    private fun enqueueDeduplicatedEvent(eventId: String = "imeev_dup") {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"eventId":"$eventId","accepted":true,"deduplicated":true,"createdAtMs":${nowMs.get()},"blocked":false,"commitmentCandidate":null}""",
                ),
        )
    }

    private fun enqueueBlockedEvent(reason: String = "otp_or_pin") {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"eventId":"blocked_123456","accepted":false,"deduplicated":false,"createdAtMs":${nowMs.get()},"blocked":true,"blockReason":"$reason","commitmentCandidate":null}""",
                ),
        )
    }

    @Test
    fun syncNowSendsStrictSingleEventJsonAndAdvancesOnAcceptedDeduplicatedAndBlocked() {
        buffer.append(sampleEvent("id-1", text = "周四下午三点开会"))
        buffer.append(sampleEvent("id-2", text = "好的我提前十分钟到"))
        buffer.append(sampleEvent("id-3", text = "服务器触发敏感拦截的文本"))
        buffer.append(
            sampleEvent(
                id = "id-4",
                text = "语音整理后的会议要点",
                kind = TypingEventKind.VOICE_POLISH,
                appLabel = "飞书",
                localPackageName = "com.ss.android.lark",
            ),
        )

        enqueueAcceptedEvent("imeev_1")
        enqueueDeduplicatedEvent("imeev_2")
        enqueueBlockedEvent("otp_or_pin")
        enqueueAcceptedEvent("imeev_4")

        val result = uploader.syncNow()
        assertTrue("Expected Uploaded, got $result", result is TypingUploadResult.Uploaded)
        val uploaded = result as TypingUploadResult.Uploaded
        assertEquals(2, uploaded.acceptedCount)
        assertEquals(1, uploaded.deduplicatedCount)
        assertEquals(1, uploaded.rejectedCount)
        assertEquals(0, uploaded.remainingCount)
        assertEquals(0, buffer.stats().count)
        assertEquals(nowMs.get(), typingPrefs.lastSyncedAtMs())

        val seenJtis = HashSet<String>()
        val expectedSpecs = listOf(
            Triple("id-1", "typing_capture", "com.tencent.mm"),
            Triple("id-2", "typing_capture", "com.tencent.mm"),
            Triple("id-3", "typing_capture", "com.tencent.mm"),
            Triple("id-4", "voice_memo", "com.ss.android.lark"),
        )
        for ((expectedId, expectedType, expectedPkg) in expectedSpecs) {
            val req = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("POST", req.method)
            assertEquals("/api/ime/events", req.path)
            assertEquals("DPoP slime_at_valid_events_000000000000000000001", req.getHeader("Authorization"))
            assertNull("Silan v0.3 /api/ime/events expects plain JSON, not gzip", req.getHeader("Content-Encoding"))
            assertTrue(req.getHeader("Content-Type").orEmpty().startsWith("application/json"))

            val dpopHeader = req.getHeader("DPoP")
            assertNotNull(dpopHeader)
            val dpopPayload = decodeJwtPayload(dpopHeader!!)
            assertEquals("POST", dpopPayload["htm"])
            assertEquals("${server.url("/").toString().trimEnd('/')}/api/ime/events", dpopPayload["htu"])
            val jti = dpopPayload["jti"] as String
            assertTrue("Each POST must carry a fresh unique DPoP jti", seenJtis.add(jti))

            val parsed = AiJson.parseObjectOrNull(req.body.readUtf8())!!
            assertEquals(STRICT_EVENT_KEYS, parsed.keys)
            assertEquals(expectedId, parsed["clientEventId"])
            assertEquals(expectedType, parsed["type"])
            assertEquals(expectedPkg, parsed["appPackage"])
            assertEquals(nowMs.get(), (parsed["capturedAtMs"] as Number).toLong())
            assertEquals(false, parsed["isSensitiveField"])
        }
    }

    @Test
    fun includeAppNameOffRedactsAppPackageToUnknown() {
        typingPrefs.setIncludeAppNameEnabled(false)
        buffer.append(sampleEvent("id-redacted", text = "不暴露应用包名的消息"))
        enqueueAcceptedEvent("imeev_redacted")

        val res = uploader.syncNow()
        assertTrue(res is TypingUploadResult.Uploaded)
        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        val bodyStr = req.body.readUtf8()
        val parsed = AiJson.parseObjectOrNull(bodyStr)!!
        assertEquals(STRICT_EVENT_KEYS, parsed.keys)
        assertEquals(TypingEventJson.REDACTED_APP_PACKAGE, parsed["appPackage"])
        assertFalse(bodyStr.contains("com.tencent.mm"))
        assertFalse(bodyStr.contains("微信"))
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
        for (i in 1..4) enqueueAcceptedEvent("imeev_a_$i")
        val ageRes = uploader.maybeUploadOnInputFinished()
        assertTrue(ageRes is TypingUploadResult.Uploaded)
        assertEquals(4, (ageRes as TypingUploadResult.Uploaded).acceptedCount)
        assertEquals(0, buffer.stats().count)

        // Queue 20 events -> maybeUploadAfterAppend triggers automatically!
        for (i in 1..20) {
            buffer.append(sampleEvent("b-$i"))
            enqueueAcceptedEvent("imeev_b_$i")
        }
        val batchRes = uploader.maybeUploadAfterAppend()
        assertTrue(batchRes is TypingUploadResult.Uploaded)
        assertEquals(20, (batchRes as TypingUploadResult.Uploaded).acceptedCount)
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
        for (i in 1..5) enqueueAcceptedEvent("imeev_w_$i")
        val res = uploader.maybeUploadOnInputFinished()
        assertTrue(res is TypingUploadResult.Uploaded)
        assertEquals(5, (res as TypingUploadResult.Uploaded).acceptedCount)
        assertEquals(0, buffer.stats().count)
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
        for (i in 1..5) enqueueAcceptedEvent("imeev_f_$i")
        assertTrue(uploader.maybeUploadOnInputFinished() is TypingUploadResult.Uploaded)
        assertEquals(0L, uploader.currentBackoffUntilMs())
        assertEquals(0, buffer.stats().count)
    }

    @Test
    fun partialBatchRemovesAckedEventBeforeMidBatchFailure() {
        buffer.append(sampleEvent("p-1", text = "第一条成功"))
        buffer.append(sampleEvent("p-2", text = "第二条临时失败"))

        enqueueAcceptedEvent("imeev_p1")
        server.enqueue(MockResponse().setResponseCode(503))

        val firstRes = uploader.syncNow()
        assertTrue(firstRes is TypingUploadResult.Failed)
        // p-1 was already removed atomically; only p-2 remains.
        val remaining = buffer.snapshotAll()
        assertEquals(1, remaining.size)
        assertEquals("p-2", remaining.single().clientEventId)

        // Manual retry sends only p-2.
        enqueueAcceptedEvent("imeev_p2")
        val retryRes = uploader.syncNow()
        assertTrue(retryRes is TypingUploadResult.Uploaded)
        assertEquals(1, (retryRes as TypingUploadResult.Uploaded).acceptedCount)
        assertEquals(0, buffer.stats().count)
    }

    @Test
    fun remoteDeleteSendsDpopDeleteWithRangeAndStrictlyParsesDeletedCount() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"range":"24h","deletedCount":17}"""),
        )
        val res24h = uploader.deleteRemoteRecords(RemoteDeleteRange.LAST_24H)
        assertTrue(res24h is TypingRemoteDeleteResult.Deleted)
        assertEquals(17, (res24h as TypingRemoteDeleteResult.Deleted).deletedCount)
        assertEquals(RemoteDeleteRange.LAST_24H, res24h.range)

        val req24h = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("DELETE", req24h.method)
        assertEquals("/api/ime/events?range=24h", req24h.path)
        assertEquals("DPoP slime_at_valid_events_000000000000000000001", req24h.getHeader("Authorization"))
        val dpopPayload = decodeJwtPayload(req24h.getHeader("DPoP")!!)
        assertEquals("DELETE", dpopPayload["htm"])
        // RFC 9449: htu excludes query string.
        assertEquals("${server.url("/").toString().trimEnd('/')}/api/ime/events", dpopPayload["htu"])

        // Delete all returning 200 with deletedCount = 0 succeeds cleanly.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"range":"all","deletedCount":0}"""),
        )
        val resAll = uploader.deleteRemoteRecords(RemoteDeleteRange.ALL)
        assertTrue(resAll is TypingRemoteDeleteResult.Deleted)
        assertEquals(0, (resAll as TypingRemoteDeleteResult.Deleted).deletedCount)
        val reqAll = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/api/ime/events?range=all", reqAll.path)

        // Strict parsing: 200 missing deletedCount or negative deletedCount or invalid range fails.
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"range":"24h"}"""))
        assertTrue(uploader.deleteRemoteRecords(RemoteDeleteRange.LAST_24H) is TypingRemoteDeleteResult.Failed)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"range":"24h","deletedCount":-1}"""))
        assertTrue(uploader.deleteRemoteRecords(RemoteDeleteRange.LAST_24H) is TypingRemoteDeleteResult.Failed)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"range":"invalid","deletedCount":3}"""))
        assertTrue(uploader.deleteRemoteRecords(RemoteDeleteRange.LAST_24H) is TypingRemoteDeleteResult.Failed)

        // 204 No Content with empty body remains accepted gracefully.
        server.enqueue(MockResponse().setResponseCode(204))
        val res204 = uploader.deleteRemoteRecords(RemoteDeleteRange.ALL)
        assertTrue(res204 is TypingRemoteDeleteResult.Deleted)
        assertEquals(-1, (res204 as TypingRemoteDeleteResult.Deleted).deletedCount)

        // Missing ime:memory:write scope refuses without sending HTTP request.
        pairAndEnableSync(scopes = setOf(SilanAuthClient.SCOPE_IME_ASSIST))
        val before = server.requestCount
        assertTrue(uploader.deleteRemoteRecords(RemoteDeleteRange.ALL) is TypingRemoteDeleteResult.MissingScope)
        assertEquals(before, server.requestCount)
    }

    @Test
    fun upload401RevocationPreservesLocalBufferAndMarksRevoked() {
        buffer.append(sampleEvent("keep-1"))
        // Initial POST returns 401 -> refresh_token renewal also returns 401 -> revoked.
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"device_revoked"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"device_revoked"}"""))

        val res = uploader.syncNow()
        assertTrue(res is TypingUploadResult.Revoked)
        assertEquals(SilanPairingStatus.REVOKED, pairingPrefs.status())
        assertFalse(pairingPrefs.isTypingDataSyncEnabled())
        assertFalse(secretStore.hasSilanAccessToken())
        assertFalse(secretStore.hasSilanRefreshToken())
        // Local buffer is preserved so user can choose re-pair & resume or clear in settings.
        assertEquals(1, buffer.stats().count)
    }

    @Test
    fun midBatchFailureStillFlushesPreviouslyAcceptedEventsAndForwardsSpaceId() {
        pairingPrefs.setSelectedSpaceId("space_personal_01")

        buffer.append(sampleEvent(id = "ev-b1", text = "第一条已成功"))
        buffer.append(sampleEvent(id = "ev-b2", text = "第二条也成功"))
        buffer.append(sampleEvent(id = "ev-b3", text = "第三条遇服务端故障"))

        enqueueAcceptedEvent("srv-b1")
        enqueueAcceptedEvent("srv-b2")
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"unavailable"}"""))

        val result = uploader.syncNow()
        assertTrue(result is TypingUploadResult.Failed)
        // First two events must be purged in one batched flush while the failed 3rd event stays buffered.
        assertEquals(1, buffer.stats().count)
        assertEquals("ev-b3", buffer.snapshotAll().single().clientEventId)

        val req1 = server.takeRequest(5, TimeUnit.SECONDS)!!
        val obj1 = AiJson.parseObjectOrNull(req1.body.readUtf8())!!
        assertEquals("space_personal_01", obj1["spaceId"])
    }

    private fun decodeJwtPayload(jwt: String): Map<String, Any?> {
        val parts = jwt.split('.')
        val json = String(DpopSigner.base64UrlDecode(parts[1]), StandardCharsets.UTF_8)
        return AiJson.parseObjectOrNull(json)!!
    }

    private companion object {
        val STRICT_EVENT_KEYS: Set<String> = setOf(
            "clientEventId",
            "type",
            "text",
            "appPackage",
            "capturedAtMs",
            "isSensitiveField",
        )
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
