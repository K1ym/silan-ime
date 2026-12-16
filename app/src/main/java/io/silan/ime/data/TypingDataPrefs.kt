package io.silan.ime.data

import android.content.Context
import android.content.SharedPreferences
import io.silan.ime.ai.AiJson
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanPairingPrefs
import io.silan.ime.pairing.SilanPairingRecord
import java.util.Calendar
import java.util.Locale

internal interface TypingKeyValueStore {
    fun getString(key: String, default: String): String
    fun getLong(key: String, default: Long): Long
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getStringSet(key: String): Set<String>
    fun edit(block: TypingKeyValueEditor.() -> Unit)
}

internal interface TypingKeyValueEditor {
    fun putString(key: String, value: String)
    fun putLong(key: String, value: Long)
    fun putBoolean(key: String, value: Boolean)
    fun putStringSet(key: String, values: Set<String>)
    fun remove(key: String)
}

/**
 * Typing data & privacy preferences.
 *
 * Reuses [SilanPairingPrefs] as the single source of truth for the explicit opt-in flag
 * (`typing_data_sync_enabled`, default OFF) and the app-name toggle
 * (`include_app_name_in_sync`, default ON).
 */
class TypingDataPrefs internal constructor(
    private val pairingPrefs: SilanPairingPrefs,
    private val store: TypingKeyValueStore,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    /** Effective tier: always [TypingSyncTier.OFF] when the opt-in preference is disabled. */
    fun effectiveTier(): TypingSyncTier {
        if (!pairingPrefs.isTypingDataSyncEnabled()) return TypingSyncTier.OFF
        val stored = store.getString(KEY_ACTIVE_TIER, TypingSyncTier.STANDARD.id)
        return when (stored) {
            TypingSyncTier.AI_ONLY.id -> TypingSyncTier.AI_ONLY
            else -> TypingSyncTier.STANDARD
        }
    }

    /** Updates the sync tier, keeping [SilanPairingPrefs.isTypingDataSyncEnabled] in sync. */
    fun setTier(tier: TypingSyncTier) {
        if (tier == TypingSyncTier.OFF) {
            pairingPrefs.setTypingDataSyncEnabled(false)
            return
        }
        store.edit {
            putString(KEY_ACTIVE_TIER, tier.id)
            putLong(KEY_PAUSED_UNTIL_MS, 0L)
        }
        pairingPrefs.setTypingDataSyncEnabled(true)
    }

    fun isIncludeAppNameEnabled(): Boolean = pairingPrefs.isIncludeAppNameInSync()

    fun setIncludeAppNameEnabled(enabled: Boolean) {
        pairingPrefs.setIncludeAppNameInSync(enabled)
    }

    fun isWifiOnly(): Boolean = store.getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(enabled: Boolean) {
        store.edit { putBoolean(KEY_WIFI_ONLY, enabled) }
    }

    fun pausedUntilMs(): Long = store.getLong(KEY_PAUSED_UNTIL_MS, 0L)

    fun isPaused(nowMs: Long = clockMs()): Boolean = pausedUntilMs() > nowMs

    fun pauseForMillis(durationMs: Long) {
        if (durationMs <= 0L) return
        val until = clockMs() + durationMs
        store.edit { putLong(KEY_PAUSED_UNTIL_MS, until) }
    }

    fun pauseOneHour() = pauseForMillis(ONE_HOUR_MS)

    fun pauseUntilTomorrow() {
        val cal = Calendar.getInstance().apply {
            timeInMillis = clockMs()
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        store.edit { putLong(KEY_PAUSED_UNTIL_MS, cal.timeInMillis) }
    }

    fun resume() {
        store.edit { putLong(KEY_PAUSED_UNTIL_MS, 0L) }
    }

    fun hasMemoryWriteScope(record: SilanPairingRecord = pairingPrefs.load()): Boolean =
        record.grantedScopes.isEmpty() || SilanAuthClient.SCOPE_IME_MEMORY_WRITE in record.grantedScopes

    /**
     * True only when paired, explicitly opted-in, granted `ime:memory:write` (or scope list
     * absent), tier != OFF, and not currently paused.
     */
    fun isCaptureActive(nowMs: Long = clockMs()): Boolean {
        val record = pairingPrefs.load()
        if (!record.isPaired) return false
        if (!record.typingDataSyncEnabled) return false
        if (!hasMemoryWriteScope(record)) return false
        if (isPaused(nowMs)) return false
        return effectiveTier() != TypingSyncTier.OFF
    }

    fun userExcludedPackages(): Set<String> =
        store.getStringSet(KEY_USER_EXCLUDED_PACKAGES)
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()

    fun isPackageExcluded(packageName: String?): Boolean {
        val normalized = normalizePackage(packageName) ?: return false
        if (EditorSensitivity.isHardBlockedTypingPackage(normalized)) return true
        return normalized in userExcludedPackages()
    }

    fun excludePackage(packageName: String): Boolean {
        val normalized = normalizePackage(packageName) ?: return false
        if (EditorSensitivity.isHardBlockedTypingPackage(normalized)) return false
        val current = userExcludedPackages()
        if (normalized in current) return false
        store.edit { putStringSet(KEY_USER_EXCLUDED_PACKAGES, current + normalized) }
        return true
    }

    fun includePackage(packageName: String): Boolean {
        val normalized = normalizePackage(packageName) ?: return false
        val current = userExcludedPackages()
        if (normalized !in current) return false
        store.edit { putStringSet(KEY_USER_EXCLUDED_PACKAGES, current - normalized) }
        return true
    }

    fun lastSyncedAtMs(): Long = store.getLong(KEY_LAST_SYNCED_AT_MS, 0L)

    fun setLastSyncedAtMs(timestampMs: Long) {
        store.edit { putLong(KEY_LAST_SYNCED_AT_MS, timestampMs) }
    }

    /**
     * Records a local-only recent non-sensitive app for the settings exclusion picker.
     * Writes nothing to disk when not paired or sync is disabled.
     */
    fun recordRecentApp(packageName: String, appLabel: String, nowMs: Long = clockMs()) {
        val record = pairingPrefs.load()
        if (!record.isPaired || !record.typingDataSyncEnabled) return
        val normalized = normalizePackage(packageName) ?: return
        if (EditorSensitivity.isHardBlockedTypingPackage(normalized)) return
        val cleanLabel = appLabel.trim().ifEmpty { normalized }

        val existing = recentApps().filterNot { it.packageName == normalized }.toMutableList()
        existing.add(0, RecentAppEntry(packageName = normalized, appLabel = cleanLabel, lastUsedAtMs = nowMs))
        val trimmed = existing.sortedByDescending { it.lastUsedAtMs }.take(MAX_RECENT_APPS)
        store.edit { putString(KEY_RECENT_APPS_JSON, encodeRecentApps(trimmed)) }
    }

    fun recentApps(): List<RecentAppEntry> {
        val raw = store.getString(KEY_RECENT_APPS_JSON, "")
        if (raw.isBlank()) return emptyList()
        return decodeRecentApps(raw)
    }

    fun formatPauseRemaining(nowMs: Long = clockMs()): String? {
        val until = pausedUntilMs()
        if (until <= nowMs) return null
        val diffMs = until - nowMs
        val minutes = ((diffMs + 59_999L) / 60_000L).coerceAtLeast(1L)
        return if (minutes < 60L) {
            "已暂停 · 约 $minutes 分钟后自动恢复"
        } else {
            val hours = minutes / 60L
            val remMin = minutes % 60L
            if (remMin == 0L) {
                "已暂停 · 约 $hours 小时后自动恢复"
            } else {
                "已暂停 · 约 $hours 小时 $remMin 分钟后自动恢复"
            }
        }
    }

    fun pairingRecord(): SilanPairingRecord = pairingPrefs.load()

    companion object {
        const val PREFS_NAME = "silan_ime_typing_data_prefs"
        const val MAX_RECENT_APPS = 30
        const val ONE_HOUR_MS = 60L * 60L * 1_000L

        private const val KEY_ACTIVE_TIER = "active_tier"
        private const val KEY_PAUSED_UNTIL_MS = "paused_until_ms"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_USER_EXCLUDED_PACKAGES = "user_excluded_packages"
        private const val KEY_RECENT_APPS_JSON = "recent_apps_json"
        private const val KEY_LAST_SYNCED_AT_MS = "last_synced_at_ms"

        fun create(
            context: Context,
            pairingPrefs: SilanPairingPrefs = SilanPairingPrefs.create(context),
        ): TypingDataPrefs {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return TypingDataPrefs(
                pairingPrefs = pairingPrefs,
                store = SharedPrefsTypingKeyValueStore(prefs),
            )
        }

        internal fun normalizePackage(packageName: String?): String? =
            packageName?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }

        private fun encodeRecentApps(entries: List<RecentAppEntry>): String = buildString {
            append("{\"items\":[")
            for (i in entries.indices) {
                if (i > 0) append(',')
                val e = entries[i]
                append("{\"p\":").append(AiJson.quote(e.packageName))
                append(",\"l\":").append(AiJson.quote(e.appLabel))
                append(",\"t\":").append(e.lastUsedAtMs).append('}')
            }
            append("]}")
        }

        private fun decodeRecentApps(json: String): List<RecentAppEntry> {
            val root = AiJson.parseObjectOrNull(json) ?: return emptyList()
            val items = root["items"] as? List<*> ?: return emptyList()
            val out = ArrayList<RecentAppEntry>(items.size)
            for (item in items) {
                val obj = item as? Map<*, *> ?: continue
                val pkg = normalizePackage(obj["p"] as? String) ?: continue
                if (EditorSensitivity.isHardBlockedTypingPackage(pkg)) continue
                val label = (obj["l"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: pkg
                val ts = (obj["t"] as? Number)?.toLong() ?: 0L
                out.add(RecentAppEntry(packageName = pkg, appLabel = label, lastUsedAtMs = ts))
            }
            return out.sortedByDescending { it.lastUsedAtMs }.take(MAX_RECENT_APPS)
        }
    }
}

private class SharedPrefsTypingKeyValueStore(
    private val prefs: SharedPreferences,
) : TypingKeyValueStore {
    override fun getString(key: String, default: String): String =
        prefs.getString(key, default) ?: default

    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)

    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun getStringSet(key: String): Set<String> =
        prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()

    override fun edit(block: TypingKeyValueEditor.() -> Unit) {
        val editor = prefs.edit()
        val wrapper = object : TypingKeyValueEditor {
            override fun putString(key: String, value: String) {
                editor.putString(key, value)
            }

            override fun putLong(key: String, value: Long) {
                editor.putLong(key, value)
            }

            override fun putBoolean(key: String, value: Boolean) {
                editor.putBoolean(key, value)
            }

            override fun putStringSet(key: String, values: Set<String>) {
                editor.putStringSet(key, HashSet(values))
            }

            override fun remove(key: String) {
                editor.remove(key)
            }
        }
        wrapper.block()
        editor.apply()
    }
}
