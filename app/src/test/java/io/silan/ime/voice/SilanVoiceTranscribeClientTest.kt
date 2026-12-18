package io.silan.ime.voice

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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SilanVoiceTranscribeClientTest {

    private lateinit var server: MockWebServer
    private lateinit var secretStore: SecretStore
    private lateinit var prefs: SilanPairingPrefs
    private lateinit var authClient: SilanAuthClient
    private lateinit var nowMs: AtomicLong

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        nowMs = AtomicLong(1_765_867_200_000L)
        secretStore = SecretStore(InMemoryVoiceSecrets(), VoiceTestAesCipher())
        prefs = SilanPairingPrefs(InMemoryVoicePrefs())
        val dpopSigner = DpopSigner(
            keyProvider = JvmDpopKeyProvider(),
            clockEpochSeconds = { nowMs.get() / 1_000L },
        )
        authClient = SilanAuthClient(
            secretStore = secretStore,
            prefs = prefs,
            dpopSigner = dpopSigner,
            httpClient = SilanAuthClient.defaultHttpClient(),
            clientMetadata = SilanClientMetadata("Silan Test", "tablet", "Android 16"),
            clockMs = { nowMs.get() },
        )
        secretStore.writeSilanAccessToken("voice_tok_v03")
        secretStore.writeSilanRefreshToken("voice_ref_v03")
        prefs.savePairedSession(
            serverBaseUrl = server.url("/").toString().trimEnd('/'),
            environmentId = "env-voice",
            environmentName = "Mac Studio",
            grantedScopes = setOf(
                SilanAuthClient.SCOPE_IME_ASSIST,
                SilanAuthClient.SCOPE_IME_MEMORY_WRITE,
                SilanAuthClient.SCOPE_IME_VOICE_TRANSCRIBE,
            ),
            tokenExpiresAtMs = nowMs.get() + 3_600_000L,
            deviceId = "imedev_voice_01",
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun encodesValid16kHzMonoRiffWavHeader() {
        val samples = shortArrayOf(0, 1000, -1000, 32767)
        val wav = SilanVoiceTranscribeClient.encodePcm16ToWav(samples, samples.size, 16_000)
        assertEquals(44 + samples.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, StandardCharsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, StandardCharsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, StandardCharsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, StandardCharsets.US_ASCII))
        // PCM format = 1, mono = 1, sampleRate = 16000 (0x3E80)
        assertEquals(1, wav[20].toInt() and 0xFF)
        assertEquals(1, wav[22].toInt() and 0xFF)
        val sampleRate = (wav[24].toInt() and 0xFF) or ((wav[25].toInt() and 0xFF) shl 8)
        assertEquals(16_000, sampleRate)
    }

    @Test
    fun transcribePcm16PostsStrictV03ContractWithDpopAndParsesResponse() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"transcript":"今天下午三点开会","polishedText":"今天下午三点开会。","durationMs":1200}"""),
        )
        val client = SilanVoiceTranscribeClient(authClient = authClient)
        val pcm = ShortArray(1600) { i -> ((i % 20) * 100).toShort() }
        val outcome = client.transcribePcm16(
            samples = pcm,
            locale = "zh-CN",
            appPackage = "WeChat",
            polish = true,
        )
        assertTrue(outcome is SilanVoiceTranscribeOutcome.Success)
        val value = (outcome as SilanVoiceTranscribeOutcome.Success).value
        assertEquals("今天下午三点开会", value.transcript)
        assertEquals("今天下午三点开会。", value.polishedText)
        assertEquals(1200L, value.durationMs)

        val req = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("POST", req.method)
        assertEquals("/api/ime/voice/transcribe", req.path)
        assertEquals("DPoP voice_tok_v03", req.getHeader("Authorization"))
        assertNotNull(req.getHeader("DPoP"))

        val bodyObj = AiJson.parseObjectOrNull(req.body.readUtf8())!!
        assertEquals("audio/wav", bodyObj["mimeType"])
        assertEquals("zh-CN", bodyObj["locale"])
        assertEquals("WeChat", bodyObj["appPackage"])
        assertEquals(true, bodyObj["polish"])
        val b64 = bodyObj["audioBase64"] as String
        assertTrue(b64.length > 50)
        // Strict schema: no unexpected keys.
        assertEquals(setOf("audioBase64", "mimeType", "locale", "appPackage", "polish"), bodyObj.keys)
    }

    @Test
    fun remoteEngineAndRoutingPolicyRespectStandaloneFirstAndAutoFallback() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"transcript":"测试远程转写","durationMs":100}"""),
        )
        val remoteEngine = SilanRemoteAsrEngine(
            client = SilanVoiceTranscribeClient(authClient = authClient),
            localeProvider = { "zh-CN" },
        )
        val localStarts = AtomicInteger(0)
        val fakeLocal = object : AsrEngine {
            override val state: AsrEngineState = AsrEngineState.READY
            override val isLoaded: Boolean = true
            override fun warmupAsync(onComplete: ((Result<Long>) -> Unit)?) = Unit
            override fun startSession(onPartial: (AsrPartialResult) -> Unit, onError: (Throwable) -> Unit): AsrSession {
                localStarts.incrementAndGet()
                return object : AsrSession {
                    override fun acceptPcm16(samples: ShortArray, length: Int) = Unit
                    override fun acceptFloat(samples: FloatArray, length: Int) = Unit
                    override fun finishAndFlush() = AsrFinalResult("local", 100L, 0L, 50L, 10L, 20L)
                    override fun cancel() = Unit
                }
            }
            override fun onTrimMemory(level: Int) = Unit
            override fun release() = Unit
        }

        val localInstalled = AtomicBoolean(false)
        val remoteAvailable = AtomicBoolean(true)
        val preferRemote = AtomicBoolean(false)
        val routing = RoutingAsrEngine(
            localEngine = fakeLocal,
            remoteEngine = remoteEngine,
            isLocalModelInstalled = { localInstalled.get() },
            isRemoteAvailable = { remoteAvailable.get() },
            isPreferRemote = { preferRemote.get() },
        )

        // When local model is NOT installed and Silan is paired -> routes to remote Silan ASR.
        assertTrue(routing.shouldUseRemote())
        val session = routing.startSession(onPartial = {})
        session.acceptPcm16(ShortArray(1600) { 500 })
        val result = session.finishAndFlush()
        assertEquals("测试远程转写", result.text)
        assertEquals(0, localStarts.get())

        // Once local model is installed and preferRemote is false -> prefers local offline ASR.
        localInstalled.set(true)
        assertFalse(routing.shouldUseRemote())
        val localSession = routing.startSession(onPartial = {})
        assertEquals("local", localSession.finishAndFlush().text)
        assertEquals(1, localStarts.get())

        // User explicitly toggles preferRemote -> routes to remote even when local installed.
        preferRemote.set(true)
        assertTrue(routing.shouldUseRemote())
    }

    @Test
    fun mapsAsrUnconfigured503AudioValidation400AndHardensDefaultHttpClient() {
        val http = SilanVoiceTranscribeClient.defaultHttpClient()
        assertFalse("Voice transcribe client must not follow HTTP redirects", http.followRedirects)
        assertFalse("Voice transcribe client must not follow SSL redirects", http.followSslRedirects)

        val client = SilanVoiceTranscribeClient(authClient = authClient)
        val pcm = ShortArray(320) { 123 }

        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("""{"error":"asr_unconfigured","code":"asr_unconfigured","message":"No ASR provider is configured"}"""),
        )
        val unconfigured = client.transcribePcm16(samples = pcm, locale = "zh-CN")
        assertTrue(unconfigured is SilanVoiceTranscribeOutcome.Failure)
        val f503 = unconfigured as SilanVoiceTranscribeOutcome.Failure
        assertEquals("asr_unconfigured", f503.errorCode)
        assertEquals(503, f503.httpStatus)

        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":"invalid_audio_header","code":"invalid_audio_header","message":"Invalid WAV"}"""),
        )
        val invalid = client.transcribePcm16(samples = pcm, locale = "zh-CN")
        assertTrue(invalid is SilanVoiceTranscribeOutcome.Failure)
        val f400 = invalid as SilanVoiceTranscribeOutcome.Failure
        assertEquals("invalid_audio_header", f400.errorCode)
        assertEquals(400, f400.httpStatus)
    }

    private class InMemoryVoiceSecrets : SecretStorage {
        private val map = HashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private class InMemoryVoicePrefs : PairingKeyValueStore {
        private val strings = HashMap<String, String>()
        private val longs = HashMap<String, Long>()
        private val bools = HashMap<String, Boolean>()
        private val sets = HashMap<String, Set<String>>()
        override fun getString(key: String, default: String): String = strings[key] ?: default
        override fun getLong(key: String, default: Long): Long = longs[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = bools[key] ?: default
        override fun getStringSet(key: String): Set<String> = sets[key]?.toSet() ?: emptySet()
        override fun edit(block: PairingKeyValueEditor.() -> Unit) {
            object : PairingKeyValueEditor {
                override fun putString(key: String, value: String) { strings[key] = value }
                override fun putLong(key: String, value: Long) { longs[key] = value }
                override fun putBoolean(key: String, value: Boolean) { bools[key] = value }
                override fun putStringSet(key: String, values: Set<String>) { sets[key] = values.toSet() }
                override fun remove(key: String) {
                    strings.remove(key); longs.remove(key); bools.remove(key); sets.remove(key)
                }
            }.block()
        }
    }

    private class VoiceTestAesCipher : SecretCipher {
        private var key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private val random = SecureRandom()
        override fun encrypt(plaintext: ByteArray): ByteArray {
            val iv = ByteArray(SecretStore.GCM_IV_LENGTH_BYTES).also(random::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            return iv + cipher.doFinal(plaintext)
        }
        override fun decrypt(ivAndCiphertext: ByteArray): ByteArray {
            val iv = ivAndCiphertext.copyOfRange(0, SecretStore.GCM_IV_LENGTH_BYTES)
            val ct = ivAndCiphertext.copyOfRange(SecretStore.GCM_IV_LENGTH_BYTES, ivAndCiphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            return cipher.doFinal(ct)
        }
        override fun resetKey() {
            key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }
}
