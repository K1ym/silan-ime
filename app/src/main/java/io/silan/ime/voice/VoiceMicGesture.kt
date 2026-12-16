package io.silan.ime.voice

/**
 * Capture interaction mode while [VoicePhase.Listening] is active.
 */
enum class VoiceListeningMode {
    /** Finger just pressed down (< 300ms and within drag slop); tap vs hold not yet decided. */
    PRESSING,

    /** Finger held past the tap threshold or dragged beyond touch slop: classic hold-to-talk. */
    HOLDING,

    /** Quick tap released: hands-free listening until a second tap, cancel, key press, silence timeout, or 3-minute cap. */
    LATCHED,
}

/** Action taken when the user lifts their finger from the mic button after press-down. */
enum class VoiceMicReleaseAction {
    /** Finger lifted inside the slide-up cancel zone: cancel and discard capture. */
    CANCEL,

    /** Quick tap without upward drag beyond touch slop: keep listening hands-free. */
    LATCH,

    /** Hold-to-talk release: stop capture and flush/finalize recognized speech. */
    FINISH,
}

/**
 * Pure tap-vs-hold gesture rules shared by both mic entry points (`CandidateBar` and `AskSilanPanel`).
 */
object VoiceMicGesture {
    /** Press-to-release duration below this threshold (without upward drag beyond slop) latches capture. */
    const val TAP_MAX_DURATION_MS: Long = 300L

    /** Maximum upward drag (dp) still treated as a stationary tap rather than a drag gesture. */
    const val TAP_MAX_UPWARD_DRAG_DP: Float = 12f

    /** Returns true once duration or upward drag has crossed out of the quick-tap window into hold mode. */
    fun isHoldConfirmed(
        pressDurationMs: Long,
        maxUpwardDragDp: Float,
        tapMaxDurationMs: Long = TAP_MAX_DURATION_MS,
        touchSlopDp: Float = TAP_MAX_UPWARD_DRAG_DP,
    ): Boolean {
        val safeDuration = pressDurationMs.coerceAtLeast(0L)
        val safeDrag = maxUpwardDragDp.coerceAtLeast(0f)
        return safeDuration >= tapMaxDurationMs || safeDrag > touchSlopDp
    }

    /** Decides whether lifting the finger cancels, latches hands-free capture, or finishes dictation. */
    fun resolveRelease(
        pressDurationMs: Long,
        maxUpwardDragDp: Float,
        isCancelPending: Boolean = false,
        tapMaxDurationMs: Long = TAP_MAX_DURATION_MS,
        touchSlopDp: Float = TAP_MAX_UPWARD_DRAG_DP,
    ): VoiceMicReleaseAction {
        if (isCancelPending) return VoiceMicReleaseAction.CANCEL
        return if (isHoldConfirmed(pressDurationMs, maxUpwardDragDp, tapMaxDurationMs, touchSlopDp)) {
            VoiceMicReleaseAction.FINISH
        } else {
            VoiceMicReleaseAction.LATCH
        }
    }
}
