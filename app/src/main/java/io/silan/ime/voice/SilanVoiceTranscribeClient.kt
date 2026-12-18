package io.silan.ime.voice

import io.silan.ime.ai.AiJson
import io.silan.ime.ai.SecretStore
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthError
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanNetworkPolicy
import io.silan.ime.telemetry.OutboundCategory
import io.silan.ime.telemetry.OutboundTargetKind
import io.silan.ime.telemetry.TelemetryRuntime
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class SilanVoiceTranscribeResult(
    val transcript: String,
    val polishedText: String? = null,
    val durationMs: Long? = null,
    val latencyMs: Long = 0L,
)

sealed interface SilanVoiceTranscribeOutcome {
    data class Success(val value: SilanVoiceTranscribeResult) : SilanVoiceTranscribeOutcome
    data class Failure(val errorCode: String, val message: String, val httpStatus: Int? = null) : SilanVoiceTranscribeOutcome
}

/**
 * Paired Silan v0.3 voice transcription client targeting `POST /api/ime/voice/transcribe`
 * (`ime:voice:transcribe` narrow scope, DPoP authenticated via [SilanAuthClient]).
 *
 * Strictly adheres to Silan v0.3 `ImeVoiceTranscribeRequestSchema`:
 * `{ "audioBase64": "...", "mimeType": "audio/wav", "locale"?: "...", "appPackage"?: "...", "polish": boolean }`.
 */
class SilanVoiceTranscribeClient(
    private val authClient: SilanAuthClient,
    private val baseClient: OkHttpClient = SHARED_CLIENT,
    private val transcribePath: String = DEFAULT_TRANSCRIBE_PATH,
    private val includeAppNameProvider: () -> Boolean = { authClient.isIncludeAppNameInSync() },
) {
    fun transcribePcm16(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRateHz: Int = AudioCaptureConstants.SAMPLE_RATE_HZ,
        locale: String? = Locale.getDefault().toLanguageTag(),
        appPackage: String? = null,
        polish: Boolean = false,
    ): SilanVoiceTranscribeOutcome {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count == 0) {
            return SilanVoiceTranscribeOutcome.Failure("empty_audio", "未采集到有效音频")
        }
        val wavBytes = encodePcm16ToWav(samples, count, sampleRateHz)
        val audioBase64 = SecretStore.encodeBase64(wavBytes)
        if (audioBase64.length > MAX_AUDIO_BASE64_CHARS) {
            return SilanVoiceTranscribeOutcome.Failure("audio_too_large", "语音段过长，请分段口述")
        }
        val effectiveApp = if (includeAppNameProvider()) appPackage else null
        val payloadJson = buildTranscribeRequestJson(
            audioBase64 = audioBase64,
            mimeType = MIME_AUDIO_WAV,
            locale = locale,
            appPackage = effectiveApp,
            polish = polish,
        ) ?: return SilanVoiceTranscribeOutcome.Failure("invalid_request", "语音请求参数无效")

        val client = baseClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        val body = payloadJson.toRequestBody(JSON_MEDIA_TYPE)
        val startNs = System.nanoTime()
        val resp = when (
            val res = authClient.executeAuthenticated(
                method = "POST",
                path = transcribePath,
                body = body,
                clientOverride = client,
            )
        ) {
            is SilanAuthResult.Success -> res.value
            is SilanAuthResult.Failure -> {
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
                    target = OutboundTargetKind.SILAN_PAIRED,
                    category = OutboundCategory.VOICE_TRANSCRIBE,
                    payloadUnits = wavBytes.size,
                    latencyMs = elapsedMs,
                    httpStatus = null,
                    succeeded = false,
                )
                return mapAuthFailure(res.error)
            }
        }

        val succeeded = resp.code in 200..299
        TelemetryRuntime.storeIfInitialized()?.recordOutboundRequest(
            target = OutboundTargetKind.SILAN_PAIRED,
            category = OutboundCategory.VOICE_TRANSCRIBE,
            payloadUnits = wavBytes.size,
            latencyMs = resp.latencyMs,
            httpStatus = resp.code,
            succeeded = succeeded,
        )

        if (!succeeded) {
            val errObj = AiJson.parseObjectOrNull(resp.body)
            val serverCode = ((errObj?.get("code") ?: errObj?.get("error")) as? String)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val code = when {
                resp.code == 403 -> "missing_scope"
                resp.code == 503 && serverCode == "asr_unconfigured" -> "asr_unconfigured"
                resp.code == 400 && serverCode != null -> serverCode
                resp.code in setOf(404, 502, 503, 504) -> "endpoint_unavailable"
                else -> serverCode ?: "http_${resp.code}"
            }
            val msg = when {
                resp.code == 403 -> "Silan 未授予语音转写权限（ime:voice:transcribe）"
                resp.code == 503 && serverCode == "asr_unconfigured" -> "Silan 服务端尚未配置语音转写服务"
                resp.code in setOf(404, 502, 503, 504) -> "Silan 语音转写服务暂不可用"
                else -> "Silan 语音转写失败（HTTP ${resp.code}）"
            }
            return SilanVoiceTranscribeOutcome.Failure(code, msg, httpStatus = resp.code)
        }

        val parsed = parseTranscribeResponse(resp.body, resp.latencyMs)
            ?: return SilanVoiceTranscribeOutcome.Failure("invalid_response", "Silan 语音转写响应格式无效", httpStatus = resp.code)
        return SilanVoiceTranscribeOutcome.Success(parsed)
    }

    private fun mapAuthFailure(error: SilanAuthError): SilanVoiceTranscribeOutcome.Failure = when (error) {
        is SilanAuthError.Revoked -> SilanVoiceTranscribeOutcome.Failure("revoked", error.userMessage)
        is SilanAuthError.ScopeNotGranted -> SilanVoiceTranscribeOutcome.Failure("missing_scope", error.userMessage)
        is SilanAuthError.EndpointUnavailable -> SilanVoiceTranscribeOutcome.Failure("endpoint_unavailable", error.userMessage, error.httpCode)
        is SilanAuthError.ServerError -> SilanVoiceTranscribeOutcome.Failure("http_${error.httpCode}", error.userMessage, error.httpCode)
        else -> SilanVoiceTranscribeOutcome.Failure("auth_or_network", error.userMessage)
    }

    companion object {
        const val DEFAULT_TRANSCRIBE_PATH = "/api/ime/voice/transcribe"
        const val MIME_AUDIO_WAV = "audio/wav"
        const val MAX_AUDIO_BASE64_CHARS = 16_000_000
        private const val MAX_LOCALE_CHARS = 32
        private const val MIN_LOCALE_CHARS = 2
        private const val MAX_APP_PACKAGE_CHARS = 256
        private const val CONNECT_TIMEOUT_MS = 3_000L
        private const val READ_TIMEOUT_MS = 20_000L
        private const val CALL_TIMEOUT_MS = 25_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        internal fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(SilanNetworkPolicy.cleartextGuard)
            .addNetworkInterceptor(SilanNetworkPolicy.cleartextGuard)
            .build()

        private val SHARED_CLIENT: OkHttpClient by lazy { defaultHttpClient() }

        /** Encodes signed 16-bit mono little-endian PCM samples into a canonical 44-byte RIFF WAV blob. */
        fun encodePcm16ToWav(
            samples: ShortArray,
            sampleCount: Int = samples.size,
            sampleRateHz: Int = AudioCaptureConstants.SAMPLE_RATE_HZ,
        ): ByteArray {
            val count = sampleCount.coerceIn(0, samples.size)
            val dataSize = count * 2
            val chunkSize = 36 + dataSize
            val byteRate = sampleRateHz * 2
            val out = ByteArray(44 + dataSize)

            // RIFF header
            out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
            writeIntLe(out, 4, chunkSize)
            out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()

            // fmt subchunk
            out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
            writeIntLe(out, 16, 16) // PCM subchunk size
            writeShortLe(out, 20, 1) // AudioFormat = PCM
            writeShortLe(out, 22, 1) // NumChannels = 1 (mono)
            writeIntLe(out, 24, sampleRateHz)
            writeIntLe(out, 28, byteRate)
            writeShortLe(out, 32, 2) // BlockAlign = 2 bytes/sample
            writeShortLe(out, 34, 16) // BitsPerSample = 16

            // data subchunk
            out[36] = 'd'.code.toByte(); out[37] = 'a'.code.toByte(); out[38] = 't'.code.toByte(); out[39] = 'a'.code.toByte()
            writeIntLe(out, 40, dataSize)

            var pos = 44
            for (i in 0 until count) {
                val s = samples[i].toInt()
                out[pos++] = (s and 0xFF).toByte()
                out[pos++] = ((s ushr 8) and 0xFF).toByte()
            }
            return out
        }

        internal fun buildTranscribeRequestJson(
            audioBase64: String,
            mimeType: String = MIME_AUDIO_WAV,
            locale: String? = null,
            appPackage: String? = null,
            polish: Boolean = false,
        ): String? {
            if (audioBase64.length < 4 || audioBase64.length > MAX_AUDIO_BASE64_CHARS) return null
            val safeLocale = locale?.trim()?.take(MAX_LOCALE_CHARS)?.takeIf { it.length >= MIN_LOCALE_CHARS }
            val safeApp = appPackage?.trim()?.take(MAX_APP_PACKAGE_CHARS)?.takeIf { it.isNotEmpty() }
            return buildString(audioBase64.length + 128) {
                append('{')
                append("\"audioBase64\":").append(AiJson.quote(audioBase64))
                append(",\"mimeType\":").append(AiJson.quote(mimeType))
                if (safeLocale != null) {
                    append(",\"locale\":").append(AiJson.quote(safeLocale))
                }
                if (safeApp != null) {
                    append(",\"appPackage\":").append(AiJson.quote(safeApp))
                }
                append(",\"polish\":").append(polish)
                append('}')
            }
        }

        internal fun parseTranscribeResponse(
            jsonBody: String,
            latencyMs: Long = 0L,
        ): SilanVoiceTranscribeResult? {
            val obj = AiJson.parseObjectOrNull(jsonBody) ?: return null
            val transcript = (obj["transcript"] as? String) ?: return null
            val polished = (obj["polishedText"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val durationMs = (obj["durationMs"] as? Number)?.toLong()?.takeIf { it >= 0L }
            return SilanVoiceTranscribeResult(
                transcript = transcript.trim(),
                polishedText = polished,
                durationMs = durationMs,
                latencyMs = latencyMs,
            )
        }

        private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        private fun writeShortLe(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }
    }
}

/**
 * [AsrEngine] backed by paired Silan v0.3 `POST /api/ime/voice/transcribe`.
 * Buffers 16 kHz mono PCM frames locally during capture (up to 3 minutes, capped within the
 * 16 MB Base64 wire limit) and uploads once on [AsrSession.finishAndFlush].
 */
class SilanRemoteAsrEngine(
    private val client: SilanVoiceTranscribeClient,
    private val sampleRateHz: Int = AudioCaptureConstants.SAMPLE_RATE_HZ,
    private val localeProvider: () -> String? = { Locale.getDefault().toLanguageTag() },
    private val appPackageProvider: () -> String? = { null },
) : AsrEngine {

    @Volatile
    override var state: AsrEngineState = AsrEngineState.READY
        private set

    override val isLoaded: Boolean = true

    override fun warmupAsync(onComplete: ((Result<Long>) -> Unit)?) {
        onComplete?.invoke(Result.success(0L))
    }

    override fun startSession(
        onPartial: (AsrPartialResult) -> Unit,
        onError: (Throwable) -> Unit,
    ): AsrSession {
        state = AsrEngineState.RECOGNIZING
        return RemoteSession(onError)
    }

    override fun onTrimMemory(level: Int) = Unit

    override fun release() {
        state = AsrEngineState.READY
    }

    private inner class RemoteSession(
        private val onError: (Throwable) -> Unit,
    ) : AsrSession {
        private val cancelled = AtomicBoolean(false)
        private val pcmLock = Any()
        private val pcmBytes = ByteArrayOutputStream(32_000)
        private var totalSamples = 0L

        override fun acceptPcm16(samples: ShortArray, length: Int) {
            if (cancelled.get() || length <= 0) return
            val n = length.coerceAtMost(samples.size)
            synchronized(pcmLock) {
                val allowed = (MAX_REMOTE_SAMPLES - totalSamples).coerceAtLeast(0L).toInt()
                val take = minOf(n, allowed)
                for (i in 0 until take) {
                    val s = samples[i].toInt()
                    pcmBytes.write(s and 0xFF)
                    pcmBytes.write((s ushr 8) and 0xFF)
                }
                totalSamples += take.toLong()
            }
        }

        override fun acceptFloat(samples: FloatArray, length: Int) {
            if (cancelled.get() || length <= 0) return
            val n = length.coerceAtMost(samples.size)
            val converted = ShortArray(n) { i ->
                (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            }
            acceptPcm16(converted, n)
        }

        override fun finishAndFlush(): AsrFinalResult {
            state = AsrEngineState.READY
            if (cancelled.get()) {
                return AsrFinalResult("", 0L, 0L, null, 0L, 0L)
            }
            val rawBytes: ByteArray
            val sampleCount: Int
            synchronized(pcmLock) {
                rawBytes = pcmBytes.toByteArray()
                sampleCount = (rawBytes.size / 2)
                pcmBytes.reset()
            }
            val audioMs = AudioCaptureConstants.samplesToMs(sampleCount.toLong(), sampleRateHz)
            if (sampleCount == 0) {
                return AsrFinalResult("", 0L, 0L, null, 0L, 0L)
            }
            val samples = ShortArray(sampleCount) { i ->
                val lo = rawBytes[i * 2].toInt() and 0xFF
                val hi = rawBytes[i * 2 + 1].toInt()
                ((hi shl 8) or lo).toShort()
            }
            val startNs = System.nanoTime()
            return when (
                val res = client.transcribePcm16(
                    samples = samples,
                    sampleCount = sampleCount,
                    sampleRateHz = sampleRateHz,
                    locale = localeProvider(),
                    appPackage = appPackageProvider(),
                    polish = false,
                )
            ) {
                is SilanVoiceTranscribeOutcome.Success -> {
                    val flushMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    AsrFinalResult(
                        text = res.value.transcript,
                        audioMs = res.value.durationMs ?: audioMs,
                        modelLoadMs = 0L,
                        firstCharMs = flushMs,
                        flushMs = flushMs,
                        asrCpuMs = flushMs,
                    )
                }
                is SilanVoiceTranscribeOutcome.Failure -> {
                    val err = IllegalStateException(res.message)
                    onError(err)
                    throw err
                }
            }
        }

        override fun cancel() {
            cancelled.set(true)
            synchronized(pcmLock) {
                pcmBytes.reset()
            }
            state = AsrEngineState.READY
        }
    }

    companion object {
        // 180s at 16kHz = 2,880,000 samples (~5.76 MB PCM -> ~7.68 MB Base64, well below 16 MB cap).
        const val MAX_REMOTE_SAMPLES = 180L * AudioCaptureConstants.SAMPLE_RATE_HZ
    }
}

/**
 * Selects between local on-device [SherpaAsrEngine] and paired [SilanRemoteAsrEngine].
 *
 * Policy (standalone-first):
 * 1. If user explicitly enabled Silan cloud voice transcribe AND Silan is paired with
 *    `ime:voice:transcribe` scope -> use remote Silan ASR.
 * 2. Else if offline local model is installed -> use local on-device Sherpa ASR.
 * 3. Else if Silan is paired with `ime:voice:transcribe` scope -> seamlessly fall back to
 *    remote Silan ASR so voice works immediately with zero 161 MB model download.
 * 4. Else -> delegate to local engine (which triggers download confirmation).
 */
class RoutingAsrEngine(
    private val localEngine: AsrEngine,
    private val remoteEngine: AsrEngine,
    private val isLocalModelInstalled: () -> Boolean,
    private val isRemoteAvailable: () -> Boolean,
    private val isPreferRemote: () -> Boolean,
) : AsrEngine {

    fun shouldUseRemote(): Boolean {
        if (!isRemoteAvailable()) return false
        return isPreferRemote() || !isLocalModelInstalled()
    }

    private fun activeEngine(): AsrEngine = if (shouldUseRemote()) remoteEngine else localEngine

    override val state: AsrEngineState
        get() = activeEngine().state

    override val isLoaded: Boolean
        get() = activeEngine().isLoaded

    override fun warmupAsync(onComplete: ((Result<Long>) -> Unit)?) {
        if (shouldUseRemote()) {
            remoteEngine.warmupAsync(onComplete)
        } else {
            localEngine.warmupAsync(onComplete)
        }
    }

    override fun startSession(
        onPartial: (AsrPartialResult) -> Unit,
        onError: (Throwable) -> Unit,
    ): AsrSession = activeEngine().startSession(onPartial, onError)

    override fun onTrimMemory(level: Int) {
        localEngine.onTrimMemory(level)
        remoteEngine.onTrimMemory(level)
    }

    override fun release() {
        localEngine.release()
        remoteEngine.release()
    }
}
