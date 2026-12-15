package io.silan.ime.rime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/** Thin JNI surface over librime. All calls are no-ops until [RimeEngine] reports ready. */
object Rime {
    init {
        System.loadLibrary("silan_rime")
    }

    external fun nativeStart(sharedDir: String, userDir: String, logDir: String, fullCheck: Boolean): Boolean
    external fun processKey(keycode: Int, mask: Int): Boolean
    external fun takeCommit(): String?
    external fun preedit(): String
    external fun candidates(): Array<String>
    external fun selectCandidate(index: Int): Boolean
    external fun changePage(backward: Boolean): Boolean
    external fun rawInput(): String
    external fun clearComposition()
}

/** X11 keysyms Rime expects for non-printable keys. */
object Keysym {
    const val BACKSPACE = 0xff08
    const val SPACE = 0x20
}

object RimeEngine {
    @Volatile
    var ready = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private val waiters = mutableListOf<() -> Unit>()
    private var starting = false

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
            for (name in context.assets.list("rime").orEmpty()) {
                val dest = File(if (name.endsWith(".custom.yaml")) user else shared, name)
                context.assets.open("rime/$name").use { input -> dest.outputStream().use { input.copyTo(it) } }
            }
        }
        val ok = Rime.nativeStart(shared.path, user.path, log.path, fresh)
        if (ok && fresh) stamp.writeText(installedAt)
        return ok
    }
}
