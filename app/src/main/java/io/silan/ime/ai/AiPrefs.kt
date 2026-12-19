package io.silan.ime.ai

import android.content.Context
import android.content.SharedPreferences
import java.net.URI
import java.util.Locale

enum class ThinkingMode {
    /** Alibaba DashScope compatible mode: `"enable_thinking": false`. */
    DASHSCOPE_DISABLE,

    /** Volcengine Ark / DeepSeek / Zhipu GLM: `"thinking": {"type": "disabled"}`. */
    THINKING_OBJECT_DISABLE,

    /** Infer from host; unknown gateways omit non-standard thinking fields. */
    AUTO_DETECT,

    /** Do not inject any thinking parameter. */
    NONE,
}

enum class AiProviderPreset(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val modelHint: String,
    val thinkingMode: ThinkingMode,
) {
    DASHSCOPE(
        id = "dashscope",
        displayName = "阿里云百炼",
        defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "",
        modelHint = "qwen-flash",
        thinkingMode = ThinkingMode.DASHSCOPE_DISABLE,
    ),
    ARK(
        id = "ark",
        displayName = "火山方舟（豆包）",
        defaultBaseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "",
        modelHint = "doubao-seed-1-6-flash-250828 或 ep-xxx",
        thinkingMode = ThinkingMode.THINKING_OBJECT_DISABLE,
    ),
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultModel = "",
        modelHint = "deepseek-flash",
        thinkingMode = ThinkingMode.THINKING_OBJECT_DISABLE,
    ),
    ZHIPU(
        id = "zhipu",
        displayName = "智谱",
        defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "",
        modelHint = "glm-4.5-flash",
        thinkingMode = ThinkingMode.THINKING_OBJECT_DISABLE,
    ),
    CUSTOM(
        id = "custom",
        displayName = "自定义（OpenAI 兼容）",
        defaultBaseUrl = "",
        defaultModel = "",
        modelHint = "填写模型名称",
        thinkingMode = ThinkingMode.AUTO_DETECT,
    ),
    ;

    companion object {
        // No vendor or model is preselected; presets only fill in a known endpoint.
        val DEFAULT: AiProviderPreset = CUSTOM

        fun byId(id: String?): AiProviderPreset =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

data class AiEndpointConfig(
    val preset: AiProviderPreset = AiProviderPreset.DEFAULT,
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val completionEnabled: Boolean = true,
    /** Optional lighter/cheaper model for fast tasks (complete, voice polish, simple rewrite). */
    val fastModel: String = "",
) {
    val effectiveThinkingMode: ThinkingMode
        get() = AiPrefs.resolveThinkingMode(baseUrl = baseUrl, configured = preset.thinkingMode)

    fun modelForTier(tier: AiModelTier): String =
        if (tier == AiModelTier.FAST && fastModel.isNotBlank()) fastModel.trim() else model

    override fun toString(): String =
        "AiEndpointConfig(preset=${preset.id}, baseUrl=$baseUrl, model=$model, fastModel=$fastModel, hasKey=${apiKey.isNotEmpty()}, completionEnabled=$completionEnabled)"
}

/**
 * Non-secret AI settings stored in `silan_ime_ai_prefs`.
 * API keys live exclusively in [SecretStore] (Android Keystore AES-256-GCM).
 */
object AiPrefs {
    private const val PREFS_NAME = "silan_ime_ai_prefs"
    const val KEY_PRESET_ID = "preset_id"
    const val KEY_BASE_URL = "base_url"
    const val KEY_MODEL = "model"
    const val KEY_FAST_MODEL = "fast_model"
    const val KEY_COMPLETION_ENABLED = "completion_enabled"
    const val KEY_COMPLETION_DAILY_LIMIT = "completion_daily_limit"
    const val KEY_COMPLETION_DAILY_DATE = "completion_daily_date"
    const val KEY_COMPLETION_DAILY_COUNT = "completion_daily_count"
    const val DEFAULT_COMPLETION_DAILY_LIMIT = 150

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun preset(context: Context): AiProviderPreset =
        AiProviderPreset.byId(prefs(context).getString(KEY_PRESET_ID, AiProviderPreset.DEFAULT.id))

    fun baseUrl(context: Context): String {
        val sp = prefs(context)
        val saved = sp.getString(KEY_BASE_URL, null)
        return saved ?: preset(context).defaultBaseUrl
    }

    fun model(context: Context): String {
        val sp = prefs(context)
        val saved = sp.getString(KEY_MODEL, null)
        return saved ?: preset(context).defaultModel
    }

    fun fastModel(context: Context): String =
        prefs(context).getString(KEY_FAST_MODEL, null).orEmpty()

    /** Enabled by default once an API key is configured; takes effect in Task 3. */
    fun isCompletionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_COMPLETION_ENABLED, true)

    fun setCompletionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_COMPLETION_ENABLED, enabled).apply()
    }

    fun completionDailyLimit(context: Context): Int =
        prefs(context).getInt(KEY_COMPLETION_DAILY_LIMIT, DEFAULT_COMPLETION_DAILY_LIMIT)

    fun completionDailyQuotaStore(context: Context): CompletionDailyQuotaStore =
        SharedPrefsCompletionDailyQuotaStore(prefs(context))

    fun hasApiKey(context: Context): Boolean = SecretStore.create(context).hasApiKey()

    /**
     * Fast check used by the keyboard UI: when false, no AI entry points or chips are shown.
     */
    fun isConfigured(context: Context): Boolean {
        val url = baseUrl(context).trim()
        val modelName = model(context).trim()
        return isValidEndpointUrl(url) && modelName.isNotEmpty() && hasApiKey(context)
    }

    fun saveEndpoint(
        context: Context,
        preset: AiProviderPreset,
        baseUrl: String,
        model: String,
        fastModel: String = fastModel(context),
    ) {
        prefs(context).edit()
            .putString(KEY_PRESET_ID, preset.id)
            .putString(KEY_BASE_URL, baseUrl.trim())
            .putString(KEY_MODEL, model.trim())
            .putString(KEY_FAST_MODEL, fastModel.trim())
            .apply()
    }

    fun saveApiKey(context: Context, apiKey: String): Boolean =
        SecretStore.create(context).writeApiKey(apiKey)

    fun clearApiKey(context: Context) {
        SecretStore.create(context).clearApiKey()
    }

    fun loadConfig(context: Context): AiEndpointConfig? {
        val url = baseUrl(context).trim()
        val modelName = model(context).trim()
        if (!isValidEndpointUrl(url) || modelName.isEmpty()) return null
        val key = SecretStore.create(context).readApiKey() ?: return null
        return AiEndpointConfig(
            preset = preset(context),
            baseUrl = url,
            model = modelName,
            apiKey = key,
            completionEnabled = isCompletionEnabled(context),
            fastModel = fastModel(context).trim(),
        )
    }

    /** Pure URL validator supporting http/https endpoints (including local gateways). */
    fun isValidEndpointUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.US)
            (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    /** Normalizes a base URL to the `/chat/completions` endpoint path. */
    fun normalizeChatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    /**
     * Resolves which thinking-disable parameter to inject based on endpoint host and preset.
     * Unknown custom gateways default to [ThinkingMode.NONE] so strict proxies do not reject requests.
     */
    fun resolveThinkingMode(
        baseUrl: String,
        configured: ThinkingMode = ThinkingMode.AUTO_DETECT,
    ): ThinkingMode {
        if (configured == ThinkingMode.NONE) return ThinkingMode.NONE
        val host = runCatching { URI(baseUrl.trim()).host?.lowercase(Locale.US) }.getOrNull().orEmpty()
        return when {
            host.contains("dashscope") -> ThinkingMode.DASHSCOPE_DISABLE
            host.contains("volces.com") || host.contains("volcengine.com") -> ThinkingMode.THINKING_OBJECT_DISABLE
            host.contains("deepseek.com") -> ThinkingMode.THINKING_OBJECT_DISABLE
            host.contains("bigmodel.cn") -> ThinkingMode.THINKING_OBJECT_DISABLE
            configured == ThinkingMode.DASHSCOPE_DISABLE -> ThinkingMode.DASHSCOPE_DISABLE
            configured == ThinkingMode.THINKING_OBJECT_DISABLE -> ThinkingMode.THINKING_OBJECT_DISABLE
            else -> ThinkingMode.NONE
        }
    }
}

private class SharedPrefsCompletionDailyQuotaStore(
    private val sp: SharedPreferences,
) : CompletionDailyQuotaStore {
    override fun countForDate(localDateKey: String): Int {
        val storedDate = sp.getString(AiPrefs.KEY_COMPLETION_DAILY_DATE, null)
        return if (storedDate == localDateKey) {
            sp.getInt(AiPrefs.KEY_COMPLETION_DAILY_COUNT, 0).coerceAtLeast(0)
        } else {
            0
        }
    }

    override fun incrementForDate(localDateKey: String): Int {
        val next = countForDate(localDateKey) + 1
        sp.edit()
            .putString(AiPrefs.KEY_COMPLETION_DAILY_DATE, localDateKey)
            .putInt(AiPrefs.KEY_COMPLETION_DAILY_COUNT, next)
            .apply()
        return next
    }
}
