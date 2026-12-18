package io.silan.ime.telemetry

import java.util.Arrays
import kotlin.math.roundToLong

/**
 * Fixed-capacity, zero-allocation latency reservoir storing microsecond samples in a ring buffer.
 *
 * Safe to invoke on keystroke hot paths: [recordMicros] performs no heap allocations and computes
 * percentiles lazily on [snapshot].
 */
class LatencyReservoir(
    val capacity: Int = DEFAULT_CAPACITY,
    val budgetMs: Double = 0.0,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val ring = LongArray(capacity)
    private val scratch = LongArray(capacity)
    private var writeIndex = 0
    private var sampleCount = 0
    private var totalCount = 0L
    private var overBudgetCount = 0L
    private var sumMicros = 0L
    private var maxMicros = 0L
    private val budgetMicros: Long = if (budgetMs > 0.0) (budgetMs * 1000.0).roundToLong() else Long.MAX_VALUE

    @Synchronized
    fun recordMicros(durationMicros: Long) {
        val clean = durationMicros.coerceAtLeast(0L)
        ring[writeIndex] = clean
        writeIndex = (writeIndex + 1) % capacity
        if (sampleCount < capacity) {
            sampleCount++
        }
        totalCount++
        sumMicros += clean
        if (clean > maxMicros) {
            maxMicros = clean
        }
        if (budgetMs > 0.0 && clean > budgetMicros) {
            overBudgetCount++
        }
    }

    fun recordNanos(durationNanos: Long) {
        recordMicros(durationNanos.coerceAtLeast(0L) / 1_000L)
    }

    fun recordMillis(durationMillis: Long) {
        recordMicros(durationMillis.coerceAtLeast(0L) * 1_000L)
    }

    @Synchronized
    fun snapshot(): LatencySummary {
        if (totalCount == 0L) {
            return LatencySummary.empty(budgetMs = budgetMs)
        }
        val avgMs = (sumMicros.toDouble() / totalCount.toDouble()) / 1000.0
        if (sampleCount == 0) {
            return LatencySummary(
                totalCount = totalCount,
                sampleCount = 0,
                p50Ms = avgMs,
                p95Ms = maxMicros / 1000.0,
                p99Ms = maxMicros / 1000.0,
                maxMs = maxMicros / 1000.0,
                avgMs = avgMs,
                budgetMs = budgetMs,
                overBudgetCount = overBudgetCount,
            )
        }
        System.arraycopy(ring, 0, scratch, 0, sampleCount)
        Arrays.sort(scratch, 0, sampleCount)
        return LatencySummary(
            totalCount = totalCount,
            sampleCount = sampleCount,
            p50Ms = percentileMicros(50) / 1000.0,
            p95Ms = percentileMicros(95) / 1000.0,
            p99Ms = percentileMicros(99) / 1000.0,
            maxMs = maxMicros / 1000.0,
            avgMs = avgMs,
            budgetMs = budgetMs,
            overBudgetCount = overBudgetCount,
        )
    }

    @Synchronized
    fun restoreSummary(summary: LatencySummary) {
        if (summary.totalCount <= 0L) return
        totalCount = summary.totalCount
        overBudgetCount = summary.overBudgetCount.coerceIn(0L, summary.totalCount)
        maxMicros = (summary.maxMs.coerceAtLeast(0.0) * 1000.0).roundToLong()
        sumMicros = (summary.avgMs.coerceAtLeast(0.0) * 1000.0 * summary.totalCount.toDouble()).roundToLong()
        // Seed a minimal synthetic tail if we restored persisted aggregates before new live samples arrive.
        sampleCount = 0
        writeIndex = 0
    }

    @Synchronized
    fun reset() {
        Arrays.fill(ring, 0L)
        writeIndex = 0
        sampleCount = 0
        totalCount = 0L
        overBudgetCount = 0L
        sumMicros = 0L
        maxMicros = 0L
    }

    private fun percentileMicros(p: Int): Long {
        if (sampleCount <= 0) return 0L
        val idx = ((sampleCount * p + 99) / 100 - 1).coerceIn(0, sampleCount - 1)
        return scratch[idx]
    }

    companion object {
        const val DEFAULT_CAPACITY = 256
    }
}
