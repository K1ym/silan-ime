package io.silan.ime.data

import io.silan.ime.ai.AiJson
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Typing data collection tier. */
enum class TypingSyncTier(val id: String, val label: String) {
    OFF("off", "关闭"),
    AI_ONLY("ai_only", "仅 AI"),
    STANDARD("standard", "常规与 AI"),
    ;

    companion object {
        fun byId(id: String?): TypingSyncTier =
            entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

/** Wire event kinds shared with Silan's `POST /api/ime/events` endpoint. */
enum class TypingEventKind(val wireValue: String, val displayLabel: String) {
    COMMITTED_TEXT("committed_text", "上屏文本"),
    AI_ASK("ai_ask", "叫 Silan"),
    AI_REWRITE("ai_rewrite", "AI 改写"),
    VOICE_POLISH("voice_polish", "语音润色"),
    AI_COMPLETION("ai_completion", "整句补全"),
    ;

    companion object {
        fun byWireValue(value: String?): TypingEventKind? =
            entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * One captured typing or AI-interaction event awaiting upload to the user's own Silan.
 *
 * [localPackageName] is stored exclusively in the local encrypted buffer so per-app exclusion
 * can immediately purge pending records for that app; it is never serialized to the network
 * payload or exported JSON.
 *
 * [toString] redacts all user text, app names, package names, and metadata.
 */
data class TypingEventRecord(
    val clientEventId: String,
    val kind: TypingEventKind,
    val scene: String,
    val appLabel: String?,
    val text: String,
    val meta: Map<String, String> = emptyMap(),
    val occurredAtMs: Long,
    val localPackageName: String? = null,
) {
    override fun toString(): String =
        "TypingEventRecord(id=$clientEventId, kind=${kind.wireValue}, scene=$scene, hasAppLabel=${!appLabel.isNullOrBlank()}, textLen=${text.length}, occurredAtMs=$occurredAtMs)"
}

/** Local-only recent non-sensitive app entry used to populate the excluded-apps picker. */
data class RecentAppEntry(
    val packageName: String,
    val appLabel: String,
    val lastUsedAtMs: Long,
) {
    override fun toString(): String = "RecentAppEntry(lastUsedAtMs=$lastUsedAtMs)"
}

/** Snapshot of the bounded encrypted local buffer's current occupancy. */
data class TypingBufferStats(
    val count: Int = 0,
    val totalBytes: Long = 0L,
    val oldestOccurredAtMs: Long? = null,
)

/** UTC ISO-8601 timestamp formatter compatible with minSdk 23 and pure JVM unit tests. */
internal object TypingIsoTime {
    private val formatter: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
    }

    fun formatUtc(epochMs: Long): String = formatter.get()!!.format(Date(epochMs))
}

/** Zero-dependency JSON codecs for local encrypted storage and `/api/ime/events` payloads. */
internal object TypingEventJson {
    fun encodeWireEvent(record: TypingEventRecord): String = buildString(record.text.length + 160) {
        append('{')
        append("\"clientEventId\":").append(AiJson.quote(record.clientEventId))
        append(",\"kind\":").append(AiJson.quote(record.kind.wireValue))
        append(",\"scene\":").append(AiJson.quote(record.scene))
        append(",\"appLabel\":")
        if (record.appLabel.isNullOrBlank()) {
            append("null")
        } else {
            append(AiJson.quote(record.appLabel))
        }
        append(",\"text\":").append(AiJson.quote(record.text))
        append(",\"meta\":")
        appendStringMap(this, record.meta)
        append(",\"occurredAt\":").append(AiJson.quote(TypingIsoTime.formatUtc(record.occurredAtMs)))
        append('}')
    }

    fun encodeLocalRecord(record: TypingEventRecord): String = buildString(record.text.length + 200) {
        append('{')
        append("\"clientEventId\":").append(AiJson.quote(record.clientEventId))
        append(",\"kind\":").append(AiJson.quote(record.kind.wireValue))
        append(",\"scene\":").append(AiJson.quote(record.scene))
        append(",\"appLabel\":")
        if (record.appLabel.isNullOrBlank()) append("null") else append(AiJson.quote(record.appLabel))
        append(",\"text\":").append(AiJson.quote(record.text))
        append(",\"meta\":")
        appendStringMap(this, record.meta)
        append(",\"occurredAtMs\":").append(record.occurredAtMs)
        append(",\"localPackageName\":")
        if (record.localPackageName.isNullOrBlank()) {
            append("null")
        } else {
            append(AiJson.quote(record.localPackageName))
        }
        append('}')
    }

    fun decodeLocalRecord(json: String): TypingEventRecord? {
        val obj = AiJson.parseObjectOrNull(json) ?: return null
        val id = (obj["clientEventId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val kind = TypingEventKind.byWireValue(obj["kind"] as? String) ?: return null
        val scene = (obj["scene"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "general"
        val appLabel = (obj["appLabel"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val text = (obj["text"] as? String)?.takeIf { it.isNotEmpty() } ?: return null
        val occurredAtMs = (obj["occurredAtMs"] as? Number)?.toLong() ?: return null
        val localPkg = (obj["localPackageName"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val rawMeta = obj["meta"] as? Map<*, *>
        val meta = if (rawMeta != null && rawMeta.isNotEmpty()) {
            val out = LinkedHashMap<String, String>(rawMeta.size)
            for ((k, v) in rawMeta) {
                if (k is String && v is String) {
                    out[k] = v
                }
            }
            out
        } else {
            emptyMap()
        }
        return TypingEventRecord(
            clientEventId = id,
            kind = kind,
            scene = scene,
            appLabel = appLabel,
            text = text,
            meta = meta,
            occurredAtMs = occurredAtMs,
            localPackageName = localPkg,
        )
    }

    fun encodeBatchPayload(events: List<TypingEventRecord>): String = buildString {
        append("{\"events\":[")
        for (i in events.indices) {
            if (i > 0) append(',')
            append(encodeWireEvent(events[i]))
        }
        append("]}")
    }

    fun encodeExportDocument(events: List<TypingEventRecord>, exportedAtMs: Long): String = buildString {
        append("{\n")
        append("  \"exportedAt\": ").append(AiJson.quote(TypingIsoTime.formatUtc(exportedAtMs))).append(",\n")
        append("  \"count\": ").append(events.size).append(",\n")
        append("  \"events\": [")
        if (events.isNotEmpty()) {
            append('\n')
            for (i in events.indices) {
                append("    ").append(encodeWireEvent(events[i]))
                if (i < events.lastIndex) append(',')
                append('\n')
            }
            append("  ")
        }
        append("]\n}\n")
    }

    private fun appendStringMap(sb: StringBuilder, map: Map<String, String>) {
        sb.append('{')
        var first = true
        for ((k, v) in map) {
            if (!first) sb.append(',')
            first = false
            sb.append(AiJson.quote(k)).append(':').append(AiJson.quote(v))
        }
        sb.append('}')
    }
}
