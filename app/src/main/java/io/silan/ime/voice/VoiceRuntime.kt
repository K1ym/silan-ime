package io.silan.ime.voice

import android.content.Context
import io.silan.ime.pairing.SilanAuthClient

/**
 * Process-wide holder sharing a single [VoiceModelStore], [VoiceModelDownloader],
 * [SherpaAsrEngine], and paired [RoutingAsrEngine] between [io.silan.ime.SetupActivity] and
 * [io.silan.ime.SilanImeService].
 */
object VoiceRuntime {
    @Volatile
    private var storeInstance: VoiceModelStore? = null

    @Volatile
    private var downloaderInstance: VoiceModelDownloader? = null

    @Volatile
    private var engineInstance: SherpaAsrEngine? = null

    @Volatile
    private var authClientInstance: SilanAuthClient? = null

    @Volatile
    private var routingEngineInstance: RoutingAsrEngine? = null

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

    private fun authClient(context: Context): SilanAuthClient =
        authClientInstance ?: synchronized(this) {
            authClientInstance ?: SilanAuthClient.create(context.applicationContext)
                .also { authClientInstance = it }
        }

    /** True when the paired Silan environment grants `ime:voice:transcribe`. */
    fun isRemoteSilanVoiceAvailable(context: Context): Boolean =
        authClient(context.applicationContext).hasVoiceTranscribeScope()

    /** Returns the [RoutingAsrEngine] combining local Sherpa ASR with paired Silan v0.3 cloud ASR. */
    fun routingEngine(
        context: Context,
        appPackageProvider: () -> String? = { null },
    ): RoutingAsrEngine {
        val appCtx = context.applicationContext
        val local = engine(appCtx)
        val remote = SilanRemoteAsrEngine(
            client = SilanVoiceTranscribeClient(authClient = authClient(appCtx)),
            appPackageProvider = appPackageProvider,
        )
        return RoutingAsrEngine(
            localEngine = local,
            remoteEngine = remote,
            isLocalModelInstalled = { downloader(appCtx).state is VoiceDownloadState.Ready },
            isRemoteAvailable = { isRemoteSilanVoiceAvailable(appCtx) },
            isPreferRemote = { VoicePrefs.isPreferSilanVoiceTranscribe(appCtx) },
        ).also { routingEngineInstance = it }
    }

    /** Returns the already-instantiated engine without triggering lazy construction. */
    fun engineIfInitialized(): SherpaAsrEngine? = engineInstance
}
