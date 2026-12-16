package io.silan.ime.voice

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Delayed
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SherpaAsrEngineTest {

    @Test
    fun pcmRingBufferDrainsInFifoOrderAndOverwritesOldestOnOverflow() {
        val rb = PcmRingBuffer(capacitySamples = 4)
        rb.writePcm16(shortArrayOf(16384, -16384, 0))
        assertEquals(3, rb.bufferedSamples)
        assertEquals(0L, rb.droppedSamples)

        // Write 3 more into capacity 4 -> oldest 2 samples dropped, remaining: [0, 8192, 16384, -32768]
        rb.writePcm16(shortArrayOf(8192, 16384, -32768))
        assertEquals(4, rb.bufferedSamples)
        assertEquals(2L, rb.droppedSamples)

        val drained = rb.drainToFloatArray()
        assertEquals(4, drained.size)
        assertEquals(0f, drained[0], 1e-4f)
        assertEquals(0.25f, drained[1], 1e-4f)
        assertEquals(0.5f, drained[2], 1e-4f)
        assertEquals(-1.0f, drained[3], 1e-4f)
        assertEquals(0, rb.bufferedSamples)
    }

    @Test
    fun normalizeAsrTranscriptRemovesSpuriousSpaceAfterCjkPunctuationOnly() {
        assertEquals(
            "嗯，那个周四下午可以啊，今天看 React PR！",
            SherpaAsrEngine.normalizeAsrTranscript("  嗯， 那个周四下午可以啊， 今天看 React PR！  "),
        )
        assertEquals(
            "Let's sync on the roadmap tomorrow.",
            SherpaAsrEngine.normalizeAsrTranscript("Let's sync on the roadmap tomorrow."),
        )
    }

    @Test
    fun coldLoadBuffersAudioInRingBufferReplaysWithoutDroppingAndFlushesTail() {
        val factoryEntered = CountDownLatch(1)
        val allowFactoryFinish = CountDownLatch(1)
        val fakeBackend = FakeSherpaRecognizerHandle()
        val factoryCalls = AtomicInteger(0)
        val scheduler = ManualScheduledExecutor()
        var nowNs = 1_000_000_000L

        val engine = SherpaAsrEngine(
            modelPathsProvider = { dummyPaths() },
            backendFactory = { _, _, _ ->
                factoryCalls.incrementAndGet()
                factoryEntered.countDown()
                allowFactoryFinish.await(5, TimeUnit.SECONDS)
                nowNs += 250_000_000L // simulate 250ms native load
                fakeBackend
            },
            idleUnloadDelayMs = 180_000L,
            tailPaddingMs = 1000,
            worker = Executors.newSingleThreadExecutor(),
            scheduler = scheduler,
            nanoClock = { nowNs },
        )

        // Lazy: never loads on construction.
        assertEquals(AsrEngineState.UNLOADED, engine.state)
        assertFalse(engine.isLoaded)
        assertEquals(0, factoryCalls.get())

        val partials = CopyOnWriteArrayList<AsrPartialResult>()
        val session = engine.startSession(onPartial = { partials.add(it) })
        assertTrue(factoryEntered.await(5, TimeUnit.SECONDS))

        // Feed 0.5s of audio while the native model is still cold-loading!
        session.acceptPcm16(ShortArray(8_000) { 1000 })
        // Unblock native load.
        allowFactoryFinish.countDown()

        val finalResult = session.finishAndFlush()
        assertEquals(1, factoryCalls.get())
        assertTrue(engine.isLoaded)
        assertEquals(AsrEngineState.READY, engine.state)
        assertEquals(500L, finalResult.audioMs)
        assertEquals(250L, finalResult.modelLoadMs)
        // 8,000 audio samples + 16,000 tail silence padding samples = 24,000 samples fed in order!
        assertEquals(24_000, fakeBackend.lastStream!!.acceptedSamples.get())
        assertTrue(fakeBackend.lastStream!!.inputFinishedCalled.get())
        assertTrue(finalResult.text.contains("你好"))
        assertTrue("Expected idle unload scheduled", scheduler.hasActiveTask())

        // Second session is warm (modelLoadMs == 0) and cancels the idle timer.
        val session2 = engine.startSession(onPartial = {})
        assertFalse("Idle unload must be cancelled during active session", scheduler.hasActiveTask())
        session2.acceptPcm16(ShortArray(1_600) { 500 })
        val res2 = session2.finishAndFlush()
        assertEquals(1, factoryCalls.get())
        assertEquals(0L, res2.modelLoadMs)
        assertTrue(scheduler.hasActiveTask())

        // Fire the 3-minute idle unload deterministically!
        scheduler.runPending()
        // Wait for worker unload via a synchronous release/state barrier.
        val releasedLatch = CountDownLatch(1)
        engine.release() // ensures worker drained
        releasedLatch.countDown()
        assertFalse(engine.isLoaded)
        assertEquals(AsrEngineState.UNLOADED, engine.state)
        assertTrue(fakeBackend.released.get())
    }

    @Test
    fun trimMemoryUnloadsImmediatelyWhenIdleAndDefersWhenRecognizing() {
        val fakeBackend = FakeSherpaRecognizerHandle()
        val scheduler = ManualScheduledExecutor()
        val engine = SherpaAsrEngine(
            modelPathsProvider = { dummyPaths() },
            backendFactory = { _, _, _ -> fakeBackend },
            idleUnloadDelayMs = 180_000L,
            worker = Executors.newSingleThreadExecutor(),
            scheduler = scheduler,
        )

        val session = engine.startSession(onPartial = {})
        session.acceptPcm16(ShortArray(1_600) { 100 })
        // Signal low memory mid-utterance: must NOT unload while session is active.
        engine.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        val finalResult = session.finishAndFlush()
        assertTrue(finalResult.text.isNotEmpty())

        // After session finishes, deferred trim unload releases native handle.
        assertFalse(engine.isLoaded)
        assertTrue(fakeBackend.released.get())
        assertEquals(AsrEngineState.UNLOADED, engine.state)
    }

    @Test
    fun missingModelReportsAsrModelNotInstalledException() {
        val errorRef = AtomicReference<Throwable?>()
        val errLatch = CountDownLatch(1)
        val engine = SherpaAsrEngine(
            modelPathsProvider = { null },
            worker = Executors.newSingleThreadExecutor(),
            scheduler = ManualScheduledExecutor(),
        )

        val session = engine.startSession(
            onPartial = {},
            onError = {
                errorRef.set(it)
                errLatch.countDown()
            },
        )
        assertTrue(errLatch.await(5, TimeUnit.SECONDS))
        assertNotNull(errorRef.get())
        assertTrue(errorRef.get() is AsrModelNotInstalledException)
        val res = session.finishAndFlush()
        assertEquals("", res.text)
    }

    @Test
    fun midStreamDecodeErrorReportsCallbackAndPreservesRecognizedTextOnFlush() {
        val fakeBackend = FakeSherpaRecognizerHandle()
        val errorRef = AtomicReference<Throwable?>()
        val errLatch = CountDownLatch(1)
        val firstPartialLatch = CountDownLatch(1)
        val engine = SherpaAsrEngine(
            modelPathsProvider = { dummyPaths() },
            backendFactory = { _, _, _ -> fakeBackend },
            worker = Executors.newSingleThreadExecutor(),
            scheduler = ManualScheduledExecutor(),
        )

        val session = engine.startSession(
            onPartial = {
                if (it.text.isNotEmpty()) firstPartialLatch.countDown()
            },
            onError = {
                errorRef.set(it)
                errLatch.countDown()
            },
        )
        session.acceptPcm16(ShortArray(1_600) { 500 })
        assertTrue(firstPartialLatch.await(5, TimeUnit.SECONDS))

        // Inject mid-stream decode failure on the next audio chunk.
        fakeBackend.throwOnDecode = true
        session.acceptPcm16(ShortArray(1_600) { 500 })
        assertTrue(errLatch.await(5, TimeUnit.SECONDS))
        assertNotNull(errorRef.get())

        // Even if finishAndFlush is called afterwards, already-recognized text is preserved.
        val res = session.finishAndFlush()
        assertEquals("你好", res.text)
    }

    private fun dummyPaths(): InstalledModelPaths = InstalledModelPaths(
        modelId = VoiceModelManifest.DEFAULT.id,
        directory = File("/tmp/dummy-model"),
        encoderPath = "/tmp/dummy-model/encoder.int8.onnx",
        decoderPath = "/tmp/dummy-model/decoder.onnx",
        joinerPath = "/tmp/dummy-model/joiner.int8.onnx",
        tokensPath = "/tmp/dummy-model/tokens.txt",
        totalBytes = VoiceModelManifest.DEFAULT.totalBytes,
    )

    private class FakeSherpaStreamHandle : SherpaStreamHandle {
        val acceptedSamples = AtomicInteger(0)
        val inputFinishedCalled = AtomicBoolean(false)
        val released = AtomicBoolean(false)
        var readyCount = 0

        override fun acceptWaveform(samples: FloatArray, sampleRate: Int) {
            acceptedSamples.addAndGet(samples.size)
            readyCount++
        }

        override fun inputFinished() {
            inputFinishedCalled.set(true)
            readyCount++
        }

        override fun release() {
            released.set(true)
        }
    }

    private class FakeSherpaRecognizerHandle : SherpaRecognizerHandle {
        val released = AtomicBoolean(false)
        @Volatile
        var throwOnDecode = false
        @Volatile
        var lastStream: FakeSherpaStreamHandle? = null

        override fun createStream(): SherpaStreamHandle =
            FakeSherpaStreamHandle().also { lastStream = it }

        override fun isReady(stream: SherpaStreamHandle): Boolean =
            (stream as FakeSherpaStreamHandle).readyCount > 0

        override fun decode(stream: SherpaStreamHandle) {
            if (throwOnDecode) throw IllegalStateException("native decode crash")
            (stream as FakeSherpaStreamHandle).readyCount--
        }

        override fun getResultText(stream: SherpaStreamHandle): String {
            val st = stream as FakeSherpaStreamHandle
            return if (st.inputFinishedCalled.get()) "你好， Silan。" else "你好"
        }

        override fun isEndpoint(stream: SherpaStreamHandle): Boolean = false

        override fun release() {
            released.set(true)
        }
    }

    private class ManualScheduledExecutor : ScheduledExecutorService {
        private var currentTask: Runnable? = null
        private var currentCancelled = false

        fun hasActiveTask(): Boolean = currentTask != null && !currentCancelled

        fun runPending() {
            val task = currentTask
            if (task != null && !currentCancelled) {
                currentTask = null
                task.run()
            }
        }

        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            currentTask = command
            currentCancelled = false
            return object : ScheduledFuture<Unit> {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                    currentCancelled = true
                    currentTask = null
                    return true
                }
                override fun isCancelled(): Boolean = currentCancelled
                override fun isDone(): Boolean = currentCancelled || currentTask == null
                override fun get() = Unit
                override fun get(timeout: Long, unit: TimeUnit) = Unit
                override fun getDelay(u: TimeUnit): Long = delay
                override fun compareTo(other: Delayed?): Int = 0
            }
        }

        override fun <V> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> =
            throw UnsupportedOperationException()
        override fun scheduleAtFixedRate(c: Runnable, i: Long, p: Long, u: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()
        override fun scheduleWithFixedDelay(c: Runnable, i: Long, d: Long, u: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()
        override fun shutdown() {}
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown(): Boolean = false
        override fun isTerminated(): Boolean = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
        override fun <T> submit(task: Callable<T>): Future<T> = throw UnsupportedOperationException()
        override fun <T> submit(task: Runnable, result: T): Future<T> = throw UnsupportedOperationException()
        override fun submit(task: Runnable): Future<*> = throw UnsupportedOperationException()
        override fun <T> invokeAll(tasks: MutableCollection<out Callable<T>>): MutableList<Future<T>> =
            throw UnsupportedOperationException()
        override fun <T> invokeAll(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): MutableList<Future<T>> = throw UnsupportedOperationException()
        override fun <T> invokeAny(tasks: MutableCollection<out Callable<T>>): T =
            throw UnsupportedOperationException()
        override fun <T> invokeAny(tasks: MutableCollection<out Callable<T>>, timeout: Long, unit: TimeUnit): T =
            throw UnsupportedOperationException()
        override fun execute(command: Runnable) { command.run() }
    }
}
