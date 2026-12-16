package io.silan.ime.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanPairingPrefs
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Process-wide holder sharing a single [TypingDataPrefs], [EncryptedTypingBuffer],
 * [TypingDataUploader], and single-threaded daemon IO executor between
 * [io.silan.ime.SilanImeService] and [io.silan.ime.SetupActivity].
 *
 * All encryption, disk persistence, PackageManager label lookups, and network uploads run on
 * [ioExecutor], keeping the keyboard's key path strictly non-blocking.
 */
object TypingDataRuntime {
    @Volatile
    private var prefsInstance: TypingDataPrefs? = null

    @Volatile
    private var bufferInstance: EncryptedTypingBuffer? = null

    @Volatile
    private var uploaderInstance: TypingDataUploader? = null

    private val appLabelCache = ConcurrentHashMap<String, String>()
    private const val MAX_LABEL_CACHE_SIZE = 64

    val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "silan-typing-data-io").apply { isDaemon = true }
    }

    fun prefs(context: Context): TypingDataPrefs =
        prefsInstance ?: synchronized(this) {
            prefsInstance ?: TypingDataPrefs.create(
                context = context.applicationContext,
                pairingPrefs = SilanPairingPrefs.create(context.applicationContext),
            ).also { prefsInstance = it }
        }

    fun buffer(context: Context): EncryptedTypingBuffer =
        bufferInstance ?: synchronized(this) {
            bufferInstance ?: EncryptedTypingBuffer.create(
                context = context.applicationContext,
                prefs = prefs(context.applicationContext),
            ).also { bufferInstance = it }
        }

    fun uploader(context: Context): TypingDataUploader =
        uploaderInstance ?: synchronized(this) {
            uploaderInstance ?: TypingDataUploader(
                authClient = SilanAuthClient.create(context.applicationContext),
                prefs = prefs(context.applicationContext),
                buffer = buffer(context.applicationContext),
                isOnWifi = { isOnUnmeteredWifi(context.applicationContext) },
            ).also { uploaderInstance = it }
        }

    /** Fast non-blocking memory lookup for cached app label; returns null on cache miss. */
    fun cachedAppLabel(packageName: String?): String? {
        val normalized = packageName?.trim()?.lowercase(Locale.US) ?: return null
        return appLabelCache[normalized]
    }

    /** Warms the in-memory human-readable app label cache on [ioExecutor] without blocking typing. */
    fun warmAppLabelAsync(context: Context, packageName: String?) {
        val rawPkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val appCtx = context.applicationContext
        val normalized = rawPkg.lowercase(Locale.US)
        if (normalized == appCtx.packageName.lowercase(Locale.US)) return
        if (appLabelCache.containsKey(normalized)) return
        if (EditorSensitivity.isHardBlockedTypingPackage(normalized)) return
        ioExecutor.execute {
            resolveAppLabel(appCtx, rawPkg)
        }
    }

    /** Dispatches event encryption, persistence, and threshold-based upload onto [ioExecutor]. */
    fun submitEventAsync(context: Context, record: TypingEventRecord) {
        val appCtx = context.applicationContext
        ioExecutor.execute {
            val prefs = prefs(appCtx)
            if (!prefs.isCaptureActive()) return@execute
            val pkg = record.localPackageName
            val enriched = if (record.appLabel.isNullOrBlank() &&
                prefs.isIncludeAppNameEnabled() &&
                !pkg.isNullOrBlank() &&
                !EditorSensitivity.isHardBlockedTypingPackage(pkg)
            ) {
                val resolved = resolveAppLabel(appCtx, pkg)
                if (!resolved.isNullOrBlank()) record.copy(appLabel = resolved) else record
            } else {
                record
            }
            val appended = buffer(appCtx).append(enriched)
            if (appended) {
                uploader(appCtx).maybeUploadAfterAppend()
            }
        }
    }

    /** Dispatches keyboard-hide batch check onto [ioExecutor]; does zero disk I/O when inactive. */
    fun onInputViewFinishedAsync(context: Context) {
        val appCtx = context.applicationContext
        ioExecutor.execute {
            if (!prefs(appCtx).isCaptureActive()) return@execute
            uploader(appCtx).maybeUploadOnInputFinished()
        }
    }

    /** Resolves app label and updates local recent-apps list on [ioExecutor] (only when active). */
    fun recordRecentAppAsync(context: Context, packageName: String) {
        val appCtx = context.applicationContext
        val normalized = packageName.trim().lowercase(Locale.US)
        if (normalized.isEmpty() || normalized == appCtx.packageName.lowercase(Locale.US)) return
        if (EditorSensitivity.isHardBlockedTypingPackage(normalized)) return
        ioExecutor.execute {
            val prefs = prefs(appCtx)
            if (!prefs.isCaptureActive()) return@execute
            val label = resolveAppLabel(appCtx, normalized) ?: normalized
            prefs.recordRecentApp(normalized, label)
        }
    }

    internal fun resolveAppLabel(context: Context, packageName: String): String? {
        val normalized = packageName.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return null
        appLabelCache[normalized]?.let { return it }
        val resolved = runCatching {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: return null
        if (appLabelCache.size >= MAX_LABEL_CACHE_SIZE) {
            appLabelCache.clear()
        }
        appLabelCache[normalized] = resolved
        return resolved
    }

    internal fun isOnUnmeteredWifi(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)
}
