package io.silan.ime.ai

import android.content.Context
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanPairingPrefs

/** Unified AI backend abstraction: M3 uses [OpenAiCompatBackend], M5 adds SilanPairedBackend. */
interface AiBackend {
    val id: String
    val capabilities: AiCapabilities

    /**
     * Starts a streaming text generation request.
     * - Calling [AiCallHandle.cancel] immediately aborts the underlying HTTP call.
     * - Listener callbacks may fire on background threads; callers must marshal to UI thread.
     */
    fun stream(
        request: AiTaskRequest,
        listener: AiStreamListener,
    ): AiCallHandle

    /** Minimal probe used by the settings screen to measure TTFT and diagnose config errors. */
    fun healthCheck(onResult: (Result<AiHealthStatus>) -> Unit): AiCallHandle
}

data class AiCapabilities(
    val supportsStreaming: Boolean = true,
    val supportsPersonalMemory: Boolean = false,
    val supportsCitations: Boolean = false,
    val supportsTypingTelemetry: Boolean = false,
)

data class AiHealthStatus(
    val ttftMs: Long,
    val totalMs: Long,
    val model: String,
)

enum class AppScene(val label: String, val metricTag: String) {
    CHAT("聊天", "chat"),
    EMAIL("邮件", "email"),
    NOTE("笔记", "note"),
    CODE("代码", "code"),
    BROWSER("浏览器", "browser"),
    GENERAL("通用", "general"),
}

enum class RewriteAction(val label: String, val metricTag: String) {
    POLISH("润色", "polish"),
    TRANSLATE("翻译", "translate"),
    SHORTEN("缩短", "shorten"),
    TONE("换语气", "tone"),
    CLIPBOARD_TRANSLATE("翻译", "clipboard_translate"),
    CLIPBOARD_SUMMARIZE("总结", "clipboard_summarize"),
    ;

    val isClipboardAction: Boolean
        get() = this == CLIPBOARD_TRANSLATE || this == CLIPBOARD_SUMMARIZE
}

enum class TonePreset(val label: String, val metricTag: String) {
    FORMAL("更正式", "formal"),
    CASUAL("更口语", "casual"),
    POLITE("更委婉", "polite"),
    DIRECT("更直接", "direct"),
}

/** Lightweight vs primary model tier for standalone OpenAI-compatible cost/latency routing. */
enum class AiModelTier(val metricTag: String) {
    FAST("fast"),
    SMART("smart"),
}

/** Role inside a multi-turn Ask Silan conversation. */
enum class AskChatRole {
    USER,
    ASSISTANT,
}

/** Compact historical turn sent with [AiTaskRequest.AskSilan] for multi-turn memory. */
data class AskChatTurn(
    val role: AskChatRole,
    val text: String,
) {
    override fun toString(): String = "AskChatTurn(role=$role, chars=${text.length})"
}

/** Protocol-agnostic semantic task request so M5 can delegate prompt assembly to a Silan server. */
sealed interface AiTaskRequest {
    val context: AiEditorContext
    val clientRequestId: String

    data class Rewrite(
        override val context: AiEditorContext,
        override val clientRequestId: String,
        val selectedText: String,
        val action: RewriteAction,
        val tonePreset: TonePreset? = null,
        val previousDraft: String? = null,
        val targetLanguage: String? = null,
    ) : AiTaskRequest {
        override fun toString(): String =
            "Rewrite(id=$clientRequestId, action=$action, tone=$tonePreset, targetLang=$targetLanguage, chars=${selectedText.length})"
    }

    data class Complete(
        override val context: AiEditorContext,
        override val clientRequestId: String,
        val prefixBeforeCursor: String,
    ) : AiTaskRequest {
        override fun toString(): String =
            "Complete(id=$clientRequestId, prefixChars=${prefixBeforeCursor.length})"
    }

    data class AskSilan(
        override val context: AiEditorContext,
        override val clientRequestId: String,
        val instruction: String,
        val selectedText: String? = null,
        val quotedClipboard: String? = null,
        val previousDraft: String? = null,
        val makeShorter: Boolean = false,
        val conversationHistory: List<AskChatTurn> = emptyList(),
    ) : AiTaskRequest {
        override fun toString(): String =
            "AskSilan(id=$clientRequestId, instructionChars=${instruction.length}, selectedChars=${selectedText?.length ?: 0}, hasClipboard=${!quotedClipboard.isNullOrEmpty()}, makeShorter=$makeShorter, historyTurns=${conversationHistory.size})"
    }

    data class VoicePolish(
        override val context: AiEditorContext,
        override val clientRequestId: String,
        val rawTranscript: String,
    ) : AiTaskRequest {
        override fun toString(): String =
            "VoicePolish(id=$clientRequestId, chars=${rawTranscript.length})"
    }

    /** Recommended cost/latency model tier for standalone OpenAI-compatible routing. */
    fun recommendedModelTier(): AiModelTier = when (this) {
        is Complete -> AiModelTier.FAST
        is VoicePolish -> AiModelTier.FAST
        is Rewrite -> when (action) {
            RewriteAction.POLISH,
            RewriteAction.TRANSLATE,
            RewriteAction.SHORTEN,
            RewriteAction.CLIPBOARD_TRANSLATE,
            RewriteAction.CLIPBOARD_SUMMARIZE,
            -> AiModelTier.FAST
            RewriteAction.TONE -> AiModelTier.SMART
        }
        is AskSilan -> AiModelTier.SMART
    }

    /** Returns a copy with all app-identifying context fields stripped for third-party fallback. */
    fun strippedForThirdParty(): AiTaskRequest {
        val stripped = context.strippedForThirdParty()
        if (stripped === context) return this
        return when (this) {
            is Rewrite -> copy(context = stripped)
            is Complete -> copy(context = stripped)
            is AskSilan -> copy(context = stripped)
            is VoicePolish -> copy(context = stripped)
        }
    }
}

data class AiEditorContext(
    val scene: AppScene,
    val textBeforeCursor: String,
    val textAfterCursor: String,
    val localeHint: String = "zh-CN",
    /** Only for M5 paired Silan servers when opted in; M3 third-party APIs must never send this. */
    val localPackageHint: String? = null,
    /** Human-readable app label (e.g. "微信"), sent only to paired Silan when opted in. */
    val appName: String? = null,
) {
    fun strippedForThirdParty(): AiEditorContext =
        if (localPackageHint == null && appName == null) {
            this
        } else {
            copy(localPackageHint = null, appName = null)
        }

    override fun toString(): String =
        "AiEditorContext(scene=$scene, beforeChars=${textBeforeCursor.length}, afterChars=${textAfterCursor.length}, locale=$localeHint)"
}

interface AiStreamListener {
    fun onDelta(textChunk: String)
    fun onComplete(result: AiCompletedResult)
    fun onError(error: AiError)
}

data class AiCompletedResult(
    val fullText: String,
    val citations: List<String> = emptyList(),
    val usage: AiTokenUsage? = null,
    val ttftMs: Long,
    val totalMs: Long,
) {
    override fun toString(): String =
        "AiCompletedResult(chars=${fullText.length}, citations=${citations.size}, usage=$usage, ttftMs=$ttftMs, totalMs=$totalMs)"
}

data class AiTokenUsage(
    val promptTokens: Int,
    val completionTokens: Int,
    val cachedPromptTokens: Int = 0,
)

interface AiCallHandle {
    fun cancel()
}

sealed class AiError(
    val retryable: Boolean,
    val userMessage: String,
    val errorCategory: String,
) : Exception(userMessage) {
    class Unauthorized : AiError(false, "API 密钥无效或已过期，请检查设置", "unauthorized")

    class QuotaExceeded : AiError(false, "账户额度不足或余额已耗尽，请检查账单", "quota_exceeded")

    class RateLimited(val retryAfterSec: Int? = null) :
        AiError(true, "请求过于频繁，请稍后再试", "rate_limited")

    class Timeout(val stage: String) :
        AiError(true, "响应超时，请稍后重试", "timeout_$stage")

    class NetworkOffline : AiError(false, "网络不通，请检查网络或接口地址", "network_offline")

    class ModelUnsupported(val detail: String) :
        AiError(false, "模型名错误或接口不兼容：$detail", "model_unsupported")

    class ServerError(val httpCode: Int) :
        AiError(true, "服务暂时不可用（$httpCode）", "server_$httpCode")

    class Cancelled : AiError(false, "", "cancelled")

    class Unknown(val code: String) : AiError(false, "生成失败，请重试", "unknown_$code")

    override fun toString(): String = "${javaClass.simpleName}(category=$errorCategory, retryable=$retryable)"
}

enum class AiBackendMode {
    OFF,
    OPENAI_COMPAT,
    SILAN_PAIRED,
}

/** Routes callers to the active [AiBackend]; returns null when neither Silan nor a custom endpoint is configured. */
object AiBackendProvider {
    private val silanCircuitBreaker = SilanCircuitBreaker()

    @Volatile
    private var sharedAuthClient: SilanAuthClient? = null

    private fun authClient(context: Context): SilanAuthClient =
        sharedAuthClient ?: synchronized(this) {
            sharedAuthClient ?: SilanAuthClient.create(context.applicationContext)
                .also { sharedAuthClient = it }
        }

    fun isSilanPairedAndReady(context: Context): Boolean {
        val record = SilanPairingPrefs.create(context).load()
        if (!record.isPaired || !record.preferSilanAi) return false
        if (record.grantedScopes.isNotEmpty() && SilanAuthClient.SCOPE_IME_ASSIST !in record.grantedScopes) {
            return false
        }
        val secrets = SecretStore.create(context)
        return secrets.hasSilanAccessToken() || secrets.hasSilanRefreshToken()
    }

    fun currentMode(context: Context): AiBackendMode = when {
        isSilanPairedAndReady(context) -> AiBackendMode.SILAN_PAIRED
        AiPrefs.isConfigured(context) -> AiBackendMode.OPENAI_COMPAT
        else -> AiBackendMode.OFF
    }

    /** True when either a paired Silan environment or the user's own OpenAI-compatible endpoint is ready. */
    fun isConfigured(context: Context): Boolean = currentMode(context) != AiBackendMode.OFF

    /** Clears any active 60-second Silan circuit-breaker cooldown (e.g. after pairing or health probe succeeds). */
    fun resetSilanCooldown() {
        silanCircuitBreaker.reset()
    }

    fun createOrNull(
        context: Context,
        logger: AiMetricsLogger = AiMetricsLogger.forContext(context),
    ): AiBackend? {
        val appCtx = context.applicationContext
        val silanReady = isSilanPairedAndReady(appCtx)
        val openAiConfig = AiPrefs.loadConfig(appCtx)

        if (!silanReady && openAiConfig == null) return null

        val silanBackend = if (silanReady) {
            SilanPairedBackend(
                authClient = authClient(appCtx),
                metricsLogger = logger,
            )
        } else {
            null
        }
        val fallbackBackend = openAiConfig?.let {
            OpenAiCompatBackend(config = it, metricsLogger = logger)
        }

        return RoutingAiBackend(
            silanBackend = silanBackend,
            fallbackBackend = fallbackBackend,
            preferSilan = silanReady,
            circuitBreaker = silanCircuitBreaker,
        )
    }
}
