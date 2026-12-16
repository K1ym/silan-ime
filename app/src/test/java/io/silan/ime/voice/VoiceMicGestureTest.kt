package io.silan.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMicGestureTest {

    @Test
    fun quickTapWithinDurationAndSlopLatches() {
        assertEquals(
            VoiceMicReleaseAction.LATCH,
            VoiceMicGesture.resolveRelease(pressDurationMs = 0L, maxUpwardDragDp = 0f),
        )
        assertEquals(
            VoiceMicReleaseAction.LATCH,
            VoiceMicGesture.resolveRelease(pressDurationMs = 120L, maxUpwardDragDp = 4f),
        )
        assertEquals(
            VoiceMicReleaseAction.LATCH,
            VoiceMicGesture.resolveRelease(
                pressDurationMs = VoiceMicGesture.TAP_MAX_DURATION_MS - 1L,
                maxUpwardDragDp = VoiceMicGesture.TAP_MAX_UPWARD_DRAG_DP,
            ),
        )
    }

    @Test
    fun downwardDriftAndNegativeDurationStillTreatShortTapAsLatch() {
        assertEquals(
            VoiceMicReleaseAction.LATCH,
            VoiceMicGesture.resolveRelease(pressDurationMs = 150L, maxUpwardDragDp = -18f),
        )
        assertEquals(
            VoiceMicReleaseAction.LATCH,
            VoiceMicGesture.resolveRelease(pressDurationMs = -5L, maxUpwardDragDp = 0f),
        )
    }

    @Test
    fun holdPastDurationThresholdFinishesInsteadOfLatching() {
        assertEquals(
            VoiceMicReleaseAction.FINISH,
            VoiceMicGesture.resolveRelease(
                pressDurationMs = VoiceMicGesture.TAP_MAX_DURATION_MS,
                maxUpwardDragDp = 0f,
            ),
        )
        assertEquals(
            VoiceMicReleaseAction.FINISH,
            VoiceMicGesture.resolveRelease(pressDurationMs = 1_200L, maxUpwardDragDp = 0f),
        )
    }

    @Test
    fun upwardDragBeyondSlopFinishesEvenWhenReleasedQuickly() {
        assertEquals(
            VoiceMicReleaseAction.FINISH,
            VoiceMicGesture.resolveRelease(
                pressDurationMs = 150L,
                maxUpwardDragDp = VoiceMicGesture.TAP_MAX_UPWARD_DRAG_DP + 0.1f,
            ),
        )
        assertEquals(
            VoiceMicReleaseAction.FINISH,
            VoiceMicGesture.resolveRelease(pressDurationMs = 200L, maxUpwardDragDp = 30f),
        )
    }

    @Test
    fun cancelPendingAlwaysCancelsRegardlessOfDurationOrDrag() {
        assertEquals(
            VoiceMicReleaseAction.CANCEL,
            VoiceMicGesture.resolveRelease(
                pressDurationMs = 80L,
                maxUpwardDragDp = 50f,
                isCancelPending = true,
            ),
        )
        assertEquals(
            VoiceMicReleaseAction.CANCEL,
            VoiceMicGesture.resolveRelease(
                pressDurationMs = 2_000L,
                maxUpwardDragDp = 60f,
                isCancelPending = true,
            ),
        )
    }

    @Test
    fun isHoldConfirmedMatchesDurationAndSlopBoundaries() {
        assertFalse(VoiceMicGesture.isHoldConfirmed(pressDurationMs = 0L, maxUpwardDragDp = 0f))
        assertFalse(
            VoiceMicGesture.isHoldConfirmed(
                pressDurationMs = VoiceMicGesture.TAP_MAX_DURATION_MS - 1L,
                maxUpwardDragDp = VoiceMicGesture.TAP_MAX_UPWARD_DRAG_DP,
            ),
        )
        assertTrue(
            VoiceMicGesture.isHoldConfirmed(
                pressDurationMs = VoiceMicGesture.TAP_MAX_DURATION_MS,
                maxUpwardDragDp = 0f,
            ),
        )
        assertTrue(
            VoiceMicGesture.isHoldConfirmed(
                pressDurationMs = 50L,
                maxUpwardDragDp = VoiceMicGesture.TAP_MAX_UPWARD_DRAG_DP + 0.5f,
            ),
        )
    }
}
