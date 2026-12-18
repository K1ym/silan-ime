package io.silan.ime.telemetry

import io.silan.ime.ai.AiJson
import java.util.Locale

/**
 * Privacy-safe latency summary. Contains only numeric timing aggregates (zero user text/PII).
 */
data class LatencySummary(
    val totalCount: Long,
    val sampleCount: Int,
    val p50Ms: Double,
    val p95Ms: Double,
    val p99Ms: Double,
    val maxMs: Double,
    val avgMs: Double,
    val budgetMs: Double = 0.0,
    val overBudgetCount: Long = 0L,
) {
    val overBudgetRate: Double
        get() = if (totalCount > 0L) overBudgetCount.toDouble() / totalCount.toDouble() else 0.0

    companion object {
        fun empty(budgetMs: Double = 0.0): LatencySummary = LatencySummary(
            totalCount = 0L,
            sampleCount = 0,
            p50Ms = 0.0,
            p95Ms = 0.0,
            p99Ms = 0.0,
            maxMs = 0.0,
            avgMs = 0.0,
            budgetMs = budgetMs,
            overBudgetCount = 0L,
        )
    }
}

data class TypingTelemetrySummary(
    val keyToCandidates: LatencySummary = LatencySummary.empty(16.0),
    val rimeJni: LatencySummary = LatencySummary.empty(8.0),
    val startInputView: LatencySummary = LatencySummary.empty(32.0),
    val panelOpen: LatencySummary = LatencySummary.empty(32.0),
    val keystrokesTotal: Long = 0L,
    val zhCommits: Long = 0L,
    val enCommits: Long = 0L,
    val mixedEnCommits: Long = 0L,
    val top1Picks: Long = 0L,
    val rank2To9Picks: Long = 0L,
    val gridPicks: Long = 0L,
    val nextWordShown: Long = 0L,
    val nextWordAccepted: Long = 0L,
    val backspaces: Long = 0L,
    val clearSwipes: Long = 0L,
    val layoutRecomputes: Long = 0L,
    val layoutCacheHits: Long = 0L,
    val candidateViewCreates: Long = 0L,
    val candidateViewReuses: Long = 0L,
    val rimeSyncRuns: Long = 0L,
    val rimeSyncSkippedClean: Long = 0L,
    val rimeSyncDeferredBusy: Long = 0L,
) {
    val top1HitRate: Double
        get() {
            val total = top1Picks + rank2To9Picks + gridPicks
            return if (total > 0L) top1Picks.toDouble() / total.toDouble() else 0.0
        }

    val nextWordAcceptRate: Double
        get() = if (nextWordShown > 0L) nextWordAccepted.toDouble() / nextWordShown.toDouble() else 0.0

    val candidateViewReuseRate: Double
        get() {
            val total = candidateViewCreates + candidateViewReuses
            return if (total > 0L) candidateViewReuses.toDouble() / total.toDouble() else 0.0
        }
}

data class AiTaskTelemetrySummary(
    val taskType: String,
    val calls: Long = 0L,
    val successes: Long = 0L,
    val errors: Long = 0L,
    val accepted: Long = 0L,
    val dismissed: Long = 0L,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val ttft: LatencySummary = LatencySummary.empty(800.0),
    val total: LatencySummary = LatencySummary.empty(1500.0),
)

data class VoiceTelemetrySummary(
    val localUtterances: Long = 0L,
    val remoteSilanUtterances: Long = 0L,
    val polishedCount: Long = 0L,
    val rawCount: Long = 0L,
    val cancelledCount: Long = 0L,
    val zeroAudioCount: Long = 0L,
    val firstChar: LatencySummary = LatencySummary.empty(700.0),
    val flush: LatencySummary = LatencySummary.empty(300.0),
    val polish: LatencySummary = LatencySummary.empty(1500.0),
    val avgRtf: Double = 0.0,
) {
    val totalUtterances: Long
        get() = localUtterances + remoteSilanUtterances
}

data class SyncTelemetrySummary(
    val batchesAttempted: Long = 0L,
    val eventsAccepted: Long = 0L,
    val eventsDeduplicated: Long = 0L,
    val eventsBlocked: Long = 0L,
    val eventsFailed: Long = 0L,
    val authRefreshesOk: Long = 0L,
    val authRefreshesFailed: Long = 0L,
    val bufferFlushes: Long = 0L,
    val peakBufferSize: Int = 0,
)

enum class OutboundTargetKind(val wire: String, val label: String) {
    SILAN_PAIRED("silan_paired", "我的 Silan"),
    THIRD_PARTY_OPENAI("third_party", "第三方接口"),
    ;

    companion object {
        fun fromWire(value: String?): OutboundTargetKind =
            entries.firstOrNull { it.wire == value } ?: SILAN_PAIRED
    }
}

enum class OutboundCategory(val wire: String, val label: String) {
    ASSIST("assist", "AI 辅助"),
    TYPING_EVENTS("typing_events", "打字数据"),
    VOICE_TRANSCRIBE("voice_transcribe", "语音转写"),
    AUTH("auth", "配对续期"),
    HEALTH("health", "健康检查"),
    DISCONNECT("disconnect", "断开连接"),
    ;

    companion object {
        fun fromWire(value: String?): OutboundCategory =
            entries.firstOrNull { it.wire == value } ?: ASSIST
    }
}

/**
 * Redacted outbound network audit entry ("发出去看得见").
 * Strictly excludes user text, prompts, model outputs, URLs, tokens, audio, and app package names.
 */
data class OutboundAuditEntry(
    val timestampMs: Long,
    val target: OutboundTargetKind,
    val category: OutboundCategory,
    val payloadUnits: Int,
    val latencyMs: Long,
    val httpStatus: Int?,
    val succeeded: Boolean,
)

data class TelemetrySnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val startedAtMs: Long,
    val updatedAtMs: Long,
    val typing: TypingTelemetrySummary = TypingTelemetrySummary(),
    val aiByTask: Map<String, AiTaskTelemetrySummary> = emptyMap(),
    val voice: VoiceTelemetrySummary = VoiceTelemetrySummary(),
    val sync: SyncTelemetrySummary = SyncTelemetrySummary(),
    val recentOutbound: List<OutboundAuditEntry> = emptyList(),
) {
    fun toJson(): String = buildString {
        append('{')
        append("\"schemaVersion\":").append(schemaVersion)
        append(",\"startedAtMs\":").append(startedAtMs)
        append(",\"updatedAtMs\":").append(updatedAtMs)
        append(",\"typing\":{")
        append("\"keyToCandidates\":"); appendLatencyJson(this, typing.keyToCandidates)
        append(",\"rimeJni\":"); appendLatencyJson(this, typing.rimeJni)
        append(",\"startInputView\":"); appendLatencyJson(this, typing.startInputView)
        append(",\"panelOpen\":"); appendLatencyJson(this, typing.panelOpen)
        append(",\"keystrokesTotal\":").append(typing.keystrokesTotal)
        append(",\"zhCommits\":").append(typing.zhCommits)
        append(",\"enCommits\":").append(typing.enCommits)
        append(",\"mixedEnCommits\":").append(typing.mixedEnCommits)
        append(",\"top1Picks\":").append(typing.top1Picks)
        append(",\"rank2To9Picks\":").append(typing.rank2To9Picks)
        append(",\"gridPicks\":").append(typing.gridPicks)
        append(",\"nextWordShown\":").append(typing.nextWordShown)
        append(",\"nextWordAccepted\":").append(typing.nextWordAccepted)
        append(",\"backspaces\":").append(typing.backspaces)
        append(",\"clearSwipes\":").append(typing.clearSwipes)
        append(",\"layoutRecomputes\":").append(typing.layoutRecomputes)
        append(",\"layoutCacheHits\":").append(typing.layoutCacheHits)
        append(",\"candidateViewCreates\":").append(typing.candidateViewCreates)
        append(",\"candidateViewReuses\":").append(typing.candidateViewReuses)
        append(",\"rimeSyncRuns\":").append(typing.rimeSyncRuns)
        append(",\"rimeSyncSkippedClean\":").append(typing.rimeSyncSkippedClean)
        append(",\"rimeSyncDeferredBusy\":").append(typing.rimeSyncDeferredBusy)
        append('}')
        append(",\"aiByTask\":{")
        val sortedTasks = aiByTask.entries.sortedBy { it.key }
        sortedTasks.forEachIndexed { idx, (taskKey, task) ->
            if (idx > 0) append(',')
            append(AiJson.quote(taskKey)).append(":{")
            append("\"calls\":").append(task.calls)
            append(",\"successes\":").append(task.successes)
            append(",\"errors\":").append(task.errors)
            append(",\"accepted\":").append(task.accepted)
            append(",\"dismissed\":").append(task.dismissed)
            append(",\"promptTokens\":").append(task.promptTokens)
            append(",\"completionTokens\":").append(task.completionTokens)
            append(",\"cachedTokens\":").append(task.cachedTokens)
            append(",\"ttft\":"); appendLatencyJson(this, task.ttft)
            append(",\"total\":"); appendLatencyJson(this, task.total)
            append('}')
        }
        append('}')
        append(",\"voice\":{")
        append("\"localUtterances\":").append(voice.localUtterances)
        append(",\"remoteSilanUtterances\":").append(voice.remoteSilanUtterances)
        append(",\"polishedCount\":").append(voice.polishedCount)
        append(",\"rawCount\":").append(voice.rawCount)
        append(",\"cancelledCount\":").append(voice.cancelledCount)
        append(",\"zeroAudioCount\":").append(voice.zeroAudioCount)
        append(",\"avgRtf\":").append(formatNum(voice.avgRtf, 3))
        append(",\"firstChar\":"); appendLatencyJson(this, voice.firstChar)
        append(",\"flush\":"); appendLatencyJson(this, voice.flush)
        append(",\"polish\":"); appendLatencyJson(this, voice.polish)
        append('}')
        append(",\"sync\":{")
        append("\"batchesAttempted\":").append(sync.batchesAttempted)
        append(",\"eventsAccepted\":").append(sync.eventsAccepted)
        append(",\"eventsDeduplicated\":").append(sync.eventsDeduplicated)
        append(",\"eventsBlocked\":").append(sync.eventsBlocked)
        append(",\"eventsFailed\":").append(sync.eventsFailed)
        append(",\"authRefreshesOk\":").append(sync.authRefreshesOk)
        append(",\"authRefreshesFailed\":").append(sync.authRefreshesFailed)
        append(",\"bufferFlushes\":").append(sync.bufferFlushes)
        append(",\"peakBufferSize\":").append(sync.peakBufferSize)
        append('}')
        append(",\"recentOutbound\":[")
        recentOutbound.forEachIndexed { idx, entry ->
            if (idx > 0) append(',')
            append('{')
            append("\"timestampMs\":").append(entry.timestampMs)
            append(",\"target\":").append(AiJson.quote(entry.target.wire))
            append(",\"category\":").append(AiJson.quote(entry.category.wire))
            append(",\"payloadUnits\":").append(entry.payloadUnits)
            append(",\"latencyMs\":").append(entry.latencyMs)
            if (entry.httpStatus != null) {
                append(",\"httpStatus\":").append(entry.httpStatus)
            }
            append(",\"succeeded\":").append(entry.succeeded)
            append('}')
        }
        append("]}")
    }

    fun formatCompactLogLine(): String = String.format(
        Locale.US,
        "keys=%d p50=%.2fms p95=%.2fms over16=%d rimeP95=%.2fms openP95=%.2fms top1=%.1f%% reuse=%.1f%% aiCalls=%d voice=%d syncOk=%d",
        typing.keystrokesTotal,
        typing.keyToCandidates.p50Ms,
        typing.keyToCandidates.p95Ms,
        typing.keyToCandidates.overBudgetCount,
        typing.rimeJni.p95Ms,
        typing.startInputView.p95Ms,
        typing.top1HitRate * 100.0,
        typing.candidateViewReuseRate * 100.0,
        aiByTask.values.sumOf { it.calls },
        voice.totalUtterances,
        sync.eventsAccepted + sync.eventsDeduplicated,
    )

    companion object {
        const val SCHEMA_VERSION = 1

        private fun formatNum(value: Double, decimals: Int = 2): String {
            val safe = if (value.isFinite()) value else 0.0
            return String.format(Locale.US, "%.${decimals}f", safe)
        }

        private fun appendLatencyJson(sb: StringBuilder, l: LatencySummary) {
            sb.append('{')
            sb.append("\"totalCount\":").append(l.totalCount)
            sb.append(",\"sampleCount\":").append(l.sampleCount)
            sb.append(",\"p50Ms\":").append(formatNum(l.p50Ms))
            sb.append(",\"p95Ms\":").append(formatNum(l.p95Ms))
            sb.append(",\"p99Ms\":").append(formatNum(l.p99Ms))
            sb.append(",\"maxMs\":").append(formatNum(l.maxMs))
            sb.append(",\"avgMs\":").append(formatNum(l.avgMs))
            sb.append(",\"budgetMs\":").append(formatNum(l.budgetMs))
            sb.append(",\"overBudgetCount\":").append(l.overBudgetCount)
            sb.append('}')
        }

        @Suppress("UNCHECKED_CAST")
        fun fromJsonOrNull(json: String): TelemetrySnapshot? {
            val root = AiJson.parseObjectOrNull(json) ?: return null
            val schemaVersion = (root["schemaVersion"] as? Number)?.toInt() ?: SCHEMA_VERSION
            val startedAtMs = (root["startedAtMs"] as? Number)?.toLong() ?: 0L
            val updatedAtMs = (root["updatedAtMs"] as? Number)?.toLong() ?: 0L

            val tObj = root["typing"] as? Map<String, Any?> ?: emptyMap()
            val typing = TypingTelemetrySummary(
                keyToCandidates = parseLatency(tObj["keyToCandidates"], 16.0),
                rimeJni = parseLatency(tObj["rimeJni"], 8.0),
                startInputView = parseLatency(tObj["startInputView"], 32.0),
                panelOpen = parseLatency(tObj["panelOpen"], 32.0),
                keystrokesTotal = numLong(tObj["keystrokesTotal"]),
                zhCommits = numLong(tObj["zhCommits"]),
                enCommits = numLong(tObj["enCommits"]),
                mixedEnCommits = numLong(tObj["mixedEnCommits"]),
                top1Picks = numLong(tObj["top1Picks"]),
                rank2To9Picks = numLong(tObj["rank2To9Picks"]),
                gridPicks = numLong(tObj["gridPicks"]),
                nextWordShown = numLong(tObj["nextWordShown"]),
                nextWordAccepted = numLong(tObj["nextWordAccepted"]),
                backspaces = numLong(tObj["backspaces"]),
                clearSwipes = numLong(tObj["clearSwipes"]),
                layoutRecomputes = numLong(tObj["layoutRecomputes"]),
                layoutCacheHits = numLong(tObj["layoutCacheHits"]),
                candidateViewCreates = numLong(tObj["candidateViewCreates"]),
                candidateViewReuses = numLong(tObj["candidateViewReuses"]),
                rimeSyncRuns = numLong(tObj["rimeSyncRuns"]),
                rimeSyncSkippedClean = numLong(tObj["rimeSyncSkippedClean"]),
                rimeSyncDeferredBusy = numLong(tObj["rimeSyncDeferredBusy"]),
            )

            val aiMapObj = root["aiByTask"] as? Map<String, Any?> ?: emptyMap()
            val aiByTask = LinkedHashMap<String, AiTaskTelemetrySummary>()
            for ((taskKey, raw) in aiMapObj) {
                val obj = raw as? Map<String, Any?> ?: continue
                aiByTask[taskKey] = AiTaskTelemetrySummary(
                    taskType = taskKey,
                    calls = numLong(obj["calls"]),
                    successes = numLong(obj["successes"]),
                    errors = numLong(obj["errors"]),
                    accepted = numLong(obj["accepted"]),
                    dismissed = numLong(obj["dismissed"]),
                    promptTokens = numLong(obj["promptTokens"]),
                    completionTokens = numLong(obj["completionTokens"]),
                    cachedTokens = numLong(obj["cachedTokens"]),
                    ttft = parseLatency(obj["ttft"], 800.0),
                    total = parseLatency(obj["total"], 1500.0),
                )
            }

            val vObj = root["voice"] as? Map<String, Any?> ?: emptyMap()
            val voice = VoiceTelemetrySummary(
                localUtterances = numLong(vObj["localUtterances"]),
                remoteSilanUtterances = numLong(vObj["remoteSilanUtterances"]),
                polishedCount = numLong(vObj["polishedCount"]),
                rawCount = numLong(vObj["rawCount"]),
                cancelledCount = numLong(vObj["cancelledCount"]),
                zeroAudioCount = numLong(vObj["zeroAudioCount"]),
                firstChar = parseLatency(vObj["firstChar"], 700.0),
                flush = parseLatency(vObj["flush"], 300.0),
                polish = parseLatency(vObj["polish"], 1500.0),
                avgRtf = (vObj["avgRtf"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0,
            )

            val sObj = root["sync"] as? Map<String, Any?> ?: emptyMap()
            val sync = SyncTelemetrySummary(
                batchesAttempted = numLong(sObj["batchesAttempted"]),
                eventsAccepted = numLong(sObj["eventsAccepted"]),
                eventsDeduplicated = numLong(sObj["eventsDeduplicated"]),
                eventsBlocked = numLong(sObj["eventsBlocked"]),
                eventsFailed = numLong(sObj["eventsFailed"]),
                authRefreshesOk = numLong(sObj["authRefreshesOk"]),
                authRefreshesFailed = numLong(sObj["authRefreshesFailed"]),
                bufferFlushes = numLong(sObj["bufferFlushes"]),
                peakBufferSize = (sObj["peakBufferSize"] as? Number)?.toInt() ?: 0,
            )

            val outList = root["recentOutbound"] as? List<Any?> ?: emptyList()
            val outbound = ArrayList<OutboundAuditEntry>(outList.size)
            for (item in outList) {
                val o = item as? Map<String, Any?> ?: continue
                outbound.add(
                    OutboundAuditEntry(
                        timestampMs = numLong(o["timestampMs"]),
                        target = OutboundTargetKind.fromWire(o["target"] as? String),
                        category = OutboundCategory.fromWire(o["category"] as? String),
                        payloadUnits = (o["payloadUnits"] as? Number)?.toInt() ?: 0,
                        latencyMs = numLong(o["latencyMs"]),
                        httpStatus = (o["httpStatus"] as? Number)?.toInt(),
                        succeeded = (o["succeeded"] as? Boolean) ?: false,
                    ),
                )
            }

            return TelemetrySnapshot(
                schemaVersion = schemaVersion,
                startedAtMs = startedAtMs,
                updatedAtMs = updatedAtMs,
                typing = typing,
                aiByTask = aiByTask,
                voice = voice,
                sync = sync,
                recentOutbound = outbound,
            )
        }

        private fun numLong(raw: Any?): Long = (raw as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

        @Suppress("UNCHECKED_CAST")
        private fun parseLatency(raw: Any?, defaultBudgetMs: Double): LatencySummary {
            val o = raw as? Map<String, Any?> ?: return LatencySummary.empty(defaultBudgetMs)
            return LatencySummary(
                totalCount = numLong(o["totalCount"]),
                sampleCount = (o["sampleCount"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
                p50Ms = (o["p50Ms"] as? Number)?.toDouble() ?: 0.0,
                p95Ms = (o["p95Ms"] as? Number)?.toDouble() ?: 0.0,
                p99Ms = (o["p99Ms"] as? Number)?.toDouble() ?: 0.0,
                maxMs = (o["maxMs"] as? Number)?.toDouble() ?: 0.0,
                avgMs = (o["avgMs"] as? Number)?.toDouble() ?: 0.0,
                budgetMs = (o["budgetMs"] as? Number)?.toDouble() ?: defaultBudgetMs,
                overBudgetCount = numLong(o["overBudgetCount"]),
            )
        }
    }
}
