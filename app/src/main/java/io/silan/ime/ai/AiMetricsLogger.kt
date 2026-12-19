package io.silan.ime.ai

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import io.silan.ime.telemetry.TelemetryRuntime
import io.silan.ime.telemetry.TelemetryStore

/**
 * Privacy-safe metrics snapshot for a single AI call.
 * Never carries user input, model output, raw package names, or API keys.
 */
data class AiMetricEvent(
    val taskType: String,
    val action: String? = null,
    val scene: String? = null,
    val inputChars: Int = 0,
    val outputChars: Int = 0,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val cachedTokens: Int? = null,
    val ttftMs: Long? = null,
    val totalMs: Long = 0L,
    val httpStatus: Int? = null,
    val errorCategory: String? = null,
    val accepted: Boolean? = null,
    val hasKey: Boolean = true,
    val modelTier: String? = null,
)

/**
 * Redacted structured logger mirroring [io.silan.ime.PerfTracker].
 * Logs only latency, token counts, character counts, and error categories in debuggable builds,
 * and aggregates privacy-safe counters into [TelemetryStore] when attached.
 */
class AiMetricsLogger(
    val enabled: Boolean,
    private val telemetry: TelemetryStore? = null,
    private val sink: (tag: String, message: String) -> Unit = DEFAULT_SINK,
) {
    fun log(event: AiMetricEvent) {
        telemetry?.recordAiEvent(event)
        if (!enabled) return
        sink(TAG, format(event))
    }

    companion object {
        const val TAG = "SilanAi"

        private val DEFAULT_SINK: (String, String) -> Unit = { tag, message ->
            try {
                Log.d(tag, message)
            } catch (_: RuntimeException) {
                // android.util.Log is stubbed in pure JVM unit tests.
            }
        }

        val NOOP = AiMetricsLogger(enabled = false)

        fun forContext(context: Context): AiMetricsLogger {
            val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return AiMetricsLogger(
                enabled = debuggable,
                telemetry = TelemetryRuntime.store(context),
            )
        }

        fun format(event: AiMetricEvent): String = buildString {
            append("task=").append(event.taskType)
            event.action?.let { append(" action=").append(it) }
            event.scene?.let { append(" scene=").append(it) }
            append(" inChars=").append(event.inputChars)
            append(" outChars=").append(event.outputChars)
            event.promptTokens?.let { append(" pt=").append(it) }
            event.completionTokens?.let { append(" ct=").append(it) }
            event.cachedTokens?.let { append(" cached=").append(it) }
            event.ttftMs?.let { append(" ttftMs=").append(it) }
            append(" totalMs=").append(event.totalMs)
            event.httpStatus?.let { append(" http=").append(it) }
            event.errorCategory?.let { append(" err=").append(it) }
            event.accepted?.let { append(" accepted=").append(it) }
            event.modelTier?.let { append(" tier=").append(it) }
            append(" hasKey=").append(event.hasKey)
        }
    }
}
