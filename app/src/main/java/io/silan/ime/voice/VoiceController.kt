package io.silan.ime.voice

import io.silan.ime.ai.AiBackend
import io.silan.ime.ai.AiCallHandle
import io.silan.ime.ai.AiCompletedResult
import io.silan.ime.ai.AiEditorContext
import io.silan.ime.ai.AiError
import io.silan.ime.ai.AiMetricEvent
import io.silan.ime.ai.AiMetricsLogger
import io.silan.ime.ai.AiOutputSanitizer
import io.silan.ime.ai.AiStreamListener
import io.silan.ime.ai.AiTaskRequest
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.ai.EditorSignal
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Host editor operations abstracted so [VoiceController] stays pure-JVM unit-testable.
 * Every method is invoked on the main thread via [VoiceScheduler].
 */
interface VoiceEditorBridge {
    /** Writes live streaming ASR transcript as an uncommitted composing span. */
    fun setComposingText(text: String): Boolean

    /** Atomically clears any active composing span without leaving residual text. */
    fun clearComposingText(): Boolean

    /** Finalizes the current composing span as committed text. */
    fun finishComposingText(): Boolean

    /** Atomically commits [text], replacing any active composing span. */
    fun commitText(text: String): Boolean

    /** Reads up to [maxChars] before the cursor for AI polish context. */
    fun getTextBeforeCursor(maxChars: Int): String

    /** Reads up to [maxChars] after the cursor for AI polish context. */
    fun getTextAfterCursor(maxChars: Int): String

    /**
     * Verifies that the text immediately before the cursor equals [expectedBeforeCursor]
     * and atomically replaces it with [replacement] (empty [replacement] acts as undo).
     * Must return `false` without mutating text if verification fails.
     */
    fun replaceCommittedPrefix(expectedBeforeCursor: String, replacement: String): Boolean
}

/** Main-thread and delayed timer abstraction for deterministic testing without sleeps. */
interface VoiceScheduler {
    fun postMain(action: () -> Unit)
    fun postDelayed(delayMs: Long, action: () -> Unit): Runnable
    fun cancel(token: Runnable)
}

/** Injectable monotonic clock for composing throttling, polish duration, and expiry tests. */
interface VoiceClock {
    fun nowMs(): Long

    companion object {
        val SYSTEM: VoiceClock = object : VoiceClock {
            override fun nowMs(): Long = System.nanoTime() / 1_000_000L
        }
    }
}

/**
 * UI-framework-agnostic voice phase emitted by [VoiceController] for Task 3 (`CandidateBar`)
 * and Task 4 (`AskSilanPanel` pmic).
 *
 * Every `toString()` implementation intentionally omits transcript text (zero content logging).
 */
sealed interface VoicePhase {
    data object Idle : VoicePhase

    /** Microphone permission missing when user tries to start voice; never interrupts mid-hold. */
    data class PermissionRequired(
        val status: VoicePermissionStatus,
        val target: VoiceTarget,
    ) : VoicePhase {
        val isPermanentlyDenied: Boolean
            get() = status == VoicePermissionStatus.PERMANENTLY_DENIED
    }

    /** Offline ASR model not installed; inline Wi-Fi / cellular confirmation prompt. */
    data class ModelDownloadConfirm(
        val target: VoiceTarget,
        val modelBytes: Long,
        val isMeteredNetwork: Boolean,
        val hasPartialCache: Boolean = false,
        val cachedBytes: Long = 0L,
    ) : VoicePhase

    /** Offline ASR model download or SHA-256 verification running while typing remains usable. */
    data class ModelDownloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val progressPercent: Int,
        val verifying: Boolean = false,
    ) : VoicePhase

    /** Audio capture and streaming ASR active (pressing, hold-to-talk, or tap-latched). */
    data class Listening(
        val target: VoiceTarget,
        val partialText: String = "",
        val rmsLevel: Float = 0f,
        val willPolish: Boolean = false,
        val nearingMaxDuration: Boolean = false,
        val zeroAudioWarning: Boolean = false,
        val silenceWarning: Boolean = false,
        val mode: VoiceListeningMode = VoiceListeningMode.HOLDING,
    ) : VoicePhase {
        val isLatched: Boolean
            get() = mode == VoiceListeningMode.LATCHED

        override fun toString(): String =
            "Listening(target=$target, chars=${partialText.length}, rms=$rmsLevel, " +
                "willPolish=$willPolish, nearingMax=$nearingMaxDuration, zeroAudio=$zeroAudioWarning, " +
                "silenceWarning=$silenceWarning, mode=$mode)"
    }

    /** Finger slid up >= 48dp; releasing here cancels and clears composing text. */
    data class CancelPending(
        val target: VoiceTarget,
        val partialText: String = "",
    ) : VoicePhase {
        override fun toString(): String =
            "CancelPending(target=$target, chars=${partialText.length})"
    }

    /** Mic stopped & released; flushing ASR tail frames asynchronously (~50-150ms). */
    data class Flushing(
        val target: VoiceTarget,
        val partialText: String = "",
    ) : VoicePhase {
        override fun toString(): String =
            "Flushing(target=$target, chars=${partialText.length})"
    }

    /** Raw transcript remains in composing span while optional cloud AI polish runs. */
    data class Polishing(
        val rawText: String,
    ) : VoicePhase {
        override fun toString(): String = "Polishing(chars=${rawText.length})"
    }

    /** Polish committed; user can toggle unlimited times between polished and raw for 15 seconds. */
    data class TidiedToggle(
        val rawText: String,
        val polishedText: String,
        val showingPolished: Boolean = true,
    ) : VoicePhase {
        val displayedText: String
            get() = if (showingPolished) polishedText else rawText

        override fun toString(): String =
            "TidiedToggle(rawChars=${rawText.length}, polishedChars=${polishedText.length}, showingPolished=$showingPolished)"
    }

    /** Raw transcript committed directly; offers a 5-second "[撤销]" strip. */
    data class RawCommittedUndo(
        val rawText: String,
        val label: String = DEFAULT_RAW_COMMITTED_LABEL,
    ) : VoicePhase {
        override fun toString(): String = "RawCommittedUndo(chars=${rawText.length}, label=$label)"
    }

    /** Transient 1-2s inline status notice. */
    data class Notice(
        val message: String,
        val isError: Boolean = false,
    ) : VoicePhase

    companion object {
        const val DEFAULT_RAW_COMMITTED_LABEL = "语音已上屏"
    }
}

/** Snapshot emitted to UI observers whenever any voice presentation state changes. */
data class VoiceUiState(
    /** False in password / sensitive fields so the mic button is completely hidden. */
    val micVisible: Boolean = true,
    /** True when cloud AI polish will run after release for editor dictation. */
    val willPolish: Boolean = false,
    val phase: VoicePhase = VoicePhase.Idle,
) {
    val isCapturing: Boolean
        get() = phase is VoicePhase.Listening || phase is VoicePhase.CancelPending

    val isLatchedListening: Boolean
        get() = (phase as? VoicePhase.Listening)?.isLatched == true

    val isCapturingOrFlushing: Boolean
        get() = isCapturing || phase is VoicePhase.Flushing

    /** Keeps the screen awake during active recording, ASR tail flush, and voice polish. */
    val shouldKeepScreenOn: Boolean
        get() = isCapturingOrFlushing || phase is VoicePhase.Polishing

    val blocksKeyboardTouch: Boolean
        get() = (isCapturing && !isLatchedListening) || phase is VoicePhase.Flushing

    val isActive: Boolean
        get() = phase !is VoicePhase.Idle
}

/**
 * Pure Kotlin state machine for Silan IME M4 voice input (Sections 3.3, 4.1, 4.2, 5.2-5.6, 6.3-6.4):
 * - Privacy & environment gating: hard-blocked in password/sensitive fields; local-only in incognito.
 * - Inline permission & on-demand model download gating (never pops a dialog mid-hold).
 * - Hold-to-talk and tap-latched capture with 3-minute hard cap (15s warning), 15s latched silence
 *   auto-finish (5s warning), RMS metering, and 500ms zero-audio probe.
 * - Slide-up cancel with hysteresis (`>= 48dp` enter, `< 42dp` resume without losing words).
 * - 80ms throttled + deduplicated `setComposingText` streaming updates for editor dictation.
 * - Asynchronous ASR tail flush so the UI thread never blocks.
 * - Optional cloud `VoicePolish` reusing user-configured [AiBackend] with silent raw fallback on
 *   unconfigured AI, incognito, disabled toggle, timeout, error, empty output, or length bloat.
 * - Unlimited 15-second raw/polished toggle with strict prefix verification, plus 5-second raw undo.
 * - Monotonic [sessionSeq] guard discarding out-of-order ASR partials, flushes, and AI completions.
 * - Privacy-safe metrics logging (never logs audio, transcripts, prompts, or package names).
 */
class VoiceController(
    private val asrEngine: AsrEngine,
    private val audioCapture: AudioCapture,
    private val backendProvider: () -> AiBackend?,
    private val editorBridge: VoiceEditorBridge,
    private val scheduler: VoiceScheduler,
    private val clock: VoiceClock = VoiceClock.SYSTEM,
    private val flushExecutor: Executor = DEFAULT_FLUSH_EXECUTOR,
    private val permissionStatusProvider: () -> VoicePermissionStatus,
    private val modelDownloadStateProvider: () -> VoiceDownloadState,
    private val modelTotalBytes: Long = VoiceModelManifest.DEFAULT.totalBytes,
    private val isMeteredNetworkProvider: () -> Boolean = { false },
    private val isInputViewShownProvider: () -> Boolean = { true },
    private val aiConfiguredProvider: () -> Boolean = { backendProvider() != null },
    private val autoPolishEnabledProvider: () -> Boolean = { true },
    private val onRequestMicPermission: () -> Unit = {},
    private val onOpenAppPermissionSettings: () -> Unit = {},
    private val onStartModelDownload: () -> Unit = {},
    private val onCancelModelDownload: () -> Unit = {},
    private val onVoiceStarting: () -> Unit = {},
    private val onAskPanelTranscriptReady: (String) -> Unit = {},
    private val voiceMetricsLogger: VoiceMetricsLogger = VoiceMetricsLogger.NOOP,
    private val aiMetricsLogger: AiMetricsLogger = AiMetricsLogger.NOOP,
    private val onTextFinalized: (text: String, polished: Boolean) -> Unit = { _, _ -> },
    private val appNameProvider: () -> String? = { null },
    private val onStateChanged: (VoiceUiState) -> Unit = {},
    private val isRemoteAsrAvailableProvider: () -> Boolean = { false },
    private val isRemoteAsrActiveProvider: () -> Boolean = { false },
) {
    private data class ActiveCaptureContext(
        val seq: Long,
        val target: VoiceTarget,
        val willPolish: Boolean,
        val asrSession: AsrSession,
        val captureSession: AudioCaptureSession,
        val pressDownAtMs: Long,
        var lastTextChangedAtMs: Long = pressDownAtMs,
        var maxUpwardDragDp: Float = 0f,
        var mode: VoiceListeningMode = VoiceListeningMode.PRESSING,
        var latestPartialText: String = "",
        var lastRmsLevel: Float = 0f,
        var nearingMaxDuration: Boolean = false,
        var zeroAudioDetected: Boolean = false,
        var silenceWarning: Boolean = false,
    )

    private data class ActivePolishContext(
        val seq: Long,
        val rawText: String,
        val asrResult: AsrFinalResult?,
        val audioMs: Long,
        val zeroAudioFlag: Boolean,
        val startedAtMs: Long,
        var callHandle: AiCallHandle? = null,
    )

    var state: VoiceUiState = VoiceUiState(micVisible = false, willPolish = false, phase = VoicePhase.Idle)
        private set

    private var currentSignal: EditorSignal? = null
    private var voiceBlocked: Boolean = true
    private var isIncognitoEditor: Boolean = false
    private var editorPolishAllowed: Boolean = false
    private var aiConfigured: Boolean = false
    private var autoPolishEnabled: Boolean = true

    private var sessionSeq: Long = 0L
    private var activeCapture: ActiveCaptureContext? = null
    private var activePolish: ActivePolishContext? = null
    private var pendingPromptTarget: VoiceTarget? = null
    private var wasDownloadingModel: Boolean = false
    private var toggleRejectionLogged: Boolean = false
    private var awaitingSelfEditSelectionAck: Boolean = false

    // 80ms composing throttle state
    private var lastComposingSentText: String = ""
    private var lastComposingSentAtMs: Long = Long.MIN_VALUE
    private var pendingComposingText: String? = null
    private var composingThrottleToken: Runnable? = null

    // Gesture, capture & expiry timers
    private var holdConfirmTimerToken: Runnable? = null
    private var capWarningTimerToken: Runnable? = null
    private var capFinishTimerToken: Runnable? = null
    private var silenceWarningTimerToken: Runnable? = null
    private var silenceFinishTimerToken: Runnable? = null
    private var toggleTimerToken: Runnable? = null
    private var undoTimerToken: Runnable? = null
    private var noticeTimerToken: Runnable? = null

    // Key-press-while-latched flush coordination
    private var pendingFlushSkipPolish: Boolean = false
    private val pendingPostFlushActions = mutableListOf<() -> Unit>()

    /** Updates editor sensitivity & AI settings on `onStartInputView`. */
    fun onEditorChanged(
        signal: EditorSignal?,
        aiConfigured: Boolean = aiConfiguredProvider(),
        autoPolishEnabled: Boolean = autoPolishEnabledProvider(),
    ) {
        abortCaptureAndFlushInternal(clearComposingInEditor = false, logCancelled = false)
        cancelPolishInternal(finalizeRawInEditor = false, logOutcome = null)
        cancelAllTimers()
        pendingPromptTarget = null
        toggleRejectionLogged = false
        awaitingSelfEditSelectionAck = false

        currentSignal = signal
        this.aiConfigured = aiConfigured
        this.autoPolishEnabled = autoPolishEnabled
        voiceBlocked = signal == null || EditorSensitivity.isVoiceBlocked(signal)
        isIncognitoEditor = signal != null && EditorSensitivity.isIncognito(signal)
        editorPolishAllowed = signal != null && EditorSensitivity.isVoicePolishAllowed(signal)

        val nextPhase = if (!voiceBlocked) {
            downloadPhaseIfRunning(modelDownloadStateProvider()) ?: VoicePhase.Idle
        } else {
            VoicePhase.Idle
        }
        emitPhase(nextPhase)
    }

    /**
     * Called on finger press-down on the mic button (`CandidateBar` or `AskSilanPanel`).
     * - If currently latched, immediately finishes capture (flush -> polish/raw) and returns `false`
     *   so the button does not track a new hold gesture on the finishing tap.
     * - Otherwise starts capture immediately and returns `true`, or `false` if gated/blocked.
     */
    fun onMicPressDown(target: VoiceTarget = VoiceTarget.EDITOR): Boolean {
        val existing = activeCapture
        if (existing != null && state.isLatchedListening) {
            beginFlush(existing, skipPolish = false)
            return false
        }

        refreshConfigFlags()
        if (voiceBlocked) return false
        if (!isInputViewShownProvider()) return false
        if (state.isCapturing || state.phase is VoicePhase.Flushing) return false

        // Preserve any previous raw dictation if user presses mic again while polish is still running.
        if (activePolish != null) {
            cancelPolishInternal(finalizeRawInEditor = true, logOutcome = VoiceOutcome.RAW_DISABLED)
        }
        cancelAllTimers()
        toggleRejectionLogged = false
        awaitingSelfEditSelectionAck = false

        // Gate 1: Microphone permission (never open system dialog mid-hold).
        val perm = permissionStatusProvider()
        if (perm != VoicePermissionStatus.GRANTED) {
            emitPhase(VoicePhase.PermissionRequired(status = perm, target = target))
            return false
        }

        // Gate 2: On-device ASR model readiness (bypassed when paired Silan remote ASR is available).
        if (!isRemoteAsrAvailableProvider()) {
            when (val dl = modelDownloadStateProvider()) {
                is VoiceDownloadState.Ready -> Unit
                is VoiceDownloadState.Downloading -> {
                    wasDownloadingModel = true
                    emitPhase(
                        VoicePhase.ModelDownloading(
                            downloadedBytes = dl.downloadedBytes,
                            totalBytes = dl.totalBytes,
                            progressPercent = dl.progressPercent,
                            verifying = false,
                        ),
                    )
                    return false
                }
                is VoiceDownloadState.Verifying -> {
                    wasDownloadingModel = true
                    emitPhase(
                        VoicePhase.ModelDownloading(
                            downloadedBytes = dl.totalBytes,
                            totalBytes = dl.totalBytes,
                            progressPercent = 100,
                            verifying = true,
                        ),
                    )
                    return false
                }
                is VoiceDownloadState.NotInstalled -> {
                    emitPhase(
                        VoicePhase.ModelDownloadConfirm(
                            target = target,
                            modelBytes = modelTotalBytes,
                            isMeteredNetwork = isMeteredNetworkProvider(),
                            hasPartialCache = dl.hasPartialCache,
                            cachedBytes = dl.cachedBytes,
                        ),
                    )
                    return false
                }
                is VoiceDownloadState.Failed -> {
                    emitPhase(
                        VoicePhase.ModelDownloadConfirm(
                            target = target,
                            modelBytes = modelTotalBytes,
                            isMeteredNetwork = isMeteredNetworkProvider(),
                            hasPartialCache = dl.hasPartialCache,
                            cachedBytes = dl.cachedBytes,
                        ),
                    )
                    return false
                }
            }
        }

        // All gates passed: start hold-to-talk capture immediately.
        onVoiceStarting()
        resetComposingThrottle()

        val seq = ++sessionSeq
        val shouldPolish = (target == VoiceTarget.EDITOR) && computeWillPolish()

        val asrSession = try {
            asrEngine.startSession(
                onPartial = { partial ->
                    scheduler.postMain { handleAsrPartial(seq, partial) }
                },
                onError = { _ ->
                    scheduler.postMain { handleAsrError(seq) }
                },
            )
        } catch (_: Throwable) {
            showTemporaryNotice("语音引擎启动失败，请重试", NOTICE_TIMEOUT_MS, isError = true)
            return false
        }

        val captureListener = object : AudioCaptureListener {
            override fun onPcmFrame(samples: ShortArray, length: Int) {
                asrSession.acceptPcm16(samples, length)
            }

            override fun onRmsLevel(level: Float) {
                scheduler.postMain { handleRmsLevel(seq, level) }
            }

            override fun onZeroAudioDetected() {
                scheduler.postMain { handleZeroAudioDetected(seq) }
            }

            override fun onDurationWarning(elapsedMs: Long, maxDurationMs: Long) {
                scheduler.postMain { handleDurationWarning(seq) }
            }

            override fun onMaxDurationReached(elapsedMs: Long) {
                scheduler.postMain { handleMaxDurationReached(seq) }
            }

            override fun onError(error: AudioCaptureException) {
                scheduler.postMain { handleCaptureError(seq, error) }
            }
        }

        val captureSession = try {
            audioCapture.start(captureListener)
        } catch (e: AudioCaptureException) {
            runCatching { asrSession.cancel() }
            val msg = if (e.code == AudioCaptureErrorCode.PERMISSION_DENIED) {
                "麦克风权限未开启，请先授权"
            } else {
                "无法开启麦克风，请重试"
            }
            showTemporaryNotice(msg, NOTICE_TIMEOUT_MS, isError = true)
            return false
        } catch (_: Throwable) {
            runCatching { asrSession.cancel() }
            showTemporaryNotice("无法开启麦克风，请重试", NOTICE_TIMEOUT_MS, isError = true)
            return false
        }

        val pressDownAtMs = clock.nowMs()
        activeCapture = ActiveCaptureContext(
            seq = seq,
            target = target,
            willPolish = shouldPolish,
            asrSession = asrSession,
            captureSession = captureSession,
            pressDownAtMs = pressDownAtMs,
            lastTextChangedAtMs = pressDownAtMs,
            mode = VoiceListeningMode.PRESSING,
        )
        emitPhase(
            VoicePhase.Listening(
                target = target,
                partialText = "",
                rmsLevel = 0f,
                willPolish = shouldPolish,
                mode = VoiceListeningMode.PRESSING,
            ),
        )
        scheduleHoldConfirmation(seq)
        scheduleCaptureCapTimers(seq)
        return true
    }

    /**
     * Tracks vertical drag offset while holding the mic button (`dyDp = downYDp - currentYDp`).
     * Enters [VoicePhase.CancelPending] at `>= 48dp`, returns to [VoicePhase.Listening] at `< 42dp`.
     */
    fun onMicDrag(dyDp: Float) {
        val ctx = activeCapture ?: return
        if (ctx.mode == VoiceListeningMode.LATCHED) return
        if (dyDp > ctx.maxUpwardDragDp) {
            ctx.maxUpwardDragDp = dyDp
        }
        if (ctx.mode == VoiceListeningMode.PRESSING &&
            VoiceMicGesture.isHoldConfirmed(
                pressDurationMs = clock.nowMs() - ctx.pressDownAtMs,
                maxUpwardDragDp = ctx.maxUpwardDragDp,
            )
        ) {
            cancelHoldConfirmTimer()
            ctx.mode = VoiceListeningMode.HOLDING
            val current = state.phase as? VoicePhase.Listening
            if (current != null && current.mode != VoiceListeningMode.HOLDING) {
                emitPhase(current.copy(mode = VoiceListeningMode.HOLDING))
            }
        }
        when (state.phase) {
            is VoicePhase.Listening -> {
                if (dyDp >= CANCEL_SLIDE_UP_THRESHOLD_DP) {
                    cancelHoldConfirmTimer()
                    ctx.mode = VoiceListeningMode.HOLDING
                    emitPhase(
                        VoicePhase.CancelPending(
                            target = ctx.target,
                            partialText = ctx.latestPartialText,
                        ),
                    )
                }
            }
            is VoicePhase.CancelPending -> {
                if (dyDp < CANCEL_SLIDE_BACK_THRESHOLD_DP) {
                    emitPhase(
                        VoicePhase.Listening(
                            target = ctx.target,
                            partialText = ctx.latestPartialText,
                            rmsLevel = ctx.lastRmsLevel,
                            willPolish = ctx.willPolish,
                            nearingMaxDuration = ctx.nearingMaxDuration,
                            zeroAudioWarning = ctx.zeroAudioDetected,
                            mode = ctx.mode,
                        ),
                    )
                    if (ctx.target == VoiceTarget.EDITOR && ctx.latestPartialText != lastComposingSentText) {
                        scheduleComposingUpdate(ctx.seq, ctx.latestPartialText)
                    }
                }
            }
            else -> Unit
        }
    }

    /**
     * Handles finger release on the mic button.
     * Quick taps without upward drag beyond touch slop latch capture; holds finish immediately;
     * slide-up releases cancel.
     */
    fun onMicRelease() {
        val ctx = activeCapture ?: return
        if (ctx.mode == VoiceListeningMode.LATCHED) return
        cancelHoldConfirmTimer()
        val elapsedMs = (clock.nowMs() - ctx.pressDownAtMs).coerceAtLeast(0L)
        when (
            VoiceMicGesture.resolveRelease(
                pressDurationMs = elapsedMs,
                maxUpwardDragDp = ctx.maxUpwardDragDp,
                isCancelPending = state.phase is VoicePhase.CancelPending,
            )
        ) {
            VoiceMicReleaseAction.CANCEL -> cancelCaptureAndShowNotice(ctx)
            VoiceMicReleaseAction.LATCH -> {
                ctx.mode = VoiceListeningMode.LATCHED
                emitPhase(
                    VoicePhase.Listening(
                        target = ctx.target,
                        partialText = ctx.latestPartialText,
                        rmsLevel = ctx.lastRmsLevel,
                        willPolish = ctx.willPolish,
                        nearingMaxDuration = ctx.nearingMaxDuration,
                        zeroAudioWarning = ctx.zeroAudioDetected,
                        silenceWarning = ctx.silenceWarning,
                        mode = VoiceListeningMode.LATCHED,
                    ),
                )
                scheduleLatchedSilenceTimers(ctx)
            }
            VoiceMicReleaseAction.FINISH -> beginFlush(ctx, skipPolish = false)
        }
    }

    /**
     * Finishes a latched capture before handling an interrupting keyboard key press.
     * Flushes ASR and commits the recognized raw text (skipping cloud polish so typing stays
     * offline and never interleaves with subsequent keystrokes), then runs [onFinished] on the
     * main thread in FIFO order.
     *
     * Returns `true` if the action was intercepted and deferred until flush completes.
     */
    fun finishLatchedForTyping(onFinished: () -> Unit): Boolean {
        val ctx = activeCapture
        if (ctx != null && state.isLatchedListening) {
            pendingPostFlushActions.add(onFinished)
            beginFlush(ctx, skipPolish = true)
            return true
        }
        if (state.phase is VoicePhase.Flushing && pendingFlushSkipPolish) {
            pendingPostFlushActions.add(onFinished)
            return true
        }
        return false
    }

    /** Cancels any active voice capture, flush, or polish (e.g. touch cancel, × button, or back key). */
    fun cancelActiveVoice() {
        cancelCaptureTimers()
        pendingFlushSkipPolish = false
        pendingPostFlushActions.clear()
        val ctx = activeCapture
        if (ctx != null) {
            cancelCaptureAndShowNotice(ctx)
            return
        }
        val flushing = state.phase as? VoicePhase.Flushing
        if (flushing != null) {
            sessionSeq++
            cancelComposingThrottle()
            if (flushing.target == VoiceTarget.EDITOR) {
                editorBridge.clearComposingText()
            }
            emitPhase(VoicePhase.Idle)
            return
        }
        if (activePolish != null) {
            useRawDuringPolish()
            return
        }
        if (state.phase !is VoicePhase.Idle && state.phase !is VoicePhase.ModelDownloading) {
            cancelAllTimers()
            emitPhase(VoicePhase.Idle)
        }
    }

    /** Triggered when user taps `[去授权]` / `[重试]` / `[去系统设置]` in [VoicePhase.PermissionRequired]. */
    fun onRequestPermissionClicked() {
        val permPhase = state.phase as? VoicePhase.PermissionRequired ?: return
        pendingPromptTarget = permPhase.target
        if (permPhase.isPermanentlyDenied) {
            pendingPromptTarget = null
            emitPhase(VoicePhase.Idle)
            onOpenAppPermissionSettings()
        } else {
            onRequestMicPermission()
        }
    }

    /** Receives the permission outcome from [VoicePermissionBridge] after [VoicePermissionActivity] closes. */
    fun onPermissionResult(status: VoicePermissionStatus) {
        val target = pendingPromptTarget ?: VoiceTarget.EDITOR
        pendingPromptTarget = null
        if (voiceBlocked) {
            emitPhase(VoicePhase.Idle)
            return
        }

        when (status) {
            VoicePermissionStatus.GRANTED -> {
                when (val dl = modelDownloadStateProvider()) {
                    is VoiceDownloadState.Ready -> {
                        showTemporaryNotice("已开启语音 · 按住麦克风说话", NOTICE_TIMEOUT_MS)
                    }
                    is VoiceDownloadState.Downloading -> {
                        wasDownloadingModel = true
                        emitPhase(
                            VoicePhase.ModelDownloading(
                                downloadedBytes = dl.downloadedBytes,
                                totalBytes = dl.totalBytes,
                                progressPercent = dl.progressPercent,
                                verifying = false,
                            ),
                        )
                    }
                    is VoiceDownloadState.Verifying -> {
                        wasDownloadingModel = true
                        emitPhase(
                            VoicePhase.ModelDownloading(
                                downloadedBytes = dl.totalBytes,
                                totalBytes = dl.totalBytes,
                                progressPercent = 100,
                                verifying = true,
                            ),
                        )
                    }
                    is VoiceDownloadState.NotInstalled -> {
                        emitPhase(
                            VoicePhase.ModelDownloadConfirm(
                                target = target,
                                modelBytes = modelTotalBytes,
                                isMeteredNetwork = isMeteredNetworkProvider(),
                                hasPartialCache = dl.hasPartialCache,
                                cachedBytes = dl.cachedBytes,
                            ),
                        )
                    }
                    is VoiceDownloadState.Failed -> {
                        emitPhase(
                            VoicePhase.ModelDownloadConfirm(
                                target = target,
                                modelBytes = modelTotalBytes,
                                isMeteredNetwork = isMeteredNetworkProvider(),
                                hasPartialCache = dl.hasPartialCache,
                                cachedBytes = dl.cachedBytes,
                            ),
                        )
                    }
                }
            }
            VoicePermissionStatus.DENIED_RETRYABLE,
            VoicePermissionStatus.PERMANENTLY_DENIED,
            VoicePermissionStatus.NOT_REQUESTED,
            -> {
                emitPhase(VoicePhase.PermissionRequired(status = status, target = target))
            }
        }
    }

    /** Triggered when user taps `[下载]` / `[仍要下载]` in [VoicePhase.ModelDownloadConfirm]. */
    fun onConfirmModelDownload() {
        if (state.phase !is VoicePhase.ModelDownloadConfirm) return
        wasDownloadingModel = true
        onStartModelDownload()
    }

    /** Triggered when user taps `[取消]` in [VoicePhase.ModelDownloading]. */
    fun onCancelModelDownload() {
        wasDownloadingModel = false
        onCancelModelDownload.invoke()
        if (state.phase is VoicePhase.ModelDownloading) {
            emitPhase(VoicePhase.Idle)
        }
    }

    /** Triggered when user taps `[×]` on inline permission, download confirm, or notice strips. */
    fun onDismissPrompt() {
        when (state.phase) {
            is VoicePhase.PermissionRequired,
            is VoicePhase.ModelDownloadConfirm,
            is VoicePhase.Notice,
            -> {
                cancelNoticeTimer()
                pendingPromptTarget = null
                emitPhase(VoicePhase.Idle)
            }
            else -> Unit
        }
    }

    /** Updates inline download progress / ready notice from [VoiceModelDownloader]. */
    fun onDownloadStateChanged(downloadState: VoiceDownloadState) {
        if (voiceBlocked) return
        when (downloadState) {
            is VoiceDownloadState.Downloading -> {
                wasDownloadingModel = true
                if (canDisplayDownloadPhase()) {
                    emitPhase(
                        VoicePhase.ModelDownloading(
                            downloadedBytes = downloadState.downloadedBytes,
                            totalBytes = downloadState.totalBytes,
                            progressPercent = downloadState.progressPercent,
                            verifying = false,
                        ),
                    )
                }
            }
            is VoiceDownloadState.Verifying -> {
                wasDownloadingModel = true
                if (canDisplayDownloadPhase()) {
                    emitPhase(
                        VoicePhase.ModelDownloading(
                            downloadedBytes = downloadState.totalBytes,
                            totalBytes = downloadState.totalBytes,
                            progressPercent = 100,
                            verifying = true,
                        ),
                    )
                }
            }
            is VoiceDownloadState.Ready -> {
                if (wasDownloadingModel) {
                    wasDownloadingModel = false
                    if (canDisplayDownloadPhase()) {
                        showTemporaryNotice("语音模型已就绪 · 按住麦克风说话", NOTICE_TIMEOUT_MS)
                    }
                }
            }
            is VoiceDownloadState.Failed -> {
                if (wasDownloadingModel) {
                    wasDownloadingModel = false
                    if (canDisplayDownloadPhase()) {
                        showTemporaryNotice(downloadState.message, NOTICE_TIMEOUT_MS, isError = true)
                    }
                }
            }
            is VoiceDownloadState.NotInstalled -> {
                wasDownloadingModel = false
                if (state.phase is VoicePhase.ModelDownloading) {
                    emitPhase(VoicePhase.Idle)
                }
            }
        }
    }

    /**
     * Triggered when user taps `[用原话]` while [VoicePhase.Polishing] is in flight.
     * Immediately finalizes raw composing text and cancels the in-flight AI request.
     */
    fun useRawDuringPolish(): Boolean {
        val ctx = activePolish ?: return false
        cancelPolishInternal(finalizeRawInEditor = true, logOutcome = VoiceOutcome.RAW_DISABLED)
        activateRawUndo(rawText = ctx.rawText, label = VoicePhase.DEFAULT_RAW_COMMITTED_LABEL)
        return true
    }

    /**
     * Toggles between polished text and raw transcript inside [VoicePhase.TidiedToggle].
     * Verifies the prefix before cursor matches before replacing; if drifted, safely clears the strip.
     */
    fun togglePolishedAndRaw(): Boolean {
        val current = state.phase as? VoicePhase.TidiedToggle ?: return false
        val expected = current.displayedText
        val target = if (current.showingPolished) current.rawText else current.polishedText

        awaitingSelfEditSelectionAck = true
        val replaced = editorBridge.replaceCommittedPrefix(
            expectedBeforeCursor = expected,
            replacement = target,
        )
        if (!replaced) {
            awaitingSelfEditSelectionAck = false
            cancelToggleTimer()
            toggleRejectionLogged = false
            emitPhase(VoicePhase.Idle)
            return false
        }

        val nextShowingPolished = !current.showingPolished
        if (!nextShowingPolished && !toggleRejectionLogged) {
            toggleRejectionLogged = true
            aiMetricsLogger.log(
                AiMetricEvent(
                    taskType = "voice_polish",
                    scene = EditorSensitivity.resolveAppScene(currentSignal?.packageName).metricTag,
                    inputChars = current.rawText.length,
                    outputChars = current.polishedText.length,
                    accepted = false,
                    hasKey = aiConfigured,
                ),
            )
        }
        emitPhase(current.copy(showingPolished = nextShowingPolished))
        return true
    }

    /**
     * Reverts the last raw voice commit inside [VoicePhase.RawCommittedUndo] after prefix verification.
     */
    fun undoRawCommit(): Boolean {
        val current = state.phase as? VoicePhase.RawCommittedUndo ?: return false
        cancelUndoTimer()

        awaitingSelfEditSelectionAck = true
        val undone = editorBridge.replaceCommittedPrefix(
            expectedBeforeCursor = current.rawText,
            replacement = "",
        )
        if (undone) {
            showTemporaryNotice("已撤销", NOTICE_TIMEOUT_MS)
            return true
        }
        awaitingSelfEditSelectionAck = false
        showTemporaryNotice("位置已变，无法撤销", NOTICE_TIMEOUT_MS)
        return false
    }

    /**
     * Synchronous 0ms fast-path hook invoked on any typing key, candidate pick, or cursor scrub.
     * - Finalizes raw text & cancels AI if [VoicePhase.Polishing] is active.
     * - Clears toggle / undo / prompt / notice strips.
     * - Never cancels an active background model download (typing stays uninterrupted).
     */
    fun onUserTypingAction() {
        val phase = state.phase
        if (phase is VoicePhase.Idle || phase is VoicePhase.ModelDownloading) return
        if (state.isLatchedListening) {
            finishLatchedForTyping {}
            return
        }
        if (state.isCapturing || phase is VoicePhase.Flushing) return

        awaitingSelfEditSelectionAck = false
        if (activePolish != null) {
            cancelPolishInternal(finalizeRawInEditor = true, logOutcome = VoiceOutcome.RAW_DISABLED)
            cancelAllTimers()
            emitPhase(VoicePhase.Idle)
            return
        }
        cancelAllTimers()
        toggleRejectionLogged = false
        pendingPromptTarget = null
        emitPhase(VoicePhase.Idle)
    }

    /** Tracks host cursor / selection updates to auto-expire toggle and undo strips. */
    fun onSelectionChanged(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) {
        val phase = state.phase
        if (phase !is VoicePhase.TidiedToggle && phase !is VoicePhase.RawCommittedUndo) {
            awaitingSelfEditSelectionAck = false
            return
        }
        val hasSelection = newSelStart != newSelEnd && newSelStart >= 0 && newSelEnd >= 0
        if (hasSelection) {
            awaitingSelfEditSelectionAck = false
            cancelToggleTimer()
            cancelUndoTimer()
            toggleRejectionLogged = false
            emitPhase(VoicePhase.Idle)
            return
        }
        if (awaitingSelfEditSelectionAck) {
            awaitingSelfEditSelectionAck = false
            return
        }
        if (newSelStart == oldSelStart && newSelEnd == oldSelEnd) {
            return
        }
        cancelToggleTimer()
        cancelUndoTimer()
        toggleRejectionLogged = false
        emitPhase(VoicePhase.Idle)
    }

    /**
     * Called on `onFinishInputView`, `onWindowHidden`, or `onDestroy`.
     * Immediately stops and releases [AudioRecord], cancels active ASR/AI calls, and clears timers.
     */
    fun onInputViewFinished() {
        abortCaptureAndFlushInternal(clearComposingInEditor = true, logCancelled = true)
        cancelPolishInternal(finalizeRawInEditor = true, logOutcome = VoiceOutcome.RAW_DISABLED)
        cancelAllTimers()
        pendingPromptTarget = null
        toggleRejectionLogged = false
        awaitingSelfEditSelectionAck = false
        emitPhase(VoicePhase.Idle)
    }

    private fun handleAsrPartial(seq: Long, partial: AsrPartialResult) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq || !state.isCapturing) return

        val textChanged = partial.text.trim() != ctx.latestPartialText.trim()
        ctx.latestPartialText = partial.text
        if (textChanged) {
            ctx.lastTextChangedAtMs = clock.nowMs()
            ctx.silenceWarning = false
            if (ctx.mode == VoiceListeningMode.LATCHED) {
                scheduleLatchedSilenceTimers(ctx)
            }
        }
        when (val phase = state.phase) {
            is VoicePhase.Listening -> {
                val next = phase.copy(
                    partialText = partial.text,
                    silenceWarning = ctx.silenceWarning,
                )
                if (phase != next) {
                    emitPhase(next)
                }
            }
            is VoicePhase.CancelPending -> {
                if (phase.partialText != partial.text) {
                    emitPhase(phase.copy(partialText = partial.text))
                }
            }
            else -> return
        }

        if (ctx.target == VoiceTarget.EDITOR) {
            scheduleComposingUpdate(seq, partial.text)
        }
    }

    private fun handleRmsLevel(seq: Long, level: Float) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq) return
        val clamped = level.coerceIn(0f, 1f)
        ctx.lastRmsLevel = clamped
        val phase = state.phase as? VoicePhase.Listening ?: return
        if (abs(phase.rmsLevel - clamped) >= RMS_CHANGE_EPSILON) {
            emitPhase(phase.copy(rmsLevel = clamped))
        }
    }

    private fun handleZeroAudioDetected(seq: Long) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq) return
        ctx.zeroAudioDetected = true
        val phase = state.phase as? VoicePhase.Listening ?: return
        if (!phase.zeroAudioWarning) {
            emitPhase(phase.copy(zeroAudioWarning = true))
        }
    }

    private fun handleDurationWarning(seq: Long) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq) return
        cancelCapWarningTimer()
        ctx.nearingMaxDuration = true
        val phase = state.phase as? VoicePhase.Listening ?: return
        if (!phase.nearingMaxDuration) {
            emitPhase(phase.copy(nearingMaxDuration = true))
        }
    }

    private fun handleMaxDurationReached(seq: Long) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq) return
        if (state.phase is VoicePhase.CancelPending) {
            cancelCaptureAndShowNotice(ctx)
        } else {
            beginFlush(ctx)
        }
    }

    private fun handleLatchedSilenceWarning(seq: Long) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq || ctx.mode != VoiceListeningMode.LATCHED) return
        ctx.silenceWarning = true
        val phase = state.phase as? VoicePhase.Listening ?: return
        if (!phase.silenceWarning) {
            emitPhase(phase.copy(silenceWarning = true))
        }
    }

    private fun handleLatchedSilenceTimeout(seq: Long) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq || ctx.mode != VoiceListeningMode.LATCHED) return
        beginFlush(ctx, skipPolish = false)
    }

    private fun handleCaptureError(seq: Long, error: AudioCaptureException) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq) return
        val wasCancelPending = state.phase is VoicePhase.CancelPending
        val savedText = if (wasCancelPending) "" else ctx.latestPartialText.trim()
        val audioMs = ctx.captureSession.capturedAudioMs
        val zeroAudio = ctx.zeroAudioDetected || ctx.captureSession.zeroAudioDetected
        activeCapture = null
        sessionSeq++
        cancelCaptureTimers()
        pendingFlushSkipPolish = false
        pendingPostFlushActions.clear()
        runCatching { ctx.captureSession.stopAndRelease() }
        runCatching { ctx.asrSession.cancel() }
        cancelComposingThrottle()

        if (savedText.isNotEmpty()) {
            preserveRecognizedTextOnFailure(
                target = ctx.target,
                rawText = savedText,
                label = NOTICE_CAPTURE_ERROR_SAVED_RAW,
                audioMs = audioMs,
                zeroAudio = zeroAudio,
            )
            return
        }

        if (ctx.target == VoiceTarget.EDITOR) {
            editorBridge.clearComposingText()
        }
        voiceMetricsLogger.log(
            VoiceMetricEvent(
                target = ctx.target,
                audioMs = audioMs,
                outcome = VoiceOutcome.EMPTY,
                zeroAudioFlag = zeroAudio,
            ),
        )
        val msg = when {
            error.code == AudioCaptureErrorCode.PERMISSION_DENIED -> "麦克风权限已关闭，请检查系统设置"
            zeroAudio -> "未检测到麦克风声音，请检查系统麦克风权限"
            else -> "麦克风采集异常，请重试"
        }
        showTemporaryNotice(msg, NOTICE_TIMEOUT_MS, isError = true)
    }

    private fun handleAsrError(seq: Long) {
        val ctx = activeCapture ?: return
        if (ctx.seq != seq) return
        val wasCancelPending = state.phase is VoicePhase.CancelPending
        val savedText = if (wasCancelPending) "" else ctx.latestPartialText.trim()
        val audioMs = ctx.captureSession.capturedAudioMs
        val zeroAudio = ctx.zeroAudioDetected || ctx.captureSession.zeroAudioDetected
        activeCapture = null
        sessionSeq++
        cancelCaptureTimers()
        pendingFlushSkipPolish = false
        pendingPostFlushActions.clear()
        runCatching { ctx.captureSession.stopAndRelease() }
        runCatching { ctx.asrSession.cancel() }
        cancelComposingThrottle()

        if (savedText.isNotEmpty()) {
            preserveRecognizedTextOnFailure(
                target = ctx.target,
                rawText = savedText,
                label = NOTICE_ASR_ERROR_SAVED_RAW,
                audioMs = audioMs,
                zeroAudio = zeroAudio,
            )
            return
        }

        if (ctx.target == VoiceTarget.EDITOR) {
            editorBridge.clearComposingText()
        }
        voiceMetricsLogger.log(
            VoiceMetricEvent(
                target = ctx.target,
                audioMs = audioMs,
                outcome = VoiceOutcome.EMPTY,
                zeroAudioFlag = zeroAudio,
            ),
        )
        showTemporaryNotice("语音识别失败，请重试", NOTICE_TIMEOUT_MS, isError = true)
    }

    private fun preserveRecognizedTextOnFailure(
        target: VoiceTarget,
        rawText: String,
        label: String,
        audioMs: Long,
        zeroAudio: Boolean,
    ) {
        if (target == VoiceTarget.ASK_PANEL) {
            logVoiceMetric(
                target = VoiceTarget.ASK_PANEL,
                asr = null,
                audioMs = audioMs,
                rawChars = rawText.length,
                polishMs = null,
                outcome = VoiceOutcome.FALLBACK_ERROR,
                zeroAudioFlag = zeroAudio,
            )
            emitPhase(VoicePhase.Idle)
            onAskPanelTranscriptReady(rawText)
            return
        }
        commitRawWithUndo(
            rawText = rawText,
            label = label,
            asr = null,
            audioMs = audioMs,
            polishMs = null,
            outcome = VoiceOutcome.FALLBACK_ERROR,
            zeroAudioFlag = zeroAudio,
        )
    }

    private fun cancelCaptureAndShowNotice(ctx: ActiveCaptureContext) {
        val audioMs = ctx.captureSession.capturedAudioMs
        val zeroAudio = ctx.zeroAudioDetected || ctx.captureSession.zeroAudioDetected
        activeCapture = null
        sessionSeq++
        cancelCaptureTimers()
        pendingFlushSkipPolish = false
        pendingPostFlushActions.clear()
        runCatching { ctx.captureSession.stopAndRelease() }
        runCatching { ctx.asrSession.cancel() }
        cancelComposingThrottle()
        if (ctx.target == VoiceTarget.EDITOR) {
            editorBridge.clearComposingText()
        }
        voiceMetricsLogger.log(
            VoiceMetricEvent(
                target = ctx.target,
                audioMs = audioMs,
                outcome = VoiceOutcome.CANCELLED,
                zeroAudioFlag = zeroAudio,
            ),
        )
        showTemporaryNotice("已取消", CANCEL_NOTICE_TIMEOUT_MS)
    }

    private fun beginFlush(ctx: ActiveCaptureContext, skipPolish: Boolean = false) {
        activeCapture = null
        cancelCaptureTimers()
        pendingFlushSkipPolish = skipPolish
        // Close and release AudioRecord immediately before running tail flush.
        runCatching { ctx.captureSession.stopAndRelease() }
        cancelComposingThrottle()

        val seq = ctx.seq
        val captureAudioMs = ctx.captureSession.capturedAudioMs
        val zeroAudio = ctx.zeroAudioDetected || ctx.captureSession.zeroAudioDetected
        val fallbackPartialText = ctx.latestPartialText.trim()

        emitPhase(VoicePhase.Flushing(target = ctx.target, partialText = ctx.latestPartialText))

        flushExecutor.execute {
            val result = runCatching { ctx.asrSession.finishAndFlush() }
            scheduler.postMain {
                if (seq != sessionSeq || state.phase !is VoicePhase.Flushing) return@postMain
                val postActions = if (skipPolish) pendingPostFlushActions.toList() else emptyList()
                pendingFlushSkipPolish = false
                pendingPostFlushActions.clear()
                onFlushCompleted(
                    seq = seq,
                    target = ctx.target,
                    finalResult = result,
                    fallbackPartialText = fallbackPartialText,
                    captureAudioMs = captureAudioMs,
                    zeroAudioFlag = zeroAudio,
                    skipPolish = skipPolish,
                )
                for (action in postActions) {
                    action()
                }
            }
        }
    }

    private fun onFlushCompleted(
        seq: Long,
        target: VoiceTarget,
        finalResult: Result<AsrFinalResult>,
        fallbackPartialText: String,
        captureAudioMs: Long,
        zeroAudioFlag: Boolean,
        skipPolish: Boolean = false,
    ) {
        if (finalResult.isFailure) {
            if (fallbackPartialText.isNotEmpty()) {
                if (target == VoiceTarget.EDITOR && skipPolish) {
                    awaitingSelfEditSelectionAck = true
                    editorBridge.commitText(fallbackPartialText)
                    onTextFinalized(fallbackPartialText, false)
                    logVoiceMetric(
                        target = VoiceTarget.EDITOR,
                        asr = null,
                        audioMs = captureAudioMs,
                        rawChars = fallbackPartialText.length,
                        polishMs = null,
                        outcome = VoiceOutcome.FALLBACK_ERROR,
                        zeroAudioFlag = zeroAudioFlag,
                    )
                    emitPhase(VoicePhase.Idle)
                } else {
                    preserveRecognizedTextOnFailure(
                        target = target,
                        rawText = fallbackPartialText,
                        label = NOTICE_ASR_ERROR_SAVED_RAW,
                        audioMs = captureAudioMs,
                        zeroAudio = zeroAudioFlag,
                    )
                }
                return
            }
            if (target == VoiceTarget.EDITOR) {
                editorBridge.clearComposingText()
            }
            logVoiceMetric(
                target = target,
                asr = null,
                audioMs = captureAudioMs,
                rawChars = 0,
                polishMs = null,
                outcome = VoiceOutcome.EMPTY,
                zeroAudioFlag = zeroAudioFlag,
            )
            if (skipPolish) {
                emitPhase(VoicePhase.Idle)
            } else {
                showTemporaryNotice("语音识别失败，请重试", NOTICE_TIMEOUT_MS, isError = true)
            }
            return
        }

        val asr = finalResult.getOrNull()
        val rawText = asr?.text?.trim().orEmpty().ifEmpty { fallbackPartialText }
        val audioMs = maxOf(asr?.audioMs ?: 0L, captureAudioMs)

        if (rawText.isEmpty()) {
            if (target == VoiceTarget.EDITOR) {
                editorBridge.clearComposingText()
            }
            logVoiceMetric(
                target = target,
                asr = asr,
                audioMs = audioMs,
                rawChars = 0,
                polishMs = null,
                outcome = VoiceOutcome.EMPTY,
                zeroAudioFlag = zeroAudioFlag,
            )
            if (skipPolish) {
                emitPhase(VoicePhase.Idle)
            } else if (zeroAudioFlag) {
                showTemporaryNotice("未检测到麦克风声音，请检查系统麦克风权限", NOTICE_TIMEOUT_MS, isError = true)
            } else {
                showTemporaryNotice("没听清", NOTICE_TIMEOUT_MS)
            }
            return
        }

        // Ask Silan voice instruction skips cloud polish and goes straight to draft generation (Section 5.6).
        if (target == VoiceTarget.ASK_PANEL) {
            logVoiceMetric(
                target = target,
                asr = asr,
                audioMs = audioMs,
                rawChars = rawText.length,
                polishMs = null,
                outcome = VoiceOutcome.RAW_DISABLED,
                zeroAudioFlag = zeroAudioFlag,
            )
            emitPhase(VoicePhase.Idle)
            onAskPanelTranscriptReady(rawText)
            return
        }

        refreshConfigFlags()
        if (skipPolish) {
            val outcome = when {
                isIncognitoEditor || !editorPolishAllowed -> VoiceOutcome.RAW_INCOGNITO
                !aiConfigured -> VoiceOutcome.RAW_NO_AI
                else -> VoiceOutcome.RAW_DISABLED
            }
            awaitingSelfEditSelectionAck = true
            editorBridge.commitText(rawText)
            onTextFinalized(rawText, false)
            logVoiceMetric(
                target = VoiceTarget.EDITOR,
                asr = asr,
                audioMs = audioMs,
                rawChars = rawText.length,
                polishMs = null,
                outcome = outcome,
                zeroAudioFlag = zeroAudioFlag,
            )
            emitPhase(VoicePhase.Idle)
            return
        }
        val directRawOutcome: VoiceOutcome? = when {
            isIncognitoEditor || !editorPolishAllowed -> VoiceOutcome.RAW_INCOGNITO
            !aiConfigured -> VoiceOutcome.RAW_NO_AI
            !autoPolishEnabled -> VoiceOutcome.RAW_DISABLED
            else -> null
        }

        if (directRawOutcome != null) {
            commitRawWithUndo(
                rawText = rawText,
                label = VoicePhase.DEFAULT_RAW_COMMITTED_LABEL,
                asr = asr,
                audioMs = audioMs,
                polishMs = null,
                outcome = directRawOutcome,
                zeroAudioFlag = zeroAudioFlag,
            )
            return
        }

        if (rawText.length > EditorSensitivity.VOICE_POLISH_MAX_TRANSCRIPT_CHARS) {
            commitRawWithUndo(
                rawText = rawText,
                label = NOTICE_OVER_LIMIT_SAVED_RAW,
                asr = asr,
                audioMs = audioMs,
                polishMs = null,
                outcome = VoiceOutcome.FALLBACK_GUARD,
                zeroAudioFlag = zeroAudioFlag,
            )
            return
        }

        val backend = backendProvider()
        if (backend == null) {
            commitRawWithUndo(
                rawText = rawText,
                label = VoicePhase.DEFAULT_RAW_COMMITTED_LABEL,
                asr = asr,
                audioMs = audioMs,
                polishMs = null,
                outcome = VoiceOutcome.RAW_NO_AI,
                zeroAudioFlag = zeroAudioFlag,
            )
            return
        }

        startVoicePolish(
            seq = seq,
            rawText = rawText,
            asr = asr,
            audioMs = audioMs,
            zeroAudioFlag = zeroAudioFlag,
            backend = backend,
        )
    }

    private fun startVoicePolish(
        seq: Long,
        rawText: String,
        asr: AsrFinalResult?,
        audioMs: Long,
        zeroAudioFlag: Boolean,
        backend: AiBackend,
    ) {
        // Keep final raw transcript visible as composing text while polishing (Section 5.4).
        editorBridge.setComposingText(rawText)
        lastComposingSentText = rawText
        emitPhase(VoicePhase.Polishing(rawText = rawText))

        val rawBefore = editorBridge.getTextBeforeCursor(EditorSensitivity.REWRITE_BEFORE_MAX_CHARS)
        val contextBefore = if (rawBefore.endsWith(rawText)) {
            rawBefore.dropLast(rawText.length)
        } else {
            rawBefore
        }
        val contextAfter = editorBridge.getTextAfterCursor(EditorSensitivity.REWRITE_AFTER_MAX_CHARS)
        val scene = EditorSensitivity.resolveAppScene(currentSignal?.packageName)
        val request = AiTaskRequest.VoicePolish(
            context = AiEditorContext(
                scene = scene,
                textBeforeCursor = contextBefore,
                textAfterCursor = contextAfter,
                localPackageHint = null,
                appName = appNameProvider(),
            ),
            clientRequestId = "vp-$seq",
            rawTranscript = rawText,
        )

        val polishStartMs = clock.nowMs()
        val polishContext = ActivePolishContext(
            seq = seq,
            rawText = rawText,
            asrResult = asr,
            audioMs = audioMs,
            zeroAudioFlag = zeroAudioFlag,
            startedAtMs = polishStartMs,
            callHandle = null,
        )
        activePolish = polishContext

        val streamBuffer = StringBuilder()
        val returnedHandle = try {
            backend.stream(
                request = request,
                listener = object : AiStreamListener {
                    override fun onDelta(textChunk: String) {
                        if (textChunk.isNotEmpty()) {
                            streamBuffer.append(textChunk)
                        }
                    }

                    override fun onComplete(result: AiCompletedResult) {
                        scheduler.postMain {
                            if (seq != sessionSeq) return@postMain
                            val currentPolish = activePolish
                            if (currentPolish == null || currentPolish.seq != seq) return@postMain
                            activePolish = null

                            val polishMs = (clock.nowMs() - polishStartMs).coerceAtLeast(0L)
                            val modelOutput = result.fullText.ifEmpty { streamBuffer.toString() }
                            val sanitized = AiOutputSanitizer.sanitizeVoicePolish(modelOutput, rawText)
                            if (sanitized == null) {
                                commitRawWithUndo(
                                    rawText = rawText,
                                    label = NOTICE_POLISH_FAILED_SAVED_RAW,
                                    asr = asr,
                                    audioMs = audioMs,
                                    polishMs = polishMs,
                                    outcome = VoiceOutcome.FALLBACK_GUARD,
                                    zeroAudioFlag = zeroAudioFlag,
                                )
                                return@postMain
                            }

                            if (sanitized == rawText) {
                                commitRawWithUndo(
                                    rawText = rawText,
                                    label = VoicePhase.DEFAULT_RAW_COMMITTED_LABEL,
                                    asr = asr,
                                    audioMs = audioMs,
                                    polishMs = polishMs,
                                    outcome = VoiceOutcome.POLISHED,
                                    zeroAudioFlag = zeroAudioFlag,
                                )
                                return@postMain
                            }

                            awaitingSelfEditSelectionAck = true
                            editorBridge.commitText(sanitized)
                            onTextFinalized(sanitized, true)
                            logVoiceMetric(
                                target = VoiceTarget.EDITOR,
                                asr = asr,
                                audioMs = audioMs,
                                rawChars = rawText.length,
                                polishMs = polishMs,
                                outcome = VoiceOutcome.POLISHED,
                                zeroAudioFlag = zeroAudioFlag,
                            )
                            activateTidiedToggle(rawText = rawText, polishedText = sanitized)
                        }
                    }

                    override fun onError(error: AiError) {
                        scheduler.postMain {
                            if (seq != sessionSeq) return@postMain
                            val currentPolish = activePolish
                            if (currentPolish == null || currentPolish.seq != seq) return@postMain
                            activePolish = null

                            // Controller-initiated cancels always invalidate sessionSeq first,
                            // so any error (including an unexpected Cancelled) reaching here must
                            // commit raw text instead of leaving the strip stuck in Polishing.
                            val polishMs = (clock.nowMs() - polishStartMs).coerceAtLeast(0L)
                            val (outcome, label) = if (error is AiError.Timeout) {
                                VoiceOutcome.FALLBACK_TIMEOUT to NOTICE_POLISH_TIMEOUT_SAVED_RAW
                            } else {
                                VoiceOutcome.FALLBACK_ERROR to NOTICE_POLISH_FAILED_SAVED_RAW
                            }
                            commitRawWithUndo(
                                rawText = rawText,
                                label = label,
                                asr = asr,
                                audioMs = audioMs,
                                polishMs = polishMs,
                                outcome = outcome,
                                zeroAudioFlag = zeroAudioFlag,
                            )
                        }
                    }
                },
            )
        } catch (_: Throwable) {
            if (activePolish === polishContext) {
                activePolish = null
                val polishMs = (clock.nowMs() - polishStartMs).coerceAtLeast(0L)
                commitRawWithUndo(
                    rawText = rawText,
                    label = NOTICE_POLISH_FAILED_SAVED_RAW,
                    asr = asr,
                    audioMs = audioMs,
                    polishMs = polishMs,
                    outcome = VoiceOutcome.FALLBACK_ERROR,
                    zeroAudioFlag = zeroAudioFlag,
                )
            }
            return
        }

        if (activePolish === polishContext) {
            polishContext.callHandle = returnedHandle
        } else if (seq != sessionSeq) {
            runCatching { returnedHandle.cancel() }
        }
    }

    private fun commitRawWithUndo(
        rawText: String,
        label: String,
        asr: AsrFinalResult?,
        audioMs: Long,
        polishMs: Long?,
        outcome: VoiceOutcome,
        zeroAudioFlag: Boolean,
    ) {
        awaitingSelfEditSelectionAck = true
        editorBridge.commitText(rawText)
        onTextFinalized(rawText, false)
        logVoiceMetric(
            target = VoiceTarget.EDITOR,
            asr = asr,
            audioMs = audioMs,
            rawChars = rawText.length,
            polishMs = polishMs,
            outcome = outcome,
            zeroAudioFlag = zeroAudioFlag,
        )
        activateRawUndo(rawText = rawText, label = label)
    }

    private fun activateTidiedToggle(rawText: String, polishedText: String) {
        cancelAllTimers()
        toggleRejectionLogged = false
        val phase = VoicePhase.TidiedToggle(
            rawText = rawText,
            polishedText = polishedText,
            showingPolished = true,
        )
        emitPhase(phase)
        toggleTimerToken = scheduler.postDelayed(TOGGLE_TIMEOUT_MS) {
            toggleTimerToken = null
            if (state.phase is VoicePhase.TidiedToggle) {
                toggleRejectionLogged = false
                emitPhase(VoicePhase.Idle)
            }
        }
    }

    private fun activateRawUndo(rawText: String, label: String) {
        cancelAllTimers()
        emitPhase(VoicePhase.RawCommittedUndo(rawText = rawText, label = label))
        undoTimerToken = scheduler.postDelayed(RAW_UNDO_TIMEOUT_MS) {
            undoTimerToken = null
            if (state.phase is VoicePhase.RawCommittedUndo) {
                emitPhase(VoicePhase.Idle)
            }
        }
    }

    private fun showTemporaryNotice(
        message: String,
        durationMs: Long,
        isError: Boolean = false,
    ) {
        cancelNoticeTimer()
        emitPhase(VoicePhase.Notice(message = message, isError = isError))
        noticeTimerToken = scheduler.postDelayed(durationMs) {
            noticeTimerToken = null
            if (state.phase is VoicePhase.Notice) {
                emitPhase(VoicePhase.Idle)
            }
        }
    }

    private fun scheduleComposingUpdate(seq: Long, text: String) {
        if (text == lastComposingSentText && pendingComposingText == null) return

        val now = clock.nowMs()
        val elapsed = if (lastComposingSentAtMs == Long.MIN_VALUE) {
            COMPOSING_THROTTLE_MS
        } else {
            now - lastComposingSentAtMs
        }

        if (elapsed >= COMPOSING_THROTTLE_MS) {
            cancelComposingThrottle()
            if (text != lastComposingSentText) {
                editorBridge.setComposingText(text)
                lastComposingSentText = text
                lastComposingSentAtMs = now
            }
            return
        }

        pendingComposingText = text
        if (composingThrottleToken == null) {
            val delay = (COMPOSING_THROTTLE_MS - elapsed).coerceAtLeast(1L)
            composingThrottleToken = scheduler.postDelayed(delay) {
                composingThrottleToken = null
                val pending = pendingComposingText
                pendingComposingText = null
                val ctx = activeCapture
                if (pending != null && ctx != null && ctx.seq == seq && state.isCapturing) {
                    if (pending != lastComposingSentText) {
                        editorBridge.setComposingText(pending)
                        lastComposingSentText = pending
                        lastComposingSentAtMs = clock.nowMs()
                    }
                }
            }
        }
    }

    private fun abortCaptureAndFlushInternal(
        clearComposingInEditor: Boolean,
        logCancelled: Boolean,
    ) {
        cancelCaptureTimers()
        pendingFlushSkipPolish = false
        pendingPostFlushActions.clear()
        val ctx = activeCapture
        if (ctx != null) {
            val audioMs = ctx.captureSession.capturedAudioMs
            val zeroAudio = ctx.zeroAudioDetected || ctx.captureSession.zeroAudioDetected
            activeCapture = null
            sessionSeq++
            runCatching { ctx.captureSession.stopAndRelease() }
            runCatching { ctx.asrSession.cancel() }
            cancelComposingThrottle()
            if (clearComposingInEditor && ctx.target == VoiceTarget.EDITOR) {
                editorBridge.clearComposingText()
            }
            if (logCancelled) {
                voiceMetricsLogger.log(
                    VoiceMetricEvent(
                        target = ctx.target,
                        audioMs = audioMs,
                        outcome = VoiceOutcome.CANCELLED,
                        zeroAudioFlag = zeroAudio,
                    ),
                )
            }
        } else if (state.phase is VoicePhase.Flushing) {
            val flushing = state.phase as VoicePhase.Flushing
            sessionSeq++
            cancelComposingThrottle()
            if (clearComposingInEditor && flushing.target == VoiceTarget.EDITOR) {
                editorBridge.clearComposingText()
            }
        }
    }

    private fun cancelPolishInternal(
        finalizeRawInEditor: Boolean,
        logOutcome: VoiceOutcome?,
    ) {
        val ctx = activePolish ?: return
        activePolish = null
        sessionSeq++
        runCatching { ctx.callHandle?.cancel() }
        if (finalizeRawInEditor) {
            awaitingSelfEditSelectionAck = true
            editorBridge.finishComposingText()
        }
        if (logOutcome != null) {
            val polishMs = (clock.nowMs() - ctx.startedAtMs).coerceAtLeast(0L)
            logVoiceMetric(
                target = VoiceTarget.EDITOR,
                asr = ctx.asrResult,
                audioMs = ctx.audioMs,
                rawChars = ctx.rawText.length,
                polishMs = polishMs,
                outcome = logOutcome,
                zeroAudioFlag = ctx.zeroAudioFlag,
            )
        }
    }

    private fun logVoiceMetric(
        target: VoiceTarget,
        asr: AsrFinalResult?,
        audioMs: Long,
        rawChars: Int,
        polishMs: Long?,
        outcome: VoiceOutcome,
        zeroAudioFlag: Boolean,
    ) {
        voiceMetricsLogger.log(
            VoiceMetricEvent(
                target = target,
                audioMs = audioMs,
                modelLoadMs = asr?.modelLoadMs ?: 0L,
                firstCharMs = asr?.firstCharMs,
                flushMs = asr?.flushMs ?: 0L,
                asrCpuMs = asr?.asrCpuMs ?: 0L,
                rawChars = rawChars,
                polishMs = polishMs,
                outcome = outcome,
                zeroAudioFlag = zeroAudioFlag,
                isRemoteSilan = isRemoteAsrActiveProvider(),
            ),
        )
    }

    private fun refreshConfigFlags() {
        aiConfigured = aiConfiguredProvider()
        autoPolishEnabled = autoPolishEnabledProvider()
    }

    private fun computeWillPolish(): Boolean =
        !voiceBlocked && editorPolishAllowed && aiConfigured && autoPolishEnabled

    private fun canDisplayDownloadPhase(): Boolean = when (state.phase) {
        is VoicePhase.Idle,
        is VoicePhase.ModelDownloadConfirm,
        is VoicePhase.ModelDownloading,
        is VoicePhase.Notice,
        -> true
        else -> false
    }

    private fun downloadPhaseIfRunning(dl: VoiceDownloadState): VoicePhase.ModelDownloading? = when (dl) {
        is VoiceDownloadState.Downloading -> {
            wasDownloadingModel = true
            VoicePhase.ModelDownloading(
                downloadedBytes = dl.downloadedBytes,
                totalBytes = dl.totalBytes,
                progressPercent = dl.progressPercent,
                verifying = false,
            )
        }
        is VoiceDownloadState.Verifying -> {
            wasDownloadingModel = true
            VoicePhase.ModelDownloading(
                downloadedBytes = dl.totalBytes,
                totalBytes = dl.totalBytes,
                progressPercent = 100,
                verifying = true,
            )
        }
        else -> null
    }

    private fun resetComposingThrottle() {
        cancelComposingThrottle()
        lastComposingSentText = ""
        lastComposingSentAtMs = Long.MIN_VALUE
    }

    private fun cancelComposingThrottle() {
        composingThrottleToken?.let(scheduler::cancel)
        composingThrottleToken = null
        pendingComposingText = null
    }

    private fun scheduleHoldConfirmation(seq: Long) {
        cancelHoldConfirmTimer()
        holdConfirmTimerToken = scheduler.postDelayed(VoiceMicGesture.TAP_MAX_DURATION_MS) {
            holdConfirmTimerToken = null
            val ctx = activeCapture ?: return@postDelayed
            if (ctx.seq != seq || ctx.mode != VoiceListeningMode.PRESSING) return@postDelayed
            ctx.mode = VoiceListeningMode.HOLDING
            val current = state.phase as? VoicePhase.Listening ?: return@postDelayed
            if (current.mode == VoiceListeningMode.PRESSING) {
                emitPhase(current.copy(mode = VoiceListeningMode.HOLDING))
            }
        }
    }

    private fun cancelHoldConfirmTimer() {
        holdConfirmTimerToken?.let(scheduler::cancel)
        holdConfirmTimerToken = null
    }

    private fun scheduleCaptureCapTimers(seq: Long) {
        cancelCaptureCapTimers()
        val warningAtMs = VoiceDictationTiming.capWarningAtMs()
        if (warningAtMs > 0L) {
            capWarningTimerToken = scheduler.postDelayed(warningAtMs) {
                capWarningTimerToken = null
                handleDurationWarning(seq)
            }
        }
        capFinishTimerToken = scheduler.postDelayed(VoiceDictationTiming.MAX_CAPTURE_DURATION_MS) {
            capFinishTimerToken = null
            handleMaxDurationReached(seq)
        }
    }

    private fun cancelCapWarningTimer() {
        capWarningTimerToken?.let(scheduler::cancel)
        capWarningTimerToken = null
    }

    private fun cancelCaptureCapTimers() {
        cancelCapWarningTimer()
        capFinishTimerToken?.let(scheduler::cancel)
        capFinishTimerToken = null
    }

    private fun scheduleLatchedSilenceTimers(ctx: ActiveCaptureContext) {
        cancelSilenceTimers()
        if (ctx.mode != VoiceListeningMode.LATCHED) return
        val seq = ctx.seq
        val nowMs = clock.nowMs()
        when (
            VoiceDictationTiming.resolveSilenceState(
                mode = ctx.mode,
                nowMs = nowMs,
                lastActivityAtMs = ctx.lastTextChangedAtMs,
            )
        ) {
            VoiceSilenceState.AUTO_FINISH -> {
                handleLatchedSilenceTimeout(seq)
                return
            }
            VoiceSilenceState.WARNING -> {
                handleLatchedSilenceWarning(seq)
            }
            VoiceSilenceState.ACTIVE -> {
                val warnDelay = VoiceDictationTiming.delayUntilSilenceWarningMs(
                    mode = ctx.mode,
                    nowMs = nowMs,
                    lastActivityAtMs = ctx.lastTextChangedAtMs,
                )
                if (warnDelay != null) {
                    silenceWarningTimerToken = scheduler.postDelayed(warnDelay) {
                        silenceWarningTimerToken = null
                        handleLatchedSilenceWarning(seq)
                    }
                }
            }
        }
        val finishDelay = VoiceDictationTiming.delayUntilSilenceFinishMs(
            mode = ctx.mode,
            nowMs = nowMs,
            lastActivityAtMs = ctx.lastTextChangedAtMs,
        )
        if (finishDelay != null) {
            silenceFinishTimerToken = scheduler.postDelayed(finishDelay) {
                silenceFinishTimerToken = null
                handleLatchedSilenceTimeout(seq)
            }
        }
    }

    private fun cancelSilenceTimers() {
        silenceWarningTimerToken?.let(scheduler::cancel)
        silenceWarningTimerToken = null
        silenceFinishTimerToken?.let(scheduler::cancel)
        silenceFinishTimerToken = null
    }

    private fun cancelCaptureTimers() {
        cancelHoldConfirmTimer()
        cancelCaptureCapTimers()
        cancelSilenceTimers()
    }

    private fun cancelToggleTimer() {
        toggleTimerToken?.let(scheduler::cancel)
        toggleTimerToken = null
    }

    private fun cancelUndoTimer() {
        undoTimerToken?.let(scheduler::cancel)
        undoTimerToken = null
    }

    private fun cancelNoticeTimer() {
        noticeTimerToken?.let(scheduler::cancel)
        noticeTimerToken = null
    }

    private fun cancelAllTimers() {
        cancelCaptureTimers()
        cancelComposingThrottle()
        cancelToggleTimer()
        cancelUndoTimer()
        cancelNoticeTimer()
    }

    private fun emitPhase(phase: VoicePhase) {
        val next = VoiceUiState(
            micVisible = !voiceBlocked,
            willPolish = computeWillPolish(),
            phase = phase,
        )
        if (state == next) return
        state = next
        onStateChanged(next)
    }

    companion object {
        const val CANCEL_SLIDE_UP_THRESHOLD_DP = 48f
        const val CANCEL_SLIDE_BACK_THRESHOLD_DP = 42f
        const val COMPOSING_THROTTLE_MS = 80L
        const val TOGGLE_TIMEOUT_MS = 15_000L
        const val RAW_UNDO_TIMEOUT_MS = 5_000L
        const val NOTICE_TIMEOUT_MS = 2_000L
        const val CANCEL_NOTICE_TIMEOUT_MS = 1_000L
        const val NOTICE_POLISH_FAILED_SAVED_RAW = "整理失败，已保留原话"
        const val NOTICE_POLISH_TIMEOUT_SAVED_RAW = "整理超时，已保留原话"
        const val NOTICE_OVER_LIMIT_SAVED_RAW = "文本较长，已保留原话"
        const val NOTICE_CAPTURE_ERROR_SAVED_RAW = "录音中断，已保留原话"
        const val NOTICE_ASR_ERROR_SAVED_RAW = "识别中断，已保留原话"
        private const val RMS_CHANGE_EPSILON = 0.01f

        private val DEFAULT_FLUSH_EXECUTOR: Executor by lazy {
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "silan-voice-flush").apply { isDaemon = true }
            }
        }
    }
}
