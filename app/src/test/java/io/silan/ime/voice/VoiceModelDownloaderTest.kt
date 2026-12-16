package io.silan.ime.voice

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class VoiceModelDownloaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var rootDir: File
    private lateinit var client: OkHttpClient
    private val payloads = linkedMapOf(
        "encoder.int8.onnx" to ByteArray(4096) { (it * 31 + 7).toByte() },
        "decoder.onnx" to ByteArray(1024) { (it * 17 + 3).toByte() },
        "joiner.int8.onnx" to ByteArray(512) { (it * 13 + 5).toByte() },
        "tokens.txt" to "a 1\nb 2\n你 3\n好 4\n".toByteArray(Charsets.UTF_8),
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        rootDir = tempFolder.newFolder("voice-models")
        client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
        client.dispatcher.executorService.shutdownNow()
    }

    @Test
    fun downloadsAllFourFilesVerifiesSha256AndAtomicallyActivates() {
        server.dispatcher = servingDispatcher(prefix = "/m1/")
        val spec = testSpec(listOf(server.url("/m1").toString()))
        val store = VoiceModelStore(rootDir, availableBytesProvider = { 500L * 1024L * 1024L })
        val downloader = newDownloader(store, spec)

        val states = CopyOnWriteArrayList<VoiceDownloadState>()
        val done = CountDownLatch(1)
        downloader.addListener { s ->
            states.add(s)
            if (s is VoiceDownloadState.Ready || s is VoiceDownloadState.Failed) {
                done.countDown()
            }
        }

        assertTrue(downloader.startDownload())
        assertTrue("download did not finish in time", done.await(10, TimeUnit.SECONDS))

        val finalState = downloader.state
        assertTrue("Expected Ready, got $finalState", finalState is VoiceDownloadState.Ready)
        assertTrue(states.any { it is VoiceDownloadState.Downloading })
        assertTrue(states.any { it is VoiceDownloadState.Verifying })
        assertTrue(store.isReady(spec))
        assertTrue(store.verifyActiveIntegrity(spec))
        assertTrue(store.readyMarkerFile(store.activeDir(spec)).isFile)
        assertFalse("staging dir should be atomically moved", store.stagingDir(spec).exists())
    }

    @Test
    fun resumesFromExistingPartFileWithHttp206Range() {
        val observedRanges = CopyOnWriteArrayList<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.path!!.substringAfterLast('/')
                val bytes = payloads[name] ?: return MockResponse().setResponseCode(404)
                val range = request.getHeader("Range")
                if (name == "encoder.int8.onnx") {
                    observedRanges.add(range)
                }
                if (range != null && range.startsWith("bytes=")) {
                    val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                    val slice = bytes.copyOfRange(start, bytes.size)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                        .setBody(Buffer().write(slice))
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
            }
        }

        val spec = testSpec(listOf(server.url("/m1").toString()))
        val store = VoiceModelStore(rootDir, availableBytesProvider = { 500L * 1024L * 1024L })
        val encoderSpec = spec.files.first()
        val part = store.partFile(spec, encoderSpec)
        part.parentFile!!.mkdirs()
        val prefixLen = 1500
        part.writeBytes(payloads["encoder.int8.onnx"]!!.copyOfRange(0, prefixLen))

        val downloader = newDownloader(store, spec)
        assertEquals(
            VoiceDownloadState.NotInstalled(hasPartialCache = true, cachedBytes = prefixLen.toLong()),
            downloader.state,
        )

        val done = CountDownLatch(1)
        downloader.addListener { s ->
            if (s is VoiceDownloadState.Ready || s is VoiceDownloadState.Failed) done.countDown()
        }
        downloader.startDownload()
        assertTrue(done.await(10, TimeUnit.SECONDS))

        assertTrue("Expected Ready, got ${downloader.state}", downloader.state is VoiceDownloadState.Ready)
        assertEquals(listOf("bytes=$prefixLen-"), observedRanges)
        assertTrue(store.verifyActiveIntegrity(spec))
    }

    @Test
    fun fallsBackCleanlyWhenServerIgnoresRangeWith200OrReturns416() {
        val encoderAttempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.path!!.substringAfterLast('/')
                val bytes = payloads[name] ?: return MockResponse().setResponseCode(404)
                if (name == "encoder.int8.onnx") {
                    // Return 416 on first ranged request, then 200 full body.
                    if (encoderAttempts.incrementAndGet() == 1 && request.getHeader("Range") != null) {
                        return MockResponse().setResponseCode(416)
                    }
                    return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
                }
                if (name == "decoder.onnx") {
                    // Ignore Range header and always reply 200 OK with full body.
                    return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
            }
        }

        val spec = testSpec(listOf(server.url("/m1").toString()))
        val store = VoiceModelStore(rootDir, availableBytesProvider = { 500L * 1024L * 1024L })
        store.stagingDir(spec).mkdirs()
        // Pre-seed both encoder (will hit 416) and decoder (will hit 200 ignore-Range).
        store.partFile(spec, spec.files[0]).writeBytes(ByteArray(300) { 0x55 })
        store.partFile(spec, spec.files[1]).writeBytes(ByteArray(200) { 0x22 })

        val downloader = newDownloader(store, spec)
        val done = CountDownLatch(1)
        downloader.addListener { s ->
            if (s is VoiceDownloadState.Ready || s is VoiceDownloadState.Failed) done.countDown()
        }
        downloader.startDownload()
        assertTrue(done.await(10, TimeUnit.SECONDS))

        assertTrue("Expected Ready, got ${downloader.state}", downloader.state is VoiceDownloadState.Ready)
        assertEquals(2, encoderAttempts.get())
        assertTrue(store.verifyActiveIntegrity(spec))
    }

    @Test
    fun switchesMirrorWhenPrimaryMirrorServesCorruptedBytes() {
        val mirror1Hits = AtomicInteger(0)
        val mirror2Hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                val name = path.substringAfterLast('/')
                val bytes = payloads[name] ?: return MockResponse().setResponseCode(404)
                if (path.startsWith("/bad/")) {
                    mirror1Hits.incrementAndGet()
                    // Same length as expected, but corrupted byte -> must fail SHA-256!
                    val corrupted = bytes.copyOf()
                    corrupted[0] = (corrupted[0].toInt() xor 0xFF).toByte()
                    return MockResponse().setResponseCode(200).setBody(Buffer().write(corrupted))
                }
                mirror2Hits.incrementAndGet()
                return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
            }
        }

        val spec = testSpec(listOf(server.url("/bad").toString(), server.url("/good").toString()))
        val store = VoiceModelStore(rootDir, availableBytesProvider = { 500L * 1024L * 1024L })
        val downloader = newDownloader(store, spec)

        val done = CountDownLatch(1)
        downloader.addListener { s ->
            if (s is VoiceDownloadState.Ready || s is VoiceDownloadState.Failed) done.countDown()
        }
        downloader.startDownload()
        assertTrue(done.await(10, TimeUnit.SECONDS))

        assertTrue("Expected Ready, got ${downloader.state}", downloader.state is VoiceDownloadState.Ready)
        assertTrue(mirror1Hits.get() >= 4)
        assertEquals(4, mirror2Hits.get())
        assertTrue(store.verifyActiveIntegrity(spec))
    }

    @Test
    fun failsWithChecksumMismatchWithoutPollutingActiveWhenAllMirrorsCorrupt() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.path!!.substringAfterLast('/')
                val bytes = payloads[name] ?: return MockResponse().setResponseCode(404)
                val bad = bytes.copyOf().apply { this[0] = (this[0].toInt() xor 0x0F).toByte() }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(bad))
            }
        }

        val spec = testSpec(listOf(server.url("/bad1").toString(), server.url("/bad2").toString()))
        val store = VoiceModelStore(rootDir, availableBytesProvider = { 500L * 1024L * 1024L })
        val downloader = newDownloader(store, spec)

        val done = CountDownLatch(1)
        downloader.addListener { s ->
            if (s is VoiceDownloadState.Ready || s is VoiceDownloadState.Failed) done.countDown()
        }
        downloader.startDownload()
        assertTrue(done.await(10, TimeUnit.SECONDS))

        val failed = downloader.state as? VoiceDownloadState.Failed
        assertNotNull("Expected Failed state", failed)
        assertEquals(VoiceDownloadFailure.CHECKSUM_MISMATCH, failed!!.reason)
        assertFalse(store.isReady(spec))
        assertNull(store.resolveInstalled(spec))
    }

    @Test
    fun rejectsStartWhenDiskSpaceBelowHeadroomWithoutNetworkCalls() {
        val spec = testSpec(listOf(server.url("/m1").toString()))
        val store = VoiceModelStore(rootDir, availableBytesProvider = { 1024L }) // tiny disk
        val downloader = newDownloader(store, spec, headroomBytes = 100L * 1024L * 1024L)

        assertFalse(downloader.startDownload())
        val failed = downloader.state as? VoiceDownloadState.Failed
        assertNotNull(failed)
        assertEquals(VoiceDownloadFailure.INSUFFICIENT_STORAGE, failed!!.reason)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun cancelPreservesPartFileAndDeleteInvokesReleaseBeforeWipingDisk() {
        val startedSecondFile = CountDownLatch(1)
        val allowSecondFileToFinish = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.path!!.substringAfterLast('/')
                val bytes = payloads[name] ?: return MockResponse().setResponseCode(404)
                if (name == "decoder.onnx") {
                    startedSecondFile.countDown()
                    allowSecondFileToFinish.await(5, TimeUnit.SECONDS)
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
            }
        }

        val spec = testSpec(listOf(server.url("/m1").toString()))
        val store = VoiceModelStore(rootDir, availableBytesProvider = { 500L * 1024L * 1024L })
        val downloader = newDownloader(store, spec)

        val cancelledLatch = CountDownLatch(1)
        downloader.addListener { s ->
            if (s is VoiceDownloadState.NotInstalled && s.hasPartialCache) {
                cancelledLatch.countDown()
            }
        }

        assertTrue(downloader.startDownload())
        assertTrue(startedSecondFile.await(5, TimeUnit.SECONDS))
        downloader.cancel()
        allowSecondFileToFinish.countDown()
        assertTrue("Expected cancelled NotInstalled with cache", cancelledLatch.await(5, TimeUnit.SECONDS))

        // encoder.int8.onnx was already verified & staged, so partial cache is preserved!
        assertTrue(store.hasStagingCache(spec))
        assertEquals(payloads["encoder.int8.onnx"]!!.size.toLong(), store.stagedBytes(spec))

        // Clear partial cache removes staging.
        val cleared = CountDownLatch(1)
        downloader.clearPartialCache { cleared.countDown() }
        assertTrue(cleared.await(5, TimeUnit.SECONDS))
        assertFalse(store.hasStagingCache(spec))

        // Now complete a fresh install and verify deleteModel calls onBeforeDelete BEFORE erasing active files.
        server.dispatcher = servingDispatcher(prefix = "/m1/")
        val readyLatch = CountDownLatch(1)
        downloader.addListener { s -> if (s is VoiceDownloadState.Ready) readyLatch.countDown() }
        assertTrue(downloader.startDownload())
        assertTrue(readyLatch.await(10, TimeUnit.SECONDS))
        assertTrue(store.isReady(spec))

        val filesExistedDuringCallback = AtomicBoolean(false)
        val deletedLatch = CountDownLatch(1)
        downloader.deleteModel(
            onBeforeDelete = { filesExistedDuringCallback.set(store.isReady(spec)) },
            onComplete = { deletedLatch.countDown() },
        )
        assertTrue(deletedLatch.await(5, TimeUnit.SECONDS))
        assertTrue("onBeforeDelete must run before deleting files on disk", filesExistedDuringCallback.get())
        assertFalse(store.isReady(spec))
        assertFalse(store.activeDir(spec).exists())
        assertFalse(store.stagingDir(spec).exists())
        assertEquals(VoiceDownloadState.NotInstalled(false, 0L), downloader.state)
    }

    private fun servingDispatcher(prefix: String): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            if (!path.startsWith(prefix)) return MockResponse().setResponseCode(404)
            val name = path.substringAfterLast('/')
            val bytes = payloads[name] ?: return MockResponse().setResponseCode(404)
            return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
        }
    }

    private fun newDownloader(
        store: VoiceModelStore,
        spec: VoiceModelSpec,
        headroomBytes: Long = 1024L,
    ): VoiceModelDownloader = VoiceModelDownloader(
        store = store,
        spec = spec,
        client = client,
        executor = Executors.newSingleThreadExecutor(),
        headroomBytes = headroomBytes,
    )

    private fun testSpec(mirrors: List<String>): VoiceModelSpec = VoiceModelSpec(
        id = "test-model-v1",
        displayName = "Test Model",
        version = "1.0",
        license = "Apache-2.0",
        sampleRate = 16_000,
        featureDim = 80,
        chunkMs = 480,
        hasPunctuation = true,
        encoderFile = "encoder.int8.onnx",
        decoderFile = "decoder.onnx",
        joinerFile = "joiner.int8.onnx",
        tokensFile = "tokens.txt",
        officialTarballUrl = "https://example.com/test.tar.bz2",
        officialTarballSha256 = "0".repeat(64),
        mirrorBaseUrls = mirrors,
        files = payloads.map { (name, bytes) ->
            VoiceModelFileSpec(name = name, sizeBytes = bytes.size.toLong(), sha256 = sha256(bytes))
        },
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
