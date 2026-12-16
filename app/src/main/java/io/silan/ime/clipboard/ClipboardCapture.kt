package io.silan.ime.clipboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

/** Snapshot read from Android's [ClipboardManager] without logging or retaining raw ClipData. */
data class PrimaryClipSnapshot(
    val text: String,
    val timestampMs: Long,
    val hasExplicitTimestamp: Boolean,
    val isSensitive: Boolean,
) {
    override fun toString(): String =
        "PrimaryClipSnapshot(chars=${text.length}, ts=$timestampMs, explicitTs=$hasExplicitTimestamp, sensitive=$isSensitive)"
}

object ClipboardCapture {
    /** Literal fallback key for `ClipDescription.EXTRA_IS_SENSITIVE` (API 33+). */
    const val EXTRA_IS_SENSITIVE_FALLBACK = "android.content.extra.IS_SENSITIVE"

    fun isSensitiveDescription(desc: ClipDescription?): Boolean {
        if (desc == null) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val extras = desc.extras ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)) return true
        }
        return extras.getBoolean(EXTRA_IS_SENSITIVE_FALLBACK, false)
    }

    fun readPrimaryClip(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): PrimaryClipSnapshot? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        if (!cm.hasPrimaryClip()) return null
        val desc = cm.primaryClipDescription
        if (isSensitiveDescription(desc)) {
            return PrimaryClipSnapshot(
                text = "",
                timestampMs = nowMs,
                hasExplicitTimestamp = false,
                isSensitive = true,
            )
        }
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        val item = clip.getItemAt(0) ?: return null
        val coerced = runCatching { item.coerceToText(context)?.toString() }.getOrNull().orEmpty()
        val trimmed = coerced.trim()
        if (trimmed.isEmpty()) return null

        val descTs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            desc?.timestamp ?: 0L
        } else {
            0L
        }
        val hasTs = descTs > 0L
        return PrimaryClipSnapshot(
            text = trimmed,
            timestampMs = if (hasTs) descTs else nowMs,
            hasExplicitTimestamp = hasTs,
            isSensitive = false,
        )
    }
}
