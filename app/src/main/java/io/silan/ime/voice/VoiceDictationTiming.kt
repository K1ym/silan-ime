package io.silan.ime.voice

/** Lifecycle stage of a single voice capture relative to the hard duration cap. */
enum class VoiceCaptureCapState {
    /** Below the nearing-cap warning window. */
    NORMAL,

    /** Inside the final warning lead window before the hard cap. */
    NEARING_CAP,

    /** Reached or exceeded the single-capture hard cap; capture must finish. */
    CAP_REACHED,
}

/** Lifecycle stage of latched hands-free capture relative to text-progress silence timeout. */
enum class VoiceSilenceState {
    /** Recognized text changed recently, or capture is not latched (hold mode never auto-finishes). */
    ACTIVE,

    /** Latched with no new recognized text inside the final ~5 s warning window. */
    WARNING,

    /** Latched with no new recognized text for the full silence timeout; auto-finish. */
    AUTO_FINISH,
}

/**
 * Pure timing rules for long voice dictation:
 * - Single-capture hard cap: 3 minutes (180 s), with a nearing-cap warning 15 s before the end.
 * - Latched silence auto-finish: 15 s after the last recognized partial text change (or capture
 *   start if nothing was recognized yet), with a subtle warning in the final 5 s.
 * - Hold mode (`PRESSING` / `HOLDING`) never auto-finishes on silence because the finger is down.
 */
object VoiceDictationTiming {
    const val MAX_CAPTURE_DURATION_MS: Long = 180_000L
    const val CAP_WARNING_LEAD_MS: Long = 15_000L
    const val CAP_WARNING_AT_MS: Long = MAX_CAPTURE_DURATION_MS - CAP_WARNING_LEAD_MS

    const val LATCHED_SILENCE_TIMEOUT_MS: Long = 15_000L
    const val LATCHED_SILENCE_WARNING_LEAD_MS: Long = 5_000L
    const val LATCHED_SILENCE_WARNING_AT_MS: Long =
        LATCHED_SILENCE_TIMEOUT_MS - LATCHED_SILENCE_WARNING_LEAD_MS

    /** Elapsed timestamp at which the nearing-cap warning begins, or 0 if disabled. */
    fun capWarningAtMs(
        maxDurationMs: Long = MAX_CAPTURE_DURATION_MS,
        warningLeadMs: Long = CAP_WARNING_LEAD_MS,
    ): Long {
        if (maxDurationMs <= 0L || warningLeadMs <= 0L || warningLeadMs >= maxDurationMs) return 0L
        return maxDurationMs - warningLeadMs
    }

    /** Resolves whether [elapsedMs] is normal, inside the nearing-cap window, or at the hard cap. */
    fun resolveCaptureCapState(
        elapsedMs: Long,
        maxDurationMs: Long = MAX_CAPTURE_DURATION_MS,
        warningLeadMs: Long = CAP_WARNING_LEAD_MS,
    ): VoiceCaptureCapState {
        if (maxDurationMs <= 0L) return VoiceCaptureCapState.NORMAL
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        if (safeElapsed >= maxDurationMs) return VoiceCaptureCapState.CAP_REACHED
        val warningAtMs = capWarningAtMs(maxDurationMs, warningLeadMs)
        if (warningAtMs in 1L until maxDurationMs && safeElapsed >= warningAtMs) {
            return VoiceCaptureCapState.NEARING_CAP
        }
        return VoiceCaptureCapState.NORMAL
    }

    /** Silent duration at which the latched silence warning begins, or 0 if disabled. */
    fun silenceWarningAtMs(
        silenceTimeoutMs: Long = LATCHED_SILENCE_TIMEOUT_MS,
        warningLeadMs: Long = LATCHED_SILENCE_WARNING_LEAD_MS,
    ): Long {
        if (silenceTimeoutMs <= 0L || warningLeadMs <= 0L || warningLeadMs >= silenceTimeoutMs) return 0L
        return silenceTimeoutMs - warningLeadMs
    }

    /**
     * Resolves latched silence state from [nowMs] and [lastActivityAtMs] (last recognized text
     * change, or capture start if nothing was recognized yet).
     * Non-latched modes always return [VoiceSilenceState.ACTIVE].
     */
    fun resolveSilenceState(
        mode: VoiceListeningMode,
        nowMs: Long,
        lastActivityAtMs: Long,
        silenceTimeoutMs: Long = LATCHED_SILENCE_TIMEOUT_MS,
        warningLeadMs: Long = LATCHED_SILENCE_WARNING_LEAD_MS,
    ): VoiceSilenceState {
        if (mode != VoiceListeningMode.LATCHED || silenceTimeoutMs <= 0L) {
            return VoiceSilenceState.ACTIVE
        }
        val silentMs = (nowMs - lastActivityAtMs).coerceAtLeast(0L)
        if (silentMs >= silenceTimeoutMs) return VoiceSilenceState.AUTO_FINISH
        val warningAtMs = silenceWarningAtMs(silenceTimeoutMs, warningLeadMs)
        if (warningAtMs in 1L until silenceTimeoutMs && silentMs >= warningAtMs) {
            return VoiceSilenceState.WARNING
        }
        return VoiceSilenceState.ACTIVE
    }

    /** Delay from [nowMs] until the silence warning should appear, or null if not applicable / past timeout. */
    fun delayUntilSilenceWarningMs(
        mode: VoiceListeningMode,
        nowMs: Long,
        lastActivityAtMs: Long,
        silenceTimeoutMs: Long = LATCHED_SILENCE_TIMEOUT_MS,
        warningLeadMs: Long = LATCHED_SILENCE_WARNING_LEAD_MS,
    ): Long? {
        if (mode != VoiceListeningMode.LATCHED || silenceTimeoutMs <= 0L) return null
        val warningAtMs = silenceWarningAtMs(silenceTimeoutMs, warningLeadMs)
        if (warningAtMs !in 1L until silenceTimeoutMs) return null
        val silentMs = (nowMs - lastActivityAtMs).coerceAtLeast(0L)
        if (silentMs >= silenceTimeoutMs) return null
        return (warningAtMs - silentMs).coerceAtLeast(0L)
    }

    /** Delay from [nowMs] until latched silence auto-finish should fire, or null if not latched. */
    fun delayUntilSilenceFinishMs(
        mode: VoiceListeningMode,
        nowMs: Long,
        lastActivityAtMs: Long,
        silenceTimeoutMs: Long = LATCHED_SILENCE_TIMEOUT_MS,
    ): Long? {
        if (mode != VoiceListeningMode.LATCHED || silenceTimeoutMs <= 0L) return null
        val silentMs = (nowMs - lastActivityAtMs).coerceAtLeast(0L)
        return (silenceTimeoutMs - silentMs).coerceAtLeast(0L)
    }
}
