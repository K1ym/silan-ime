package io.silan.ime.voice

import android.content.Context
import android.content.SharedPreferences

/**
 * Non-sensitive voice input preferences stored in `silan_ime_voice_prefs`.
 */
object VoicePrefs {
    private const val PREFS_NAME = "silan_ime_voice_prefs"
    const val KEY_AUTO_POLISH_ENABLED = "auto_polish_enabled"
    const val KEY_HAS_REQUESTED_MIC_PERMISSION = "has_requested_mic_permission"
    const val KEY_MIC_PERMISSION_PERMANENTLY_DENIED = "mic_permission_permanently_denied"
    const val KEY_SELECTED_MODEL_ID = "selected_model_id"
    const val KEY_PREFER_SILAN_VOICE_TRANSCRIBE = "prefer_silan_voice_transcribe"
    const val KEY_FGS_CAPTURE_FALLBACK = "fgs_capture_fallback"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Enabled by default when AI is configured; gracefully ignored when AI is not configured. */
    fun isAutoPolishEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_POLISH_ENABLED, true)

    fun setAutoPolishEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_POLISH_ENABLED, enabled).apply()
    }

    fun hasRequestedMicPermission(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HAS_REQUESTED_MIC_PERMISSION, false)

    fun setHasRequestedMicPermission(context: Context, requested: Boolean) {
        prefs(context).edit().putBoolean(KEY_HAS_REQUESTED_MIC_PERMISSION, requested).apply()
    }

    fun isMicPermissionPermanentlyDenied(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MIC_PERMISSION_PERMANENTLY_DENIED, false)

    fun setMicPermissionPermanentlyDenied(context: Context, permanentlyDenied: Boolean) {
        prefs(context).edit().putBoolean(KEY_MIC_PERMISSION_PERMANENTLY_DENIED, permanentlyDenied).apply()
    }

    fun selectedModelId(context: Context): String =
        prefs(context).getString(KEY_SELECTED_MODEL_ID, VoiceModelManifest.DEFAULT.id)
            ?: VoiceModelManifest.DEFAULT.id

    fun setSelectedModelId(context: Context, modelId: String) {
        prefs(context).edit().putString(KEY_SELECTED_MODEL_ID, modelId).apply()
    }

    /** Optional preference to route voice ASR directly to paired Silan (`POST /api/ime/voice/transcribe`), OFF by default. */
    fun isPreferSilanVoiceTranscribe(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PREFER_SILAN_VOICE_TRANSCRIBE, false)

    fun setPreferSilanVoiceTranscribe(context: Context, prefer: Boolean) {
        prefs(context).edit().putBoolean(KEY_PREFER_SILAN_VOICE_TRANSCRIBE, prefer).apply()
    }

    /** Auto-latched on Android 14-16 devices if OEM silent zero-audio occurs on direct AudioRecord. */
    fun isFgsFallbackEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FGS_CAPTURE_FALLBACK, false)

    fun setFgsFallbackEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FGS_CAPTURE_FALLBACK, enabled).apply()
    }
}
