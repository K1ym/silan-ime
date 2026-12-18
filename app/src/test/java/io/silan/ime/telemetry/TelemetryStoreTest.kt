package io.silan.ime.telemetry

import io.silan.ime.PerfTracker
import io.silan.ime.ai.AiMetricEvent
import io.silan.ime.ai.AiMetricsLogger
import io.silan.ime.voice.VoiceMetricEvent
import io.silan.ime.voice.VoiceMetricsLogger
import io.silan.ime.voice.VoiceOutcome
import io.silan.ime.voice.VoiceTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class TelemetryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun latencyReservoirComputesExactPercentilesAndBudgetOverruns() {
        val reservoir = LatencyReservoir(capacity = 100, budgetMs = 16.0)
        for (ms in 1L..100L) {
            reservoir.recordMillis(ms)
        }
        val snap = reservoir.snapshot()
        assertEquals(100L, snap.totalCount)
        assertEquals(100, snap.sampleCount)
        assertEquals(50.0, snap.p50Ms, 0.01)
        assertEquals(95.0, snap.p95Ms, 0.01)
        assertEquals(99.0, snap.p99Ms, 0.01)
        assertEquals(100.0, snap.maxMs, 0.01)
        assertEquals(50.5, snap.avgMs, 0.01)
        assertEquals(84L, snap.overBudgetCount)
        assertEquals(0.84, snap.overBudgetRate, 0.001)
    }

    @Test
    fun latencyReservoirWrapsRingBufferWithoutGrowing() {
        val reservoir = LatencyReservoir(capacity = 4, budgetMs = 10.0)
        for (ms in 1L..10L) {
            reservoir.recordMillis(ms)
        }
        val snap = reservoir.snapshot()
        assertEquals(10L, snap.totalCount)
        assertEquals(4, snap.sampleCount)
        // Last 4 samples are 7, 8, 9, 10 ms.
        assertEquals(8.0, snap.p50Ms, 0.01)
        assertEquals(10.0, snap.p95Ms, 0.01)
        assertEquals(10.0, snap.maxMs, 0.01)
        assertEquals(0L, snap.overBudgetCount)
    }

    @Test
    fun storeAggregatesTypingAiVoiceSyncAndPersistsJsonRoundTrip() {
        val file = File(tempFolder.root, "telemetry.json")
        val now = AtomicLong(1_765_867_200_000L)
        val debugLines = ArrayList<String>()
        val store = TelemetryStore(
            file = file,
            isEnabled = { true },
            clockMs = { now.get() },
            debugLogEnabled = true,
            logSink = { _, msg -> debugLines.add(msg) },
        )

        store.recordKeyToCandidatesNanos(4_000_000L)
        store.recordKeyToCandidatesNanos(20_000_000L)
        store.recordRimeJniNanos(1_500_000L)
        store.recordStartInputViewNanos(12_000_000L)
        store.recordPanelOpenNanos(9_000_000L)
        store.recordCommit(isChinese = true)
        store.recordCommit(isChinese = false)
        store.recordCommit(isChinese = true, isMixedZhEn = true)
        store.recordCandidatePick(0)
        store.recordCandidatePick(2)
        store.recordCandidatePick(12, fromGrid = true)
        store.recordNextWordShown()
        store.recordNextWordShown()
        store.recordNextWordAccepted()
        store.recordBackspace()
        store.recordClearSwipe()
        store.recordLayoutRecompute()
        store.recordLayoutCacheHit()
        store.recordCandidateViewCreated(9)
        store.recordCandidateViewReused(27)
        store.recordRimeSyncRun()
        store.recordRimeSyncSkippedClean()
        store.recordRimeSyncDeferredBusy()

        val aiLogger = AiMetricsLogger(enabled = false, telemetry = store)
        aiLogger.log(
            AiMetricEvent(
                taskType = "rewrite",
                inputChars = 40,
                outputChars = 35,
                promptTokens = 120,
                completionTokens = 45,
                cachedTokens = 30,
                ttftMs = 320L,
                totalMs = 880L,
                httpStatus = 200,
                accepted = true,
            ),
        )
        aiLogger.log(
            AiMetricEvent(
                taskType = "rewrite",
                inputChars = 20,
                totalMs = 500L,
                httpStatus = 503,
                errorCategory = "server_error",
                accepted = false,
            ),
        )

        val voiceLogger = VoiceMetricsLogger(enabled = false, telemetry = store)
        voiceLogger.log(
            VoiceMetricEvent(
                target = VoiceTarget.EDITOR,
                audioMs = 3_000L,
                firstCharMs = 450L,
                flushMs = 110L,
                asrCpuMs = 600L,
                rawChars = 24,
                polishMs = 700L,
                outcome = VoiceOutcome.POLISHED,
                zeroAudioFlag = false,
                isRemoteSilan = true,
            ),
        )

        store.recordSyncBatchResult(
            accepted = 8,
            deduplicated = 2,
            blocked = 1,
            failed = 0,
            bufferFlushes = 1,
            remainingCount = 4,
        )
        store.recordAuthRefresh(succeeded = true)
        store.recordAuthRefresh(succeeded = false)
        store.recordOutboundRequest(
            target = OutboundTargetKind.SILAN_PAIRED,
            category = OutboundCategory.ASSIST,
            payloadUnits = 40,
            latencyMs = 880L,
            httpStatus = 200,
            succeeded = true,
        )

        store.flushAsync()
        assertTrue("telemetry file should be persisted", file.exists())
        assertEquals(1, debugLines.size)

        val json = store.exportJson()
        val parsed = TelemetrySnapshot.fromJsonOrNull(json)
        assertNotNull(parsed)
        val snap = parsed!!
        assertEquals(2L, snap.typing.keystrokesTotal)
        assertEquals(1L, snap.typing.keyToCandidates.overBudgetCount)
        assertEquals(1L, snap.typing.zhCommits)
        assertEquals(1L, snap.typing.enCommits)
        assertEquals(1L, snap.typing.mixedEnCommits)
        assertEquals(1.0 / 3.0, snap.typing.top1HitRate, 0.001)
        assertEquals(0.5, snap.typing.nextWordAcceptRate, 0.001)
        assertEquals(0.75, snap.typing.candidateViewReuseRate, 0.001)
        assertEquals(1L, snap.typing.rimeSyncRuns)
        assertEquals(1L, snap.typing.rimeSyncSkippedClean)
        assertEquals(1L, snap.typing.rimeSyncDeferredBusy)

        val rewriteStats = snap.aiByTask["rewrite"]!!
        assertEquals(2L, rewriteStats.calls)
        assertEquals(1L, rewriteStats.successes)
        assertEquals(1L, rewriteStats.errors)
        assertEquals(1L, rewriteStats.accepted)
        assertEquals(1L, rewriteStats.dismissed)
        assertEquals(120L, rewriteStats.promptTokens)
        assertEquals(45L, rewriteStats.completionTokens)
        assertEquals(30L, rewriteStats.cachedTokens)

        assertEquals(0L, snap.voice.localUtterances)
        assertEquals(1L, snap.voice.remoteSilanUtterances)
        assertEquals(1L, snap.voice.polishedCount)
        assertEquals(0.2, snap.voice.avgRtf, 0.001)

        assertEquals(8L, snap.sync.eventsAccepted)
        assertEquals(2L, snap.sync.eventsDeduplicated)
        assertEquals(1L, snap.sync.eventsBlocked)
        assertEquals(1L, snap.sync.authRefreshesOk)
        assertEquals(1L, snap.sync.authRefreshesFailed)
        assertEquals(1L, snap.sync.bufferFlushes)
        assertEquals(4, snap.sync.peakBufferSize)
        assertEquals(1, snap.recentOutbound.size)
        assertEquals(OutboundCategory.ASSIST, snap.recentOutbound.first().category)

        // Restart recovery loads persisted aggregates.
        val restored = TelemetryStore(file = file, isEnabled = { true }, clockMs = { now.get() })
        restored.warmUpSync()
        val restoredSnap = restored.snapshot()
        assertEquals(2L, restoredSnap.typing.keystrokesTotal)
        assertEquals(8L, restoredSnap.sync.eventsAccepted)
        assertEquals(1, restoredSnap.recentOutbound.size)

        restored.reset()
        assertEquals(0L, restored.snapshot().typing.keystrokesTotal)
        assertFalse(file.exists())
    }

    @Test
    fun disabledTelemetryIgnoresAllRecordsAndBoundsOutboundAuditRing() {
        val enabled = AtomicBoolean(false)
        val store = TelemetryStore(file = null, isEnabled = { enabled.get() })
        val perf = PerfTracker(enabled = false, telemetry = store)
        perf.markKeyStart(System.nanoTime() - 5_000_000L)
        perf.markCandidatesUpdated()
        assertEquals(0L, store.snapshot().typing.keystrokesTotal)

        enabled.set(true)
        perf.markKeyStart(System.nanoTime() - 3_000_000L)
        perf.markCandidatesUpdated()
        assertEquals(1L, store.snapshot().typing.keystrokesTotal)

        for (i in 1..75) {
            store.recordOutboundRequest(
                target = OutboundTargetKind.THIRD_PARTY_OPENAI,
                category = OutboundCategory.ASSIST,
                payloadUnits = i,
                latencyMs = i.toLong(),
                httpStatus = 200,
                succeeded = true,
            )
        }
        val audit = store.snapshot().recentOutbound
        assertEquals(TelemetryStore.MAX_OUTBOUND_AUDIT_ENTRIES, audit.size)
        assertEquals(26, audit.first().payloadUnits)
        assertEquals(75, audit.last().payloadUnits)
    }
}
