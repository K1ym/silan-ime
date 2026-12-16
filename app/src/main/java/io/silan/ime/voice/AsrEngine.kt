package io.silan.ime.voice

enum class AsrEngineState {
    UNLOADED,
    LOADING,
    READY,
    RECOGNIZING,
    ERROR,
}

data class AsrPartialResult(
    val text: String,
    val isEndpoint: Boolean = false,
    val audioMs: Long = 0L,
) {
    // Never leak transcript text into logs via toString().
    override fun toString(): String =
        "AsrPartialResult(chars=${text.length}, isEndpoint=$isEndpoint, audioMs=$audioMs)"
}

data class AsrFinalResult(
    val text: String,
    val audioMs: Long,
    val modelLoadMs: Long,
    val firstCharMs: Long?,
    val flushMs: Long,
    val asrCpuMs: Long,
) {
    val rtf: Double
        get() = if (audioMs > 0L) asrCpuMs.toDouble() / audioMs.toDouble() else 0.0

    // Never leak transcript text into logs via toString().
    override fun toString(): String =
        "AsrFinalResult(chars=${text.length}, audioMs=$audioMs, modelLoadMs=$modelLoadMs, " +
            "firstCharMs=$firstCharMs, flushMs=$flushMs, asrCpuMs=$asrCpuMs)"
}

class AsrModelNotInstalledException(
    message: String = "Voice ASR model is not installed",
) : IllegalStateException(message)

/**
 * Active streaming ASR session fed by Task 2's 16 kHz mono AudioRecord loop.
 */
interface AsrSession {
    /** Feeds 16 kHz mono signed 16-bit PCM frames. Non-blocking; safe from audio capture thread. */
    fun acceptPcm16(samples: ShortArray, length: Int = samples.size)

    /** Feeds 16 kHz mono normalized float frames in [-1.0, 1.0]. Non-blocking. */
    fun acceptFloat(samples: FloatArray, length: Int = samples.size)

    /** Flushes remaining buffered audio and tail padding, then returns the final transcript and metrics. */
    fun finishAndFlush(): AsrFinalResult

    /** Cancels recognition immediately without tail flush. */
    fun cancel()
}

/**
 * On-device streaming ASR engine abstraction decoupled from Android UI and AudioRecord.
 */
interface AsrEngine {
    val state: AsrEngineState
    val isLoaded: Boolean

    /** Preloads the native recognizer on the background worker thread when the model is installed. */
    fun warmupAsync(onComplete: ((Result<Long>) -> Unit)? = null)

    /**
     * Starts a streaming recognition session.
     *
     * If the native recognizer is cold-loading, audio accepted via [AsrSession.acceptPcm16] is
     * held in an in-memory ring buffer (up to 4 seconds at 16 kHz, ~128 KB) and replayed once
     * ready so leading syllables are never dropped.
     */
    fun startSession(
        onPartial: (AsrPartialResult) -> Unit,
        onError: (Throwable) -> Unit = {},
    ): AsrSession

    /** Unloads native memory when the system signals memory pressure (TRIM_MEMORY_RUNNING_LOW+). */
    fun onTrimMemory(level: Int)

    /** Immediately unloads native recognizer memory. */
    fun release()
}

/**
 * Fixed-capacity 16-bit PCM ring buffer (~128 KB for 4 seconds at 16 kHz mono).
 * Overwrites oldest samples when full so cold-loading never grows unbounded memory.
 */
class PcmRingBuffer(
    val capacitySamples: Int = DEFAULT_CAPACITY_SAMPLES,
) {
    init {
        require(capacitySamples > 0) { "capacitySamples must be positive" }
    }

    private val buffer = ShortArray(capacitySamples)
    private var readPos = 0
    private var writePos = 0
    private var count = 0
    private var dropped = 0L

    val bufferedSamples: Int
        @Synchronized get() = count

    val droppedSamples: Long
        @Synchronized get() = dropped

    @Synchronized
    fun writePcm16(samples: ShortArray, offset: Int = 0, length: Int = samples.size) {
        if (length <= 0) return
        val end = (offset + length).coerceAtMost(samples.size)
        var i = offset.coerceAtLeast(0)
        val total = end - i
        if (total <= 0) return

        // If incoming chunk alone exceeds capacity, only keep the newest capacitySamples.
        if (total >= capacitySamples) {
            val skip = total - capacitySamples
            dropped += count.toLong() + skip.toLong()
            val start = end - capacitySamples
            System.arraycopy(samples, start, buffer, 0, capacitySamples)
            readPos = 0
            writePos = 0
            count = capacitySamples
            return
        }

        val overflow = (count + total) - capacitySamples
        if (overflow > 0) {
            readPos = (readPos + overflow) % capacitySamples
            count -= overflow
            dropped += overflow.toLong()
        }

        val firstCopy = (capacitySamples - writePos).coerceAtMost(total)
        System.arraycopy(samples, i, buffer, writePos, firstCopy)
        writePos = (writePos + firstCopy) % capacitySamples
        val remaining = total - firstCopy
        if (remaining > 0) {
            System.arraycopy(samples, i + firstCopy, buffer, 0, remaining)
            writePos = remaining
        }
        count += total
    }

    @Synchronized
    fun writeFloat(samples: FloatArray, offset: Int = 0, length: Int = samples.size) {
        if (length <= 0) return
        val start = offset.coerceAtLeast(0)
        val end = (offset + length).coerceAtMost(samples.size)
        val n = end - start
        if (n <= 0) return
        val pcm = ShortArray(n)
        for (k in 0 until n) {
            val clamped = samples[start + k].coerceIn(-1f, 1f)
            pcm[k] = (clamped * 32767f).toInt().toShort()
        }
        writePcm16(pcm, 0, n)
    }

    @Synchronized
    fun drainToFloatArray(): FloatArray {
        if (count == 0) return FloatArray(0)
        val out = FloatArray(count)
        val firstPart = (capacitySamples - readPos).coerceAtMost(count)
        for (i in 0 until firstPart) {
            out[i] = buffer[readPos + i] / 32768f
        }
        val secondPart = count - firstPart
        for (i in 0 until secondPart) {
            out[firstPart + i] = buffer[i] / 32768f
        }
        readPos = 0
        writePos = 0
        count = 0
        return out
    }

    @Synchronized
    fun clear() {
        readPos = 0
        writePos = 0
        count = 0
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_CAPACITY_SECONDS = 4
        const val DEFAULT_CAPACITY_SAMPLES = SAMPLE_RATE_HZ * DEFAULT_CAPACITY_SECONDS // 64,000 shorts = 128 KB
    }
}
