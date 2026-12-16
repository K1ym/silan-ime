package io.silan.ime.voice

import android.content.Context

/**
 * Process-wide holder sharing a single [VoiceModelStore], [VoiceModelDownloader], and
 * [SherpaAsrEngine] between [io.silan.ime.SetupActivity] and [io.silan.ime.SilanImeService].
 */
object VoiceRuntime {
    @Volatile
    private var storeInstance: VoiceModelStore? = null

    @Volatile
    private var downloaderInstance: VoiceModelDownloader? = null

    @Volatile
    private var engineInstance: SherpaAsrEngine? = null

    fun store(context: Context): VoiceModelStore =
        storeInstance ?: synchronized(this) {
            storeInstance ?: VoiceModelStore.forContext(context).also { storeInstance = it }
        }

    fun downloader(context: Context): VoiceModelDownloader =
        downloaderInstance ?: synchronized(this) {
            downloaderInstance ?: VoiceModelDownloader(
                store = store(context),
                spec = VoiceModelManifest.DEFAULT,
            ).also { downloaderInstance = it }
        }

    fun engine(context: Context): SherpaAsrEngine =
        engineInstance ?: synchronized(this) {
            engineInstance ?: SherpaAsrEngine(
                store = store(context),
                spec = VoiceModelManifest.DEFAULT,
            ).also { engineInstance = it }
        }

    /** Returns the already-instantiated engine without triggering lazy construction. */
    fun engineIfInitialized(): SherpaAsrEngine? = engineInstance
}
