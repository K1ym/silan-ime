package io.silan.ime.prediction

import android.content.Context
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide holder sharing [EncryptedNextWordStore], the read-only CC-BY-4.0 seed table,
 * and a single-threaded daemon I/O executor between [io.silan.ime.SilanImeService] and
 * [io.silan.ime.SetupActivity].
 */
object PredictionRuntime {
    private const val TAG = "SilanPredict"
    private const val SEED_ASSET_PATH = "rime/silan_predict_seed.tsv"

    @Volatile
    private var storeInstance: EncryptedNextWordStore? = null

    @Volatile
    private var seedTable: NextWordSeedTable = NextWordSeedTable.EMPTY

    private val seedLoadQueued = AtomicBoolean(false)
    private val clearListeners = CopyOnWriteArrayList<() -> Unit>()

    val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "silan-predict-io").apply { isDaemon = true }
    }

    fun store(context: Context): EncryptedNextWordStore {
        val appCtx = context.applicationContext
        ensureSeedLoading(appCtx)
        return storeInstance ?: synchronized(this) {
            storeInstance ?: EncryptedNextWordStore.create(
                context = appCtx,
                seedTableProvider = { seedTable },
                persistExecutor = ioExecutor,
            ).also { storeInstance = it }
        }
    }

    /** Preloads both the seed table and the encrypted user bigram store off the main thread. */
    fun warmUpAsync(context: Context) {
        val appCtx = context.applicationContext
        val model = store(appCtx)
        ioExecutor.execute {
            model.warmUp()
        }
    }

    /** Clears all learned next-word pairs and tombstones, and notifies active IME listeners. */
    fun clearAll(context: Context): Int {
        val removed = store(context).clear()
        for (listener in clearListeners) {
            listener()
        }
        return removed
    }

    fun addClearListener(listener: () -> Unit) {
        clearListeners.addIfAbsent(listener)
    }

    fun removeClearListener(listener: () -> Unit) {
        clearListeners.remove(listener)
    }

    private fun ensureSeedLoading(appContext: Context) {
        if (!seedLoadQueued.compareAndSet(false, true)) return
        ioExecutor.execute {
            val loaded = runCatching {
                appContext.assets.open(SEED_ASSET_PATH).use { NextWordSeedTable.parse(it) }
            }.onFailure {
                Log.w(TAG, "Prediction seed unavailable")
            }.getOrDefault(NextWordSeedTable.EMPTY)
            seedTable = loaded
            Log.d(TAG, "Loaded prediction seed: prefixes=${loaded.prefixCount}")
        }
    }
}
