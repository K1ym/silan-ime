package io.silan.ime.emoji

import android.content.Context
import android.graphics.Paint
import android.os.Build
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide holder for the lazily loaded, `Paint.hasGlyph`-filtered [EmojiCatalog]
 * and [EmojiRecentsStore].
 */
object EmojiRuntime {
    private const val ASSET_PATH = "rime/silan_emoji.tsv"

    @Volatile
    private var sharedRecents: EmojiRecentsStore? = null

    @Volatile
    private var cachedCatalog: EmojiCatalog? = null

    private val loadQueued = AtomicBoolean(false)

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "silan-emoji-io").apply { isDaemon = true }
    }

    fun recents(context: Context): EmojiRecentsStore =
        sharedRecents ?: synchronized(this) {
            sharedRecents ?: EmojiRecentsStore.create(context.applicationContext).also { sharedRecents = it }
        }

    fun warmUpAsync(context: Context) {
        if (cachedCatalog != null || !loadQueued.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        ioExecutor.execute {
            loadCatalogSync(appCtx)
        }
    }

    fun catalog(context: Context): EmojiCatalog =
        cachedCatalog ?: loadCatalogSync(context.applicationContext)

    private fun loadCatalogSync(appContext: Context): EmojiCatalog = synchronized(this) {
        cachedCatalog?.let { return@synchronized it }
        val raw = runCatching {
            appContext.assets.open(ASSET_PATH).use { EmojiCatalog.parse(it) }
        }.getOrDefault(EmojiCatalog.EMPTY)
        val filtered = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !raw.isEmpty) {
            val paint = Paint()
            raw.filterRenderable(
                hasGlyph = { emoji -> paint.hasGlyph(emoji) },
                fallbackToUnfilteredIfAllRejected = true,
            )
        } else {
            raw
        }
        if (!filtered.isEmpty) {
            cachedCatalog = filtered
        }
        filtered
    }
}
