package io.silan.ime.telemetry

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.util.Log
import io.silan.ime.ai.AiMetricEvent
import io.silan.ime.voice.VoiceMetricEvent
import io.silan.ime.voice.VoiceOutcome
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Preferences for local-only, privacy-safe IME telemetry.
 * Enabled by default for anonymous on-device numeric counters; can be turned off at any time.
 */
object TelemetryPrefs {
    private const val PREFS_NAME = "silan_ime_telemetry_prefs"
    const val KEY_ENABLED = "local_telemetry_enabled"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}

/**
 * Privacy-first local telemetry aggregator & persistent snapshot store.
 *
 * Strict invariants:
 * - Zero user text, candidate words, audio PCM, prompts, URLs, tokens, or raw package names.
 * - Zero disk I/O on keystroke hot paths; disk persistence runs asynchronously only on [flushAsync].
 * - Zero heap allocation on [recordKeyToCandidatesNanos], [recordRimeJniNanos], and typing counters.
 */
class TelemetryStore internal constructor(
    private val file: File?,
    private val isEnabled: () -> Boolean = { true },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val persistExecutor: Executor = Executor { it.run() },
    private val debugLogEnabled: Boolean = false,
    private val logSink: (tag: String, message: String) -> Unit = DEFAULT_LOG_SINK,
) {
    private class MutableAiTaskBucket(val taskType: String) {
        val calls = AtomicLong(0L)
        val successes = AtomicLong(0L)
        val errors = AtomicLong(0L)
        val accepted = AtomicLong(0L)
        val dismissed = AtomicLong(0L)
        val promptTokens = AtomicLong(0L)
        val completionTokens = AtomicLong(0L)
        val cachedTokens = AtomicLong(0L)
        val ttft = LatencyReservoir(capacity = 128, budgetMs = 800.0)
        val total = LatencyReservoir(capacity = 128, budgetMs = 1500.0)

        fun snapshot(): AiTaskTelemetrySummary = AiTaskTelemetrySummary(
            taskType = taskType,
            calls = calls.get(),
            successes = successes.get(),
            errors = errors.get(),
            accepted = accepted.get(),
            dismissed = dismissed.get(),
            promptTokens = promptTokens.get(),
            completionTokens = completionTokens.get(),
            cachedTokens = cachedTokens.get(),
            ttft = ttft.snapshot(),
            total = total.snapshot(),
        )
    }

    private val ioLock = Any()
    private val auditLock = Any()
    private val dirty = AtomicBoolean(false)
    private val loaded = AtomicBoolean(false)

    @Volatile
    private var startedAtMs: Long = clockMs()

    @Volatile
    private var updatedAtMs: Long = startedAtMs

    // Typing reservoirs & counters (hot path)
    private val keyToCandidates = LatencyReservoir(capacity = 256, budgetMs = 16.0)
    private val rimeJni = LatencyReservoir(capacity = 256, budgetMs = 8.0)
    private val startInputView = LatencyReservoir(capacity = 128, budgetMs = 32.0)
    private val panelOpen = LatencyReservoir(capacity = 128, budgetMs = 32.0)

    private val keystrokesTotal = AtomicLong(0L)
    private val zhCommits = AtomicLong(0L)
    private val enCommits = AtomicLong(0L)
    private val mixedEnCommits = AtomicLong(0L)
    private val top1Picks = AtomicLong(0L)
    private val rank2To9Picks = AtomicLong(0L)
    private val gridPicks = AtomicLong(0L)
    private val nextWordShown = AtomicLong(0L)
    private val nextWordAccepted = AtomicLong(0L)
    private val backspaces = AtomicLong(0L)
    private val clearSwipes = AtomicLong(0L)
    private val layoutRecomputes = AtomicLong(0L)
    private val layoutCacheHits = AtomicLong(0L)
    private val candidateViewCreates = AtomicLong(0L)
    private val candidateViewReuses = AtomicLong(0L)
    private val rimeSyncRuns = AtomicLong(0L)
    private val rimeSyncSkippedClean = AtomicLong(0L)
    private val rimeSyncDeferredBusy = AtomicLong(0L)

    // AI per-task buckets
    private val aiBuckets = ConcurrentHashMap<String, MutableAiTaskBucket>()

    // Voice reservoirs & counters
    private val voiceLocal = AtomicLong(0L)
    private val voiceRemoteSilan = AtomicLong(0L)
    private val voicePolished = AtomicLong(0L)
    private val voiceRaw = AtomicLong(0L)
    private val voiceCancelled = AtomicLong(0L)
    private val voiceZeroAudio = AtomicLong(0L)
    private val voiceFirstChar = LatencyReservoir(capacity = 128, budgetMs = 700.0)
    private val voiceFlush = LatencyReservoir(capacity = 128, budgetMs = 300.0)
    private val voicePolish = LatencyReservoir(capacity = 128, budgetMs = 1500.0)
    private var voiceRtfSum = 0.0
    private var voiceRtfCount = 0L

    // Sync & auth counters
    private val syncBatches = AtomicLong(0L)
    private val syncAccepted = AtomicLong(0L)
    private val syncDedup = AtomicLong(0L)
    private val syncBlocked = AtomicLong(0L)
    private val syncFailed = AtomicLong(0L)
    private val authRefreshesOk = AtomicLong(0L)
    private val authRefreshesFailed = AtomicLong(0L)
    private val syncBufferFlushes = AtomicLong(0L)
    private val syncPeakBuffer = AtomicInteger(0)

    // Bounded outbound transparency audit ring (last 50 calls, metadata only)
    private val outboundRing = ArrayDeque<OutboundAuditEntry>(MAX_OUTBOUND_AUDIT_ENTRIES)

    /** Loads any previously persisted snapshot off the UI thread. */
    fun warmUpAsync() {
        if (file == null || loaded.get()) return
        persistExecutor.execute {
            warmUpSync()
        }
    }

    internal fun warmUpSync() {
        val target = file ?: return
        if (!loaded.compareAndSet(false, true)) return
        val restored = synchronized(ioLock) {
            if (!target.exists()) return@synchronized null
            runCatching {
                val text = target.readText(StandardCharsets.UTF_8)
                TelemetrySnapshot.fromJsonOrNull(text)
            }.getOrNull()
        } ?: return
        restoreFromSnapshot(restored)
    }

    private fun restoreFromSnapshot(snap: TelemetrySnapshot) {
        if (snap.startedAtMs > 0L) startedAtMs = snap.startedAtMs
        if (snap.updatedAtMs > 0L) updatedAtMs = snap.updatedAtMs
        val t = snap.typing
        keyToCandidates.restoreSummary(t.keyToCandidates)
        rimeJni.restoreSummary(t.rimeJni)
        startInputView.restoreSummary(t.startInputView)
        panelOpen.restoreSummary(t.panelOpen)
        keystrokesTotal.addAndGet(t.keystrokesTotal)
        zhCommits.addAndGet(t.zhCommits)
        enCommits.addAndGet(t.enCommits)
        mixedEnCommits.addAndGet(t.mixedEnCommits)
        top1Picks.addAndGet(t.top1Picks)
        rank2To9Picks.addAndGet(t.rank2To9Picks)
        gridPicks.addAndGet(t.gridPicks)
        nextWordShown.addAndGet(t.nextWordShown)
        nextWordAccepted.addAndGet(t.nextWordAccepted)
        backspaces.addAndGet(t.backspaces)
        clearSwipes.addAndGet(t.clearSwipes)
        layoutRecomputes.addAndGet(t.layoutRecomputes)
        layoutCacheHits.addAndGet(t.layoutCacheHits)
        candidateViewCreates.addAndGet(t.candidateViewCreates)
        candidateViewReuses.addAndGet(t.candidateViewReuses)
        rimeSyncRuns.addAndGet(t.rimeSyncRuns)
        rimeSyncSkippedClean.addAndGet(t.rimeSyncSkippedClean)
        rimeSyncDeferredBusy.addAndGet(t.rimeSyncDeferredBusy)

        for ((taskKey, task) in snap.aiByTask) {
            val bucket = aiBuckets.getOrPut(taskKey) { MutableAiTaskBucket(taskKey) }
            bucket.calls.addAndGet(task.calls)
            bucket.successes.addAndGet(task.successes)
            bucket.errors.addAndGet(task.errors)
            bucket.accepted.addAndGet(task.accepted)
            bucket.dismissed.addAndGet(task.dismissed)
            bucket.promptTokens.addAndGet(task.promptTokens)
            bucket.completionTokens.addAndGet(task.completionTokens)
            bucket.cachedTokens.addAndGet(task.cachedTokens)
            bucket.ttft.restoreSummary(task.ttft)
            bucket.total.restoreSummary(task.total)
        }

        val v = snap.voice
        voiceLocal.addAndGet(v.localUtterances)
        voiceRemoteSilan.addAndGet(v.remoteSilanUtterances)
        voicePolished.addAndGet(v.polishedCount)
        voiceRaw.addAndGet(v.rawCount)
        voiceCancelled.addAndGet(v.cancelledCount)
        voiceZeroAudio.addAndGet(v.zeroAudioCount)
        voiceFirstChar.restoreSummary(v.firstChar)
        voiceFlush.restoreSummary(v.flush)
        voicePolish.restoreSummary(v.polish)
        synchronized(this) {
            if (v.totalUtterances > 0L && v.avgRtf > 0.0) {
                voiceRtfSum += v.avgRtf * v.totalUtterances.toDouble()
                voiceRtfCount += v.totalUtterances
            }
        }

        val s = snap.sync
        syncBatches.addAndGet(s.batchesAttempted)
        syncAccepted.addAndGet(s.eventsAccepted)
        syncDedup.addAndGet(s.eventsDeduplicated)
        syncBlocked.addAndGet(s.eventsBlocked)
        syncFailed.addAndGet(s.eventsFailed)
        authRefreshesOk.addAndGet(s.authRefreshesOk)
        authRefreshesFailed.addAndGet(s.authRefreshesFailed)
        syncBufferFlushes.addAndGet(s.bufferFlushes)
        updatePeakBufferSize(s.peakBufferSize)

        synchronized(auditLock) {
            for (entry in snap.recentOutbound.takeLast(MAX_OUTBOUND_AUDIT_ENTRIES)) {
                if (outboundRing.size >= MAX_OUTBOUND_AUDIT_ENTRIES) {
                    outboundRing.removeFirst()
                }
                outboundRing.addLast(entry)
            }
        }
    }

    private fun markDirty() {
        updatedAtMs = clockMs()
        dirty.set(true)
    }

    // --- Typing hot-path hooks ---

    fun recordKeyToCandidatesNanos(elapsedNs: Long) {
        if (!isEnabled()) return
        keyToCandidates.recordNanos(elapsedNs)
        keystrokesTotal.incrementAndGet()
        markDirty()
    }

    fun recordRimeJniNanos(elapsedNs: Long) {
        if (!isEnabled()) return
        rimeJni.recordNanos(elapsedNs)
        markDirty()
    }

    fun recordStartInputViewNanos(elapsedNs: Long) {
        if (!isEnabled()) return
        startInputView.recordNanos(elapsedNs)
        markDirty()
    }

    fun recordPanelOpenNanos(elapsedNs: Long) {
        if (!isEnabled()) return
        panelOpen.recordNanos(elapsedNs)
        markDirty()
    }

    fun recordCommit(isChinese: Boolean, isMixedZhEn: Boolean = false) {
        if (!isEnabled()) return
        when {
            isMixedZhEn -> mixedEnCommits.incrementAndGet()
            isChinese -> zhCommits.incrementAndGet()
            else -> enCommits.incrementAndGet()
        }
        markDirty()
    }

    fun recordCandidatePick(index: Int, fromGrid: Boolean = false) {
        if (!isEnabled()) return
        when {
            fromGrid -> gridPicks.incrementAndGet()
            index == 0 -> top1Picks.incrementAndGet()
            else -> rank2To9Picks.incrementAndGet()
        }
        markDirty()
    }

    fun recordNextWordShown() {
        if (!isEnabled()) return
        nextWordShown.incrementAndGet()
        markDirty()
    }

    fun recordNextWordAccepted() {
        if (!isEnabled()) return
        nextWordAccepted.incrementAndGet()
        markDirty()
    }

    fun recordBackspace() {
        if (!isEnabled()) return
        backspaces.incrementAndGet()
        markDirty()
    }

    fun recordClearSwipe() {
        if (!isEnabled()) return
        clearSwipes.incrementAndGet()
        markDirty()
    }

    fun recordLayoutRecompute() {
        if (!isEnabled()) return
        layoutRecomputes.incrementAndGet()
        markDirty()
    }

    fun recordLayoutCacheHit() {
        if (!isEnabled()) return
        layoutCacheHits.incrementAndGet()
        markDirty()
    }

    fun recordCandidateViewCreated(count: Int = 1) {
        if (!isEnabled() || count <= 0) return
        candidateViewCreates.addAndGet(count.toLong())
        markDirty()
    }

    fun recordCandidateViewReused(count: Int = 1) {
        if (!isEnabled() || count <= 0) return
        candidateViewReuses.addAndGet(count.toLong())
        markDirty()
    }

    fun recordRimeSyncRun() {
        if (!isEnabled()) return
        rimeSyncRuns.incrementAndGet()
        markDirty()
    }

    fun recordRimeSyncSkippedClean() {
        if (!isEnabled()) return
        rimeSyncSkippedClean.incrementAndGet()
        markDirty()
    }

    fun recordRimeSyncDeferredBusy() {
        if (!isEnabled()) return
        rimeSyncDeferredBusy.incrementAndGet()
        markDirty()
    }

    // --- AI & Voice hooks ---

    fun recordAiEvent(event: AiMetricEvent) {
        if (!isEnabled()) return
        val bucket = aiBuckets.getOrPut(event.taskType) { MutableAiTaskBucket(event.taskType) }
        bucket.calls.incrementAndGet()
        if (event.errorCategory == null) {
            bucket.successes.incrementAndGet()
        } else {
            bucket.errors.incrementAndGet()
        }
        when (event.accepted) {
            true -> bucket.accepted.incrementAndGet()
            false -> bucket.dismissed.incrementAndGet()
            null -> Unit
        }
        event.promptTokens?.let { if (it > 0) bucket.promptTokens.addAndGet(it.toLong()) }
        event.completionTokens?.let { if (it > 0) bucket.completionTokens.addAndGet(it.toLong()) }
        event.cachedTokens?.let { if (it > 0) bucket.cachedTokens.addAndGet(it.toLong()) }
        event.ttftMs?.let { if (it >= 0L) bucket.ttft.recordMillis(it) }
        if (event.totalMs > 0L) {
            bucket.total.recordMillis(event.totalMs)
        }
        markDirty()
    }

    fun recordVoiceEvent(event: VoiceMetricEvent, isRemoteSilan: Boolean = false) {
        if (!isEnabled()) return
        if (isRemoteSilan) {
            voiceRemoteSilan.incrementAndGet()
        } else {
            voiceLocal.incrementAndGet()
        }
        when (event.outcome) {
            VoiceOutcome.POLISHED -> voicePolished.incrementAndGet()
            VoiceOutcome.CANCELLED, VoiceOutcome.EMPTY -> voiceCancelled.incrementAndGet()
            else -> voiceRaw.incrementAndGet()
        }
        if (event.zeroAudioFlag) {
            voiceZeroAudio.incrementAndGet()
        }
        event.firstCharMs?.let { voiceFirstChar.recordMillis(it) }
        if (event.flushMs > 0L) {
            voiceFlush.recordMillis(event.flushMs)
        }
        event.polishMs?.let { voicePolish.recordMillis(it) }
        if (event.rtf.isFinite() && event.rtf > 0.0) {
            synchronized(this) {
                voiceRtfSum += event.rtf
                voiceRtfCount++
            }
        }
        markDirty()
    }

    // --- Sync, Auth & Outbound Transparency hooks ---

    fun recordSyncBatchResult(
        accepted: Int,
        deduplicated: Int,
        blocked: Int,
        failed: Int,
        bufferFlushes: Int = 0,
        remainingCount: Int = 0,
    ) {
        if (!isEnabled()) return
        syncBatches.incrementAndGet()
        if (accepted > 0) syncAccepted.addAndGet(accepted.toLong())
        if (deduplicated > 0) syncDedup.addAndGet(deduplicated.toLong())
        if (blocked > 0) syncBlocked.addAndGet(blocked.toLong())
        if (failed > 0) syncFailed.addAndGet(failed.toLong())
        if (bufferFlushes > 0) syncBufferFlushes.addAndGet(bufferFlushes.toLong())
        updatePeakBufferSize(remainingCount)
        markDirty()
    }

    fun recordBufferSize(size: Int) {
        if (!isEnabled()) return
        updatePeakBufferSize(size)
    }

    private fun updatePeakBufferSize(size: Int) {
        if (size <= 0) return
        while (true) {
            val prev = syncPeakBuffer.get()
            if (size <= prev || syncPeakBuffer.compareAndSet(prev, size)) break
        }
    }

    fun recordAuthRefresh(succeeded: Boolean) {
        if (!isEnabled()) return
        if (succeeded) authRefreshesOk.incrementAndGet() else authRefreshesFailed.incrementAndGet()
        markDirty()
    }

    fun recordOutboundRequest(
        target: OutboundTargetKind,
        category: OutboundCategory,
        payloadUnits: Int,
        latencyMs: Long,
        httpStatus: Int?,
        succeeded: Boolean,
    ) {
        if (!isEnabled()) return
        val entry = OutboundAuditEntry(
            timestampMs = clockMs(),
            target = target,
            category = category,
            payloadUnits = payloadUnits.coerceAtLeast(0),
            latencyMs = latencyMs.coerceAtLeast(0L),
            httpStatus = httpStatus,
            succeeded = succeeded,
        )
        synchronized(auditLock) {
            if (outboundRing.size >= MAX_OUTBOUND_AUDIT_ENTRIES) {
                outboundRing.removeFirst()
            }
            outboundRing.addLast(entry)
        }
        markDirty()
    }

    // --- Snapshot, Persistence & Reset ---

    fun snapshot(): TelemetrySnapshot {
        val avgRtf = synchronized(this) {
            if (voiceRtfCount > 0L) voiceRtfSum / voiceRtfCount.toDouble() else 0.0
        }
        val outboundCopy = synchronized(auditLock) { outboundRing.toList() }
        val aiSnapshot = LinkedHashMap<String, AiTaskTelemetrySummary>(aiBuckets.size)
        for ((k, bucket) in aiBuckets) {
            aiSnapshot[k] = bucket.snapshot()
        }
        return TelemetrySnapshot(
            schemaVersion = TelemetrySnapshot.SCHEMA_VERSION,
            startedAtMs = startedAtMs,
            updatedAtMs = updatedAtMs,
            typing = TypingTelemetrySummary(
                keyToCandidates = keyToCandidates.snapshot(),
                rimeJni = rimeJni.snapshot(),
                startInputView = startInputView.snapshot(),
                panelOpen = panelOpen.snapshot(),
                keystrokesTotal = keystrokesTotal.get(),
                zhCommits = zhCommits.get(),
                enCommits = enCommits.get(),
                mixedEnCommits = mixedEnCommits.get(),
                top1Picks = top1Picks.get(),
                rank2To9Picks = rank2To9Picks.get(),
                gridPicks = gridPicks.get(),
                nextWordShown = nextWordShown.get(),
                nextWordAccepted = nextWordAccepted.get(),
                backspaces = backspaces.get(),
                clearSwipes = clearSwipes.get(),
                layoutRecomputes = layoutRecomputes.get(),
                layoutCacheHits = layoutCacheHits.get(),
                candidateViewCreates = candidateViewCreates.get(),
                candidateViewReuses = candidateViewReuses.get(),
                rimeSyncRuns = rimeSyncRuns.get(),
                rimeSyncSkippedClean = rimeSyncSkippedClean.get(),
                rimeSyncDeferredBusy = rimeSyncDeferredBusy.get(),
            ),
            aiByTask = aiSnapshot,
            voice = VoiceTelemetrySummary(
                localUtterances = voiceLocal.get(),
                remoteSilanUtterances = voiceRemoteSilan.get(),
                polishedCount = voicePolished.get(),
                rawCount = voiceRaw.get(),
                cancelledCount = voiceCancelled.get(),
                zeroAudioCount = voiceZeroAudio.get(),
                firstChar = voiceFirstChar.snapshot(),
                flush = voiceFlush.snapshot(),
                polish = voicePolish.snapshot(),
                avgRtf = avgRtf,
            ),
            sync = SyncTelemetrySummary(
                batchesAttempted = syncBatches.get(),
                eventsAccepted = syncAccepted.get(),
                eventsDeduplicated = syncDedup.get(),
                eventsBlocked = syncBlocked.get(),
                eventsFailed = syncFailed.get(),
                authRefreshesOk = authRefreshesOk.get(),
                authRefreshesFailed = authRefreshesFailed.get(),
                bufferFlushes = syncBufferFlushes.get(),
                peakBufferSize = syncPeakBuffer.get(),
            ),
            recentOutbound = outboundCopy,
        )
    }

    fun exportJson(): String = snapshot().toJson()

    /** Persists snapshot off the UI thread if dirty, and emits a compact debug log line. */
    fun flushAsync() {
        if (!dirty.compareAndSet(true, false)) return
        val snap = snapshot()
        if (debugLogEnabled) {
            logSink(TAG, snap.formatCompactLogLine())
        }
        val target = file ?: return
        persistExecutor.execute {
            writeAtomic(target, snap.toJson())
        }
    }

    fun reset() {
        startedAtMs = clockMs()
        updatedAtMs = startedAtMs
        dirty.set(false)
        keyToCandidates.reset()
        rimeJni.reset()
        startInputView.reset()
        panelOpen.reset()
        keystrokesTotal.set(0L)
        zhCommits.set(0L)
        enCommits.set(0L)
        mixedEnCommits.set(0L)
        top1Picks.set(0L)
        rank2To9Picks.set(0L)
        gridPicks.set(0L)
        nextWordShown.set(0L)
        nextWordAccepted.set(0L)
        backspaces.set(0L)
        clearSwipes.set(0L)
        layoutRecomputes.set(0L)
        layoutCacheHits.set(0L)
        candidateViewCreates.set(0L)
        candidateViewReuses.set(0L)
        rimeSyncRuns.set(0L)
        rimeSyncSkippedClean.set(0L)
        rimeSyncDeferredBusy.set(0L)
        aiBuckets.clear()
        voiceLocal.set(0L)
        voiceRemoteSilan.set(0L)
        voicePolished.set(0L)
        voiceRaw.set(0L)
        voiceCancelled.set(0L)
        voiceZeroAudio.set(0L)
        voiceFirstChar.reset()
        voiceFlush.reset()
        voicePolish.reset()
        synchronized(this) {
            voiceRtfSum = 0.0
            voiceRtfCount = 0L
        }
        syncBatches.set(0L)
        syncAccepted.set(0L)
        syncDedup.set(0L)
        syncBlocked.set(0L)
        syncFailed.set(0L)
        authRefreshesOk.set(0L)
        authRefreshesFailed.set(0L)
        syncBufferFlushes.set(0L)
        syncPeakBuffer.set(0)
        synchronized(auditLock) {
            outboundRing.clear()
        }
        val target = file ?: return
        persistExecutor.execute {
            synchronized(ioLock) {
                runCatching { if (target.exists()) target.delete() }
                runCatching {
                    val tmp = File(target.parentFile, "${target.name}.tmp")
                    if (tmp.exists()) tmp.delete()
                }
            }
        }
    }

    private fun writeAtomic(target: File, json: String) {
        synchronized(ioLock) {
            val parent = target.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tmp = File(target.parentFile, "${target.name}.tmp")
            runCatching {
                FileOutputStream(tmp).use { fos ->
                    fos.write(json.toByteArray(StandardCharsets.UTF_8))
                    fos.flush()
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }.onFailure {
                runCatching { tmp.delete() }
            }
        }
    }

    companion object {
        const val TAG = "SilanTelemetry"
        const val STORE_FILE_NAME = "ime-telemetry-v1.json"
        const val MAX_OUTBOUND_AUDIT_ENTRIES = 50

        private val DEFAULT_LOG_SINK: (String, String) -> Unit = { tag, message ->
            try {
                Log.d(tag, message)
            } catch (_: RuntimeException) {
                // android.util.Log is stubbed in pure JVM unit tests.
            }
        }

        fun create(
            context: Context,
            persistExecutor: Executor,
        ): TelemetryStore {
            val appCtx = context.applicationContext
            val debuggable = (appCtx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return TelemetryStore(
                file = File(appCtx.noBackupFilesDir, STORE_FILE_NAME),
                isEnabled = { TelemetryPrefs.isEnabled(appCtx) },
                persistExecutor = persistExecutor,
                debugLogEnabled = debuggable,
            )
        }
    }
}

/**
 * Process-wide holder sharing a single [TelemetryStore] and background daemon executor between
 * [io.silan.ime.SilanImeService], network clients, and [io.silan.ime.SetupActivity].
 */
object TelemetryRuntime {
    @Volatile
    private var storeInstance: TelemetryStore? = null

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "silan-telemetry-io").apply { isDaemon = true }
    }

    fun store(context: Context): TelemetryStore =
        storeInstance ?: synchronized(this) {
            storeInstance ?: TelemetryStore.create(
                context = context.applicationContext,
                persistExecutor = ioExecutor,
            ).also {
                storeInstance = it
                it.warmUpAsync()
            }
        }

    /** Returns the already-initialized store without requiring a Context (safe in background/static paths). */
    fun storeIfInitialized(): TelemetryStore? = storeInstance
}
