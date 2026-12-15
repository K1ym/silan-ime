package io.silan.ime

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import java.util.Locale

/**
 * Debug-only keystroke-to-candidate-bar latency recorder.
 * Zero-allocation 50-sample ring; logs p50/p95/max under tag [TAG]. No-op in release builds.
 */
class PerfTracker(val enabled: Boolean) {
    private val samples = LongArray(WINDOW_SIZE)
    private val sorted = LongArray(WINDOW_SIZE)
    private var count = 0
    private var pendingStartNs = 0L

    fun nowIfEnabled(): Long = if (enabled) System.nanoTime() else 0L

    fun markKeyStart(startNs: Long = nowIfEnabled()) {
        if (!enabled || startNs == 0L) return
        pendingStartNs = startNs
    }

    fun markCandidatesUpdated() {
        if (!enabled) return
        val start = pendingStartNs
        if (start == 0L) return
        pendingStartNs = 0L

        val elapsedNs = (System.nanoTime() - start).coerceAtLeast(0L)
        samples[count++] = elapsedNs
        if (count >= WINDOW_SIZE) {
            System.arraycopy(samples, 0, sorted, 0, WINDOW_SIZE)
            sorted.sort()
            val p50Ns = sorted[(WINDOW_SIZE * 50 + 99) / 100 - 1]
            val p95Ns = sorted[(WINDOW_SIZE * 95 + 99) / 100 - 1]
            val maxNs = sorted[WINDOW_SIZE - 1]
            Log.d(
                TAG,
                String.format(
                    Locale.US,
                    "key->candidates n=%d p50=%.2fms p95=%.2fms max=%.2fms",
                    WINDOW_SIZE,
                    p50Ns / 1_000_000.0,
                    p95Ns / 1_000_000.0,
                    maxNs / 1_000_000.0,
                ),
            )
            count = 0
        }
    }

    fun clearPending() {
        pendingStartNs = 0L
    }

    companion object {
        const val TAG = "SilanPerf"
        const val WINDOW_SIZE = 50

        fun forContext(context: Context): PerfTracker {
            val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return PerfTracker(enabled = debuggable)
        }
    }
}
