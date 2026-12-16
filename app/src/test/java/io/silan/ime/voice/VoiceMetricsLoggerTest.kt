package io.silan.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMetricsLoggerTest {

    @Test
    fun logsAllowedFieldsOnlyAndSuppressesWhenDisabled() {
        val captured = mutableListOf<Pair<String, String>>()
        val logger = VoiceMetricsLogger(enabled = true) { tag, msg -> captured.add(tag to msg) }

        logger.log(
            VoiceMetricEvent(
                target = VoiceTarget.EDITOR,
                audioMs = 4_200L,
                modelLoadMs = 680L,
                firstCharMs = 590L,
                flushMs = 74L,
                asrCpuMs = 504L,
                rawChars = 28,
                polishMs = 910L,
                outcome = VoiceOutcome.POLISHED,
                zeroAudioFlag = false,
            ),
        )

        assertEquals(1, captured.size)
        val (tag, line) = captured.single()
        assertEquals("SilanVoice", tag)
        assertTrue(line.contains("target=editor"))
        assertTrue(line.contains("audioMs=4200"))
        assertTrue(line.contains("modelLoadMs=680"))
        assertTrue(line.contains("firstCharMs=590"))
        assertTrue(line.contains("flushMs=74"))
        assertTrue(line.contains("asrCpuMs=504"))
        assertTrue(line.contains("rtf=0.120"))
        assertTrue(line.contains("rawChars=28"))
        assertTrue(line.contains("polishMs=910"))
        assertTrue(line.contains("outcome=polished"))
        assertTrue(line.contains("zeroAudioFlag=false"))

        val noopCaptured = mutableListOf<String>()
        VoiceMetricsLogger(enabled = false) { _, msg -> noopCaptured.add(msg) }.log(
            VoiceMetricEvent(target = VoiceTarget.ASK_PANEL, audioMs = 1_000L, outcome = VoiceOutcome.CANCELLED),
        )
        assertTrue(noopCaptured.isEmpty())
    }

    @Test
    fun asrResultsNeverLeakTranscriptsInToString() {
        val secretPhrase = "机密会议密码9527"
        val partial = AsrPartialResult(text = secretPhrase, audioMs = 800L)
        val finalResult = AsrFinalResult(
            text = secretPhrase,
            audioMs = 2_000L,
            modelLoadMs = 0L,
            firstCharMs = 450L,
            flushMs = 60L,
            asrCpuMs = 240L,
        )
        assertFalse(partial.toString().contains(secretPhrase))
        assertFalse(finalResult.toString().contains(secretPhrase))
        assertTrue(partial.toString().contains("chars=${secretPhrase.length}"))
        assertTrue(finalResult.toString().contains("chars=${secretPhrase.length}"))
    }
}
