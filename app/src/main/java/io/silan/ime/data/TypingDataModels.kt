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

/** Local event kinds mapped to Silan v0.3 `POST /api/ime/events` `ImeEventTypeSchema`. */
enum class TypingEventKind(
    val wireValue: String,
    val displayLabel: String,
    val imeEventType: String,
) {
    COMMITTED_TEXT("committed_text", "上屏文本", IME_TYPE_TYPING_CAPTURE),
    AI_ASK("ai_ask", "叫 Silan", IME_TYPE_TYPING_CAPTURE),
    AI_REWRITE("ai_rewrite", "AI 改写", IME_TYPE_TYPING_CAPTURE),
    VOICE_POLISH("voice_polish", "语音润色", IME_TYPE_VOICE_MEMO),
    AI_COMPLETION("ai_completion", "整句补全", IME_TYPE_TYPING_CAPTURE),
    ;

    companion object {
        const val IME_TYPE_TYPING_CAPTURE = "typing_capture"
        const val IME_TYPE_COMMITMENT_CANDIDATE = "commitment_candidate"
        const val IME_TYPE_VOICE_MEMO = "voice_memo"

        fun byWireValue(value: String?): TypingEventKind? =
            entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * One captured typing or AI-interaction event awaiting upload to the user's own Silan.
 *
 * [localPackageName] is stored in the local encrypted buffer so per-app exclusion can immediately
 * purge pending records for that app, and is sent in `appPackage` only when the user allows
 * including source app info (`includeAppNameInSync`). It is never exposed in exported JSON.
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

/** Zero-dependency JSON codecs for local encrypted storage, user export, and Silan v0.3 `/api/ime/events`. */
internal object TypingEventJson {
    const val REDACTED_APP_PACKAGE = "unknown"
    const val MAX_CLIENT_EVENT_ID_CHARS = 128
    const val MAX_IME_EVENT_TEXT_CHARS = 8_000
    const val MAX_IME_APP_PACKAGE_CHARS = 256

    /**
     * Encodes one record into the strict Silan v0.3 `POST /api/ime/events` JSON contract
     * (`ImeEventCreateRequestSchema`):
     * `{ "clientEventId", "type", "text", "appPackage", "capturedAtMs", "spaceId"?, "isSensitiveField": false }`.
     */
    fun encodeImeEventRequest(
        record: TypingEventRecord,
        includeAppName: Boolean = true,
        spaceId: String? = null,
    ): String? {
        val cleanId = sanitizeId(record.clientEventId) ?: return null
        val cleanText = truncateSafely(record.text.trim(), MAX_IME_EVENT_TEXT_CHARS)
        if (cleanText.isEmpty()) return null
        val appPackage = resolveWireAppPackage(record, includeAppName)
        val capturedAtMs = record.occurredAtMs.coerceAtLeast(0L)
        val cleanSpaceId = spaceId?.let(::sanitizeId)

        return buildString(cleanText.length + 180) {
            append('{')
            append("\"clientEventId\":").append(AiJson.quote(cleanId))
            append(",\"type\":").append(AiJson.quote(record.kind.imeEventType))
            append(",\"text\":").append(AiJson.quote(cleanText))
            append(",\"appPackage\":").append(AiJson.quote(appPackage))
            append(",\"capturedAtMs\":").append(capturedAtMs)
            if (cleanSpaceId != null) {
                append(",\"spaceId\":").append(AiJson.quote(cleanSpaceId))
            }
            append(",\"isSensitiveField\":false")
            append('}')
        }
    }

    fun encodeWireEvent(record: TypingEventRecord, includeAppName: Boolean = true): String =
        encodeImeEventRequest(record, includeAppName = includeAppName).orEmpty()

    private fun encodeExportEvent(record: TypingEventRecord): String = buildString(record.text.length + 160) {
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

    fun encodeExportDocument(events: List<TypingEventRecord>, exportedAtMs: Long): String = buildString {
        append("{\n")
        append("  \"exportedAt\": ").append(AiJson.quote(TypingIsoTime.formatUtc(exportedAtMs))).append(",\n")
        append("  \"count\": ").append(events.size).append(",\n")
        append("  \"events\": [")
        if (events.isNotEmpty()) {
            append('\n')
            for (i in events.indices) {
                append("    ").append(encodeExportEvent(events[i]))
                if (i < events.lastIndex) append(',')
                append('\n')
            }
            append("  ")
        }
        append("]\n}\n")
    }

    private fun resolveWireAppPackage(record: TypingEventRecord, includeAppName: Boolean): String {
        if (!includeAppName) return REDACTED_APP_PACKAGE
        val raw = record.localPackageName?.trim()?.takeIf { it.isNotEmpty() }
            ?: record.appLabel?.trim()?.takeIf { it.isNotEmpty() }
            ?: REDACTED_APP_PACKAGE
        return truncateSafely(raw, MAX_IME_APP_PACKAGE_CHARS).ifEmpty { REDACTED_APP_PACKAGE }
    }

    private fun sanitizeId(raw: String): String? {
        val cleaned = buildString(raw.length) {
            for (ch in raw.trim()) {
                if (ch.code >= 0x20 && ch.code != 0x7F) {
                    append(ch)
                }
            }
        }.trim()
        if (cleaned.isEmpty()) return null
        return truncateSafely(cleaned, MAX_CLIENT_EVENT_ID_CHARS)
    }

    private fun truncateSafely(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end)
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
