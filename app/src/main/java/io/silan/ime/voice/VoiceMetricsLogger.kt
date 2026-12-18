package io.silan.ime.voice

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import io.silan.ime.telemetry.TelemetryRuntime
import io.silan.ime.telemetry.TelemetryStore
import java.util.Locale

enum class VoiceTarget(val wire: String) {
    EDITOR("editor"),
    ASK_PANEL("ask_panel"),
}

enum class VoiceOutcome(val wire: String) {
    POLISHED("polished"),
    RAW_NO_AI("raw_no_ai"),
    RAW_INCOGNITO("raw_incognito"),
    RAW_DISABLED("raw_disabled"),
    FALLBACK_TIMEOUT("fallback_timeout"),
    FALLBACK_ERROR("fallback_error"),
    FALLBACK_GUARD("fallback_guard"),
    CANCELLED("cancelled"),
    EMPTY("empty"),
}

/**
 * Privacy-safe metrics snapshot for a single voice input utterance.
 * Never carries audio PCM, raw transcripts, polished text, cursor context, package names, or API keys.
 */
data class VoiceMetricEvent(
    val target: VoiceTarget,
    val audioMs: Long,
    val modelLoadMs: Long = 0L,
    val firstCharMs: Long? = null,
    val flushMs: Long = 0L,
    val asrCpuMs: Long = 0L,
    val rtf: Double = if (audioMs > 0L) asrCpuMs.toDouble() / audioMs.toDouble() else 0.0,
    val rawChars: Int = 0,
    val polishMs: Long? = null,
    val outcome: VoiceOutcome,
    val zeroAudioFlag: Boolean = false,
    val isRemoteSilan: Boolean = false,
)

/**
 * Redacted structured logger for voice input mirroring [io.silan.ime.ai.AiMetricsLogger].
 * Logs only in debuggable builds (`ApplicationInfo.FLAG_DEBUGGABLE`) and forwards aggregate
 * counters into [TelemetryStore] when attached.
 */
class VoiceMetricsLogger(
    val enabled: Boolean,
    private val sink: (tag: String, message: String) -> Unit = DEFAULT_SINK,
    private val telemetry: TelemetryStore? = null,
) {
    fun log(event: VoiceMetricEvent) {
        telemetry?.recordVoiceEvent(event, isRemoteSilan = event.isRemoteSilan)
        if (!enabled) return
        sink(TAG, format(event))
    }

    companion object {
        const val TAG = "SilanVoice"

        private val DEFAULT_SINK: (String, String) -> Unit = { tag, message ->
            try {
                Log.d(tag, message)
            } catch (_: RuntimeException) {
                // android.util.Log is stubbed in pure JVM unit tests.
            }
        }

        val NOOP = VoiceMetricsLogger(enabled = false)

        fun forContext(context: Context): VoiceMetricsLogger {
            val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return VoiceMetricsLogger(
                enabled = debuggable,
                telemetry = TelemetryRuntime.store(context),
            )
        }

        fun format(event: VoiceMetricEvent): String = buildString {
            append("target=").append(event.target.wire)
            append(" audioMs=").append(event.audioMs)
            append(" modelLoadMs=").append(event.modelLoadMs)
            event.firstCharMs?.let { append(" firstCharMs=").append(it) }
            append(" flushMs=").append(event.flushMs)
            append(" asrCpuMs=").append(event.asrCpuMs)
            append(" rtf=").append(String.format(Locale.US, "%.3f", event.rtf))
            append(" rawChars=").append(event.rawChars)
            event.polishMs?.let { append(" polishMs=").append(it) }
            append(" outcome=").append(event.outcome.wire)
            append(" zeroAudioFlag=").append(event.zeroAudioFlag)
        }
    }
}
