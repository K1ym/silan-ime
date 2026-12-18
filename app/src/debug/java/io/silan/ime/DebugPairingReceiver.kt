package io.silan.ime

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.silan.ime.ai.AiBackendProvider
import io.silan.ime.ai.AiCompletedResult
import io.silan.ime.ai.AiEditorContext
import io.silan.ime.ai.AiError
import io.silan.ime.ai.AiJson
import io.silan.ime.ai.AiPrefs
import io.silan.ime.ai.AiStreamListener
import io.silan.ime.ai.AiTaskRequest
import io.silan.ime.ai.AppScene
import io.silan.ime.ai.RewriteAction
import io.silan.ime.ai.SilanPairedBackend
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanNetworkPolicy
import io.silan.ime.pairing.SilanPairingParseResult
import io.silan.ime.pairing.SilanPairingPrefs
import io.silan.ime.pairing.SilanPairingUrlParser
import io.silan.ime.voice.VoicePrefs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Debug-only headless pairing & M5 end-to-end probe receiver (compiled and manifest-registered
 * strictly under `app/src/debug/`; completely absent from release builds).
 *
 * Security invariants:
 * - Only accepts loopback (`127.0.0.1`/`localhost`) and RFC 1918 / Tailscale private hosts.
 * - Never writes pairing URLs, one-time tokens, access/refresh tokens, or DPoP proofs to logcat or files.
 * - Prefer passing `pair_url_file` (basename inside app-private `filesDir`), which is deleted immediately on read.
 */
class DebugPairingReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_PAIR && action != ACTION_HEALTH && action != ACTION_PROBE_ASSIST) {
            return
        }

        val appCtx = context.applicationContext
        val pendingResult = goAsync()
        executor.execute {
            try {
                val outcome = when (action) {
                    ACTION_PAIR -> handlePair(appCtx, intent)
                    ACTION_HEALTH -> handleHealth(appCtx)
                    ACTION_PROBE_ASSIST -> handleProbeAssist(appCtx, intent)
                    else -> ProbeOutcome(ok = false, statusJson = errorJson(action, "unsupported_action", "Unsupported action"), logLine = "action=$action ok=false error=unsupported_action")
                }
                writePrivateStatusFile(appCtx, outcome.statusJson)
                Log.i(TAG, outcome.logLine)
                pendingResult.setResult(
                    if (outcome.ok) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                    outcome.statusJson,
                    null,
                )
            } catch (e: Exception) {
                val errJson = errorJson(action, "exception", e.javaClass.simpleName)
                writePrivateStatusFile(appCtx, errJson)
                Log.w(TAG, "action=$action ok=false error=exception(${e.javaClass.simpleName})")
                pendingResult.setResult(Activity.RESULT_CANCELED, errJson, null)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun handlePair(context: Context, intent: Intent): ProbeOutcome {
        val rawUrl = readPairingUrlFromIntent(context, intent)
            ?: return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PAIR, "missing_pair_url", "Provide pair_url_file or pair_url"),
                logLine = "action=$ACTION_PAIR ok=false error=missing_pair_url",
            )

        val target = when (val parsed = SilanPairingUrlParser.parse(rawUrl)) {
            is SilanPairingParseResult.Failure -> {
                val code = parsed.error.javaClass.simpleName
                return ProbeOutcome(
                    ok = false,
                    statusJson = errorJson(ACTION_PAIR, "parse_failed", code),
                    logLine = "action=$ACTION_PAIR ok=false error=parse_failed($code)",
                )
            }
            is SilanPairingParseResult.Success -> parsed.target
        }

        if (!isPrivateOrLoopbackUrl(target.serverBaseUrl)) {
            return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PAIR, "host_not_private", "Debug pairing only allows loopback/private hosts"),
                logLine = "action=$ACTION_PAIR ok=false error=host_not_private",
            )
        }

        // Preserve server-side grant.device_label (e.g. CLI --label) when no explicit override extra is given.
        val labelOverride = intent.getStringExtra(EXTRA_DEVICE_LABEL)?.trim() ?: ""
        val authClient = SilanAuthClient.create(context)
        return when (val res = authClient.pair(target, deviceLabelOverride = labelOverride)) {
            is SilanAuthResult.Failure -> {
                val errName = res.error.javaClass.simpleName
                ProbeOutcome(
                    ok = false,
                    statusJson = errorJson(ACTION_PAIR, errName, res.error.userMessage),
                    logLine = "action=$ACTION_PAIR ok=false error=$errName",
                )
            }
            is SilanAuthResult.Success -> {
                AiBackendProvider.resetSilanCooldown()
                val outcome = res.value
                val record = SilanPairingPrefs.create(context).load()
                val aiMode = AiBackendProvider.currentMode(context).name
                val aiConfigured = AiBackendProvider.isConfigured(context)
                val completionEnabled = AiPrefs.isCompletionEnabled(context)
                val voiceAutoPolish = VoicePrefs.isAutoPolishEnabled(context)
                val statusJson = buildString {
                    append('{')
                    append("\"action\":").append(AiJson.quote(ACTION_PAIR))
                    append(",\"ok\":true")
                    append(",\"status\":").append(AiJson.quote(record.status.id))
                    append(",\"serverBaseUrl\":").append(AiJson.quote(record.serverBaseUrl))
                    append(",\"deviceId\":").append(AiJson.quote(outcome.deviceId))
                    append(",\"compartmentId\":").append(AiJson.quote(outcome.compartmentId))
                    append(",\"authorityEpoch\":").append(outcome.authorityEpoch)
                    append(",\"selectedSpaceId\":").append(AiJson.quote(record.selectedSpaceId))
                    append(",\"allowedSpaceIds\":").append(jsonStringArray(record.allowedSpaceIds))
                    append(",\"grantedScopes\":").append(jsonStringArray(outcome.grantedScopes))
                    append(",\"healthOk\":").append(outcome.health?.ok == true)
                    append(",\"lastLatencyMs\":").append(record.lastLatencyMs)
                    append(",\"aiMode\":").append(AiJson.quote(aiMode))
                    append(",\"aiConfigured\":").append(aiConfigured)
                    append(",\"completionEnabled\":").append(completionEnabled)
                    append(",\"voiceAutoPolishEnabled\":").append(voiceAutoPolish)
                    append(",\"typingDataSyncEnabled\":").append(record.typingDataSyncEnabled)
                    append('}')
                }
                val logLine =
                    "action=$ACTION_PAIR ok=true server=${record.serverBaseUrl} deviceId=${outcome.deviceId} " +
                        "space=${record.selectedSpaceId} latencyMs=${record.lastLatencyMs} " +
                        "aiMode=$aiMode completion=$completionEnabled typingSync=${record.typingDataSyncEnabled}"
                ProbeOutcome(ok = true, statusJson = statusJson, logLine = logLine)
            }
        }
    }

    private fun handleHealth(context: Context): ProbeOutcome {
        val authClient = SilanAuthClient.create(context)
        return when (val res = authClient.checkHealth()) {
            is SilanAuthResult.Failure -> {
                val errName = res.error.javaClass.simpleName
                ProbeOutcome(
                    ok = false,
                    statusJson = errorJson(ACTION_HEALTH, errName, res.error.userMessage),
                    logLine = "action=$ACTION_HEALTH ok=false error=$errName",
                )
            }
            is SilanAuthResult.Success -> {
                AiBackendProvider.resetSilanCooldown()
                val health = res.value
                val record = SilanPairingPrefs.create(context).load()
                val statusJson = buildString {
                    append('{')
                    append("\"action\":").append(AiJson.quote(ACTION_HEALTH))
                    append(",\"ok\":true")
                    append(",\"serverBaseUrl\":").append(AiJson.quote(record.serverBaseUrl))
                    append(",\"protocolVersion\":").append(AiJson.quote(health.protocolVersion))
                    append(",\"authorityEpoch\":").append(health.authorityEpoch)
                    append(",\"latencyMs\":").append(health.latencyMs)
                    append(",\"selectedSpaceId\":").append(AiJson.quote(record.selectedSpaceId))
                    append(",\"grantedScopes\":").append(jsonStringArray(health.grantedScopes))
                    append('}')
                }
                ProbeOutcome(
                    ok = true,
                    statusJson = statusJson,
                    logLine = "action=$ACTION_HEALTH ok=true latencyMs=${health.latencyMs} epoch=${health.authorityEpoch}",
                )
            }
        }
    }

    private fun handleProbeAssist(context: Context, intent: Intent): ProbeOutcome {
        val prefs = SilanPairingPrefs.create(context).load()
        if (!prefs.isPaired) {
            return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PROBE_ASSIST, "not_paired", "Device is not paired"),
                logLine = "action=$ACTION_PROBE_ASSIST ok=false error=not_paired",
            )
        }
        if (!isPrivateOrLoopbackUrl(prefs.serverBaseUrl)) {
            return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PROBE_ASSIST, "host_not_private", "Paired server host is not private/loopback"),
                logLine = "action=$ACTION_PROBE_ASSIST ok=false error=host_not_private",
            )
        }

        val taskName = intent.getStringExtra(EXTRA_TASK)?.trim()?.lowercase(Locale.US).orEmpty().ifEmpty { "rewrite" }
        val customText = intent.getStringExtra(EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
        val request = buildProbeRequest(taskName, customText)
            ?: return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PROBE_ASSIST, "invalid_task", "Unsupported task: $taskName"),
                logLine = "action=$ACTION_PROBE_ASSIST ok=false error=invalid_task",
            )

        val authClient = SilanAuthClient.create(context)
        val backend = SilanPairedBackend(authClient = authClient)
        val latch = CountDownLatch(1)
        val deltaCount = AtomicInteger(0)
        val completedRef = AtomicReference<AiCompletedResult?>(null)
        val errorRef = AtomicReference<AiError?>(null)

        val handle = backend.stream(
            request = request,
            listener = object : AiStreamListener {
                override fun onDelta(textChunk: String) {
                    if (textChunk.isNotEmpty()) {
                        deltaCount.incrementAndGet()
                    }
                }

                override fun onComplete(result: AiCompletedResult) {
                    completedRef.set(result)
                    latch.countDown()
                }

                override fun onError(error: AiError) {
                    errorRef.set(error)
                    latch.countDown()
                }
            },
        )

        val finished = latch.await(ASSIST_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            handle.cancel()
            return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PROBE_ASSIST, "probe_timeout", "Assist probe timed out"),
                logLine = "action=$ACTION_PROBE_ASSIST ok=false task=$taskName error=probe_timeout",
            )
        }

        val err = errorRef.get()
        if (err != null) {
            return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PROBE_ASSIST, err.errorCategory, err.userMessage),
                logLine = "action=$ACTION_PROBE_ASSIST ok=false task=$taskName error=${err.errorCategory}",
            )
        }

        val result = completedRef.get()
            ?: return ProbeOutcome(
                ok = false,
                statusJson = errorJson(ACTION_PROBE_ASSIST, "empty_result", "No result received"),
                logLine = "action=$ACTION_PROBE_ASSIST ok=false task=$taskName error=empty_result",
            )

        val preview = sanitizePreview(result.fullText)
        val statusJson = buildString {
            append('{')
            append("\"action\":").append(AiJson.quote(ACTION_PROBE_ASSIST))
            append(",\"ok\":true")
            append(",\"task\":").append(AiJson.quote(taskName))
            append(",\"serverBaseUrl\":").append(AiJson.quote(prefs.serverBaseUrl))
            append(",\"selectedSpaceId\":").append(AiJson.quote(prefs.selectedSpaceId))
            append(",\"ttftMs\":").append(result.ttftMs)
            append(",\"totalMs\":").append(result.totalMs)
            append(",\"deltaCount\":").append(deltaCount.get())
            append(",\"outputChars\":").append(result.fullText.length)
            append(",\"citationsCount\":").append(result.citations.size)
            append(",\"outputPreview\":").append(AiJson.quote(preview))
            append('}')
        }
        val logLine =
            "action=$ACTION_PROBE_ASSIST ok=true task=$taskName ttftMs=${result.ttftMs} " +
                "totalMs=${result.totalMs} deltas=${deltaCount.get()} outputChars=${result.fullText.length} " +
                "citations=${result.citations.size}"
        return ProbeOutcome(ok = true, statusJson = statusJson, logLine = logLine)
    }

    private fun readPairingUrlFromIntent(context: Context, intent: Intent): String? {
        val fileName = intent.getStringExtra(EXTRA_PAIR_URL_FILE)?.trim()
        if (!fileName.isNullOrEmpty()) {
            val targetFile = resolveSafePairUrlFile(context.filesDir, fileName) ?: return null
            if (!targetFile.isFile) return null
            return try {
                targetFile.readText(StandardCharsets.UTF_8).trim().takeIf { it.isNotEmpty() }
            } finally {
                runCatching { targetFile.delete() }
            }
        }
        return intent.getStringExtra(EXTRA_PAIR_URL)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun writePrivateStatusFile(context: Context, statusJson: String) {
        runCatching {
            val outFile = File(context.filesDir, STATUS_FILE_NAME)
            outFile.writeText(statusJson + "\n", StandardCharsets.UTF_8)
        }
    }

    private data class ProbeOutcome(
        val ok: Boolean,
        val statusJson: String,
        val logLine: String,
    )

    companion object {
        private const val TAG = "SilanDebugPairing"

        const val ACTION_PAIR = "io.silan.ime.debug.ACTION_PAIR"
        const val ACTION_HEALTH = "io.silan.ime.debug.ACTION_HEALTH"
        const val ACTION_PROBE_ASSIST = "io.silan.ime.debug.ACTION_PROBE_ASSIST"

        const val EXTRA_PAIR_URL = "pair_url"
        const val EXTRA_PAIR_URL_FILE = "pair_url_file"
        const val EXTRA_DEVICE_LABEL = "device_label"
        const val EXTRA_TASK = "task"
        const val EXTRA_TEXT = "text"

        const val STATUS_FILE_NAME = "debug_pairing_status.json"

        private const val ASSIST_PROBE_TIMEOUT_SECONDS = 20L
        private const val MAX_PREVIEW_CHARS = 180
        private val SAFE_FILENAME_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")

        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "silan-debug-pairing").apply { isDaemon = true }
        }

        /** Debug receiver strictly restricts targets to loopback/RFC1918/Tailscale private hosts (even over HTTPS). */
        internal fun isPrivateOrLoopbackUrl(url: String): Boolean {
            val parsed = url.trim().toHttpUrlOrNull() ?: return false
            return SilanNetworkPolicy.isCleartextAllowedHost(parsed.host)
        }

        /** Resolves a basename-only file under [filesDir], rejecting any directory traversal or nested paths. */
        internal fun resolveSafePairUrlFile(filesDir: File, fileName: String): File? {
            val trimmed = fileName.trim()
            if (trimmed == "." || trimmed == ".." || !SAFE_FILENAME_REGEX.matches(trimmed)) {
                return null
            }
            val candidate = File(filesDir, trimmed)
            val baseCanonical = runCatching { filesDir.canonicalPath }.getOrNull() ?: return null
            val candCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
            if (!candCanonical.startsWith(baseCanonical + File.separator)) {
                return null
            }
            return candidate
        }

        internal fun buildProbeRequest(taskName: String, customText: String?): AiTaskRequest? {
            val reqId = "dbg-${UUID.randomUUID()}"
            val ctx = AiEditorContext(
                scene = AppScene.CHAT,
                textBeforeCursor = "",
                textAfterCursor = "",
                localeHint = "zh-CN",
            )
            return when (taskName) {
                "rewrite" -> AiTaskRequest.Rewrite(
                    context = ctx,
                    clientRequestId = reqId,
                    selectedText = customText ?: "今天下午三点我们开个会把方案确定一下",
                    action = RewriteAction.POLISH,
                )
                "ask_silan" -> AiTaskRequest.AskSilan(
                    context = ctx,
                    clientRequestId = reqId,
                    instruction = customText ?: "用简短自然的一句话回复：收到，下午三点会议室见。",
                )
                "complete" -> {
                    val prefix = customText ?: "今天下午三点我们在"
                    AiTaskRequest.Complete(
                        context = ctx.copy(textBeforeCursor = prefix),
                        clientRequestId = reqId,
                        prefixBeforeCursor = prefix,
                    )
                }
                "voice_polish" -> AiTaskRequest.VoicePolish(
                    context = ctx,
                    clientRequestId = reqId,
                    rawTranscript = customText ?: "嗯那个今天下午三点吧咱们开个会把方案定下来",
                )
                else -> null
            }
        }

        internal fun sanitizePreview(text: String): String {
            val compact = text.replace('\r', ' ').replace('\n', ' ').trim()
            return if (compact.length <= MAX_PREVIEW_CHARS) {
                compact
            } else {
                compact.substring(0, MAX_PREVIEW_CHARS) + "…"
            }
        }

        private fun errorJson(action: String, code: String, message: String): String =
            """{"action":${AiJson.quote(action)},"ok":false,"error":${AiJson.quote(code)},"message":${AiJson.quote(message)}}"""

        private fun jsonStringArray(values: Collection<String>): String = buildString {
            append('[')
            values.sorted().forEachIndexed { idx, value ->
                if (idx > 0) append(',')
                append(AiJson.quote(value))
            }
            append(']')
        }
    }
}
