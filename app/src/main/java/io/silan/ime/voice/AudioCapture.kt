package io.silan.ime.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.log10
import kotlin.math.sqrt

enum class AudioCaptureErrorCode {
    PERMISSION_DENIED,
    INIT_FAILED,
    START_FAILED,
    READ_FAILED,
}

class AudioCaptureException(
    val code: AudioCaptureErrorCode,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

interface AudioCaptureListener {
    /** Called on the audio capture thread with 16 kHz mono signed 16-bit PCM frames. */
    fun onPcmFrame(samples: ShortArray, length: Int)

    /** Called at most ~15 FPS with normalized RMS amplitude in `[0f, 1f]`. */
    fun onRmsLevel(level: Float) {}

    /**
     * Called once if the initial 500ms probe observes strictly all-zero PCM samples
     * (typical signature of Android 14-16 OEM mic restriction on non-FGS services).
     */
    fun onZeroAudioDetected() {}

    /** Called once 15s before the 3-minute single-utterance cap to warn that the cap is approaching. */
    fun onDurationWarning(elapsedMs: Long, maxDurationMs: Long) {}

    /** Called once when the 3-minute hard cap is hit; AudioRecord is already stopped & released. */
    fun onMaxDurationReached(elapsedMs: Long) {}

    /** Called when AudioRecord fails to initialize, start, or read. */
    fun onError(error: AudioCaptureException) {}
}

/** Active microphone capture handle. [stopAndRelease] is idempotent and non-blocking on UI threads. */
interface AudioCaptureSession {
    val isActive: Boolean
    val zeroAudioDetected: Boolean
    val capturedAudioMs: Long

    /** Stops recording immediately and releases native AudioRecord resources. */
    fun stopAndRelease()
}

/**
 * Abstraction over 16 kHz mono 16-bit PCM audio capture so [VoiceController]
 * stays pure-JVM unit-testable without Android AudioRecord.
 */
interface AudioCapture {
    fun start(listener: AudioCaptureListener): AudioCaptureSession
}

/**
 * Detects strictly all-zero audio across the opening [thresholdSamples] (default 500ms at 16 kHz).
 * Real microphone ADC hardware always exhibits a tiny non-zero noise floor; strictly zero frames
 * across 500ms strongly indicate OS/OEM privacy silencing.
 */
internal class ZeroAudioProbe(
    private val thresholdSamples: Int = AudioCaptureConstants.ZERO_AUDIO_PROBE_SAMPLES,
) {
    private var observedSamples: Long = 0L
    private var nonZeroSeen: Boolean = false
    private var tripped: Boolean = false

    val isTripped: Boolean
        get() = tripped

    /** Returns true once on the exact frame that crosses [thresholdSamples] with zero non-zero samples. */
    fun observe(samples: ShortArray, length: Int): Boolean {
        if (tripped || nonZeroSeen || length <= 0) return false
        val n = length.coerceAtMost(samples.size)
        for (i in 0 until n) {
            if (samples[i].toInt() != 0) {
                nonZeroSeen = true
                return false
            }
        }
        observedSamples += n.toLong()
        if (observedSamples >= thresholdSamples.toLong()) {
            tripped = true
            return true
        }
        return false
    }
}

object AudioCaptureConstants {
    const val SAMPLE_RATE_HZ = 16_000
    const val FRAME_SAMPLES = 640 // 40 ms chunks at 16 kHz
    const val MAX_DURATION_MS = VoiceDictationTiming.MAX_CAPTURE_DURATION_MS
    const val WARNING_LEAD_MS = VoiceDictationTiming.CAP_WARNING_LEAD_MS
    const val WARNING_DURATION_MS = VoiceDictationTiming.CAP_WARNING_AT_MS
    const val ZERO_AUDIO_PROBE_MS = 500
    const val ZERO_AUDIO_PROBE_SAMPLES = (SAMPLE_RATE_HZ * ZERO_AUDIO_PROBE_MS) / 1000 // 8,000 samples
    const val RMS_EMIT_INTERVAL_MS = 66L // ~15 FPS

    /** Computes perceptually scaled RMS amplitude in `[0f, 1f]` from 16-bit PCM frames. */
    fun computeNormalizedRms(samples: ShortArray, length: Int = samples.size): Float {
        val n = length.coerceAtMost(samples.size)
        if (n <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until n) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        val rms = sqrt(sumSq / n.toDouble())
        if (rms <= 1.0) return 0f
        // Map -50 dBFS .. -10 dBFS (typical close-mic speech) smoothly into [0f, 1f].
        val db = 20.0 * log10(rms / 32768.0)
        return ((db + 50.0) / 40.0).toFloat().coerceIn(0f, 1f)
    }

    fun samplesToMs(samples: Long, sampleRateHz: Int = SAMPLE_RATE_HZ): Long =
        if (sampleRateHz <= 0) 0L else (samples * 1000L) / sampleRateHz.toLong()
}

/**
 * Direct 16 kHz mono [AudioRecord] capture for visible IME hold-to-talk sessions (Section 4.2).
 *
 * Compliance invariants:
 * - Never calls `AudioManager.requestAudioFocus()` (Android 15 non-top-app restriction).
 * - Only opened while capturing voice in a visible IME window; hard-capped at 3 minutes.
 * - Immediately stops and releases [AudioRecord] on release, cancel, error, or 3-minute cap.
 * - Includes the 500ms zero-audio probe to detect Android 14-16 OEM silent muting.
 */
class AndroidAudioCapture(
    private val sampleRateHz: Int = AudioCaptureConstants.SAMPLE_RATE_HZ,
    private val maxDurationMs: Long = AudioCaptureConstants.MAX_DURATION_MS,
    private val warningDurationMs: Long = AudioCaptureConstants.WARNING_DURATION_MS,
    private val rmsEmitIntervalMs: Long = AudioCaptureConstants.RMS_EMIT_INTERVAL_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val fgsBridge: VoiceCaptureFgsBridge = VoiceCaptureFgsBridge.NOOP,
) : AudioCapture {

    @SuppressLint("MissingPermission")
    override fun start(listener: AudioCaptureListener): AudioCaptureSession {
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes == AudioRecord.ERROR || minBufBytes == AudioRecord.ERROR_BAD_VALUE || minBufBytes <= 0) {
            throw AudioCaptureException(
                code = AudioCaptureErrorCode.INIT_FAILED,
                message = "AudioRecord.getMinBufferSize failed ($minBufBytes)",
            )
        }

        val frameBytes = AudioCaptureConstants.FRAME_SAMPLES * 2
        val bufferSizeBytes = maxOf(minBufBytes * 2, frameBytes * 4)

        var fgsStarted = if (fgsBridge.shouldUseFallback()) {
            fgsBridge.startForCapture()
        } else {
            false
        }

        fun constructRecord(): AudioRecord = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSizeBytes,
        )

        val record = try {
            constructRecord()
        } catch (se: SecurityException) {
            if (!fgsStarted && fgsBridge.startForCapture()) {
                fgsStarted = true
                fgsBridge.onZeroAudioObserved()
                try {
                    constructRecord()
                } catch (retryErr: Throwable) {
                    fgsBridge.stopAfterCapture()
                    throw AudioCaptureException(
                        code = AudioCaptureErrorCode.PERMISSION_DENIED,
                        message = "RECORD_AUDIO denied even after FGS fallback",
                        cause = retryErr,
                    )
                }
            } else {
                if (fgsStarted) fgsBridge.stopAfterCapture()
                throw AudioCaptureException(
                    code = AudioCaptureErrorCode.PERMISSION_DENIED,
                    message = "RECORD_AUDIO denied while constructing AudioRecord",
                    cause = se,
                )
            }
        } catch (t: Throwable) {
            if (fgsStarted) fgsBridge.stopAfterCapture()
            throw AudioCaptureException(
                code = AudioCaptureErrorCode.INIT_FAILED,
                message = "Failed to construct AudioRecord",
                cause = t,
            )
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            if (fgsStarted) fgsBridge.stopAfterCapture()
            throw AudioCaptureException(
                code = AudioCaptureErrorCode.INIT_FAILED,
                message = "AudioRecord state not initialized (${record.state})",
            )
        }

        try {
            record.startRecording()
        } catch (se: SecurityException) {
            runCatching { record.release() }
            if (fgsStarted) fgsBridge.stopAfterCapture()
            throw AudioCaptureException(
                code = AudioCaptureErrorCode.PERMISSION_DENIED,
                message = "RECORD_AUDIO denied on startRecording()",
                cause = se,
            )
        } catch (t: Throwable) {
            runCatching { record.release() }
            if (fgsStarted) fgsBridge.stopAfterCapture()
            throw AudioCaptureException(
                code = AudioCaptureErrorCode.START_FAILED,
                message = "AudioRecord.startRecording() failed",
                cause = t,
            )
        }

        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            runCatching { record.stop() }
            runCatching { record.release() }
            if (fgsStarted) fgsBridge.stopAfterCapture()
            throw AudioCaptureException(
                code = AudioCaptureErrorCode.START_FAILED,
                message = "AudioRecord did not enter RECORDSTATE_RECORDING",
            )
        }

        val session = CaptureSessionImpl(record, listener, fgsStarted)
        session.startReaderThread()
        return session
    }

    private inner class CaptureSessionImpl(
        private val record: AudioRecord,
        private val listener: AudioCaptureListener,
        private val fgsStarted: Boolean,
    ) : AudioCaptureSession {
        private val activeFlag = AtomicBoolean(true)
        private val stopCalled = AtomicBoolean(false)
        private val released = AtomicBoolean(false)
        private val zeroAudioFlag = AtomicBoolean(false)
        private val totalSamplesRead = AtomicLong(0L)
        private val probe = ZeroAudioProbe(
            thresholdSamples = (sampleRateHz * AudioCaptureConstants.ZERO_AUDIO_PROBE_MS) / 1000,
        )

        override val isActive: Boolean
            get() = activeFlag.get()

        override val zeroAudioDetected: Boolean
            get() = zeroAudioFlag.get()

        override val capturedAudioMs: Long
            get() = AudioCaptureConstants.samplesToMs(totalSamplesRead.get(), sampleRateHz)

        fun startReaderThread() {
            val thread = Thread(::readLoop, "silan-voice-capture").apply {
                isDaemon = true
            }
            thread.start()
        }

        override fun stopAndRelease() {
            activeFlag.set(false)
            // Calling stop() unblocks any in-flight AudioRecord.read() immediately on Android;
            // the reader thread's finally block performs release() right after read() unwinds
            // so we never block the UI thread and never release native memory mid-read.
            if (stopCalled.compareAndSet(false, true)) {
                runCatching { record.stop() }
            }
        }

        private fun readLoop() {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val buffer = ShortArray(AudioCaptureConstants.FRAME_SAMPLES)
            var lastRmsEmitMs = Long.MIN_VALUE
            var warningEmitted = false
            var hitMaxDuration = false
            var terminalError: AudioCaptureException? = null

            try {
                while (activeFlag.get()) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (!activeFlag.get()) break

                    if (read < 0) {
                        terminalError = AudioCaptureException(
                            code = AudioCaptureErrorCode.READ_FAILED,
                            message = "AudioRecord.read returned error code $read",
                        )
                        activeFlag.set(false)
                        break
                    }
                    if (read == 0) {
                        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                            zeroAudioFlag.set(true)
                            listener.onZeroAudioDetected()
                            terminalError = AudioCaptureException(
                                code = AudioCaptureErrorCode.READ_FAILED,
                                message = "AudioRecord stopped unexpectedly by system",
                            )
                            activeFlag.set(false)
                            break
                        }
                        continue
                    }

                    val totalSamples = totalSamplesRead.addAndGet(read.toLong())
                    val elapsedMs = AudioCaptureConstants.samplesToMs(totalSamples, sampleRateHz)

                    // Deliver PCM immediately to ASR ring buffer without blocking.
                    listener.onPcmFrame(buffer, read)

                    if (probe.observe(buffer, read)) {
                        zeroAudioFlag.set(true)
                        fgsBridge.onZeroAudioObserved()
                        listener.onZeroAudioDetected()
                    }

                    val now = clockMs()
                    if (lastRmsEmitMs == Long.MIN_VALUE || now - lastRmsEmitMs >= rmsEmitIntervalMs) {
                        lastRmsEmitMs = now
                        listener.onRmsLevel(AudioCaptureConstants.computeNormalizedRms(buffer, read))
                    }

                    val warningLeadMs = if (warningDurationMs in 1L until maxDurationMs) {
                        maxDurationMs - warningDurationMs
                    } else {
                        0L
                    }
                    when (
                        VoiceDictationTiming.resolveCaptureCapState(
                            elapsedMs = elapsedMs,
                            maxDurationMs = maxDurationMs,
                            warningLeadMs = warningLeadMs,
                        )
                    ) {
                        VoiceCaptureCapState.NEARING_CAP -> {
                            if (!warningEmitted) {
                                warningEmitted = true
                                listener.onDurationWarning(elapsedMs, maxDurationMs)
                            }
                        }
                        VoiceCaptureCapState.CAP_REACHED -> {
                            hitMaxDuration = true
                            activeFlag.set(false)
                            break
                        }
                        VoiceCaptureCapState.NORMAL -> Unit
                    }
                }
            } catch (t: Throwable) {
                if (activeFlag.get()) {
                    terminalError = AudioCaptureException(
                        code = AudioCaptureErrorCode.READ_FAILED,
                        message = "Unexpected exception in AudioRecord read loop",
                        cause = t,
                    )
                    activeFlag.set(false)
                }
            } finally {
                releaseRecordOnce()
            }

            if (hitMaxDuration) {
                listener.onMaxDurationReached(capturedAudioMs)
            } else if (terminalError != null) {
                listener.onError(terminalError)
            }
        }

        private fun releaseRecordOnce() {
            if (stopCalled.compareAndSet(false, true)) {
                runCatching { record.stop() }
            }
            if (released.compareAndSet(false, true)) {
                runCatching { record.release() }
                if (fgsStarted) {
                    fgsBridge.stopAfterCapture()
                }
            }
        }
    }
}
