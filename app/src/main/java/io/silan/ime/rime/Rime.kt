package io.silan.ime.rime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.silan.ime.telemetry.TelemetryRuntime
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Atomic result of a single JNI round-trip (commit + preedit + current-page candidates)
 * constructed directly by `rime_jni.cpp` under one mutex lock and one `RimeContext` fetch.
 */
class RimeSnapshot(
    val handled: Boolean,
    val committed: String?,
    val preedit: String,
    val candidates: Array<String>,
) {
    companion object {
        val EMPTY = RimeSnapshot(
            handled = false,
            committed = null,
            preedit = "",
            candidates = emptyArray(),
        )
    }
}

/** Supported Chinese Rime schemas bundled with Silan IME. */
enum class RimeInputScheme(val schemaId: String, val label: String) {
    PINYIN("silan_pinyin", "全拼"),
    PINYIN_FUZZY("silan_pinyin_fuzzy", "全拼（模糊音）"),
    SHUANGPIN_XIAOHE("silan_shuangpin_xiaohe", "小鹤双拼"),
    ;

    companion object {
        fun fromSchemaId(schemaId: String?): RimeInputScheme =
            entries.firstOrNull { it.schemaId == schemaId } ?: PINYIN
    }
}

/** Thin JNI surface over librime. All calls are no-ops until [RimeEngine] reports ready. */
object Rime {
    init {
        System.loadLibrary("silan_rime")
    }

    external fun nativeStart(sharedDir: String, userDir: String, logDir: String, fullCheck: Boolean): Boolean
    external fun processKey(keycode: Int, mask: Int): Boolean
    external fun processKeySnapshot(keycode: Int, mask: Int): RimeSnapshot
    external fun selectCandidateSnapshot(index: Int): RimeSnapshot
    external fun querySnapshot(): RimeSnapshot
    external fun takeCommit(): String?
    external fun preedit(): String
    external fun candidates(): Array<String>
    external fun selectCandidate(index: Int): Boolean
    external fun deleteCandidate(index: Int): Boolean
    external fun changePage(backward: Boolean): Boolean
    external fun rawInput(): String
    external fun clearComposition()
    external fun syncUserData(): Boolean
    external fun trySyncUserData(): Int
    external fun setOption(option: String, value: Boolean)
    external fun getOption(option: String): Boolean
    external fun selectSchema(schemaId: String): Boolean
    external fun currentSchema(): String
}

/** Narrow candidate-operations surface over [Rime] so deletion and refresh flows stay JVM-testable. */
interface RimeCandidateApi {
    val isReady: Boolean
    fun candidates(): Array<String>
    fun preedit(): String
    fun selectCandidate(index: Int): Boolean
    fun deleteCandidate(index: Int): Boolean
    fun changePage(backward: Boolean): Boolean
}

object LiveRimeCandidateApi : RimeCandidateApi {
    override val isReady: Boolean get() = RimeEngine.ready
    override fun candidates(): Array<String> = if (RimeEngine.ready) Rime.candidates() else emptyArray()
    override fun preedit(): String = if (RimeEngine.ready) Rime.preedit() else ""
    override fun selectCandidate(index: Int): Boolean = RimeEngine.ready && Rime.selectCandidate(index)
    override fun deleteCandidate(index: Int): Boolean {
        val ok = RimeEngine.ready && Rime.deleteCandidate(index)
        if (ok) RimeEngine.markUserDictDirty()
        return ok
    }
    override fun changePage(backward: Boolean): Boolean = RimeEngine.ready && Rime.changePage(backward)
}

/** X11 keysyms Rime expects for non-printable keys. */
object Keysym {
    const val BACKSPACE = 0xff08
    const val SPACE = 0x20
}

object RimeEngine {
    const val SCHEMA_PINYIN = "silan_pinyin"
    const val SCHEMA_PINYIN_FUZZY = "silan_pinyin_fuzzy"
    const val SCHEMA_SHUANGPIN_XIAOHE = "silan_shuangpin_xiaohe"

    @Volatile
    var ready = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private val waiters = mutableListOf<() -> Unit>()
    private var starting = false
    private val syncQueued = AtomicBoolean(false)
    private val dirtySinceLastSync = AtomicBoolean(false)
    @Volatile private var inputSessionActive = false
    @Volatile private var lastSyncMs = 0L
    @Volatile private var pendingSyncFuture: ScheduledFuture<*>? = null
    private const val SYNC_INTERVAL_MS = 10 * 60 * 1000L
    private const val IDLE_SYNC_DELAY_MS = 5_000L
    private val syncScheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "rime-sync").apply { isDaemon = true }
    }

    /** Copies the bundled Rime data and deploys it once per install; [onReady] runs on the main thread. */
    fun start(context: Context, onReady: () -> Unit) {
        if (ready) return onReady()
        synchronized(this) {
            waiters += onReady
            if (starting) return
            starting = true
        }
        val app = context.applicationContext
        Thread({
            val ok = runCatching { prepare(app) }
                .onFailure { Log.e("SilanIme", "Rime failed to start", it) }
                .getOrDefault(false)
            ready = ok
            main.post {
                val pending = synchronized(this) {
                    starting = false
                    waiters.toList().also { waiters.clear() }
                }
                pending.forEach { it() }
            }
        }, "rime-start").start()
    }

    /** Marks that userdb has uncommitted mutations worth syncing when the keyboard next goes idle. */
    fun markUserDictDirty() {
        dirtySinceLastSync.set(true)
    }

    /** Cancels any pending deferred userdb sync so active typing never competes with maintenance. */
    fun onInputSessionActive() {
        inputSessionActive = true
        pendingSyncFuture?.cancel(false)
        pendingSyncFuture = null
        syncQueued.set(false)
    }

    /**
     * Flushes and syncs user dictionary data (`files/rime/user/silan_pinyin.userdb` -> `sync/`) off the UI thread.
     *
     * When [force] is `false` (normal `onFinishInputView`), waits [IDLE_SYNC_DELAY_MS] so rapid field
     * switches never contend with typing, skips sync if no user commits happened since the last sync,
     * and uses non-blocking `trySyncUserData()` so active typing always wins the native mutex.
     */
    fun syncUserData(force: Boolean = false) {
        if (!ready) return
        if (!force) {
            inputSessionActive = false
            if (!dirtySinceLastSync.get()) {
                TelemetryRuntime.storeIfInitialized()?.recordRimeSyncSkippedClean()
                return
            }
            val now = System.currentTimeMillis()
            if (now - lastSyncMs < SYNC_INTERVAL_MS) return
            if (!syncQueued.compareAndSet(false, true)) return
            pendingSyncFuture?.cancel(false)
            pendingSyncFuture = syncScheduler.schedule(
                {
                    syncQueued.set(false)
                    if (!ready || inputSessionActive) {
                        TelemetryRuntime.storeIfInitialized()?.recordRimeSyncDeferredBusy()
                        return@schedule
                    }
                    if (!dirtySinceLastSync.get()) {
                        TelemetryRuntime.storeIfInitialized()?.recordRimeSyncSkippedClean()
                        return@schedule
                    }
                    val status = runCatching { Rime.trySyncUserData() }
                        .onFailure { Log.e("SilanIme", "Rime failed to sync user data", it) }
                        .getOrDefault(0)
                    when (status) {
                        1 -> {
                            dirtySinceLastSync.set(false)
                            lastSyncMs = System.currentTimeMillis()
                            TelemetryRuntime.storeIfInitialized()?.recordRimeSyncRun()
                        }
                        -1 -> {
                            TelemetryRuntime.storeIfInitialized()?.recordRimeSyncDeferredBusy()
                        }
                    }
                },
                IDLE_SYNC_DELAY_MS,
                TimeUnit.MILLISECONDS,
            )
            return
        }

        pendingSyncFuture?.cancel(false)
        pendingSyncFuture = null
        if (!dirtySinceLastSync.get()) {
            TelemetryRuntime.storeIfInitialized()?.recordRimeSyncSkippedClean()
            return
        }
        syncScheduler.execute {
            if (!ready) return@execute
            val ok = runCatching { Rime.syncUserData() }
                .onFailure { Log.e("SilanIme", "Rime failed to sync user data", it) }
                .getOrDefault(false)
            if (ok) {
                dirtySinceLastSync.set(false)
                lastSyncMs = System.currentTimeMillis()
                TelemetryRuntime.storeIfInitialized()?.recordRimeSyncRun()
            }
        }
    }

    /** Returns the active bundled Chinese input scheme. */
    fun currentScheme(): RimeInputScheme =
        if (ready) RimeInputScheme.fromSchemaId(Rime.currentSchema()) else RimeInputScheme.PINYIN

    /** Switches between full pinyin, fuzzy pinyin, and Xiaohe Shuangpin (all share `silan_pinyin` userdb). */
    fun setScheme(scheme: RimeInputScheme): Boolean {
        if (!ready) return false
        return Rime.selectSchema(scheme.schemaId)
    }

    /** Returns whether fuzzy pinyin (`z/zh`, `c/ch`, `s/sh`, `n/l`, `an/ang`, `en/eng`, `in/ing`) is active. */
    fun isFuzzyPinyinEnabled(): Boolean =
        ready && Rime.currentSchema() == SCHEMA_PINYIN_FUZZY

    /**
     * Toggles fuzzy pinyin at runtime by switching between [SCHEMA_PINYIN] and [SCHEMA_PINYIN_FUZZY].
     * Both schemas share the same dictionary and user_dict; Rime persists the selection in `user/user.yaml`.
     */
    fun setFuzzyPinyin(enabled: Boolean): Boolean {
        if (!ready) return false
        return Rime.selectSchema(if (enabled) SCHEMA_PINYIN_FUZZY else SCHEMA_PINYIN)
    }

    fun setOption(option: String, value: Boolean) {
        if (ready) Rime.setOption(option, value)
    }

    fun getOption(option: String): Boolean =
        ready && Rime.getOption(option)

    private fun prepare(context: Context): Boolean {
        val root = File(context.filesDir, "rime")
        val shared = File(root, "shared")
        val user = File(root, "user")
        val log = File(root, "log")
        listOf(shared, user, log).forEach { it.mkdirs() }

        // Re-copy and fully redeploy after every install or update, so new dictionaries take effect.
        val stamp = File(root, "installed-at")
        val installedAt = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        val fresh = runCatching { stamp.readText() }.getOrNull() != installedAt
        if (fresh) {
            // Clear stale shared schemas/dicts from previous installs; never touch user/ (keeps userdb).
            shared.listFiles()?.forEach { it.deleteRecursively() }
            for (name in context.assets.list("rime").orEmpty()) {
                if (name.endsWith(".tsv") || name == ".rev") continue
                val dest = File(if (name.endsWith(".custom.yaml")) user else shared, name)
                context.assets.open("rime/$name").use { input -> dest.outputStream().use { input.copyTo(it) } }
            }
        }
        val ok = Rime.nativeStart(shared.path, user.path, log.path, fresh)
        if (ok && fresh) stamp.writeText(installedAt)
        return ok
    }
}
