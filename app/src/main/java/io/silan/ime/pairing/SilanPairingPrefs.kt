package io.silan.ime.pairing

import android.content.Context
import android.content.SharedPreferences

enum class SilanPairingStatus(val id: String) {
    UNPAIRED("unpaired"),
    PAIRED("paired"),
    REVOKED("revoked"),
    ;

    companion object {
        fun byId(id: String?): SilanPairingStatus =
            entries.firstOrNull { it.id == id } ?: UNPAIRED
    }
}

/** Snapshot of non-secret Silan pairing metadata stored in [SilanPairingPrefs]. */
data class SilanPairingRecord(
    val status: SilanPairingStatus = SilanPairingStatus.UNPAIRED,
    val serverBaseUrl: String = "",
    val environmentId: String = "",
    val environmentName: String = "",
    val grantedScopes: Set<String> = emptySet(),
    val tokenExpiresAtMs: Long = 0L,
    val preferSilanAi: Boolean = true,
    val lastHealthyAtMs: Long = 0L,
    val lastLatencyMs: Long = -1L,
    val typingDataSyncEnabled: Boolean = false,
    val includeAppNameInSync: Boolean = true,
    val deviceId: String = "",
    val compartmentId: String = "",
    val authorityEpoch: Long = 0L,
    val renewalExpiresAtMs: Long = 0L,
    val jkt: String = "",
    val allowedSpaceIds: Set<String> = emptySet(),
    val selectedSpaceId: String = "",
) {
    val isPaired: Boolean
        get() = status == SilanPairingStatus.PAIRED && serverBaseUrl.isNotBlank()

    val transportKind: SilanTransportKind?
        get() = serverBaseUrl.takeIf { it.isNotBlank() }?.let { SilanTransportKind.classify(it) }
}

internal interface PairingKeyValueStore {
    fun getString(key: String, default: String): String
    fun getLong(key: String, default: Long): Long
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getStringSet(key: String): Set<String>
    fun edit(block: PairingKeyValueEditor.() -> Unit)
}

internal interface PairingKeyValueEditor {
    fun putString(key: String, value: String)
    fun putLong(key: String, value: Long)
    fun putBoolean(key: String, value: Boolean)
    fun putStringSet(key: String, values: Set<String>)
    fun remove(key: String)
}

/**
 * Non-secret Silan pairing preferences stored in `silan_ime_pairing_prefs`.
 * Access tokens live exclusively in [io.silan.ime.ai.SecretStore] and the DPoP private key
 * lives exclusively in `AndroidKeyStore`.
 */
class SilanPairingPrefs internal constructor(
    private val store: PairingKeyValueStore,
) {
    fun load(): SilanPairingRecord = SilanPairingRecord(
        status = SilanPairingStatus.byId(store.getString(KEY_STATUS, SilanPairingStatus.UNPAIRED.id)),
        serverBaseUrl = store.getString(KEY_SERVER_BASE_URL, ""),
        environmentId = store.getString(KEY_ENVIRONMENT_ID, ""),
        environmentName = store.getString(KEY_ENVIRONMENT_NAME, ""),
        grantedScopes = store.getStringSet(KEY_GRANTED_SCOPES),
        tokenExpiresAtMs = store.getLong(KEY_TOKEN_EXPIRES_AT_MS, 0L),
        preferSilanAi = store.getBoolean(KEY_PREFER_SILAN_AI, true),
        lastHealthyAtMs = store.getLong(KEY_LAST_HEALTHY_AT_MS, 0L),
        lastLatencyMs = store.getLong(KEY_LAST_LATENCY_MS, -1L),
        typingDataSyncEnabled = store.getBoolean(KEY_TYPING_DATA_SYNC_ENABLED, false),
        includeAppNameInSync = store.getBoolean(KEY_INCLUDE_APP_NAME_IN_SYNC, true),
        deviceId = store.getString(KEY_DEVICE_ID, ""),
        compartmentId = store.getString(KEY_COMPARTMENT_ID, ""),
        authorityEpoch = store.getLong(KEY_AUTHORITY_EPOCH, 0L),
        renewalExpiresAtMs = store.getLong(KEY_RENEWAL_EXPIRES_AT_MS, 0L),
        jkt = store.getString(KEY_JKT, ""),
        allowedSpaceIds = store.getStringSet(KEY_ALLOWED_SPACE_IDS),
        selectedSpaceId = store.getString(KEY_SELECTED_SPACE_ID, ""),
    )

    fun isPaired(): Boolean = load().isPaired

    fun status(): SilanPairingStatus = load().status

    fun serverBaseUrl(): String = store.getString(KEY_SERVER_BASE_URL, "")

    fun grantedScopes(): Set<String> = store.getStringSet(KEY_GRANTED_SCOPES)

    fun tokenExpiresAtMs(): Long = store.getLong(KEY_TOKEN_EXPIRES_AT_MS, 0L)

    fun deviceId(): String = store.getString(KEY_DEVICE_ID, "")

    fun compartmentId(): String = store.getString(KEY_COMPARTMENT_ID, "")

    fun authorityEpoch(): Long = store.getLong(KEY_AUTHORITY_EPOCH, 0L)

    fun renewalExpiresAtMs(): Long = store.getLong(KEY_RENEWAL_EXPIRES_AT_MS, 0L)

    fun jkt(): String = store.getString(KEY_JKT, "")

    fun allowedSpaceIds(): Set<String> = store.getStringSet(KEY_ALLOWED_SPACE_IDS)

    fun selectedSpaceId(): String? = store.getString(KEY_SELECTED_SPACE_ID, "").trim().takeIf { it.isNotEmpty() }

    fun setSelectedSpaceId(spaceId: String?) {
        val clean = spaceId?.trim().orEmpty()
        store.edit {
            if (clean.isEmpty()) remove(KEY_SELECTED_SPACE_ID) else putString(KEY_SELECTED_SPACE_ID, clean)
        }
    }

    fun isTypingDataSyncEnabled(): Boolean = store.getBoolean(KEY_TYPING_DATA_SYNC_ENABLED, false)

    fun setTypingDataSyncEnabled(enabled: Boolean) {
        store.edit { putBoolean(KEY_TYPING_DATA_SYNC_ENABLED, enabled) }
    }

    fun isIncludeAppNameInSync(): Boolean = store.getBoolean(KEY_INCLUDE_APP_NAME_IN_SYNC, true)

    fun setIncludeAppNameInSync(enabled: Boolean) {
        store.edit { putBoolean(KEY_INCLUDE_APP_NAME_IN_SYNC, enabled) }
    }

    fun isPreferSilanAi(): Boolean = store.getBoolean(KEY_PREFER_SILAN_AI, true)

    fun setPreferSilanAi(enabled: Boolean) {
        store.edit { putBoolean(KEY_PREFER_SILAN_AI, enabled) }
    }

    fun savePairedSession(
        serverBaseUrl: String,
        environmentId: String,
        environmentName: String,
        grantedScopes: Set<String>,
        tokenExpiresAtMs: Long,
        lastHealthyAtMs: Long = 0L,
        lastLatencyMs: Long = -1L,
        deviceId: String = "",
        compartmentId: String = "",
        authorityEpoch: Long = 0L,
        renewalExpiresAtMs: Long = 0L,
        jkt: String = "",
        allowedSpaceIds: Set<String> = emptySet(),
    ) {
        store.edit {
            putString(KEY_STATUS, SilanPairingStatus.PAIRED.id)
            putString(KEY_SERVER_BASE_URL, serverBaseUrl.trim().trimEnd('/'))
            putString(KEY_ENVIRONMENT_ID, environmentId.trim())
            putString(KEY_ENVIRONMENT_NAME, environmentName.trim())
            putStringSet(KEY_GRANTED_SCOPES, grantedScopes.toSet())
            putLong(KEY_TOKEN_EXPIRES_AT_MS, tokenExpiresAtMs)
            putBoolean(KEY_PREFER_SILAN_AI, true)
            putLong(KEY_LAST_HEALTHY_AT_MS, lastHealthyAtMs)
            putLong(KEY_LAST_LATENCY_MS, lastLatencyMs)
            // Always start a newly paired session with typing data sync OFF (explicit opt-in).
            putBoolean(KEY_TYPING_DATA_SYNC_ENABLED, false)
            putBoolean(KEY_INCLUDE_APP_NAME_IN_SYNC, true)
            putString(KEY_DEVICE_ID, deviceId.trim())
            putString(KEY_COMPARTMENT_ID, compartmentId.trim())
            putLong(KEY_AUTHORITY_EPOCH, authorityEpoch.coerceAtLeast(0L))
            putLong(KEY_RENEWAL_EXPIRES_AT_MS, renewalExpiresAtMs.coerceAtLeast(0L))
            putString(KEY_JKT, jkt.trim())
            putStringSet(KEY_ALLOWED_SPACE_IDS, allowedSpaceIds.toSet())
            if (allowedSpaceIds.size == 1) {
                putString(KEY_SELECTED_SPACE_ID, allowedSpaceIds.first())
            } else {
                remove(KEY_SELECTED_SPACE_ID)
            }
        }
    }

    fun updateTokenMetadata(
        tokenExpiresAtMs: Long,
        grantedScopes: Set<String>? = null,
        deviceId: String? = null,
        compartmentId: String? = null,
        authorityEpoch: Long? = null,
        renewalExpiresAtMs: Long? = null,
        jkt: String? = null,
        allowedSpaceIds: Set<String>? = null,
    ) {
        store.edit {
            putLong(KEY_TOKEN_EXPIRES_AT_MS, tokenExpiresAtMs)
            if (grantedScopes != null && grantedScopes.isNotEmpty()) {
                putStringSet(KEY_GRANTED_SCOPES, grantedScopes.toSet())
            }
            if (!deviceId.isNullOrBlank()) {
                putString(KEY_DEVICE_ID, deviceId.trim())
            }
            if (!compartmentId.isNullOrBlank()) {
                putString(KEY_COMPARTMENT_ID, compartmentId.trim())
            }
            if (authorityEpoch != null && authorityEpoch >= 1L) {
                putLong(KEY_AUTHORITY_EPOCH, authorityEpoch)
            }
            if (renewalExpiresAtMs != null && renewalExpiresAtMs > 0L) {
                putLong(KEY_RENEWAL_EXPIRES_AT_MS, renewalExpiresAtMs)
            }
            if (!jkt.isNullOrBlank()) {
                putString(KEY_JKT, jkt.trim())
            }
            if (allowedSpaceIds != null) {
                putStringSet(KEY_ALLOWED_SPACE_IDS, allowedSpaceIds.toSet())
            }
        }
    }

    fun updateHealthInfo(
        environmentId: String,
        environmentName: String,
        grantedScopes: Set<String>,
        lastHealthyAtMs: Long,
        lastLatencyMs: Long,
        authorityEpoch: Long = 0L,
    ) {
        store.edit {
            if (environmentId.isNotBlank()) putString(KEY_ENVIRONMENT_ID, environmentId.trim())
            if (environmentName.isNotBlank()) putString(KEY_ENVIRONMENT_NAME, environmentName.trim())
            if (grantedScopes.isNotEmpty()) putStringSet(KEY_GRANTED_SCOPES, grantedScopes.toSet())
            if (authorityEpoch >= 1L) putLong(KEY_AUTHORITY_EPOCH, authorityEpoch)
            putLong(KEY_LAST_HEALTHY_AT_MS, lastHealthyAtMs)
            putLong(KEY_LAST_LATENCY_MS, lastLatencyMs)
        }
    }

    fun markRevoked() {
        store.edit {
            putString(KEY_STATUS, SilanPairingStatus.REVOKED.id)
            putLong(KEY_TOKEN_EXPIRES_AT_MS, 0L)
            putLong(KEY_RENEWAL_EXPIRES_AT_MS, 0L)
            putBoolean(KEY_TYPING_DATA_SYNC_ENABLED, false)
        }
    }

    fun clearAll() {
        store.edit {
            remove(KEY_STATUS)
            remove(KEY_SERVER_BASE_URL)
            remove(KEY_ENVIRONMENT_ID)
            remove(KEY_ENVIRONMENT_NAME)
            remove(KEY_GRANTED_SCOPES)
            remove(KEY_TOKEN_EXPIRES_AT_MS)
            remove(KEY_PREFER_SILAN_AI)
            remove(KEY_LAST_HEALTHY_AT_MS)
            remove(KEY_LAST_LATENCY_MS)
            remove(KEY_TYPING_DATA_SYNC_ENABLED)
            remove(KEY_INCLUDE_APP_NAME_IN_SYNC)
            remove(KEY_DEVICE_ID)
            remove(KEY_COMPARTMENT_ID)
            remove(KEY_AUTHORITY_EPOCH)
            remove(KEY_RENEWAL_EXPIRES_AT_MS)
            remove(KEY_JKT)
            remove(KEY_ALLOWED_SPACE_IDS)
            remove(KEY_SELECTED_SPACE_ID)
        }
    }

    companion object {
        const val PREFS_NAME = "silan_ime_pairing_prefs"
        private const val KEY_STATUS = "status"
        private const val KEY_SERVER_BASE_URL = "server_base_url"
        private const val KEY_ENVIRONMENT_ID = "environment_id"
        private const val KEY_ENVIRONMENT_NAME = "environment_name"
        private const val KEY_GRANTED_SCOPES = "granted_scopes"
        private const val KEY_TOKEN_EXPIRES_AT_MS = "token_expires_at_ms"
        private const val KEY_PREFER_SILAN_AI = "prefer_silan_ai"
        private const val KEY_LAST_HEALTHY_AT_MS = "last_healthy_at_ms"
        private const val KEY_LAST_LATENCY_MS = "last_latency_ms"
        private const val KEY_TYPING_DATA_SYNC_ENABLED = "typing_data_sync_enabled"
        private const val KEY_INCLUDE_APP_NAME_IN_SYNC = "include_app_name_in_sync"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_COMPARTMENT_ID = "compartment_id"
        private const val KEY_AUTHORITY_EPOCH = "authority_epoch"
        private const val KEY_RENEWAL_EXPIRES_AT_MS = "renewal_expires_at_ms"
        private const val KEY_JKT = "jkt"
        private const val KEY_ALLOWED_SPACE_IDS = "allowed_space_ids"
        private const val KEY_SELECTED_SPACE_ID = "selected_space_id"

        fun create(context: Context): SilanPairingPrefs {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return SilanPairingPrefs(SharedPrefsPairingKeyValueStore(prefs))
        }
    }
}

private class SharedPrefsPairingKeyValueStore(
    private val prefs: SharedPreferences,
) : PairingKeyValueStore {
    override fun getString(key: String, default: String): String =
        prefs.getString(key, default) ?: default

    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)

    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun getStringSet(key: String): Set<String> =
        prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()

    override fun edit(block: PairingKeyValueEditor.() -> Unit) {
        val editor = prefs.edit()
        val wrapper = object : PairingKeyValueEditor {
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
