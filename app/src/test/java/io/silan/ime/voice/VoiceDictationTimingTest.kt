package io.silan.ime.voice

import io.silan.ime.ai.AiTimeoutPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDictationTimingTest {

    @Test
    fun singleCaptureCapIsThreeMinutesWithFifteenSecondWarning() {
        assertEquals(180_000L, VoiceDictationTiming.MAX_CAPTURE_DURATION_MS)
        assertEquals(15_000L, VoiceDictationTiming.CAP_WARNING_LEAD_MS)
        assertEquals(165_000L, VoiceDictationTiming.CAP_WARNING_AT_MS)
        assertEquals(180_000L, AudioCaptureConstants.MAX_DURATION_MS)
        assertEquals(165_000L, AudioCaptureConstants.WARNING_DURATION_MS)

        assertEquals(VoiceCaptureCapState.NORMAL, VoiceDictationTiming.resolveCaptureCapState(0L))
        assertEquals(VoiceCaptureCapState.NORMAL, VoiceDictationTiming.resolveCaptureCapState(60_000L))
        assertEquals(VoiceCaptureCapState.NORMAL, VoiceDictationTiming.resolveCaptureCapState(164_999L))
        assertEquals(VoiceCaptureCapState.NEARING_CAP, VoiceDictationTiming.resolveCaptureCapState(165_000L))
        assertEquals(VoiceCaptureCapState.NEARING_CAP, VoiceDictationTiming.resolveCaptureCapState(179_999L))
        assertEquals(VoiceCaptureCapState.CAP_REACHED, VoiceDictationTiming.resolveCaptureCapState(180_000L))
        assertEquals(VoiceCaptureCapState.CAP_REACHED, VoiceDictationTiming.resolveCaptureCapState(200_000L))
    }

    @Test
    fun latchedSilenceWarnsInLastFiveSecondsAndAutoFinishesAtFifteenSeconds() {
        assertEquals(15_000L, VoiceDictationTiming.LATCHED_SILENCE_TIMEOUT_MS)
        assertEquals(5_000L, VoiceDictationTiming.LATCHED_SILENCE_WARNING_LEAD_MS)
        assertEquals(10_000L, VoiceDictationTiming.LATCHED_SILENCE_WARNING_AT_MS)

        val base = 50_000L
        assertEquals(
            VoiceSilenceState.ACTIVE,
            VoiceDictationTiming.resolveSilenceState(VoiceListeningMode.LATCHED, nowMs = base, lastActivityAtMs = base),
        )
        assertEquals(
            VoiceSilenceState.ACTIVE,
            VoiceDictationTiming.resolveSilenceState(VoiceListeningMode.LATCHED, nowMs = base + 9_999L, lastActivityAtMs = base),
        )
        assertEquals(
            VoiceSilenceState.WARNING,
            VoiceDictationTiming.resolveSilenceState(VoiceListeningMode.LATCHED, nowMs = base + 10_000L, lastActivityAtMs = base),
        )
        assertEquals(
            VoiceSilenceState.WARNING,
            VoiceDictationTiming.resolveSilenceState(VoiceListeningMode.LATCHED, nowMs = base + 14_999L, lastActivityAtMs = base),
        )
        assertEquals(
            VoiceSilenceState.AUTO_FINISH,
            VoiceDictationTiming.resolveSilenceState(VoiceListeningMode.LATCHED, nowMs = base + 15_000L, lastActivityAtMs = base),
        )

        // Delays subtract elapsed silence since last text change (or capture start).
        assertEquals(
            9_880L,
            VoiceDictationTiming.delayUntilSilenceWarningMs(VoiceListeningMode.LATCHED, nowMs = base + 120L, lastActivityAtMs = base),
        )
        assertEquals(
            14_880L,
            VoiceDictationTiming.delayUntilSilenceFinishMs(VoiceListeningMode.LATCHED, nowMs = base + 120L, lastActivityAtMs = base),
        )
        assertEquals(
            0L,
            VoiceDictationTiming.delayUntilSilenceWarningMs(VoiceListeningMode.LATCHED, nowMs = base + 12_000L, lastActivityAtMs = base),
        )
        assertEquals(
            3_000L,
            VoiceDictationTiming.delayUntilSilenceFinishMs(VoiceListeningMode.LATCHED, nowMs = base + 12_000L, lastActivityAtMs = base),
        )
        assertNull(
            VoiceDictationTiming.delayUntilSilenceWarningMs(VoiceListeningMode.LATCHED, nowMs = base + 15_000L, lastActivityAtMs = base),
        )
    }

    @Test
    fun holdAndPressingModesNeverWarnOrAutoFinishOnSilence() {
        val base = 10_000L
        for (mode in listOf(VoiceListeningMode.PRESSING, VoiceListeningMode.HOLDING)) {
            assertEquals(
                VoiceSilenceState.ACTIVE,
                VoiceDictationTiming.resolveSilenceState(mode, nowMs = base + 12_000L, lastActivityAtMs = base),
            )
            assertEquals(
                VoiceSilenceState.ACTIVE,
                VoiceDictationTiming.resolveSilenceState(mode, nowMs = base + 120_000L, lastActivityAtMs = base),
            )
            assertNull(VoiceDictationTiming.delayUntilSilenceWarningMs(mode, nowMs = base, lastActivityAtMs = base))
            assertNull(VoiceDictationTiming.delayUntilSilenceFinishMs(mode, nowMs = base, lastActivityAtMs = base))
        }
    }

    @Test
    fun voicePolishTimeoutScalesWithTranscriptLengthWithinCaps() {
        // Short transcripts preserve the fast base budget.
        assertEquals(AiTimeoutPolicy.VOICE_POLISH, AiTimeoutPolicy.forVoicePolish(transcriptChars = 40, silanPaired = false))
        assertEquals(AiTimeoutPolicy.VOICE_POLISH, AiTimeoutPolicy.forVoicePolish(transcriptChars = 120, silanPaired = false))
        assertEquals(AiTimeoutPolicy.SILAN_VOICE_POLISH, AiTimeoutPolicy.forVoicePolish(transcriptChars = 120, silanPaired = true))

        // Long 3-minute transcript (~1500 chars) gets ample prefill + streaming headroom.
        val longDirect = AiTimeoutPolicy.forVoicePolish(transcriptChars = 1_500, silanPaired = false)
        assertEquals(AiTimeoutPolicy.VOICE_POLISH.connectMs, longDirect.connectMs)
        assertTrue(longDirect.ttftMs > AiTimeoutPolicy.VOICE_POLISH.ttftMs)
        assertTrue(longDirect.ttftMs <= AiTimeoutPolicy.VOICE_POLISH_MAX_TTFT_MS)
        assertTrue(longDirect.totalMs >= 25_000L)
        assertTrue(longDirect.totalMs <= AiTimeoutPolicy.VOICE_POLISH_MAX_TOTAL_MS)

        // Extreme length clamps cleanly to sane maximums.
        val clampedDirect = AiTimeoutPolicy.forVoicePolish(transcriptChars = 5_000, silanPaired = false)
        assertEquals(AiTimeoutPolicy.VOICE_POLISH_MAX_TTFT_MS, clampedDirect.ttftMs)
        assertEquals(AiTimeoutPolicy.VOICE_POLISH_MAX_CHUNK_READ_MS, clampedDirect.chunkReadMs)
        assertEquals(AiTimeoutPolicy.VOICE_POLISH_MAX_TOTAL_MS, clampedDirect.totalMs)

        val clampedSilan = AiTimeoutPolicy.forVoicePolish(transcriptChars = 5_000, silanPaired = true)
        assertEquals(AiTimeoutPolicy.SILAN_VOICE_POLISH_MAX_TTFT_MS, clampedSilan.ttftMs)
        assertEquals(AiTimeoutPolicy.SILAN_VOICE_POLISH_MAX_CHUNK_READ_MS, clampedSilan.chunkReadMs)
        assertEquals(AiTimeoutPolicy.SILAN_VOICE_POLISH_MAX_TOTAL_MS, clampedSilan.totalMs)

        // Paired Silan backend timeouts allow realistic tunnel + primary-model TTFT headroom.
        assertTrue(AiTimeoutPolicy.SILAN_COMPLETE.ttftMs >= 4_000L)
        assertTrue(AiTimeoutPolicy.SILAN_VOICE_POLISH.ttftMs >= 6_000L)
    }
}
