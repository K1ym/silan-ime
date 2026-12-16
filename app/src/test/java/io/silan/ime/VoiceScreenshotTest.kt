package io.silan.ime

import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.voice.VoiceListeningMode
import io.silan.ime.voice.VoiceModelManifest
import io.silan.ime.voice.VoicePermissionStatus
import io.silan.ime.voice.VoicePhase
import io.silan.ime.voice.VoiceTarget
import io.silan.ime.voice.VoiceUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class VoiceSnapshotCase(val id: String) {
    IDLE_MIC("idle_mic"),
    IDLE_MIC_SWITCHER("idle_mic_switcher"),
    LISTENING_PROMPT("listening_prompt"),
    LISTENING_PARTIAL("listening_partial"),
    LISTENING_LATCHED("listening_latched"),
    LISTENING_LATCHED_SILENCE_WARNING("listening_latched_silence_warning"),
    CANCEL_PENDING("cancel_pending"),
    FLUSHING("flushing"),
    POLISHING("polishing"),
    TIDIED_POLISHED("tidied_polished"),
    TIDIED_RAW("tidied_raw"),
    RAW_UNDO("raw_undo"),
    DOWNLOAD_CONFIRM_WIFI("download_confirm_wifi"),
    DOWNLOAD_CONFIRM_METERED("download_confirm_metered"),
    DOWNLOAD_PROGRESS("download_progress"),
    PERMISSION_REQUIRED("permission_required"),
    PERMISSION_PERMANENTLY_DENIED("permission_permanently_denied"),
    NOTICE_READY("notice_ready"),
    NOTICE_ERROR("notice_error"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class VoiceScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: VoiceSnapshotCase,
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
        val spec = resolveKeyboardLayoutSpec(
            smallestScreenWidthDp = formFactor.smallestWidthDp,
            isLandscape = formFactor.isLandscape,
        )
        val rig = buildKeyboardRig(
            context = paparazzi.context,
            formFactor = formFactor,
            state = BoardState.LETTERS,
            zh = true,
            returnLabelOverride = "发送",
        )
        rig.bar.isSplitLayout = spec.split != null

        val modelTotalBytes = VoiceModelManifest.DEFAULT.totalBytes
        when (snapshotCase) {
            VoiceSnapshotCase.IDLE_MIC -> {
                rig.bar.setVoiceUiState(VoiceUiState(micVisible = true, willPolish = true, phase = VoicePhase.Idle))
            }
            VoiceSnapshotCase.IDLE_MIC_SWITCHER -> {
                rig.bar.setImeSwitcher(visible = true)
                rig.bar.setVoiceUiState(VoiceUiState(micVisible = true, willPolish = true, phase = VoicePhase.Idle))
            }
            VoiceSnapshotCase.LISTENING_PROMPT -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Listening(
                            target = VoiceTarget.EDITOR,
                            partialText = "",
                            rmsLevel = 0.35f,
                            willPolish = true,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.LISTENING_PARTIAL -> {
                rig.bar.setImeSwitcher(visible = true)
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Listening(
                            target = VoiceTarget.EDITOR,
                            partialText = "周四下午可以啊，三点之前我有个会",
                            rmsLevel = 0.68f,
                            willPolish = true,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.LISTENING_LATCHED -> {
                rig.bar.setImeSwitcher(visible = true)
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Listening(
                            target = VoiceTarget.EDITOR,
                            partialText = "周四下午可以啊，三点之前我有个会",
                            rmsLevel = 0.62f,
                            willPolish = true,
                            mode = VoiceListeningMode.LATCHED,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.LISTENING_LATCHED_SILENCE_WARNING -> {
                rig.bar.setImeSwitcher(visible = true)
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Listening(
                            target = VoiceTarget.EDITOR,
                            partialText = "周四下午可以啊，三点之前我有个会",
                            rmsLevel = 0.08f,
                            willPolish = true,
                            silenceWarning = true,
                            mode = VoiceListeningMode.LATCHED,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.CANCEL_PENDING -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.CancelPending(
                            target = VoiceTarget.EDITOR,
                            partialText = "周四下午可以啊",
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.FLUSHING -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Flushing(
                            target = VoiceTarget.EDITOR,
                            partialText = "周四下午可以啊，四点半以后都行",
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.POLISHING -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Polishing(
                            rawText = "嗯，那个，周四下午可以啊，四点吧，不对，四点半以后都行。",
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.TIDIED_POLISHED -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.TidiedToggle(
                            rawText = "嗯，那个，周四下午可以啊，四点吧，不对，四点半以后都行。",
                            polishedText = "周四下午可以，四点半以后都行。",
                            showingPolished = true,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.TIDIED_RAW -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.TidiedToggle(
                            rawText = "嗯，那个，周四下午可以啊，四点吧，不对，四点半以后都行。",
                            polishedText = "周四下午可以，四点半以后都行。",
                            showingPolished = false,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.RAW_UNDO -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = false,
                        phase = VoicePhase.RawCommittedUndo(
                            rawText = "周四下午可以，四点半以后都行。",
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.DOWNLOAD_CONFIRM_WIFI -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.ModelDownloadConfirm(
                            target = VoiceTarget.EDITOR,
                            modelBytes = modelTotalBytes,
                            isMeteredNetwork = false,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.DOWNLOAD_CONFIRM_METERED -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.ModelDownloadConfirm(
                            target = VoiceTarget.EDITOR,
                            modelBytes = modelTotalBytes,
                            isMeteredNetwork = true,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.DOWNLOAD_PROGRESS -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.ModelDownloading(
                            downloadedBytes = (modelTotalBytes * 42L) / 100L,
                            totalBytes = modelTotalBytes,
                            progressPercent = 42,
                            verifying = false,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.PERMISSION_REQUIRED -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.PermissionRequired(
                            status = VoicePermissionStatus.NOT_REQUESTED,
                            target = VoiceTarget.EDITOR,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.PERMISSION_PERMANENTLY_DENIED -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.PermissionRequired(
                            status = VoicePermissionStatus.PERMANENTLY_DENIED,
                            target = VoiceTarget.EDITOR,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.NOTICE_READY -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Notice(
                            message = "语音模型已就绪 · 按住麦克风说话",
                            isError = false,
                        ),
                    ),
                )
            }
            VoiceSnapshotCase.NOTICE_ERROR -> {
                rig.bar.setVoiceUiState(
                    VoiceUiState(
                        micVisible = true,
                        willPolish = true,
                        phase = VoicePhase.Notice(
                            message = "未检测到麦克风声音，请检查系统麦克风权限",
                            isError = true,
                        ),
                    ),
                )
            }
        }
        paparazzi.snapshot(rig.root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = buildList {
            // Full coverage on phone portrait light.
            for (case in VoiceSnapshotCase.entries) {
                add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, case))
            }
            // Key coverage on phone portrait dark.
            val phoneDarkCases = listOf(
                VoiceSnapshotCase.IDLE_MIC_SWITCHER,
                VoiceSnapshotCase.LISTENING_PARTIAL,
                VoiceSnapshotCase.LISTENING_LATCHED,
                VoiceSnapshotCase.LISTENING_LATCHED_SILENCE_WARNING,
                VoiceSnapshotCase.CANCEL_PENDING,
                VoiceSnapshotCase.POLISHING,
                VoiceSnapshotCase.TIDIED_POLISHED,
                VoiceSnapshotCase.TIDIED_RAW,
                VoiceSnapshotCase.RAW_UNDO,
                VoiceSnapshotCase.DOWNLOAD_CONFIRM_WIFI,
                VoiceSnapshotCase.DOWNLOAD_PROGRESS,
                VoiceSnapshotCase.NOTICE_ERROR,
            )
            for (case in phoneDarkCases) {
                add(arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, case))
            }
            // Key coverage on tablet landscape split (light & dark).
            val tabletSplitCases = listOf(
                VoiceSnapshotCase.IDLE_MIC_SWITCHER,
                VoiceSnapshotCase.LISTENING_PARTIAL,
                VoiceSnapshotCase.LISTENING_LATCHED,
                VoiceSnapshotCase.LISTENING_LATCHED_SILENCE_WARNING,
                VoiceSnapshotCase.CANCEL_PENDING,
                VoiceSnapshotCase.POLISHING,
                VoiceSnapshotCase.TIDIED_POLISHED,
                VoiceSnapshotCase.DOWNLOAD_PROGRESS,
            )
            for (theme in BoardTheme.entries) {
                for (case in tabletSplitCases) {
                    add(arrayOf(BoardFormFactor.TABLET_LANDSCAPE, theme, case))
                }
            }
        }
    }
}
