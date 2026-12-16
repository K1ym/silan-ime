package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.voice.InstalledModelPaths
import io.silan.ime.voice.MicPermissionUiState
import io.silan.ime.voice.VoiceDownloadFailure
import io.silan.ime.voice.VoiceDownloadState
import io.silan.ime.voice.VoiceModelManifest
import io.silan.ime.voice.VoiceSettingsSectionView
import io.silan.ime.voice.VoiceSettingsUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

enum class VoiceSettingsSnapshotCase(val id: String) {
    NOT_INSTALLED("not_installed"),
    PAUSED_CACHE("paused_cache"),
    DOWNLOADING_42("downloading_42"),
    READY_AI_ON("ready_ai_on"),
    FAILED_STORAGE("failed_storage"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class VoiceSettingsScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: VoiceSettingsSnapshotCase,
) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = formFactor.deviceConfig(theme),
        theme = theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        val root = buildVoiceSettingsRig(
            context = paparazzi.context,
            formFactor = formFactor,
            isDark = theme == BoardTheme.DARK,
            snapshotCase = snapshotCase,
        )
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = listOf(
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, VoiceSettingsSnapshotCase.NOT_INSTALLED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, VoiceSettingsSnapshotCase.NOT_INSTALLED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, VoiceSettingsSnapshotCase.PAUSED_CACHE),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, VoiceSettingsSnapshotCase.DOWNLOADING_42),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, VoiceSettingsSnapshotCase.DOWNLOADING_42),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, VoiceSettingsSnapshotCase.READY_AI_ON),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, VoiceSettingsSnapshotCase.READY_AI_ON),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, VoiceSettingsSnapshotCase.FAILED_STORAGE),
            arrayOf(BoardFormFactor.TABLET_PORTRAIT, BoardTheme.LIGHT, VoiceSettingsSnapshotCase.READY_AI_ON),
        )
    }
}

private fun buildVoiceSettingsRig(
    context: Context,
    formFactor: BoardFormFactor,
    isDark: Boolean,
    snapshotCase: VoiceSettingsSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val dp = { v: Float -> (v * density).toInt() }
    val screenWidthPx = (formFactor.widthDp * density).toInt()
    val spec = VoiceModelManifest.DEFAULT

    val section = VoiceSettingsSectionView(
        context = context,
        palette = palette,
        isDark = isDark,
    ).apply {
        setPadding(dp(20f), dp(20f), dp(20f), dp(24f))
    }

    val state = when (snapshotCase) {
        VoiceSettingsSnapshotCase.NOT_INSTALLED -> VoiceSettingsUiState(
            modelSpec = spec,
            downloadState = VoiceDownloadState.NotInstalled(hasPartialCache = false, cachedBytes = 0L),
            micPermission = MicPermissionUiState.NOT_GRANTED,
            aiConfigured = false,
            autoPolishEnabled = true,
        )
        VoiceSettingsSnapshotCase.PAUSED_CACHE -> VoiceSettingsUiState(
            modelSpec = spec,
            downloadState = VoiceDownloadState.NotInstalled(
                hasPartialCache = true,
                cachedBytes = 68L * 1024L * 1024L,
            ),
            micPermission = MicPermissionUiState.NOT_GRANTED,
            aiConfigured = true,
            autoPolishEnabled = true,
        )
        VoiceSettingsSnapshotCase.DOWNLOADING_42 -> VoiceSettingsUiState(
            modelSpec = spec,
            downloadState = VoiceDownloadState.Downloading(
                downloadedBytes = (spec.totalBytes * 42L) / 100L,
                totalBytes = spec.totalBytes,
                currentFileName = "encoder.int8.onnx",
                fileIndex = 0,
                fileCount = 4,
                mirrorIndex = 0,
            ),
            micPermission = MicPermissionUiState.GRANTED,
            aiConfigured = true,
            autoPolishEnabled = true,
        )
        VoiceSettingsSnapshotCase.READY_AI_ON -> VoiceSettingsUiState(
            modelSpec = spec,
            downloadState = VoiceDownloadState.Ready(
                paths = InstalledModelPaths(
                    modelId = spec.id,
                    directory = File("/data/voice-models/active/${spec.id}"),
                    encoderPath = "/data/voice-models/active/${spec.id}/${spec.encoderFile}",
                    decoderPath = "/data/voice-models/active/${spec.id}/${spec.decoderFile}",
                    joinerPath = "/data/voice-models/active/${spec.id}/${spec.joinerFile}",
                    tokensPath = "/data/voice-models/active/${spec.id}/${spec.tokensFile}",
                    totalBytes = spec.totalBytes,
                ),
            ),
            micPermission = MicPermissionUiState.GRANTED,
            aiConfigured = true,
            autoPolishEnabled = true,
        )
        VoiceSettingsSnapshotCase.FAILED_STORAGE -> VoiceSettingsUiState(
            modelSpec = spec,
            downloadState = VoiceDownloadState.Failed(
                reason = VoiceDownloadFailure.INSUFFICIENT_STORAGE,
                message = "存储空间不足（需预留约 262 MB）",
                hasPartialCache = false,
                cachedBytes = 0L,
            ),
            micPermission = MicPermissionUiState.PERMANENTLY_DENIED,
            aiConfigured = false,
            autoPolishEnabled = false,
        )
    }
    section.render(state)

    val maxContentWidthPx = dp(520f).coerceAtMost(screenWidthPx)
    return FrameLayout(context).apply {
        setBackgroundColor(palette.kb)
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            section,
            FrameLayout.LayoutParams(
                maxContentWidthPx,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
    }
}
