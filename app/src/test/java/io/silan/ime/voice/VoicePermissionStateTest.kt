package io.silan.ime.voice

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VoicePermissionStateTest {

    @Before
    fun setUp() {
        VoicePermissionBridge.resetForTest()
    }

    @After
    fun tearDown() {
        VoicePermissionBridge.resetForTest()
    }

    @Test
    fun resolvesUnrequestedRetryablePermanentlyDeniedAndGrantedStates() {
        // Initial state before ever requesting.
        assertEquals(
            VoicePermissionStatus.NOT_REQUESTED,
            VoicePermissionState.resolve(granted = false, hasRequestedBefore = false, shouldShowRationale = false),
        )

        // First denial: Android reports shouldShowRequestPermissionRationale == true.
        assertEquals(
            VoicePermissionStatus.DENIED_RETRYABLE,
            VoicePermissionState.onRequestResult(granted = false, shouldShowRationale = true),
        )
        assertEquals(
            VoicePermissionStatus.DENIED_RETRYABLE,
            VoicePermissionState.resolve(granted = false, hasRequestedBefore = true, shouldShowRationale = true),
        )

        // Second denial / "Don't ask again": requested before and rationale == false.
        assertEquals(
            VoicePermissionStatus.PERMANENTLY_DENIED,
            VoicePermissionState.onRequestResult(granted = false, shouldShowRationale = false),
        )
        assertEquals(
            VoicePermissionStatus.PERMANENTLY_DENIED,
            VoicePermissionState.resolve(granted = false, hasRequestedBefore = true, shouldShowRationale = false),
        )

        // Granted always wins regardless of historical flags.
        assertEquals(
            VoicePermissionStatus.GRANTED,
            VoicePermissionState.resolve(granted = true, hasRequestedBefore = true, shouldShowRationale = false),
        )
        assertEquals(
            VoicePermissionStatus.GRANTED,
            VoicePermissionState.onRequestResult(granted = true, shouldShowRationale = false),
        )
    }

    @Test
    fun serviceResolverMapsPersistedPermanentDenialWithoutRationaleApi() {
        assertEquals(
            VoicePermissionStatus.NOT_REQUESTED,
            VoicePermissionState.resolveWithoutRationale(
                granted = false,
                hasRequestedBefore = false,
                permanentlyDeniedRecorded = false,
            ),
        )
        assertEquals(
            VoicePermissionStatus.DENIED_RETRYABLE,
            VoicePermissionState.resolveWithoutRationale(
                granted = false,
                hasRequestedBefore = true,
                permanentlyDeniedRecorded = false,
            ),
        )
        assertEquals(
            VoicePermissionStatus.PERMANENTLY_DENIED,
            VoicePermissionState.resolveWithoutRationale(
                granted = false,
                hasRequestedBefore = true,
                permanentlyDeniedRecorded = true,
            ),
        )
        assertEquals(
            VoicePermissionStatus.GRANTED,
            VoicePermissionState.resolveWithoutRationale(
                granted = true,
                hasRequestedBefore = true,
                permanentlyDeniedRecorded = true,
            ),
        )
    }

    @Test
    fun permissionBridgeDeliversUnicastResultsAndSafelyClearsOnlyMatchingListener() {
        assertNull(VoicePermissionBridge.lastResult)

        val firstEvents = mutableListOf<VoicePermissionStatus>()
        val secondEvents = mutableListOf<VoicePermissionStatus>()
        val first: (VoicePermissionStatus) -> Unit = { firstEvents.add(it) }
        val second: (VoicePermissionStatus) -> Unit = { secondEvents.add(it) }

        VoicePermissionBridge.setListener(first)
        VoicePermissionBridge.dispatchResult(VoicePermissionStatus.DENIED_RETRYABLE)
        assertEquals(listOf(VoicePermissionStatus.DENIED_RETRYABLE), firstEvents)
        assertEquals(VoicePermissionStatus.DENIED_RETRYABLE, VoicePermissionBridge.lastResult)

        // Replacing listener makes previous listener inert and clearing old one does not clear new one.
        VoicePermissionBridge.setListener(second)
        VoicePermissionBridge.clearListener(first)
        VoicePermissionBridge.dispatchResult(VoicePermissionStatus.GRANTED)
        assertEquals(listOf(VoicePermissionStatus.DENIED_RETRYABLE), firstEvents)
        assertEquals(listOf(VoicePermissionStatus.GRANTED), secondEvents)

        VoicePermissionBridge.clearListener(second)
        VoicePermissionBridge.dispatchResult(VoicePermissionStatus.PERMANENTLY_DENIED)
        assertEquals(listOf(VoicePermissionStatus.GRANTED), secondEvents)
        assertEquals(VoicePermissionStatus.PERMANENTLY_DENIED, VoicePermissionBridge.lastResult)
    }

    @Test
    fun zeroAudioProbeAndNormalizedRmsBehaveDeterministically() {
        // Strictly all-zero across 500ms (8000 samples) trips exactly once.
        val probe = ZeroAudioProbe(thresholdSamples = 8_000)
        val silentFrame = ShortArray(2_000)
        assertFalse(probe.observe(silentFrame, silentFrame.size))
        assertFalse(probe.observe(silentFrame, silentFrame.size))
        assertFalse(probe.observe(silentFrame, silentFrame.size))
        assertTrue(probe.observe(silentFrame, silentFrame.size))
        assertTrue(probe.isTripped)
        // Subsequent zero frames do not fire a second time.
        assertFalse(probe.observe(silentFrame, silentFrame.size))

        // Any tiny ADC noise floor prevents false zero-audio detection.
        val noisyProbe = ZeroAudioProbe(thresholdSamples = 8_000)
        val noisyFrame = ShortArray(2_000).apply { this[100] = 3 }
        assertFalse(noisyProbe.observe(noisyFrame, noisyFrame.size))
        repeat(10) {
            assertFalse(noisyProbe.observe(silentFrame, silentFrame.size))
        }
        assertFalse(noisyProbe.isTripped)

        // Normalized RMS spans [0f, 1f] monotonically.
        assertEquals(0f, AudioCaptureConstants.computeNormalizedRms(ShortArray(640)), 1e-5f)
        val quietSpeech = ShortArray(640) { 1000 }
        val loudSpeech = ShortArray(640) { 12000 }
        val quietRms = AudioCaptureConstants.computeNormalizedRms(quietSpeech)
        val loudRms = AudioCaptureConstants.computeNormalizedRms(loudSpeech)
        assertTrue("Quiet speech RMS should be > 0, got $quietRms", quietRms in 0.3f..0.7f)
        assertTrue("Loud speech RMS should exceed quiet speech ($loudRms vs $quietRms)", loudRms > quietRms)
        assertEquals(1f, loudRms, 1e-5f)
    }
}
