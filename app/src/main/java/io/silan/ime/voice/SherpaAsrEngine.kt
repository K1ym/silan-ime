package io.silan.ime.voice

import android.content.ComponentCallbacks2
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Internal abstraction over native `sherpa-onnx` JNI classes for pure JVM unit testing. */
internal interface SherpaStreamHandle {
    fun acceptWaveform(samples: FloatArray, sampleRate: Int)
    fun inputFinished()
    fun release()
}

internal interface SherpaRecognizerHandle {
    fun createStream(): SherpaStreamHandle
    fun isReady(stream: SherpaStreamHandle): Boolean
    fun decode(stream: SherpaStreamHandle)
    fun getResultText(stream: SherpaStreamHandle): String
    fun isEndpoint(stream: SherpaStreamHandle): Boolean
    fun release()
}

private class NativeSherpaStreamHandle(
    val native: OnlineStream,
) : SherpaStreamHandle {
    override fun acceptWaveform(samples: FloatArray, sampleRate: Int) =
        native.acceptWaveform(samples, sampleRate)

    override fun inputFinished() = native.inputFinished()

    override fun release() = native.release()
}

private class NativeSherpaRecognizerHandle(
    private val native: OnlineRecognizer,
) : SherpaRecognizerHandle {
    override fun createStream(): SherpaStreamHandle =
        NativeSherpaStreamHandle(native.createStream())

    override fun isReady(stream: SherpaStreamHandle): Boolean =
        native.isReady((stream as NativeSherpaStreamHandle).native)

    override fun decode(stream: SherpaStreamHandle) =
        native.decode((stream as NativeSherpaStreamHandle).native)

    override fun getResultText(stream: SherpaStreamHandle): String =
        native.getResult((stream as NativeSherpaStreamHandle).native).text

    override fun isEndpoint(stream: SherpaStreamHandle): Boolean =
        native.isEndpoint((stream as NativeSherpaStreamHandle).native)

    override fun release() = native.release()
}

/**
 * On-device streaming ASR engine backed by `sherpa-onnx` [OnlineRecognizer].
 *
 * Lifecycle guarantees:
 * - Lazy loading: zero native memory allocated at IME startup.
 * - Cold-load ring buffer: up to 4s (~128 KB) of 16 kHz PCM buffered while model initializes.
 * - Idle auto-unload: releases native memory (~300 MB) after 3 minutes of inactivity or on
 *   `onTrimMemory(TRIM_MEMORY_RUNNING_LOW)`+.
 */
class SherpaAsrEngine internal constructor(
    private val modelPathsProvider: () -> InstalledModelPaths?,
    private val spec: VoiceModelSpec = VoiceModelManifest.DEFAULT,
    private val backendFactory: (InstalledModelPaths, VoiceModelSpec, Int) -> SherpaRecognizerHandle = DEFAULT_BACKEND_FACTORY,
    private val numThreads: Int = defaultNumThreads(),
    private val idleUnloadDelayMs: Long = DEFAULT_IDLE_UNLOAD_DELAY_MS,
    private val tailPaddingMs: Int = DEFAULT_TAIL_PADDING_MS,
    private val ringBufferCapacitySamples: Int = PcmRingBuffer.DEFAULT_CAPACITY_SAMPLES,
    private val worker: ExecutorService = newWorkerExecutor(),
    private val scheduler: ScheduledExecutorService = newIdleScheduler(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val nanoClock: () -> Long = System::nanoTime,
) : AsrEngine {

    constructor(
        store: VoiceModelStore,
        spec: VoiceModelSpec = VoiceModelManifest.DEFAULT,
    ) : this(
        modelPathsProvider = { store.resolveInstalled(spec) },
        spec = spec,
    )

    private val stateRef = AtomicReference(AsrEngineState.UNLOADED)
    private val loadedFlag = AtomicBoolean(false)
    private val activeSessionFlag = AtomicBoolean(false)
    private val pendingTrimUnload = AtomicBoolean(false)
    private val idleTimerLock = Any()
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    // Only accessed on [worker].
    private var recognizer: SherpaRecognizerHandle? = null
    private var loadedModelId: String? = null

    override val state: AsrEngineState
        get() = stateRef.get()

    override val isLoaded: Boolean
        get() = loadedFlag.get()

    override fun warmupAsync(onComplete: ((Result<Long>) -> Unit)?) {
        cancelIdleUnloadTimer()
        worker.execute {
            val result = runCatching {
                ensureRecognizerLoaded().second
            }
            if (!activeSessionFlag.get()) {
                if (result.isSuccess) {
                    stateRef.set(AsrEngineState.READY)
                    scheduleIdleUnloadTimer()
                } else {
                    stateRef.set(if (loadedFlag.get()) AsrEngineState.READY else AsrEngineState.ERROR)
                }
            }
            onComplete?.invoke(result)
        }
    }

    override fun startSession(
        onPartial: (AsrPartialResult) -> Unit,
        onError: (Throwable) -> Unit,
    ): AsrSession {
        cancelIdleUnloadTimer()
        activeSessionFlag.set(true)
        if (!loadedFlag.get()) {
            stateRef.set(AsrEngineState.LOADING)
        } else {
            stateRef.set(AsrEngineState.RECOGNIZING)
        }
        val session = SessionImpl(onPartial = onPartial, onError = onError)
        session.beginAsync()
        return session
    }

    override fun onTrimMemory(level: Int) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return
        if (activeSessionFlag.get()) {
            pendingTrimUnload.set(true)
            return
        }
        releaseAsync()
    }

    override fun release() {
        cancelIdleUnloadTimer()
        pendingTrimUnload.set(false)
        val latch = CountDownLatch(1)
        worker.execute {
            try {
                unloadOnWorker()
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(RELEASE_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
    }

    private fun releaseAsync() {
        cancelIdleUnloadTimer()
        pendingTrimUnload.set(false)
        worker.execute {
            if (!activeSessionFlag.get()) {
                unloadOnWorker()
            } else {
                pendingTrimUnload.set(true)
            }
        }
    }

    private fun ensureRecognizerLoaded(): Pair<SherpaRecognizerHandle, Long> {
        val paths = modelPathsProvider() ?: throw AsrModelNotInstalledException()
        val existing = recognizer
        if (existing != null && loadedModelId == paths.modelId) {
            return existing to 0L
        }
        if (existing != null) {
            unloadOnWorker()
        }
        stateRef.set(AsrEngineState.LOADING)
        val startNs = nanoClock()
        val created = backendFactory(paths, spec, numThreads)
        val loadMs = ((nanoClock() - startNs) / 1_000_000L).coerceAtLeast(0L)
        recognizer = created
        loadedModelId = paths.modelId
        loadedFlag.set(true)
        return created to loadMs
    }

    private fun unloadOnWorker() {
        val current = recognizer
        recognizer = null
        loadedModelId = null
        loadedFlag.set(false)
        if (current != null) {
            runCatching { current.release() }
        }
        if (!activeSessionFlag.get()) {
            stateRef.set(AsrEngineState.UNLOADED)
        }
    }

    private fun scheduleIdleUnloadTimer() {
        if (idleUnloadDelayMs <= 0L) return
        synchronized(idleTimerLock) {
            idleUnloadFuture?.cancel(false)
            idleUnloadFuture = scheduler.schedule(
                {
                    if (!activeSessionFlag.get()) {
                        releaseAsync()
                    }
                },
                idleUnloadDelayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun cancelIdleUnloadTimer() {
        synchronized(idleTimerLock) {
            idleUnloadFuture?.cancel(false)
            idleUnloadFuture = null
        }
    }

    private inner class SessionImpl(
        private val onPartial: (AsrPartialResult) -> Unit,
        private val onError: (Throwable) -> Unit,
    ) : AsrSession {
        private val ringBuffer = PcmRingBuffer(ringBufferCapacitySamples)
        private val drainScheduled = AtomicBoolean(false)
        private val cancelled = AtomicBoolean(false)
        private val finished = AtomicBoolean(false)
        private val totalSamplesAccepted = AtomicLong(0L)
        private val sessionStartMs = clockMs()

        // Worker-confined state.
        private var handle: SherpaRecognizerHandle? = null
        private var stream: SherpaStreamHandle? = null
        private var initError: Throwable? = null
        private var modelLoadMs: Long = 0L
        private var firstCharMs: Long? = null
        private var totalCpuNs: Long = 0L
        private var lastEmittedText: String = ""

        fun beginAsync() {
            worker.execute {
                if (cancelled.get()) {
                    cleanupSessionOnWorker()
                    return@execute
                }
                try {
                    val (rec, loadMs) = ensureRecognizerLoaded()
                    modelLoadMs = loadMs
                    if (cancelled.get()) {
                        cleanupSessionOnWorker()
                        return@execute
                    }
                    handle = rec
                    stream = rec.createStream()
                    stateRef.set(AsrEngineState.RECOGNIZING)
                    drainRingBufferOnWorker()
                } catch (t: Throwable) {
                    initError = t
                    stateRef.set(if (loadedFlag.get()) AsrEngineState.READY else AsrEngineState.ERROR)
                    onError(t)
                    cleanupSessionOnWorker()
                }
            }
        }

        override fun acceptPcm16(samples: ShortArray, length: Int) {
            if (cancelled.get() || finished.get() || length <= 0) return
            val clampedLen = length.coerceAtMost(samples.size)
            ringBuffer.writePcm16(samples, 0, clampedLen)
            totalSamplesAccepted.addAndGet(clampedLen.toLong())
            scheduleDrain()
        }

        override fun acceptFloat(samples: FloatArray, length: Int) {
            if (cancelled.get() || finished.get() || length <= 0) return
            val clampedLen = length.coerceAtMost(samples.size)
            ringBuffer.writeFloat(samples, 0, clampedLen)
            totalSamplesAccepted.addAndGet(clampedLen.toLong())
            scheduleDrain()
        }

        override fun finishAndFlush(): AsrFinalResult {
            if (!finished.compareAndSet(false, true)) {
                return AsrFinalResult(
                    text = lastEmittedText,
                    audioMs = samplesToMs(totalSamplesAccepted.get()),
                    modelLoadMs = modelLoadMs,
                    firstCharMs = firstCharMs,
                    flushMs = 0L,
                    asrCpuMs = totalCpuNs / 1_000_000L,
                )
            }

            val resultRef = AtomicReference<AsrFinalResult>()
            val latch = CountDownLatch(1)
            worker.execute {
                try {
                    resultRef.set(flushOnWorker())
                } finally {
                    cleanupSessionOnWorker()
                    latch.countDown()
                }
            }
            latch.await()
            return resultRef.get()
        }

        override fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            finished.set(true)
            ringBuffer.clear()
            worker.execute {
                cleanupSessionOnWorker()
            }
        }

        private fun scheduleDrain() {
            if (drainScheduled.compareAndSet(false, true)) {
                worker.execute {
                    drainScheduled.set(false)
                    if (!cancelled.get() && stream != null) {
                        try {
                            drainRingBufferOnWorker()
                        } catch (t: Throwable) {
                            initError = t
                            onError(t)
                            cleanupSessionOnWorker()
                        }
                    }
                }
            }
        }

        private fun drainRingBufferOnWorker() {
            val rec = handle ?: return
            val st = stream ?: return
            val chunk = ringBuffer.drainToFloatArray()
            if (chunk.isEmpty()) return

            val t0 = nanoClock()
            st.acceptWaveform(chunk, spec.sampleRate)
            while (rec.isReady(st)) {
                rec.decode(st)
            }
            val normalized = normalizeAsrTranscript(rec.getResultText(st))
            val endpoint = rec.isEndpoint(st)
            totalCpuNs += (nanoClock() - t0).coerceAtLeast(0L)

            if (normalized.isNotEmpty() && firstCharMs == null) {
                firstCharMs = (clockMs() - sessionStartMs).coerceAtLeast(0L)
            }
            if (normalized != lastEmittedText) {
                lastEmittedText = normalized
                onPartial(
                    AsrPartialResult(
                        text = normalized,
                        isEndpoint = endpoint,
                        audioMs = samplesToMs(totalSamplesAccepted.get()),
                    ),
                )
            }
        }

        private fun flushOnWorker(): AsrFinalResult {
            val audioMs = samplesToMs(totalSamplesAccepted.get())
            if (cancelled.get()) {
                return AsrFinalResult(
                    text = "",
                    audioMs = audioMs,
                    modelLoadMs = modelLoadMs,
                    firstCharMs = firstCharMs,
                    flushMs = 0L,
                    asrCpuMs = totalCpuNs / 1_000_000L,
                )
            }
            if (initError != null) {
                return AsrFinalResult(
                    text = lastEmittedText,
                    audioMs = audioMs,
                    modelLoadMs = modelLoadMs,
                    firstCharMs = firstCharMs,
                    flushMs = 0L,
                    asrCpuMs = totalCpuNs / 1_000_000L,
                )
            }

            // Preserve any text already recognized if native decode fails during flush.
            return try {
                // Drain any remaining audio buffered before release.
                drainRingBufferOnWorker()

                val rec = handle
                val st = stream
                if (rec == null || st == null) {
                    return AsrFinalResult(
                        text = lastEmittedText,
                        audioMs = audioMs,
                        modelLoadMs = modelLoadMs,
                        firstCharMs = firstCharMs,
                        flushMs = 0L,
                        asrCpuMs = totalCpuNs / 1_000_000L,
                    )
                }

                val flushStartNs = nanoClock()
                val tailSamples = (spec.sampleRate * tailPaddingMs) / 1000
                if (tailSamples > 0) {
                    st.acceptWaveform(FloatArray(tailSamples), spec.sampleRate)
                }
                st.inputFinished()
                while (rec.isReady(st)) {
                    rec.decode(st)
                }
                val finalText = normalizeAsrTranscript(rec.getResultText(st))
                val flushNs = (nanoClock() - flushStartNs).coerceAtLeast(0L)
                totalCpuNs += flushNs

                if (finalText.isNotEmpty() && firstCharMs == null) {
                    firstCharMs = (clockMs() - sessionStartMs).coerceAtLeast(0L)
                }
                lastEmittedText = finalText

                AsrFinalResult(
                    text = finalText,
                    audioMs = audioMs,
                    modelLoadMs = modelLoadMs,
                    firstCharMs = firstCharMs,
                    flushMs = flushNs / 1_000_000L,
                    asrCpuMs = totalCpuNs / 1_000_000L,
                )
            } catch (_: Throwable) {
                AsrFinalResult(
                    text = lastEmittedText,
                    audioMs = audioMs,
                    modelLoadMs = modelLoadMs,
                    firstCharMs = firstCharMs,
                    flushMs = 0L,
                    asrCpuMs = totalCpuNs / 1_000_000L,
                )
            }
        }

        private fun cleanupSessionOnWorker() {
            val st = stream
            stream = null
            handle = null
            if (st != null) {
                runCatching { st.release() }
            }
            ringBuffer.clear()
            activeSessionFlag.set(false)
            if (pendingTrimUnload.compareAndSet(true, false)) {
                unloadOnWorker()
            } else if (loadedFlag.get()) {
                stateRef.set(AsrEngineState.READY)
                scheduleIdleUnloadTimer()
            } else if (initError == null) {
                stateRef.set(AsrEngineState.UNLOADED)
            }
        }

        private fun samplesToMs(samples: Long): Long =
            if (spec.sampleRate <= 0) 0L else (samples * 1000L) / spec.sampleRate.toLong()
    }

    companion object {
        const val DEFAULT_IDLE_UNLOAD_DELAY_MS = 3L * 60L * 1000L // 3 minutes
        // 1000 ms silence tail matches X-ASR 480ms chunk + lookahead flush requirement.
        const val DEFAULT_TAIL_PADDING_MS = 1000
        private const val RELEASE_WAIT_TIMEOUT_MS = 3_000L

        private val CJK_PUNCT_TRAILING_SPACE = Regex("""([，。？！；：、])\s+""")

        /**
         * Normalizes raw BPE streaming output without altering user wording:
         * trims outer whitespace and removes spurious ASCII space emitted after full-width CJK punctuation.
         */
        fun normalizeAsrTranscript(raw: String): String {
            if (raw.isEmpty()) return ""
            return CJK_PUNCT_TRAILING_SPACE.replace(raw.trim(), "$1")
        }

        private fun defaultNumThreads(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            return when {
                cores >= 6 -> 4
                cores >= 4 -> 2
                else -> 1
            }
        }

        private val DEFAULT_BACKEND_FACTORY: (InstalledModelPaths, VoiceModelSpec, Int) -> SherpaRecognizerHandle =
            { paths, spec, threads ->
                val config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(
                        sampleRate = spec.sampleRate,
                        featureDim = spec.featureDim,
                    ),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = paths.encoderPath,
                            decoder = paths.decoderPath,
                            joiner = paths.joinerPath,
                        ),
                        tokens = paths.tokensPath,
                        numThreads = threads,
                        debug = false,
                        provider = "cpu",
                    ),
                    enableEndpoint = false,
                    decodingMethod = "greedy_search",
                )
                NativeSherpaRecognizerHandle(
                    OnlineRecognizer(assetManager = null, config = config),
                )
            }

        private fun newWorkerExecutor(): ExecutorService =
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "silan-asr-worker").apply { isDaemon = true }
            }

        private fun newIdleScheduler(): ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "silan-asr-idle").apply { isDaemon = true }
            }
    }
}
