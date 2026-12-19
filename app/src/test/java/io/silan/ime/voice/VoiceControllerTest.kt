package io.silan.ime.voice

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.silan.ime.ai.AiBackend
import io.silan.ime.ai.AiCallHandle
import io.silan.ime.ai.AiCapabilities
import io.silan.ime.ai.AiCompletedResult
import io.silan.ime.ai.AiError
import io.silan.ime.ai.AiHealthStatus
import io.silan.ime.ai.AiMetricsLogger
import io.silan.ime.ai.AiStreamListener
import io.silan.ime.ai.AiTaskRequest
import io.silan.ime.ai.AppScene
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.ai.EditorSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.PriorityQueue
import java.util.concurrent.Executor

class VoiceControllerTest {

    @Test
    fun fullLoopStreamsThrottledComposingPolishesCommitsTogglesAndExpiresAt15s() {
        val env = TestEnv()
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        assertTrue(env.controller.state.micVisible)
        assertTrue(env.controller.state.willPolish)
        assertEquals(VoicePhase.Idle, env.controller.state.phase)

        // Start hold-to-talk.
        assertTrue(env.controller.onMicPressDown())
        assertEquals(1, env.voiceStartingCount)
        assertTrue(env.controller.state.isCapturing)
        assertTrue(env.controller.state.blocksKeyboardTouch)
        val listening = env.controller.state.phase as VoicePhase.Listening
        assertTrue(listening.willPolish)

        // First partial writes composing immediately at t=0.
        env.asr.lastSession!!.emitPartial("嗯")
        assertEquals(listOf("嗯"), env.editor.composingCalls)

        // Rapid partials within 80ms are coalesced into a single scheduled update.
        env.clock.advanceBy(20L)
        env.asr.lastSession!!.emitPartial("嗯那个")
        env.clock.advanceBy(20L)
        env.asr.lastSession!!.emitPartial("嗯那个周四")
        assertEquals(listOf("嗯"), env.editor.composingCalls)

        // At t=80ms, coalesced latest partial flushes once.
        env.clock.advanceBy(40L)
        assertEquals(listOf("嗯", "嗯那个周四"), env.editor.composingCalls)

        // Identical duplicate partial after 80ms is deduplicated (no extra IPC).
        env.clock.advanceBy(100L)
        env.asr.lastSession!!.emitPartial("嗯那个周四")
        assertEquals(2, env.editor.composingCalls.size)

        // Hold past tap threshold (total 380ms) before releasing -> hold-to-talk finishes.
        env.clock.advanceBy(200L)
        assertEquals(VoiceListeningMode.HOLDING, (env.controller.state.phase as VoicePhase.Listening).mode)

        // Release finger -> AudioRecord stops immediately, enters Flushing -> Polishing.
        env.asr.nextFinalResult = AsrFinalResult(
            text = "嗯那个周四下午四点吧不对四点半以后都行",
            audioMs = 3_200L,
            modelLoadMs = 0L,
            firstCharMs = 420L,
            flushMs = 95L,
            asrCpuMs = 410L,
        )
        env.controller.onMicRelease()
        assertFalse(env.capture.lastSession!!.isActive)
        assertTrue(env.capture.lastSession!!.stopped)
        assertEquals(VoicePhase.Polishing("嗯那个周四下午四点吧不对四点半以后都行"), env.controller.state.phase)
        assertEquals(1, env.backend.calls.size)
        val polishReq = env.backend.calls.single().request as AiTaskRequest.VoicePolish
        assertEquals(AppScene.CHAT, polishReq.context.scene)
        assertEquals("嗯那个周四下午四点吧不对四点半以后都行", polishReq.rawTranscript)

        // Polish arrives -> atomically commits polished text & enters TidiedToggle.
        env.clock.advanceBy(650L)
        env.backend.calls.single().complete("周四下午四点半以后都行。")
        assertEquals("周四下午四点半以后都行。", env.editor.committedText)
        assertEquals("", env.editor.composingText)
        val toggle = env.controller.state.phase as VoicePhase.TidiedToggle
        assertTrue(toggle.showingPolished)
        assertEquals("周四下午四点半以后都行。", toggle.polishedText)
        assertEquals("嗯那个周四下午四点吧不对四点半以后都行", toggle.rawText)

        // Async selection echo from our own commitText must NOT dismiss TidiedToggle.
        env.controller.onSelectionChanged(0, 0, env.editor.committedText.length, env.editor.committedText.length)
        assertTrue(env.controller.state.phase is VoicePhase.TidiedToggle)

        // Unlimited toggling within 15s: polished -> raw -> polished -> raw.
        env.clock.advanceBy(2_000L)
        assertTrue(env.controller.togglePolishedAndRaw())
        assertEquals("嗯那个周四下午四点吧不对四点半以后都行", env.editor.committedText)
        assertFalse((env.controller.state.phase as VoicePhase.TidiedToggle).showingPolished)
        // Switching to raw logs accepted=false in AiMetricsLogger once.
        assertTrue(env.aiLogs.any { it.contains("task=voice_polish") && it.contains("accepted=false") })

        env.clock.advanceBy(2_000L)
        assertTrue(env.controller.togglePolishedAndRaw())
        assertEquals("周四下午四点半以后都行。", env.editor.committedText)
        assertTrue((env.controller.state.phase as VoicePhase.TidiedToggle).showingPolished)

        env.clock.advanceBy(2_000L)
        assertTrue(env.controller.togglePolishedAndRaw())
        assertEquals("嗯那个周四下午四点吧不对四点半以后都行", env.editor.committedText)
        assertEquals(1, env.aiLogs.count { it.contains("accepted=false") })

        // At 14,999ms total since entering TidiedToggle: still active.
        env.clock.advanceBy(8_999L)
        assertTrue(env.controller.state.phase is VoicePhase.TidiedToggle)

        // At 15,000ms: expires cleanly to Idle.
        env.clock.advanceBy(1L)
        assertEquals(VoicePhase.Idle, env.controller.state.phase)

        // Privacy check: neither voice logs, AI logs, nor state.toString() ever contain transcript text.
        assertTrue(env.voiceLogs.single().contains("outcome=polished"))
        assertTrue(env.voiceLogs.single().contains("polishMs=650"))
        assertFalse(env.voiceLogs.single().contains("四点半"))
        assertFalse(env.aiLogs.single().contains("四点半"))
        assertFalse(toggle.toString().contains("四点半"))
    }

    @Test
    fun togglePrefixMismatchSafelyInvalidatesWithoutCorruptingEditor() {
        val env = TestEnv()
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        env.dictateAndCompletePolish(raw = "那个明天见", polished = "明天见。")
        assertEquals("明天见。", env.editor.committedText)

        // Simulate user manually modifying the field before tapping [看原话].
        env.editor.committedText = "明天见。补充文字"
        assertFalse(env.controller.togglePolishedAndRaw())
        assertEquals("明天见。补充文字", env.editor.committedText)
        assertEquals(VoicePhase.Idle, env.controller.state.phase)
    }

    @Test
    fun noAiDisabledPolishAndIncognitoCommitRawDirectlyWith5sUndoAndZeroAiCalls() {
        // Case 1: AI not configured
        run {
            val env = TestEnv(aiConfigured = false)
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = false, autoPolishEnabled = true)
            assertFalse(env.controller.state.willPolish)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
            env.asr.nextFinalResult = sampleFinal("没有配置 AI 也能直接上屏")
            env.controller.onMicRelease()

            assertEquals(0, env.backend.calls.size)
            assertEquals("没有配置 AI 也能直接上屏", env.editor.committedText)
            assertTrue(env.controller.state.phase is VoicePhase.RawCommittedUndo)
            assertTrue(env.voiceLogs.single().contains("outcome=raw_no_ai"))

            // Undo reverts cleanly before 5s.
            assertTrue(env.controller.undoRawCommit())
            assertEquals("", env.editor.committedText)
            assertEquals(VoicePhase.Notice("已撤销"), env.controller.state.phase)
        }

        // Case 2: Auto-polish disabled in settings
        run {
            val env = TestEnv(aiConfigured = true, autoPolishEnabled = false)
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = false)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
            env.asr.nextFinalResult = sampleFinal("关闭润色直出原话")
            env.controller.onMicRelease()

            assertEquals(0, env.backend.calls.size)
            assertEquals("关闭润色直出原话", env.editor.committedText)
            assertTrue(env.voiceLogs.single().contains("outcome=raw_disabled"))
            // Undo strip expires at 5s.
            env.clock.advanceBy(VoiceController.RAW_UNDO_TIMEOUT_MS)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
        }

        // Case 3: Incognito editor (local ASR allowed, cloud polish strictly blocked)
        run {
            val env = TestEnv(aiConfigured = true, autoPolishEnabled = true)
            val incognitoSignal = EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = EditorInfo.IME_ACTION_SEND or EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING,
                packageName = "org.telegram.messenger",
            )
            env.controller.onEditorChanged(incognitoSignal, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.state.micVisible)
            assertFalse(env.controller.state.willPolish)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
            env.asr.nextFinalResult = sampleFinal("无痕模式本地识别")
            env.controller.onMicRelease()

            assertEquals(0, env.backend.calls.size)
            assertEquals("无痕模式本地识别", env.editor.committedText)
            assertTrue(env.voiceLogs.single().contains("outcome=raw_incognito"))
        }
    }

    @Test
    fun passwordSensitiveFieldsAndHiddenInputViewHardBlockVoice() {
        val env = TestEnv()
        val blockedSignals = listOf(
            null,
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.onepassword.android"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = "请输入短信验证码"),
        )
        for (signal in blockedSignals) {
            env.controller.onEditorChanged(signal, aiConfigured = true, autoPolishEnabled = true)
            assertFalse("Mic must be hidden for $signal", env.controller.state.micVisible)
            assertFalse("Voice must not start for $signal", env.controller.onMicPressDown())
            assertEquals(0, env.capture.startCount)
            assertEquals(0, env.asr.startCount)
            assertEquals(0, env.backend.calls.size)
        }

        // Hidden IME window (Android 14-16 while-in-use guard) also prevents opening mic.
        env.inputViewShown = false
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        assertTrue(env.controller.state.micVisible)
        assertFalse(env.controller.onMicPressDown())
        assertEquals(0, env.capture.startCount)
    }

    @Test
    fun slideUpCancelWithHysteresisResumesWithoutLosingWordsAndClearsAtomicallyOnRelease() {
        val env = TestEnv()
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        assertTrue(env.controller.onMicPressDown())
        env.asr.lastSession!!.emitPartial("测试一半的话")
        assertEquals("测试一半的话", env.editor.composingText)

        // Below 48dp stays Listening.
        env.controller.onMicDrag(47.9f)
        assertTrue(env.controller.state.phase is VoicePhase.Listening)

        // Crossing >= 48dp enters CancelPending.
        env.controller.onMicDrag(48f)
        assertEquals(VoicePhase.CancelPending(VoiceTarget.EDITOR, "测试一半的话"), env.controller.state.phase)

        // Hysteresis band [42dp, 48dp) stays CancelPending.
        env.controller.onMicDrag(45f)
        assertTrue(env.controller.state.phase is VoicePhase.CancelPending)
        env.controller.onMicDrag(42f)
        assertTrue(env.controller.state.phase is VoicePhase.CancelPending)

        // Partial update during CancelPending is preserved when dragging back below 42dp.
        env.clock.advanceBy(100L)
        env.asr.lastSession!!.emitPartial("测试一半的话继续说")
        env.controller.onMicDrag(41.5f)
        val resumed = env.controller.state.phase as VoicePhase.Listening
        assertEquals("测试一半的话继续说", resumed.partialText)
        assertEquals("测试一半的话继续说", env.editor.composingText)

        // Slide up >= 48dp again and release -> mic released, ASR cancelled, composing cleared, 0 AI calls.
        env.controller.onMicDrag(52f)
        env.controller.onMicRelease()
        assertTrue(env.capture.lastSession!!.stopped)
        assertTrue(env.asr.lastSession!!.cancelled)
        assertFalse(env.asr.lastSession!!.flushed)
        assertEquals("", env.editor.composingText)
        assertEquals("", env.editor.committedText)
        assertEquals(0, env.backend.calls.size)
        assertEquals(VoicePhase.Notice("已取消"), env.controller.state.phase)
        assertTrue(env.voiceLogs.single().contains("outcome=cancelled"))

        env.clock.advanceBy(VoiceController.CANCEL_NOTICE_TIMEOUT_MS)
        assertEquals(VoicePhase.Idle, env.controller.state.phase)
    }

    @Test
    fun timeoutErrorEmptyOutputAndLengthBloatAllFallbackSilentlyToRaw() {
        // 1. Timeout
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            env.dictateUntilPolishing("明天开会记得带电脑")
            env.backend.calls.single().error(AiError.Timeout("ttft"))

            assertEquals("明天开会记得带电脑", env.editor.committedText)
            assertEquals(
                VoicePhase.RawCommittedUndo("明天开会记得带电脑", VoiceController.NOTICE_POLISH_TIMEOUT_SAVED_RAW),
                env.controller.state.phase,
            )
            assertTrue(env.voiceLogs.single().contains("outcome=fallback_timeout"))
        }

        // 2. Network error
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            env.dictateUntilPolishing("发一下链接")
            env.backend.calls.single().error(AiError.NetworkOffline())

            assertEquals("发一下链接", env.editor.committedText)
            assertEquals(
                VoicePhase.RawCommittedUndo("发一下链接", VoiceController.NOTICE_POLISH_FAILED_SAVED_RAW),
                env.controller.state.phase,
            )
            assertTrue(env.voiceLogs.single().contains("outcome=fallback_error"))
        }

        // 2b. Unexpected backend Cancelled error during Polish must commit raw instead of sticking
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            env.dictateUntilPolishing("意外取消也要保留原话")
            env.backend.calls.single().error(AiError.Cancelled())

            assertEquals("意外取消也要保留原话", env.editor.committedText)
            assertEquals(
                VoicePhase.RawCommittedUndo("意外取消也要保留原话", VoiceController.NOTICE_POLISH_FAILED_SAVED_RAW),
                env.controller.state.phase,
            )
            assertTrue(env.voiceLogs.single().contains("outcome=fallback_error"))
        }

        // 3. Empty sanitized output
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            env.dictateUntilPolishing("好的没问题")
            env.backend.calls.single().complete("<think>只输出了思考</think>")

            assertEquals("好的没问题", env.editor.committedText)
            assertTrue(env.controller.state.phase is VoicePhase.RawCommittedUndo)
            assertTrue(env.voiceLogs.single().contains("outcome=fallback_guard"))
        }

        // 4. Hallucinated bloat (> max(raw*2.5, raw+40))
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            env.dictateUntilPolishing("今天天气怎么样") // 7 chars -> cap = max(17.5, 47) = 47
            env.backend.calls.single().complete(
                "今天北京晴转多云，最高气温二十四度，最低气温十二度，空气质量优良，非常适合外出散步和运动，建议穿薄外套并注意防晒补水。",
            )

            assertEquals("今天天气怎么样", env.editor.committedText)
            assertTrue(env.controller.state.phase is VoicePhase.RawCommittedUndo)
            assertTrue(env.voiceLogs.single().contains("outcome=fallback_guard"))
        }
    }

    @Test
    fun outOfOrderCancelDuringFlushAndPolishDiscardsStaleResponses() {
        // 1. User taps [用原话] during Polishing -> raw finalized, AI cancelled, late response ignored.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            env.dictateUntilPolishing("先直接用原话")
            val call = env.backend.calls.single()

            assertTrue(env.controller.useRawDuringPolish())
            assertTrue(call.cancelled)
            assertEquals("先直接用原话", env.editor.committedText)
            assertEquals("", env.editor.composingText)
            assertTrue(env.controller.state.phase is VoicePhase.RawCommittedUndo)

            // Late out-of-order completion must be dropped without touching editor or state.
            call.complete("迟到的整理版本")
            assertEquals("先直接用原话", env.editor.committedText)
            assertTrue(env.controller.state.phase is VoicePhase.RawCommittedUndo)
        }

        // 2. Typing key during Polishing finalizes raw text, cancels AI, goes straight to Idle.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            env.dictateUntilPolishing("边说边打字")
            val call = env.backend.calls.single()

            env.controller.onUserTypingAction()
            assertTrue(call.cancelled)
            assertEquals("边说边打字", env.editor.committedText)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)

            call.complete("晚到的覆盖")
            assertEquals("边说边打字", env.editor.committedText)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
        }

        // 3. Cancel / input view finish during async Flushing drops late flush result.
        run {
            val pendingFlushTasks = ArrayDeque<Runnable>()
            val env = TestEnv(flushExecutor = Executor { pendingFlushTasks.addLast(it) })
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.asr.lastSession!!.emitPartial("正在说")
            env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
            env.asr.nextFinalResult = sampleFinal("正在说的最终版")
            env.controller.onMicRelease()

            assertTrue(env.controller.state.phase is VoicePhase.Flushing)
            assertEquals(1, pendingFlushTasks.size)

            // Input view finishes before flush completes -> clears composing and invalidates sessionSeq.
            env.controller.onInputViewFinished()
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
            assertEquals("", env.editor.composingText)

            // Flush finally returns on worker thread -> completely dropped.
            pendingFlushTasks.removeFirst().run()
            assertEquals("", env.editor.committedText)
            assertEquals(0, env.backend.calls.size)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
        }
    }

    @Test
    fun permissionAndModelDownloadGatesChainCleanlyWithoutOpeningMic() {
        val env = TestEnv(
            permissionStatus = VoicePermissionStatus.NOT_REQUESTED,
            modelDownloadState = VoiceDownloadState.NotInstalled(),
            meteredNetwork = true,
        )
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)

        // Pressing mic without permission shows inline PermissionRequired without popping dialog mid-hold.
        assertFalse(env.controller.onMicPressDown())
        assertEquals(0, env.capture.startCount)
        assertEquals(0, env.requestPermissionCount)
        assertEquals(
            VoicePhase.PermissionRequired(VoicePermissionStatus.NOT_REQUESTED, VoiceTarget.EDITOR),
            env.controller.state.phase,
        )

        // Tapping [去授权] invokes transparent VoicePermissionActivity hook.
        env.controller.onRequestPermissionClicked()
        assertEquals(1, env.requestPermissionCount)

        // First denial -> DENIED_RETRYABLE.
        env.controller.onPermissionResult(VoicePermissionStatus.DENIED_RETRYABLE)
        assertEquals(
            VoicePhase.PermissionRequired(VoicePermissionStatus.DENIED_RETRYABLE, VoiceTarget.EDITOR),
            env.controller.state.phase,
        )

        // Permanent denial -> tapping action opens system app settings.
        env.controller.onPermissionResult(VoicePermissionStatus.PERMANENTLY_DENIED)
        assertTrue((env.controller.state.phase as VoicePhase.PermissionRequired).isPermanentlyDenied)
        env.controller.onRequestPermissionClicked()
        assertEquals(1, env.openSettingsCount)

        // Once granted while model is still missing -> chains straight into ModelDownloadConfirm.
        env.permissionStatus = VoicePermissionStatus.GRANTED
        env.controller.onPermissionResult(VoicePermissionStatus.GRANTED)
        val confirm = env.controller.state.phase as VoicePhase.ModelDownloadConfirm
        assertTrue(confirm.isMeteredNetwork)

        // Confirming download starts downloader and reports progress; typing must NOT cancel it.
        env.controller.onConfirmModelDownload()
        assertEquals(1, env.startDownloadCount)
        val dl42 = VoiceDownloadState.Downloading(
            downloadedBytes = 68L * 1024L * 1024L,
            totalBytes = 161L * 1024L * 1024L,
            currentFileName = "encoder.int8.onnx",
            fileIndex = 0,
            fileCount = 4,
            mirrorIndex = 0,
        )
        env.modelDownloadState = dl42
        env.controller.onDownloadStateChanged(dl42)
        val downloading = env.controller.state.phase as VoicePhase.ModelDownloading
        assertEquals(42, downloading.progressPercent)

        env.controller.onUserTypingAction()
        assertTrue(env.controller.state.phase is VoicePhase.ModelDownloading)

        // Completion shows 2s ready notice and auto-returns to Idle.
        env.modelDownloadState = READY_DOWNLOAD_STATE
        env.controller.onDownloadStateChanged(READY_DOWNLOAD_STATE)
        assertEquals(VoicePhase.Notice("语音模型已就绪 · 按住麦克风说话"), env.controller.state.phase)
        env.clock.advanceBy(VoiceController.NOTICE_TIMEOUT_MS)
        assertEquals(VoicePhase.Idle, env.controller.state.phase)
    }

    @Test
    fun durationWarningMaxCapZeroAudioProbeAndAskPanelBypassPolish() {
        // 1. 165s warning (15s before 3-min cap), zero-audio probe, and 180s hard cap auto-flushing.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.capture.lastListener!!.onZeroAudioDetected()
            assertTrue((env.controller.state.phase as VoicePhase.Listening).zeroAudioWarning)
            env.capture.lastListener!!.onDurationWarning(
                AudioCaptureConstants.WARNING_DURATION_MS,
                AudioCaptureConstants.MAX_DURATION_MS,
            )
            assertTrue((env.controller.state.phase as VoicePhase.Listening).nearingMaxDuration)

            // Empty result with zero-audio probe tripped surfaces actionable mic permission notice.
            env.asr.nextFinalResult = sampleFinal("", audioMs = AudioCaptureConstants.MAX_DURATION_MS)
            env.capture.lastListener!!.onMaxDurationReached(AudioCaptureConstants.MAX_DURATION_MS)
            assertTrue(env.capture.lastSession!!.stopped)
            val notice = env.controller.state.phase as VoicePhase.Notice
            assertTrue(notice.isError)
            assertTrue(env.voiceLogs.single().contains("zeroAudioFlag=true"))
            assertTrue(env.voiceLogs.single().contains("outcome=empty"))
        }

        // 2. Ask Silan panel target streams to state without touching host editor and skips polish.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown(VoiceTarget.ASK_PANEL))
            env.asr.lastSession!!.emitPartial("帮我礼貌拒绝")
            assertEquals("", env.editor.composingText)
            assertEquals("帮我礼貌拒绝", (env.controller.state.phase as VoicePhase.Listening).partialText)

            env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
            env.asr.nextFinalResult = sampleFinal("帮我礼貌拒绝周四的会议")
            env.controller.onMicRelease()
            assertEquals(0, env.backend.calls.size)
            assertEquals("", env.editor.committedText)
            assertEquals(listOf("帮我礼貌拒绝周四的会议"), env.askPanelTranscripts)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
            assertTrue(env.voiceLogs.single().contains("target=ask_panel"))
        }

        // 3. Cancelling ASK_PANEL while flushing never clears or mutates host editor composing text.
        run {
            val pendingFlushes = mutableListOf<Runnable>()
            val env = TestEnv(flushExecutor = Executor { pendingFlushes.add(it) })
            env.editor.composingText = "host-preedit"
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown(VoiceTarget.ASK_PANEL))
            env.asr.lastSession!!.emitPartial("帮我写回复")
            env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
            env.controller.onMicRelease()
            assertTrue(env.controller.state.phase is VoicePhase.Flushing)
            env.controller.cancelActiveVoice()
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
            assertEquals("host-preedit", env.editor.composingText)
            assertTrue(env.editor.composingCalls.isEmpty())
            assertTrue(env.askPanelTranscripts.isEmpty())
        }
    }

    @Test
    fun quickTapLatchesAndSecondTapFinishesThroughPolishAndAskPanelFlows() {
        // 1. Editor target: quick tap latches, streams partials, second tap finishes -> polish flow.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown(VoiceTarget.EDITOR))
            assertEquals(VoiceListeningMode.PRESSING, (env.controller.state.phase as VoicePhase.Listening).mode)
            assertTrue(env.controller.state.blocksKeyboardTouch)

            // Lift finger after 120ms without upward drag beyond slop -> latches hands-free.
            env.controller.onMicDrag(4f)
            env.clock.advanceBy(120L)
            env.controller.onMicRelease()

            val latched = env.controller.state.phase as VoicePhase.Listening
            assertEquals(VoiceListeningMode.LATCHED, latched.mode)
            assertTrue(latched.isLatched)
            assertTrue(env.controller.state.isCapturing)
            assertTrue(env.controller.state.isLatchedListening)
            assertFalse(env.controller.state.blocksKeyboardTouch)
            assertTrue(env.capture.lastSession!!.isActive)

            // Hold-confirmation timer was cancelled and must not flip latched back to HOLDING.
            env.clock.advanceBy(500L)
            assertEquals(VoiceListeningMode.LATCHED, (env.controller.state.phase as VoicePhase.Listening).mode)

            // Speech continues streaming into composing span while latched.
            env.asr.lastSession!!.emitPartial("帮我记一下明天的会议")
            assertEquals("帮我记一下明天的会议", env.editor.composingText)

            // Second tap finishes immediately via normal flush -> polish flow.
            env.asr.nextFinalResult = sampleFinal("帮我记一下明天的会议")
            assertFalse(env.controller.onMicPressDown(VoiceTarget.EDITOR))
            env.controller.onMicRelease() // trailing release is a no-op
            assertTrue(env.capture.lastSession!!.stopped)
            assertTrue(env.asr.lastSession!!.flushed)
            assertEquals(VoicePhase.Polishing("帮我记一下明天的会议"), env.controller.state.phase)

            env.backend.calls.single().complete("帮我记一下明天的会议。")
            assertEquals("帮我记一下明天的会议。", env.editor.committedText)
            assertTrue(env.controller.state.phase is VoicePhase.TidiedToggle)
        }

        // 2. Ask Silan panel target: quick tap latches, second tap finishes -> submits voice instruction.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown(VoiceTarget.ASK_PANEL))
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()

            val latched = env.controller.state.phase as VoicePhase.Listening
            assertEquals(VoiceTarget.ASK_PANEL, latched.target)
            assertEquals(VoiceListeningMode.LATCHED, latched.mode)

            env.asr.lastSession!!.emitPartial("把这段改得更委婉")
            env.asr.nextFinalResult = sampleFinal("把这段改得更委婉")
            assertFalse(env.controller.onMicPressDown(VoiceTarget.ASK_PANEL))
            assertEquals(listOf("把这段改得更委婉"), env.askPanelTranscripts)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
        }
    }

    @Test
    fun upwardDragBeyondSlopConfirmsHoldAndDoesNotLatch() {
        val env = TestEnv(autoPolishEnabled = false)
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = false)
        assertTrue(env.controller.onMicPressDown())
        assertEquals(VoiceListeningMode.PRESSING, (env.controller.state.phase as VoicePhase.Listening).mode)

        // Dragging up beyond 12dp touch slop confirms HOLDING immediately even before 300ms.
        env.clock.advanceBy(80L)
        env.controller.onMicDrag(VoiceMicGesture.TAP_MAX_UPWARD_DRAG_DP + 5f)
        assertEquals(VoiceListeningMode.HOLDING, (env.controller.state.phase as VoicePhase.Listening).mode)

        // Even if dragged back to 0dp and released before 300ms, peak drag prevents latching.
        env.controller.onMicDrag(0f)
        env.clock.advanceBy(60L)
        env.asr.nextFinalResult = sampleFinal("拖动过就不锁定")
        env.controller.onMicRelease()

        assertTrue(env.capture.lastSession!!.stopped)
        assertEquals("拖动过就不锁定", env.editor.committedText)
        assertTrue(env.controller.state.phase is VoicePhase.RawCommittedUndo)
    }

    @Test
    fun latchedCancelViaButtonAndAutoCancelPathsDiscardCaptureCleanly() {
        // 1. Tapping × / cancelActiveVoice() cancels without inserting text and shows notice.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            assertTrue(env.controller.state.isLatchedListening)

            env.asr.lastSession!!.emitPartial("这段取消掉")
            assertEquals("这段取消掉", env.editor.composingText)

            env.controller.cancelActiveVoice()
            assertTrue(env.capture.lastSession!!.stopped)
            assertTrue(env.asr.lastSession!!.cancelled)
            assertFalse(env.asr.lastSession!!.flushed)
            assertEquals("", env.editor.composingText)
            assertEquals("", env.editor.committedText)
            assertEquals(0, env.backend.calls.size)
            assertEquals(VoicePhase.Notice("已取消"), env.controller.state.phase)
        }

        // 2. Input view hidden while latched stops capture and clears composing.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            env.asr.lastSession!!.emitPartial("隐藏时取消")

            env.controller.onInputViewFinished()
            assertTrue(env.capture.lastSession!!.stopped)
            assertTrue(env.asr.lastSession!!.cancelled)
            assertEquals("", env.editor.composingText)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
        }

        // 3. Editor switch to a password field while latched stops capture and hides mic.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()

            val passwordSignal = EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            )
            env.controller.onEditorChanged(passwordSignal, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.capture.lastSession!!.stopped)
            assertTrue(env.asr.lastSession!!.cancelled)
            assertFalse(env.controller.state.micVisible)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
        }
    }

    @Test
    fun keyPressWhileLatchedFlushesAndCommitsBeforeHandlingQueuedKeys() {
        // 1. Async flush commits full recognized text BEFORE queued keys execute in FIFO order.
        run {
            val pendingFlushTasks = ArrayDeque<Runnable>()
            val env = TestEnv(flushExecutor = Executor { pendingFlushTasks.addLast(it) })
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            assertTrue(env.controller.state.isLatchedListening)

            env.asr.lastSession!!.emitPartial("今天天气不错")
            env.asr.nextFinalResult = sampleFinal("今天天气不错啊")

            val events = mutableListOf<String>()
            assertTrue(
                env.controller.finishLatchedForTyping {
                    events.add("key1:${env.editor.committedText}")
                    env.editor.commitText("，")
                },
            )
            // AudioRecord stops immediately and state enters Flushing (blocking further raw touch).
            assertTrue(env.capture.lastSession!!.stopped)
            assertTrue(env.controller.state.phase is VoicePhase.Flushing)
            assertTrue(env.controller.state.blocksKeyboardTouch)
            assertTrue(events.isEmpty())

            // A rapid second key during the typing-triggered flush queues behind the first.
            assertTrue(
                env.controller.finishLatchedForTyping {
                    events.add("key2:${env.editor.committedText}")
                    env.editor.commitText("走")
                },
            )

            // Flush completes -> full ASR text commits first, skips cloud polish, then keys run in order.
            assertEquals(1, pendingFlushTasks.size)
            pendingFlushTasks.removeFirst().run()

            assertEquals(0, env.backend.calls.size)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
            assertEquals(listOf("key1:今天天气不错啊", "key2:今天天气不错啊，"), events)
            assertEquals("今天天气不错啊，走", env.editor.committedText)
            assertEquals("", env.editor.composingText)
        }

        // 2. Cancelling or hiding input view during key-triggered flush drops queued keys safely.
        run {
            val pendingFlushTasks = ArrayDeque<Runnable>()
            val env = TestEnv(flushExecutor = Executor { pendingFlushTasks.addLast(it) })
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            env.asr.nextFinalResult = sampleFinal("测试")

            var keyRan = false
            assertTrue(env.controller.finishLatchedForTyping { keyRan = true })
            env.controller.onInputViewFinished()
            pendingFlushTasks.removeFirst().run()

            assertFalse(keyRan)
            assertEquals("", env.editor.committedText)
            assertEquals(VoicePhase.Idle, env.controller.state.phase)
        }
    }

    @Test
    fun latchedThreeMinuteCapWarnsAt165sAndFinishesNormallyAt180s() {
        val env = TestEnv()
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        assertTrue(env.controller.onMicPressDown())
        env.clock.advanceBy(100L)
        env.controller.onMicRelease()
        assertTrue(env.controller.state.isLatchedListening)

        env.capture.lastListener!!.onDurationWarning(
            AudioCaptureConstants.WARNING_DURATION_MS,
            AudioCaptureConstants.MAX_DURATION_MS,
        )
        val warned = env.controller.state.phase as VoicePhase.Listening
        assertTrue(warned.nearingMaxDuration)
        assertEquals(VoiceListeningMode.LATCHED, warned.mode)

        env.asr.nextFinalResult = sampleFinal("三分钟上限自动结束", audioMs = AudioCaptureConstants.MAX_DURATION_MS)
        env.capture.lastListener!!.onMaxDurationReached(AudioCaptureConstants.MAX_DURATION_MS)

        assertTrue(env.capture.lastSession!!.stopped)
        assertTrue(env.asr.lastSession!!.flushed)
        assertEquals(VoicePhase.Polishing("三分钟上限自动结束"), env.controller.state.phase)
    }

    @Test
    fun latchedAutoFinishesAfter15sWithNoNewTextAndIgnoresBackgroundRmsNoise() {
        // Case 1: Nothing recognized yet -> warns at 10s from capture start, auto-finishes at 15s with 「没听清」.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            assertTrue(env.controller.state.isLatchedListening)

            // Background noise RMS spikes must NOT reset the silence timer.
            env.clock.advanceBy(5_000L)
            env.capture.lastListener!!.onRmsLevel(0.85f)
            env.clock.advanceBy(4_899L) // 9,999ms since capture start
            assertFalse((env.controller.state.phase as VoicePhase.Listening).silenceWarning)

            // At 10,000ms (5s before timeout): silence warning appears.
            env.clock.advanceBy(1L)
            val warned = env.controller.state.phase as VoicePhase.Listening
            assertTrue(warned.silenceWarning)
            assertEquals(VoiceListeningMode.LATCHED, warned.mode)

            // Another RMS spike during warning must NOT clear it or delay timeout.
            env.capture.lastListener!!.onRmsLevel(0.95f)
            env.clock.advanceBy(4_999L) // 14,999ms since capture start
            assertTrue((env.controller.state.phase as VoicePhase.Listening).silenceWarning)

            // At 15,000ms: auto-finishes via normal flush -> 「没听清」 when empty.
            env.asr.nextFinalResult = sampleFinal("")
            env.clock.advanceBy(1L)
            assertTrue(env.capture.lastSession!!.stopped)
            assertTrue(env.asr.lastSession!!.flushed)
            assertEquals(VoicePhase.Notice("没听清", isError = false), env.controller.state.phase)
        }

        // Case 2: Recognized text then 15s silence -> finishes like a second tap (flush -> polish).
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()

            env.clock.advanceBy(2_000L)
            env.asr.lastSession!!.emitPartial("明天下午三点开会")
            env.asr.nextFinalResult = sampleFinal("明天下午三点开会")

            // 9,999ms after text change: no warning yet.
            env.clock.advanceBy(9_999L)
            assertFalse((env.controller.state.phase as VoicePhase.Listening).silenceWarning)

            // 10,000ms after text change: silence warning appears.
            env.clock.advanceBy(1L)
            assertTrue((env.controller.state.phase as VoicePhase.Listening).silenceWarning)

            // 15,000ms after text change: finishes -> enters Polishing -> commits polished text.
            env.clock.advanceBy(5_000L)
            assertTrue(env.capture.lastSession!!.stopped)
            assertTrue(env.asr.lastSession!!.flushed)
            assertEquals(VoicePhase.Polishing("明天下午三点开会"), env.controller.state.phase)

            env.backend.calls.single().complete("明天下午三点开会。")
            assertEquals("明天下午三点开会。", env.editor.committedText)
            assertTrue(env.controller.state.phase is VoicePhase.TidiedToggle)
        }
    }

    @Test
    fun changingRecognizedTextResetsLatchedSilenceTimerWhileDuplicatesDoNot() {
        val env = TestEnv()
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        assertTrue(env.controller.onMicPressDown())
        env.clock.advanceBy(100L)
        env.controller.onMicRelease()

        // Speak at 8s, then keep updating every 8s -> never triggers warning or auto-finish.
        env.clock.advanceBy(7_900L)
        env.asr.lastSession!!.emitPartial("第一句")
        env.clock.advanceBy(8_000L)
        assertFalse((env.controller.state.phase as VoicePhase.Listening).silenceWarning)
        env.asr.lastSession!!.emitPartial("第一句第二句")

        // Let warning appear at +10s after "第一句第二句".
        env.clock.advanceBy(10_000L)
        assertTrue((env.controller.state.phase as VoicePhase.Listening).silenceWarning)

        // Duplicate identical partial must NOT clear warning or reset the timer.
        env.clock.advanceBy(2_000L)
        env.asr.lastSession!!.emitPartial("第一句第二句")
        assertTrue((env.controller.state.phase as VoicePhase.Listening).silenceWarning)

        // Speaking new text at +13s clears the warning and resets the full 15s window.
        env.clock.advanceBy(1_000L)
        env.asr.lastSession!!.emitPartial("第一句第二句第三句")
        val resumed = env.controller.state.phase as VoicePhase.Listening
        assertFalse(resumed.silenceWarning)
        assertEquals("第一句第二句第三句", resumed.partialText)

        // Advancing 14s after the new text stays active (well past the original 15s deadline).
        env.clock.advanceBy(14_000L)
        assertTrue((env.controller.state.phase as VoicePhase.Listening).silenceWarning)
        assertTrue(env.capture.lastSession!!.isActive)

        // One more second hits 15s since last text change -> auto-finishes.
        env.asr.nextFinalResult = sampleFinal("第一句第二句第三句")
        env.clock.advanceBy(1_000L)
        assertTrue(env.capture.lastSession!!.stopped)
        assertEquals(VoicePhase.Polishing("第一句第二句第三句"), env.controller.state.phase)
    }

    @Test
    fun holdModeNeverAutoFinishesOnSilenceAndStillRespectsThreeMinuteCap() {
        val env = TestEnv()
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        assertTrue(env.controller.onMicPressDown())

        // Cross into confirmed hold mode at 300ms.
        env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
        assertEquals(VoiceListeningMode.HOLDING, (env.controller.state.phase as VoicePhase.Listening).mode)

        // Silent for 60 seconds while finger is held -> no silence warning, no auto-finish.
        env.clock.advanceBy(60_000L)
        val stillHolding = env.controller.state.phase as VoicePhase.Listening
        assertEquals(VoiceListeningMode.HOLDING, stillHolding.mode)
        assertFalse(stillHolding.silenceWarning)
        assertFalse(stillHolding.nearingMaxDuration)
        assertTrue(env.capture.lastSession!!.isActive)

        // Advance to 165s total (15s before 3-min cap): nearingMaxDuration turns on.
        env.clock.advanceBy(AudioCaptureConstants.WARNING_DURATION_MS - 60_300L)
        val warned = env.controller.state.phase as VoicePhase.Listening
        assertTrue(warned.nearingMaxDuration)
        assertFalse(warned.silenceWarning)
        assertTrue(env.capture.lastSession!!.isActive)

        // Advance final 15s to 180s total: hard cap finishes normally.
        env.asr.nextFinalResult = sampleFinal("按住说了三分钟", audioMs = AudioCaptureConstants.MAX_DURATION_MS)
        env.clock.advanceBy(VoiceDictationTiming.CAP_WARNING_LEAD_MS)
        assertTrue(env.capture.lastSession!!.stopped)
        assertTrue(env.asr.lastSession!!.flushed)
        assertEquals(VoicePhase.Polishing("按住说了三分钟"), env.controller.state.phase)
    }

    @Test
    fun overLimitTranscriptSkipsPolishAndCommitsFullRawTextWithNotice() {
        val env = TestEnv()
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
        assertTrue(env.controller.onMicPressDown())
        env.clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)

        val overLimitText = "长".repeat(EditorSensitivity.VOICE_POLISH_MAX_TRANSCRIPT_CHARS + 1)
        env.asr.nextFinalResult = sampleFinal(overLimitText, audioMs = 175_000L)
        env.controller.onMicRelease()

        assertEquals(0, env.backend.calls.size)
        assertEquals(overLimitText, env.editor.committedText)
        assertEquals(
            VoicePhase.RawCommittedUndo(overLimitText, VoiceController.NOTICE_OVER_LIMIT_SAVED_RAW),
            env.controller.state.phase,
        )
        assertTrue(env.voiceLogs.single().contains("outcome=fallback_guard"))
    }

    @Test
    fun captureAndAsrErrorsPreserveAlreadyRecognizedTextAndShowNoticeWhenEmpty() {
        // 1. AudioRecord error mid-capture preserves recognized text instead of wiping it.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            env.asr.lastSession!!.emitPartial("已经说了一大段重要内容")

            env.capture.lastListener!!.onError(
                AudioCaptureException(AudioCaptureErrorCode.READ_FAILED, "mic lost"),
            )

            assertTrue(env.capture.lastSession!!.stopped)
            assertEquals("已经说了一大段重要内容", env.editor.committedText)
            assertEquals("", env.editor.composingText)
            assertEquals(
                VoicePhase.RawCommittedUndo("已经说了一大段重要内容", VoiceController.NOTICE_CAPTURE_ERROR_SAVED_RAW),
                env.controller.state.phase,
            )
            assertTrue(env.voiceLogs.single().contains("outcome=fallback_error"))
        }

        // 2. AudioRecord error with no recognized text still shows error notice.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.capture.lastListener!!.onError(
                AudioCaptureException(AudioCaptureErrorCode.READ_FAILED, "mic lost"),
            )
            assertEquals("", env.editor.committedText)
            assertEquals(VoicePhase.Notice("麦克风采集异常，请重试", isError = true), env.controller.state.phase)
        }

        // 3. ASR mid-stream error preserves already-recognized text.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            env.asr.lastSession!!.emitPartial("识别到一半的文字")

            env.asr.lastSession!!.emitError(IllegalStateException("decoder fault"))

            assertTrue(env.capture.lastSession!!.stopped)
            assertEquals("识别到一半的文字", env.editor.committedText)
            assertEquals(
                VoicePhase.RawCommittedUndo("识别到一半的文字", VoiceController.NOTICE_ASR_ERROR_SAVED_RAW),
                env.controller.state.phase,
            )
            assertTrue(env.voiceLogs.single().contains("outcome=fallback_error"))
        }

        // 4. ASR flush exception preserves already-recognized partial text.
        run {
            val env = TestEnv()
            env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)
            assertTrue(env.controller.onMicPressDown())
            env.clock.advanceBy(100L)
            env.controller.onMicRelease()
            env.asr.lastSession!!.emitPartial("刷新前已识别的话")
            env.asr.throwOnFlush = IllegalStateException("flush crash")

            env.controller.onMicPressDown() // second tap finishes
            assertEquals("刷新前已识别的话", env.editor.committedText)
            assertEquals(
                VoicePhase.RawCommittedUndo("刷新前已识别的话", VoiceController.NOTICE_ASR_ERROR_SAVED_RAW),
                env.controller.state.phase,
            )
        }
    }

    @Test
    fun shouldKeepScreenOnTracksActiveVoiceCaptureFlushAndPolishOnly() {
        val pendingFlushes = ArrayDeque<Runnable>()
        val env = TestEnv(flushExecutor = Executor { pendingFlushes.addLast(it) })
        env.controller.onEditorChanged(CHAT_SIGNAL, aiConfigured = true, autoPolishEnabled = true)

        assertFalse(env.controller.state.shouldKeepScreenOn)

        // Pressing / Latched listening keeps screen awake.
        assertTrue(env.controller.onMicPressDown())
        assertTrue(env.controller.state.shouldKeepScreenOn)
        env.clock.advanceBy(100L)
        env.controller.onMicRelease()
        assertTrue(env.controller.state.isLatchedListening)
        assertTrue(env.controller.state.shouldKeepScreenOn)

        // Flushing keeps screen awake until ASR finishes.
        env.asr.nextFinalResult = sampleFinal("长语音防熄屏测试")
        assertFalse(env.controller.onMicPressDown())
        assertTrue(env.controller.state.phase is VoicePhase.Flushing)
        assertTrue(env.controller.state.shouldKeepScreenOn)

        // Polishing keeps screen awake until AI result commits.
        pendingFlushes.removeFirst().run()
        assertTrue(env.controller.state.phase is VoicePhase.Polishing)
        assertTrue(env.controller.state.shouldKeepScreenOn)

        // Once committed into TidiedToggle -> screen can sleep again.
        env.backend.calls.single().complete("长语音防熄屏测试。")
        assertTrue(env.controller.state.phase is VoicePhase.TidiedToggle)
        assertFalse(env.controller.state.shouldKeepScreenOn)

        // Ask Silan panel capture also keeps screen awake and releases on cancel/finish.
        assertTrue(env.controller.onMicPressDown(VoiceTarget.ASK_PANEL))
        assertTrue(env.controller.state.shouldKeepScreenOn)
        env.controller.onInputViewFinished()
        assertFalse(env.controller.state.shouldKeepScreenOn)
    }

    // ---- Test Harness ----

    private class TestEnv(
        var permissionStatus: VoicePermissionStatus = VoicePermissionStatus.GRANTED,
        var modelDownloadState: VoiceDownloadState = READY_DOWNLOAD_STATE,
        var meteredNetwork: Boolean = false,
        var inputViewShown: Boolean = true,
        var aiConfigured: Boolean = true,
        var autoPolishEnabled: Boolean = true,
        flushExecutor: Executor = Executor { it.run() },
    ) {
        val clock = FakeVoiceClock()
        val scheduler = FakeVoiceScheduler(clock)
        val editor = FakeVoiceEditorBridge()
        val asr = FakeAsrEngine()
        val capture = FakeAudioCapture()
        val backend = FakeAiBackend()
        val voiceLogs = mutableListOf<String>()
        val aiLogs = mutableListOf<String>()
        val askPanelTranscripts = mutableListOf<String>()
        var requestPermissionCount = 0
        var openSettingsCount = 0
        var startDownloadCount = 0
        var cancelDownloadCount = 0
        var voiceStartingCount = 0

        val controller = VoiceController(
            asrEngine = asr,
            audioCapture = capture,
            backendProvider = { if (aiConfigured) backend else null },
            editorBridge = editor,
            scheduler = scheduler,
            clock = clock,
            flushExecutor = flushExecutor,
            permissionStatusProvider = { permissionStatus },
            modelDownloadStateProvider = { modelDownloadState },
            isMeteredNetworkProvider = { meteredNetwork },
            isInputViewShownProvider = { inputViewShown },
            aiConfiguredProvider = { aiConfigured },
            autoPolishEnabledProvider = { autoPolishEnabled },
            onRequestMicPermission = { requestPermissionCount++ },
            onOpenAppPermissionSettings = { openSettingsCount++ },
            onStartModelDownload = { startDownloadCount++ },
            onCancelModelDownload = { cancelDownloadCount++ },
            onVoiceStarting = { voiceStartingCount++ },
            onAskPanelTranscriptReady = { askPanelTranscripts.add(it) },
            voiceMetricsLogger = VoiceMetricsLogger(enabled = true) { _, msg -> voiceLogs.add(msg) },
            aiMetricsLogger = AiMetricsLogger(enabled = true) { _, msg -> aiLogs.add(msg) },
        )

        fun dictateUntilPolishing(raw: String) {
            assertTrue(controller.onMicPressDown())
            asr.lastSession!!.emitPartial(raw)
            clock.advanceBy(VoiceMicGesture.TAP_MAX_DURATION_MS)
            asr.nextFinalResult = sampleFinal(raw)
            controller.onMicRelease()
            assertTrue(controller.state.phase is VoicePhase.Polishing)
        }

        fun dictateAndCompletePolish(raw: String, polished: String) {
            dictateUntilPolishing(raw)
            backend.calls.last().complete(polished)
            assertTrue(controller.state.phase is VoicePhase.TidiedToggle)
        }
    }

    private class FakeVoiceClock : VoiceClock {
        private var now: Long = 10_000L
        var onAdvance: ((Long) -> Unit)? = null

        override fun nowMs(): Long = now

        fun advanceBy(deltaMs: Long) {
            now += deltaMs
            onAdvance?.invoke(now)
        }
    }

    private class FakeVoiceScheduler(
        private val clock: FakeVoiceClock,
    ) : VoiceScheduler {
        private data class ScheduledTask(
            val runAtMs: Long,
            val order: Long,
            val token: Runnable,
            var cancelled: Boolean = false,
        ) : Comparable<ScheduledTask> {
            override fun compareTo(other: ScheduledTask): Int =
                compareValuesBy(this, other, { it.runAtMs }, { it.order })
        }

        private val queue = PriorityQueue<ScheduledTask>()
        private var nextOrder = 0L

        init {
            clock.onAdvance = { now -> drainDue(now) }
        }

        override fun postMain(action: () -> Unit) {
            action()
        }

        override fun postDelayed(delayMs: Long, action: () -> Unit): Runnable {
            val token = Runnable(action)
            queue.add(ScheduledTask(clock.nowMs() + delayMs, nextOrder++, token))
            return token
        }

        override fun cancel(token: Runnable) {
            for (task in queue) {
                if (task.token === token) {
                    task.cancelled = true
                }
            }
        }

        private fun drainDue(nowMs: Long) {
            while (true) {
                val head = queue.peek() ?: break
                if (head.cancelled) {
                    queue.poll()
                    continue
                }
                if (head.runAtMs > nowMs) break
                queue.poll()
                head.token.run()
            }
        }
    }

    private class FakeVoiceEditorBridge : VoiceEditorBridge {
        var committedText: String = ""
        var composingText: String = ""
        var textAfterCursor: String = ""
        val composingCalls = mutableListOf<String>()

        override fun setComposingText(text: String): Boolean {
            composingText = text
            composingCalls.add(text)
            return true
        }

        override fun clearComposingText(): Boolean {
            composingText = ""
            return true
        }

        override fun finishComposingText(): Boolean {
            if (composingText.isNotEmpty()) {
                committedText += composingText
                composingText = ""
            }
            return true
        }

        override fun commitText(text: String): Boolean {
            composingText = ""
            committedText += text
            return true
        }

        override fun getTextBeforeCursor(maxChars: Int): String =
            (committedText + composingText).takeLast(maxChars)

        override fun getTextAfterCursor(maxChars: Int): String = textAfterCursor.take(maxChars)

        override fun replaceCommittedPrefix(expectedBeforeCursor: String, replacement: String): Boolean {
            if (!committedText.endsWith(expectedBeforeCursor)) return false
            committedText = committedText.dropLast(expectedBeforeCursor.length) + replacement
            return true
        }
    }

    private class FakeAsrEngine : AsrEngine {
        override val state: AsrEngineState = AsrEngineState.READY
        override val isLoaded: Boolean = true
        var startCount = 0
        var lastSession: FakeAsrSession? = null
        var nextFinalResult: AsrFinalResult = sampleFinal("")
        var throwOnFlush: Throwable? = null

        override fun warmupAsync(onComplete: ((Result<Long>) -> Unit)?) {
            onComplete?.invoke(Result.success(0L))
        }

        override fun startSession(
            onPartial: (AsrPartialResult) -> Unit,
            onError: (Throwable) -> Unit,
        ): AsrSession {
            startCount++
            return FakeAsrSession(onPartial, onError) {
                throwOnFlush?.let { throw it }
                nextFinalResult
            }.also { lastSession = it }
        }

        override fun onTrimMemory(level: Int) = Unit
        override fun release() = Unit
    }

    private class FakeAsrSession(
        private val onPartial: (AsrPartialResult) -> Unit,
        private val onError: (Throwable) -> Unit,
        private val finalProvider: () -> AsrFinalResult,
    ) : AsrSession {
        var cancelled = false
        var flushed = false

        fun emitPartial(text: String) {
            onPartial(AsrPartialResult(text = text))
        }

        fun emitError(t: Throwable) {
            onError(t)
        }

        override fun acceptPcm16(samples: ShortArray, length: Int) = Unit
        override fun acceptFloat(samples: FloatArray, length: Int) = Unit

        override fun finishAndFlush(): AsrFinalResult {
            flushed = true
            return finalProvider()
        }

        override fun cancel() {
            cancelled = true
        }
    }

    private class FakeAudioCapture : AudioCapture {
        var startCount = 0
        var lastListener: AudioCaptureListener? = null
        var lastSession: FakeAudioCaptureSession? = null

        override fun start(listener: AudioCaptureListener): AudioCaptureSession {
            startCount++
            lastListener = listener
            return FakeAudioCaptureSession().also { lastSession = it }
        }
    }

    private class FakeAudioCaptureSession : AudioCaptureSession {
        var stopped = false
        override var isActive: Boolean = true
        override var zeroAudioDetected: Boolean = false
        override var capturedAudioMs: Long = 1_500L

        override fun stopAndRelease() {
            stopped = true
            isActive = false
        }
    }

    private class FakeAiBackend : AiBackend {
        data class CallRecord(
            val request: AiTaskRequest,
            val listener: AiStreamListener,
            var cancelled: Boolean = false,
        ) {
            fun complete(text: String) {
                listener.onComplete(
                    AiCompletedResult(fullText = text, ttftMs = 150L, totalMs = 300L),
                )
            }

            fun error(err: AiError) {
                listener.onError(err)
            }
        }

        override val id: String = "fake-ai"
        override val capabilities: AiCapabilities = AiCapabilities()
        val calls = mutableListOf<CallRecord>()

        override fun stream(request: AiTaskRequest, listener: AiStreamListener): AiCallHandle {
            val rec = CallRecord(request, listener)
            calls.add(rec)
            return object : AiCallHandle {
                override fun cancel() {
                    rec.cancelled = true
                }
            }
        }

        override fun healthCheck(onResult: (Result<AiHealthStatus>) -> Unit): AiCallHandle =
            object : AiCallHandle {
                override fun cancel() = Unit
            }
    }

    companion object {
        private val CHAT_SIGNAL = EditorSignal(
            inputType = InputType.TYPE_CLASS_TEXT,
            packageName = "com.tencent.mm",
        )

        private val READY_DOWNLOAD_STATE = VoiceDownloadState.Ready(
            InstalledModelPaths(
                modelId = VoiceModelManifest.DEFAULT.id,
                directory = File("/tmp/fake-model"),
                encoderPath = "/tmp/fake-model/encoder.int8.onnx",
                decoderPath = "/tmp/fake-model/decoder.onnx",
                joinerPath = "/tmp/fake-model/joiner.int8.onnx",
                tokensPath = "/tmp/fake-model/tokens.txt",
                totalBytes = VoiceModelManifest.DEFAULT.totalBytes,
            ),
        )

        private fun sampleFinal(text: String, audioMs: Long = 2_000L): AsrFinalResult =
            AsrFinalResult(
                text = text,
                audioMs = audioMs,
                modelLoadMs = 0L,
                firstCharMs = 450L,
                flushMs = 90L,
                asrCpuMs = 260L,
            )
    }
}
