package io.silan.ime.voice

import kotlin.math.sqrt

enum class VoiceMicVisualState {
    IDLE,
    LISTENING,
    LATCHED,
    CANCEL_PENDING,
    DISABLED,
}

enum class VoiceTextTone {
    MUTED,
    LIVE_PARTIAL,
    WARNING,
    ERROR,
    ERROR_BOLD,
}

enum class VoiceChipTone {
    ACCENT,
    NEUTRAL,
    SUBTLE,
}

enum class VoiceBarAction {
    REQUEST_PERMISSION,
    CONFIRM_DOWNLOAD,
    CANCEL_DOWNLOAD,
    USE_RAW_DURING_POLISH,
    TOGGLE_POLISHED_RAW,
    UNDO_RAW_COMMIT,
}

enum class VoiceSelectionReaction {
    NONE,
    CANCEL_CAPTURE,
    FINALIZE_POLISH,
    FORWARD_TO_CONTROLLER,
}

/**
 * Pure Kotlin presentation model for rendering [VoicePhase] inside [io.silan.ime.CandidateBar].
 * `toString()` omits live partial text to uphold the zero-content-logging rule.
 */
data class VoiceBarStripModel(
    val primaryText: String,
    val secondaryHint: String? = null,
    val textTone: VoiceTextTone = VoiceTextTone.MUTED,
    val ellipsizeStart: Boolean = false,
    val showLevelMeter: Boolean = false,
    val rmsLevel: Float = 0f,
    val downloadProgressFraction: Float? = null,
    val actionLabel: String? = null,
    val actionTone: VoiceChipTone = VoiceChipTone.ACCENT,
    val action: VoiceBarAction? = null,
    val showDismiss: Boolean = false,
    val isBackgroundDownload: Boolean = false,
) {
    override fun toString(): String =
        "VoiceBarStripModel(chars=${primaryText.length}, tone=$textTone, level=$showLevelMeter, " +
            "progress=$downloadProgressFraction, action=$action, dismiss=$showDismiss)"
}

object VoiceBarPresentation {
    const val LATCHED_FINISH_HINT_ZH = "点一下结束"
    const val LATCHED_FINISH_HINT_EN = "Tap to finish"
    const val LATCHED_SILENCE_WARNING_ZH = "没听到声音，即将结束"
    const val LATCHED_SILENCE_WARNING_EN = "No speech, finishing soon"

    private const val BYTES_PER_MIB = 1024L * 1024L
    private const val HALF_MIB = BYTES_PER_MIB / 2L

    // Asymmetric multipliers keep the 3-bar level meter balanced without synthetic looping animation.
    private val LEVEL_BAR_WEIGHTS = floatArrayOf(0.62f, 1.0f, 0.74f)

    fun latchedFinishHint(isZh: Boolean = true): String =
        if (isZh) LATCHED_FINISH_HINT_ZH else LATCHED_FINISH_HINT_EN

    fun latchedSilenceWarningHint(isZh: Boolean = true): String =
        if (isZh) LATCHED_SILENCE_WARNING_ZH else LATCHED_SILENCE_WARNING_EN

    fun resolveMicVisualState(phase: VoicePhase): VoiceMicVisualState = when (phase) {
        is VoicePhase.Listening -> if (phase.isLatched) VoiceMicVisualState.LATCHED else VoiceMicVisualState.LISTENING
        is VoicePhase.CancelPending -> VoiceMicVisualState.CANCEL_PENDING
        is VoicePhase.Flushing -> VoiceMicVisualState.DISABLED
        else -> VoiceMicVisualState.IDLE
    }

    fun resolveStrip(phase: VoicePhase, isZh: Boolean = true): VoiceBarStripModel? = when (phase) {
        VoicePhase.Idle -> null

        is VoicePhase.Listening -> {
            val clampedRms = phase.rmsLevel.coerceIn(0f, 1f)
            when (phase.mode) {
                VoiceListeningMode.LATCHED -> {
                    val finishHint = latchedFinishHint(isZh)
                    val silenceHint = latchedSilenceWarningHint(isZh)
                    when {
                        phase.zeroAudioWarning -> VoiceBarStripModel(
                            primaryText = "未检测到声音，请检查麦克风",
                            secondaryHint = finishHint,
                            textTone = VoiceTextTone.WARNING,
                            showLevelMeter = true,
                            rmsLevel = clampedRms,
                            showDismiss = true,
                        )
                        phase.nearingMaxDuration -> VoiceBarStripModel(
                            primaryText = "即将到达单次上限",
                            secondaryHint = finishHint,
                            textTone = VoiceTextTone.WARNING,
                            showLevelMeter = true,
                            rmsLevel = clampedRms,
                            showDismiss = true,
                        )
                        phase.silenceWarning && phase.partialText.isNotBlank() -> VoiceBarStripModel(
                            primaryText = phase.partialText,
                            secondaryHint = silenceHint,
                            textTone = VoiceTextTone.LIVE_PARTIAL,
                            ellipsizeStart = true,
                            showLevelMeter = true,
                            rmsLevel = clampedRms,
                            showDismiss = true,
                        )
                        phase.silenceWarning -> VoiceBarStripModel(
                            primaryText = silenceHint,
                            textTone = VoiceTextTone.MUTED,
                            showLevelMeter = true,
                            rmsLevel = clampedRms,
                            showDismiss = true,
                        )
                        phase.partialText.isNotBlank() -> VoiceBarStripModel(
                            primaryText = phase.partialText,
                            secondaryHint = finishHint,
                            textTone = VoiceTextTone.LIVE_PARTIAL,
                            ellipsizeStart = true,
                            showLevelMeter = true,
                            rmsLevel = clampedRms,
                            showDismiss = true,
                        )
                        else -> VoiceBarStripModel(
                            primaryText = if (isZh) "正在听…" else "Listening…",
                            secondaryHint = finishHint,
                            textTone = VoiceTextTone.MUTED,
                            showLevelMeter = true,
                            rmsLevel = clampedRms,
                            showDismiss = true,
                        )
                    }
                }
                VoiceListeningMode.PRESSING -> when {
                    phase.zeroAudioWarning -> VoiceBarStripModel(
                        primaryText = "未检测到声音，请检查麦克风",
                        textTone = VoiceTextTone.WARNING,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                    phase.nearingMaxDuration -> VoiceBarStripModel(
                        primaryText = "即将到达单次上限",
                        textTone = VoiceTextTone.WARNING,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                    phase.partialText.isNotBlank() -> VoiceBarStripModel(
                        primaryText = phase.partialText,
                        textTone = VoiceTextTone.LIVE_PARTIAL,
                        ellipsizeStart = true,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                    else -> VoiceBarStripModel(
                        primaryText = if (isZh) "正在听…" else "Listening…",
                        textTone = VoiceTextTone.MUTED,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                }
                VoiceListeningMode.HOLDING -> when {
                    phase.zeroAudioWarning -> VoiceBarStripModel(
                        primaryText = "未检测到声音，请检查麦克风",
                        textTone = VoiceTextTone.WARNING,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                    phase.nearingMaxDuration -> VoiceBarStripModel(
                        primaryText = "即将到达单次上限 · 松手结束",
                        textTone = VoiceTextTone.WARNING,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                    phase.partialText.isNotBlank() -> VoiceBarStripModel(
                        primaryText = phase.partialText,
                        secondaryHint = "上滑取消",
                        textTone = VoiceTextTone.LIVE_PARTIAL,
                        ellipsizeStart = true,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                    else -> VoiceBarStripModel(
                        primaryText = if (phase.willPolish) {
                            "正在听…松手整理 · 上滑取消"
                        } else {
                            "正在听…松手上屏 · 上滑取消"
                        },
                        textTone = VoiceTextTone.MUTED,
                        showLevelMeter = true,
                        rmsLevel = clampedRms,
                    )
                }
            }
        }

        is VoicePhase.CancelPending -> VoiceBarStripModel(
            primaryText = "松手取消语音",
            textTone = VoiceTextTone.ERROR_BOLD,
        )

        is VoicePhase.Flushing -> VoiceBarStripModel(
            primaryText = "正在识别…",
            textTone = VoiceTextTone.MUTED,
        )

        is VoicePhase.Polishing -> VoiceBarStripModel(
            primaryText = "正在整理成书面文字…",
            textTone = VoiceTextTone.MUTED,
            actionLabel = "用原话",
            actionTone = VoiceChipTone.NEUTRAL,
            action = VoiceBarAction.USE_RAW_DURING_POLISH,
        )

        is VoicePhase.TidiedToggle -> if (phase.showingPolished) {
            VoiceBarStripModel(
                primaryText = "已整理",
                textTone = VoiceTextTone.MUTED,
                actionLabel = "看原话",
                actionTone = VoiceChipTone.NEUTRAL,
                action = VoiceBarAction.TOGGLE_POLISHED_RAW,
            )
        } else {
            VoiceBarStripModel(
                primaryText = "这是你的原话",
                textTone = VoiceTextTone.MUTED,
                actionLabel = "用整理版",
                actionTone = VoiceChipTone.ACCENT,
                action = VoiceBarAction.TOGGLE_POLISHED_RAW,
            )
        }

        is VoicePhase.RawCommittedUndo -> VoiceBarStripModel(
            primaryText = phase.label,
            textTone = VoiceTextTone.MUTED,
            actionLabel = "撤销",
            actionTone = VoiceChipTone.ACCENT,
            action = VoiceBarAction.UNDO_RAW_COMMIT,
        )

        is VoicePhase.ModelDownloadConfirm -> {
            val totalMb = formatWholeMiB(phase.modelBytes, allowZero = false)
            when {
                phase.isMeteredNetwork -> VoiceBarStripModel(
                    primaryText = "当前为流量，模型约 $totalMb MB",
                    textTone = VoiceTextTone.MUTED,
                    actionLabel = "仍要下载",
                    actionTone = VoiceChipTone.ACCENT,
                    action = VoiceBarAction.CONFIRM_DOWNLOAD,
                    showDismiss = true,
                )
                phase.hasPartialCache && phase.cachedBytes > 0L -> {
                    val cachedMb = formatWholeMiB(phase.cachedBytes, allowZero = true).coerceAtMost(totalMb)
                    VoiceBarStripModel(
                        primaryText = "语音离线模型（已下 $cachedMb/$totalMb MB）",
                        textTone = VoiceTextTone.MUTED,
                        actionLabel = "继续下载",
                        actionTone = VoiceChipTone.ACCENT,
                        action = VoiceBarAction.CONFIRM_DOWNLOAD,
                        showDismiss = true,
                    )
                }
                else -> VoiceBarStripModel(
                    primaryText = "语音需下载离线模型（$totalMb MB）",
                    textTone = VoiceTextTone.MUTED,
                    actionLabel = "下载",
                    actionTone = VoiceChipTone.ACCENT,
                    action = VoiceBarAction.CONFIRM_DOWNLOAD,
                    showDismiss = true,
                )
            }
        }

        is VoicePhase.ModelDownloading -> {
            if (phase.verifying) {
                VoiceBarStripModel(
                    primaryText = "正在校验语音模型…",
                    textTone = VoiceTextTone.MUTED,
                    downloadProgressFraction = 1f,
                    actionLabel = "取消",
                    actionTone = VoiceChipTone.SUBTLE,
                    action = VoiceBarAction.CANCEL_DOWNLOAD,
                    isBackgroundDownload = true,
                )
            } else {
                val pct = phase.progressPercent.coerceIn(0, 100)
                val totalMb = formatWholeMiB(phase.totalBytes, allowZero = false)
                val doneMb = formatWholeMiB(phase.downloadedBytes, allowZero = true).coerceAtMost(totalMb)
                VoiceBarStripModel(
                    primaryText = "下载语音模型 $pct%（$doneMb/$totalMb MB）",
                    textTone = VoiceTextTone.MUTED,
                    downloadProgressFraction = pct / 100f,
                    actionLabel = "取消",
                    actionTone = VoiceChipTone.SUBTLE,
                    action = VoiceBarAction.CANCEL_DOWNLOAD,
                    isBackgroundDownload = true,
                )
            }
        }

        is VoicePhase.PermissionRequired -> {
            val (msg, btn) = when (phase.status) {
                VoicePermissionStatus.NOT_REQUESTED -> "需要麦克风权限才能语音输入" to "去授权"
                VoicePermissionStatus.DENIED_RETRYABLE -> "未授予麦克风权限" to "重试"
                VoicePermissionStatus.PERMANENTLY_DENIED -> "麦克风权限已关闭" to "去系统设置"
                VoicePermissionStatus.GRANTED -> "麦克风权限已开启" to "重试"
            }
            VoiceBarStripModel(
                primaryText = msg,
                textTone = VoiceTextTone.MUTED,
                actionLabel = btn,
                actionTone = VoiceChipTone.ACCENT,
                action = VoiceBarAction.REQUEST_PERMISSION,
                showDismiss = true,
            )
        }

        is VoicePhase.Notice -> VoiceBarStripModel(
            primaryText = phase.message,
            textTone = if (phase.isError) VoiceTextTone.ERROR else VoiceTextTone.MUTED,
            showDismiss = phase.isError,
        )
    }

    /**
     * Converts normalized audio RMS (`0f..1f`) into 3 bar height fractions (`0f..1f`).
     * Uses a gentle square-root lift so normal conversational speech visibly moves the bars.
     */
    fun computeLevelBarFractions(rmsLevel: Float): FloatArray {
        val clamped = rmsLevel.coerceIn(0f, 1f)
        if (clamped <= 0f) return floatArrayOf(0f, 0f, 0f)
        val lifted = sqrt(clamped.toDouble()).toFloat().coerceIn(0f, 1f)
        return FloatArray(LEVEL_BAR_WEIGHTS.size) { i ->
            (lifted * LEVEL_BAR_WEIGHTS[i]).coerceIn(0f, 1f)
        }
    }

    /** Computes upward finger displacement in dp (`positive` = dragged upward toward cancel). */
    fun computeMicDragUpDp(downRawY: Float, currentRawY: Float, density: Float): Float {
        if (density <= 0f) return 0f
        return (downRawY - currentRawY) / density
    }

    /** Rounds byte sizes to integer MiB (e.g. `169_227_953L` -> `161`). */
    fun formatWholeMiB(bytes: Long, allowZero: Boolean = true): Long {
        val safe = bytes.coerceAtLeast(0L)
        if (safe == 0L) return 0L
        val rounded = (safe + HALF_MIB) / BYTES_PER_MIB
        return if (allowZero) rounded else rounded.coerceAtLeast(1L)
    }

    /**
     * Decides how `onUpdateSelection` should affect an active voice session without false-cancelling
     * on the IME's own streaming `setComposingText(text, 1)` updates.
     */
    fun resolveSelectionReaction(
        phase: VoicePhase,
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ): VoiceSelectionReaction {
        val moved = newSelStart != oldSelStart || newSelEnd != oldSelEnd
        val hasSelection = newSelStart != newSelEnd && newSelStart >= 0 && newSelEnd >= 0
        val atComposingEnd = candidatesStart >= 0 &&
            candidatesEnd >= candidatesStart &&
            !hasSelection &&
            newSelEnd == candidatesEnd

        return when (phase) {
            is VoicePhase.Listening,
            is VoicePhase.CancelPending,
            is VoicePhase.Flushing,
            -> {
                val target = when (phase) {
                    is VoicePhase.Listening -> phase.target
                    is VoicePhase.CancelPending -> phase.target
                    is VoicePhase.Flushing -> phase.target
                    else -> return VoiceSelectionReaction.NONE
                }
                if (target != VoiceTarget.EDITOR) return VoiceSelectionReaction.NONE
                when {
                    !moved -> VoiceSelectionReaction.NONE
                    hasSelection -> VoiceSelectionReaction.CANCEL_CAPTURE
                    atComposingEnd -> VoiceSelectionReaction.NONE
                    else -> VoiceSelectionReaction.CANCEL_CAPTURE
                }
            }

            is VoicePhase.Polishing -> when {
                !moved -> VoiceSelectionReaction.NONE
                hasSelection -> VoiceSelectionReaction.FINALIZE_POLISH
                atComposingEnd -> VoiceSelectionReaction.NONE
                else -> VoiceSelectionReaction.FINALIZE_POLISH
            }

            is VoicePhase.TidiedToggle,
            is VoicePhase.RawCommittedUndo,
            -> VoiceSelectionReaction.FORWARD_TO_CONTROLLER

            else -> VoiceSelectionReaction.NONE
        }
    }
}
