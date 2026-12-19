package io.silan.ime.ai

import android.text.InputType
import io.silan.ime.voice.VoiceListeningMode
import io.silan.ime.voice.VoiceModelManifest
import io.silan.ime.voice.VoicePermissionStatus
import io.silan.ime.voice.VoicePhase
import io.silan.ime.voice.VoiceTarget
import io.silan.ime.voice.VoiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskSilanControllerTest {

    @Test
    fun unconfiguredAiShowsShortSetupPromptAndOpensSettingsWithoutReadingContext() {
        val editor = FakeEditorBridge(text = "敏感草稿", selStart = 0, selEnd = 4)
        val clipboard = FakeClipboardBridge(hasRecent = true, readResult = AskClipboardReadResult.Text("剪贴板内容"))
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        var settingsOpened = 0
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
            onOpenSettings = { settingsOpened++ },
        )

        controller.onEditorChanged(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"),
            configured = false,
        )
        controller.onMarkTapped()

        assertEquals(AskSilanBarState.SetupPrompt, controller.state.bar)
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)
        assertEquals(0, editor.readCount)
        assertEquals(0, clipboard.metadataCheckCount)
        assertEquals(0, clipboard.readCount)
        assertEquals(0, backend.calls.size)

        // Tapping setup action leads directly to SetupActivity and dismisses the prompt.
        controller.openSetupFromPrompt()
        assertEquals(1, settingsOpened)
        assertEquals(AskSilanBarState.Hidden, controller.state.bar)

        // Re-opening setup prompt and typing dismisses it immediately.
        controller.onMarkTapped()
        assertEquals(AskSilanBarState.SetupPrompt, controller.state.bar)
        controller.onHostTypingAction()
        assertEquals(AskSilanBarState.Hidden, controller.state.bar)
    }

    @Test
    fun sensitiveEditorsBlockAskSilanWithoutReadingEditorOrClipboard() {
        val blockedSignals = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, imeOptions = EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.onepassword.android"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = "请输入短信验证码"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, label = "Bank PIN"),
        )
        val editor = FakeEditorBridge(text = "secret-password", selStart = 0, selEnd = 15)
        val clipboard = FakeClipboardBridge(hasRecent = true, readResult = AskClipboardReadResult.Text("123456"))
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )

        for (signal in blockedSignals) {
            controller.onEditorChanged(signal, configured = true)
            controller.onMarkTapped()
            assertEquals("Expected panel hidden for $signal", AskSilanPanelState.Hidden, controller.state.panel)
            assertEquals(AskSilanBarState.Notice("当前输入框已开启隐私保护"), controller.state.bar)
        }
        assertEquals(0, editor.readCount)
        assertEquals(0, clipboard.metadataCheckCount)
        assertEquals(0, clipboard.readCount)
        assertEquals(0, backend.calls.size)

        // Privacy notice clears automatically after 2 seconds.
        scheduler.advanceBy(AskSilanController.NOTICE_TIMEOUT_MS)
        assertEquals(AskSilanBarState.Hidden, controller.state.bar)
    }

    @Test
    fun clipboardIsNeverReadUnlessChipIsExplicitlyTappedAndRespectsTwoMinuteFreshness() {
        val editor = FakeEditorBridge()
        val clipboard = FakeClipboardBridge(
            hasRecent = true,
            readResult = AskClipboardReadResult.Text("周四下午有空吗？想跟你过一下新版方案"),
        )
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )

        controller.onEditorChanged(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"),
            configured = true,
        )
        controller.onMarkTapped()

        val menu = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.ASK_MENU, menu.stage)
        assertTrue(menu.clipboardAvailable)
        assertNull("Clipboard must stay unquoted before explicit tap", menu.quotedClipboard)
        assertNull(menu.quotedClipboardExcerpt)
        assertEquals(1, clipboard.metadataCheckCount)
        assertEquals("Clipboard content must NOT be read on panel open", 0, clipboard.readCount)

        // Trigger a quick command WITHOUT tapping the clipboard chip -> quotedClipboard must be null.
        controller.selectQuickCommand(menu.quickCommands.first())
        val reqNoClip = backend.calls.last().request as AiTaskRequest.AskSilan
        assertNull(reqNoClip.quotedClipboard)
        assertEquals(0, clipboard.readCount)

        // Return to menu and explicitly tap the clipboard chip -> NOW clipboard is read once.
        controller.returnToMenu()
        assertTrue(controller.toggleClipboardQuote())
        assertEquals(1, clipboard.readCount)
        val quotedMenu = controller.state.panel as AskSilanPanelState.Visible
        assertEquals("周四下午有空吗？想跟你过一下新版方案", quotedMenu.quotedClipboard)
        assertNotNull(quotedMenu.quotedClipboardExcerpt)
        assertEquals(AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = true), quotedMenu.quickCommands)

        // Running a quick command now attaches quotedClipboard.
        controller.selectQuickCommand("帮我礼貌回复")
        val reqWithClip = backend.calls.last().request as AiTaskRequest.AskSilan
        assertEquals("周四下午有空吗？想跟你过一下新版方案", reqWithClip.quotedClipboard)

        // Tapping chip again unquotes without re-reading clipboard.
        controller.returnToMenu()
        assertFalse(controller.toggleClipboardQuote())
        assertEquals(1, clipboard.readCount)
        val unquotedMenu = controller.state.panel as AskSilanPanelState.Visible
        assertNull(unquotedMenu.quotedClipboard)
        assertEquals(AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = false), unquotedMenu.quickCommands)

        // If clip becomes expired (> 2 min) before next tap, chip refuses to quote it.
        clipboard.readResult = AskClipboardReadResult.Expired
        assertFalse(controller.toggleClipboardQuote())
        val expiredMenu = controller.state.panel as AskSilanPanelState.Visible
        assertNull(expiredMenu.quotedClipboard)
        assertFalse(expiredMenu.clipboardAvailable)
        assertNotNull(expiredMenu.clipboardNotice)
    }

    @Test
    fun backfillButtonStrategyAndUndoCoverEmptyDraftAndSelectionModes() {
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val clipboard = FakeClipboardBridge(hasRecent = false)

        // 1. Empty field -> INSERT ("放进输入框")
        val emptyEditor = FakeEditorBridge(text = "", selStart = 0, selEnd = 0)
        val emptyCtrl = AskSilanController(
            backendProvider = { backend },
            editorBridge = emptyEditor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )
        emptyCtrl.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"), configured = true)
        emptyCtrl.onMarkTapped()
        val emptyMenu = emptyCtrl.state.panel as AskSilanPanelState.Visible
        assertEquals(AskFieldMode.EMPTY, emptyMenu.fieldMode)
        assertEquals(AskBackfillMode.INSERT, emptyMenu.backfillMode)
        assertEquals("放进输入框", emptyMenu.primaryActionLabel)
        assertTrue(emptyMenu.contextPreview.contains("空白输入框"))
        assertEquals(AskSilanController.buildQuickCommands(AskFieldMode.EMPTY, hasClipboard = false), emptyMenu.quickCommands)

        emptyCtrl.selectQuickCommand(emptyMenu.quickCommands.first())
        backend.calls.last().listener.onComplete(AiCompletedResult("周四下午四点半方便吗？", ttftMs = 90, totalMs = 200))
        assertTrue(emptyCtrl.applyBackfill())
        assertEquals("周四下午四点半方便吗？", emptyEditor.text)
        assertEquals(1, emptyEditor.insertCallCount)
        assertEquals(0, emptyEditor.replaceCallCount)
        assertEquals(AskSilanPanelState.Hidden, emptyCtrl.state.panel)
        assertTrue(emptyCtrl.state.bar is AskSilanBarState.UndoAvailable)
        assertTrue(emptyCtrl.undoBackfill())
        assertEquals("", emptyEditor.text)

        // 2. Existing draft -> APPEND ("追加到光标处") without overwriting existing text
        val draftEditor = FakeEditorBridge(text = "下周发布延迟两天。", selStart = 9, selEnd = 9)
        val draftCtrl = AskSilanController(
            backendProvider = { backend },
            editorBridge = draftEditor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )
        draftCtrl.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.google.android.gm"), configured = true)
        draftCtrl.onMarkTapped()
        val draftMenu = draftCtrl.state.panel as AskSilanPanelState.Visible
        assertEquals(AskFieldMode.DRAFT, draftMenu.fieldMode)
        assertEquals(AskBackfillMode.APPEND, draftMenu.backfillMode)
        assertEquals("追加到光标处", draftMenu.primaryActionLabel)
        assertTrue(draftMenu.contextPreview.contains("邮件"))
        assertTrue(draftMenu.contextPreview.contains("草稿"))
        assertEquals(AskSilanController.buildQuickCommands(AskFieldMode.DRAFT, hasClipboard = false), draftMenu.quickCommands)

        draftCtrl.selectQuickCommand(draftMenu.quickCommands.first())
        backend.calls.last().listener.onComplete(AiCompletedResult("具体原因已同步给团队。", ttftMs = 80, totalMs = 190))
        assertTrue(draftCtrl.applyBackfill())
        assertEquals("下周发布延迟两天。具体原因已同步给团队。", draftEditor.text)
        assertEquals(1, draftEditor.insertCallCount)
        assertEquals(0, draftEditor.replaceCallCount)
        assertTrue(draftCtrl.undoBackfill())
        assertEquals("下周发布延迟两天。", draftEditor.text)

        // 3. Selection -> REPLACE_SELECTION ("替换选中") with live check and safe degradation
        val selEditor = FakeEditorBridge(text = "前言：太复杂了。后文", selStart = 3, selEnd = 7)
        val selCtrl = AskSilanController(
            backendProvider = { backend },
            editorBridge = selEditor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )
        selCtrl.onEditorChanged(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"),
            configured = true,
            initialSelStart = 3,
            initialSelEnd = 7,
        )
        selCtrl.onMarkTapped()
        val selMenu = selCtrl.state.panel as AskSilanPanelState.Visible
        assertEquals(AskFieldMode.SELECTION, selMenu.fieldMode)
        assertEquals(AskBackfillMode.REPLACE_SELECTION, selMenu.backfillMode)
        assertEquals("替换选中", selMenu.primaryActionLabel)
        assertTrue(selMenu.contextPreview.contains("已选"))
        assertEquals(AskSilanController.buildQuickCommands(AskFieldMode.SELECTION, hasClipboard = false), selMenu.quickCommands)

        selCtrl.selectQuickCommand(selMenu.quickCommands.first())
        val selReq = backend.calls.last().request as AiTaskRequest.AskSilan
        assertEquals("太复杂了", selReq.selectedText)
        backend.calls.last().listener.onComplete(AiCompletedResult("略显繁琐", ttftMs = 70, totalMs = 150))

        assertTrue(selCtrl.applyBackfill())
        assertEquals("前言：略显繁琐。后文", selEditor.text)
        assertEquals(1, selEditor.replaceCallCount)
        assertTrue(selCtrl.undoBackfill())
        assertEquals("前言：太复杂了。后文", selEditor.text)

        // Selection drift before backfill -> refuses blind overwrite and switches to safe cursor insert
        selEditor.setContent("前缀选中原文后缀", 2, 6)
        selCtrl.onSelectionChanged(2, 6, "选中原文")
        selCtrl.onMarkTapped()
        selCtrl.selectQuickCommand("帮我润色得更自然")
        backend.calls.last().listener.onComplete(AiCompletedResult("更自然的表达", ttftMs = 60, totalMs = 120))
        selEditor.moveCursor(8) // host selection changed silently
        assertFalse(selCtrl.applyBackfill())
        val degraded = selCtrl.state.panel as AskSilanPanelState.Visible
        assertTrue(degraded.selectionChanged)
        assertEquals("插入光标处", degraded.primaryActionLabel)
        assertEquals("前缀选中原文后缀", selEditor.text)

        // Second tap explicitly inserts at cursor
        assertTrue(selCtrl.applyBackfill())
        assertEquals("前缀选中原文后缀更自然的表达", selEditor.text)
    }

    @Test
    fun instructionBufferRoutesTypingWithoutLeakingToHostAndRestoresCleanlyOnExit() {
        val editor = FakeEditorBridge(text = "宿主原文", selStart = 4, selEnd = 4)
        val clipboard = FakeClipboardBridge(hasRecent = true, readResult = AskClipboardReadResult.Text("周四有空吗"))
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )

        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"), configured = true)
        controller.onMarkTapped()
        val hostMutationsBefore = editor.insertCallCount + editor.replaceCallCount

        // Enter instruction typing mode
        controller.enterInstructionTyping()
        assertTrue(controller.isInstructionTyping)
        assertFalse(controller.isPanelVisible)
        assertFalse(controller.canSubmitInstruction)

        // Blank submit is a no-op
        assertFalse(controller.submitInstruction())
        assertEquals(0, backend.calls.size)

        // Rime preedit + candidate commit + cursor scrub + delete + emoji surrogate safety
        assertTrue(controller.setInstructionComposing("hui ta"))
        val typingComposing = controller.state.bar as AskSilanBarState.InstructionTyping
        assertEquals("hui ta", typingComposing.composing)
        assertTrue(controller.canSubmitInstruction)

        assertTrue(controller.commitInstructionText("回他周四可以"))
        assertTrue(controller.commitInstructionText("😊"))
        assertTrue(controller.deleteInstructionBackward()) // removes whole emoji code point
        assertTrue(controller.moveInstructionCursor(-2))
        assertTrue(controller.commitInstructionText("下午"))
        val typingMid = controller.state.bar as AskSilanBarState.InstructionTyping
        assertEquals("回他周四下午", typingMid.textBeforeCursor)
        assertEquals("可以", typingMid.textAfterCursor)

        // Nothing leaked to the host editor!
        assertEquals("宿主原文", editor.text)
        assertEquals(hostMutationsBefore, editor.insertCallCount + editor.replaceCallCount)

        // Exit back to menu preserves typed draft and stops instruction routing
        controller.exitInstructionTyping(returnToMenu = true)
        assertFalse(controller.isInstructionTyping)
        assertTrue(controller.isPanelVisible)
        assertFalse(controller.commitInstructionText("should-not-capture"))
        val returnedMenu = controller.state.panel as AskSilanPanelState.Visible
        assertEquals("回他周四下午可以", returnedMenu.instructionDraft)

        // Re-enter instruction typing -> retains draft -> submit dispatches AskSilan request
        controller.enterInstructionTyping()
        assertEquals("回他周四下午可以", controller.instructionBuffer.text)
        assertTrue(controller.submitInstruction())
        assertFalse(controller.isInstructionTyping)
        assertTrue(controller.isPanelVisible)
        assertEquals(1, backend.calls.size)
        val req = backend.calls.single().request as AiTaskRequest.AskSilan
        assertEquals("回他周四下午可以", req.instruction)
        assertNull(req.quotedClipboard)
        assertEquals("宿主原文", editor.text)
    }

    @Test
    fun streamingAlternativeShorterCitationsAndCancelOnCloseOrFinish() {
        val editor = FakeEditorBridge()
        val clipboard = FakeClipboardBridge(hasRecent = false)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val loggedMetrics = mutableListOf<String>()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
            metricsLogger = AiMetricsLogger(enabled = true) { _, msg -> loggedMetrics.add(msg) },
        )

        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"), configured = true)
        controller.onMarkTapped()
        controller.selectQuickCommand("写一段约时间的消息")

        val call1 = backend.calls[0]
        assertEquals(AskSilanPanelState.Visible.Stage.LOADING, (controller.state.panel as AskSilanPanelState.Visible).stage)

        // Streaming chunks
        call1.listener.onDelta("周四下午")
        call1.listener.onDelta("有空过一下方案吗？")
        val streaming = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.STREAMING, streaming.stage)
        assertEquals("周四下午有空过一下方案吗？", streaming.streamingText)
        assertFalse(streaming.canBackfill)
        assertFalse(streaming.canRefine)

        // Complete with formatting drift -> sanitized, citations slot remains empty in M3
        call1.listener.onComplete(
            AiCompletedResult(
                fullText = "回复如下：\n「周四下午有空一起过一下方案吗？」",
                citations = emptyList(),
                ttftMs = 110,
                totalMs = 300,
            ),
        )
        val ready1 = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.READY, ready1.stage)
        assertEquals("周四下午有空一起过一下方案吗？", ready1.currentDraft)
        assertTrue(ready1.citations.isEmpty())
        assertTrue(ready1.canBackfill)
        assertTrue(ready1.canRefine)

        // "换个说法" -> makeShorter = false, previousDraft = draft1 (with citations)
        controller.regenerateAlternative()
        val reqAlt = backend.calls[1].request as AiTaskRequest.AskSilan
        assertEquals("周四下午有空一起过一下方案吗？", reqAlt.previousDraft)
        assertFalse(reqAlt.makeShorter)
        backend.calls[1].listener.onComplete(
            AiCompletedResult(
                fullText = "周四下午方便聊聊方案吗？",
                citations = listOf("日程：周四 14:00–15:30 产品周会"),
                ttftMs = 90,
                totalMs = 220,
            ),
        )
        assertEquals(
            listOf("日程：周四 14:00–15:30 产品周会"),
            (controller.state.panel as AskSilanPanelState.Visible).citations,
        )

        // "短一点" -> makeShorter = true, previousDraft = draft2
        controller.makeShorter()
        val reqShort = backend.calls[2].request as AiTaskRequest.AskSilan
        assertEquals("周四下午方便聊聊方案吗？", reqShort.previousDraft)
        assertTrue(reqShort.makeShorter)
        backend.calls[2].listener.onComplete(AiCompletedResult("周四下午过方案？", ttftMs = 70, totalMs = 180))

        val ready3 = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(3, ready3.drafts.size)
        assertEquals(2, ready3.currentDraftIndex)
        assertTrue(ready3.canSwitchVersion)
        assertTrue(ready3.citations.isEmpty())

        // Navigate back to previous variant -> restores that draft's citations
        controller.switchDraft(-1)
        val switched = controller.state.panel as AskSilanPanelState.Visible
        assertEquals("周四下午方便聊聊方案吗？", switched.currentDraft)
        assertEquals(listOf("日程：周四 14:00–15:30 产品周会"), switched.citations)

        // Trigger another request and close panel mid-flight -> must cancel immediately
        controller.regenerateAlternative()
        val inFlightOnClose = backend.calls[3]
        assertFalse(inFlightOnClose.cancelled)
        controller.closePanel()
        assertTrue(inFlightOnClose.cancelled)
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)
        assertEquals(AskSilanBarState.Hidden, controller.state.bar)

        // Late response after close must be ignored
        inFlightOnClose.listener.onComplete(AiCompletedResult("迟到草稿", ttftMs = 20, totalMs = 40))
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)

        // Re-open, start request, then finish input view -> must cancel immediately
        controller.onMarkTapped()
        controller.selectQuickCommand("礼貌催一下进度")
        val inFlightOnFinish = backend.calls[4]
        controller.onInputViewFinished()
        assertTrue(inFlightOnFinish.cancelled)
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)

        // Verify metrics never log any user or model text
        controller.onMarkTapped()
        controller.selectQuickCommand("请假或晚点到的说明")
        backend.calls[5].listener.onComplete(AiCompletedResult("机密测试正文不可入日志", ttftMs = 40, totalMs = 90))
        assertTrue(controller.applyBackfill())
        assertTrue(loggedMetrics.isNotEmpty())
        assertTrue(loggedMetrics.all { !it.contains("机密测试正文") && !it.contains("请假") })
    }

    @Test
    fun errorStateSupportsRetryAndRecoveryToPreviousDraft() {
        val editor = FakeEditorBridge()
        val clipboard = FakeClipboardBridge(hasRecent = false)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onMarkTapped()
        controller.selectQuickCommand("写一段感谢回复")
        backend.calls.last().listener.onComplete(AiCompletedResult("非常感谢你的帮忙！", ttftMs = 40, totalMs = 90))

        controller.makeShorter()
        backend.calls.last().listener.onError(AiError.Timeout("ttft"))
        val errPanel = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.ERROR, errPanel.stage)
        assertEquals("重试", errPanel.primaryActionLabel)
        assertTrue(errPanel.canReturnToDraftFromError)

        // Retry preserves makeShorter & previousDraft
        controller.retry()
        val retryReq = backend.calls.last().request as AiTaskRequest.AskSilan
        assertTrue(retryReq.makeShorter)
        assertEquals("非常感谢你的帮忙！", retryReq.previousDraft)

        // Error again -> recover previous draft without network call
        backend.calls.last().listener.onError(AiError.NetworkOffline())
        val callsBeforeRecover = backend.calls.size
        controller.switchDraft(-1)
        val recovered = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.READY, recovered.stage)
        assertEquals("非常感谢你的帮忙！", recovered.currentDraft)
        assertEquals(callsBeforeRecover, backend.calls.size)
    }

    @Test
    fun voiceInstructionStreamsInHearingAndGeneratesDirectlySkippingPolish() {
        val editor = FakeEditorBridge(text = "宿主原文", selStart = 4, selEnd = 4)
        val clipboard = FakeClipboardBridge(
            hasRecent = true,
            readResult = AskClipboardReadResult.Text("周四下午有空吗？想跟你过一下新版方案"),
        )
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )

        controller.onEditorChanged(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"),
            configured = true,
        )
        controller.onMarkTapped()
        assertTrue(controller.toggleClipboardQuote())
        val mutationsBefore = editor.insertCallCount + editor.replaceCallCount

        // Holding pmic enters HEARING stage with live streaming instruction preview.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                willPolish = false,
                phase = VoicePhase.Listening(
                    target = VoiceTarget.ASK_PANEL,
                    partialText = "帮我回他周四可以",
                    rmsLevel = 0.62f,
                    willPolish = false,
                ),
            ),
        )
        assertTrue(controller.isHearing)
        val hearing = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.HEARING, hearing.stage)
        assertEquals("帮我回他周四可以", hearing.hearingText)
        assertEquals(0.62f, hearing.hearingRmsLevel, 0.001f)
        assertFalse(hearing.hearingCancelPending)
        assertFalse(hearing.hearingFlushing)
        // Zero content logging: toString must never include the spoken transcript.
        assertFalse(hearing.toString().contains("帮我回他周四可以"))

        // Tapping menu actions while actively hearing is ignored.
        assertFalse(controller.toggleClipboardQuote())
        controller.enterInstructionTyping()
        assertTrue(controller.isHearing)
        controller.selectQuickCommand("帮我礼貌回复")
        assertEquals(0, backend.calls.size)

        // Release enters flushing inside HEARING without mutating host editor.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                willPolish = false,
                phase = VoicePhase.Flushing(
                    target = VoiceTarget.ASK_PANEL,
                    partialText = "嗯，帮我回他周四可以，四点半以后行",
                ),
            ),
        )
        val flushing = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.HEARING, flushing.stage)
        assertTrue(flushing.hearingFlushing)

        // VoiceController emits Idle then delivers raw transcript directly to AskSilanController.
        controller.onVoiceUiStateChanged(VoiceUiState(micVisible = true, willPolish = false, phase = VoicePhase.Idle))
        assertTrue(controller.submitVoiceInstruction("嗯，帮我回他周四可以，四点半以后行"))

        val loading = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.LOADING, loading.stage)
        assertEquals("嗯，帮我回他周四可以，四点半以后行", loading.activeInstruction)
        assertEquals(1, backend.calls.size)
        val req = backend.calls.single().request
        assertTrue("Voice instruction must skip VoicePolish and dispatch AskSilan directly", req is AiTaskRequest.AskSilan)
        val askReq = req as AiTaskRequest.AskSilan
        assertEquals("嗯，帮我回他周四可以，四点半以后行", askReq.instruction)
        assertEquals("周四下午有空吗？想跟你过一下新版方案", askReq.quotedClipboard)
        assertEquals("宿主原文", editor.text)
        assertEquals(mutationsBefore, editor.insertCallCount + editor.replaceCallCount)

        // Direct submitVoiceInstruction from HEARING stage also works cleanly.
        controller.returnToMenu()
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.Listening(target = VoiceTarget.ASK_PANEL, partialText = "帮我写请假说明"),
            ),
        )
        assertTrue(controller.submitVoiceInstruction("  帮我写请假说明  "))
        assertEquals(2, backend.calls.size)
        assertEquals("帮我写请假说明", (backend.calls.last().request as AiTaskRequest.AskSilan).instruction)
    }

    @Test
    fun voiceSlideUpCancelAndResumeReturnsToMenuWithoutGenerating() {
        val editor = FakeEditorBridge(text = "宿主原文", selStart = 4, selEnd = 4)
        val clipboard = FakeClipboardBridge(hasRecent = false)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )

        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onMarkTapped()

        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.Listening(target = VoiceTarget.ASK_PANEL, partialText = "帮我推迟会议", rmsLevel = 0.5f),
            ),
        )
        assertTrue(controller.isHearing)

        // Slide up >= 48dp -> CancelPending inside HEARING.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.CancelPending(target = VoiceTarget.ASK_PANEL, partialText = "帮我推迟会议"),
            ),
        )
        val cancelPending = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.HEARING, cancelPending.stage)
        assertTrue(cancelPending.hearingCancelPending)
        assertEquals("帮我推迟会议", cancelPending.hearingText)

        // Drag back down -> resumes HEARING without losing partial text.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.Listening(target = VoiceTarget.ASK_PANEL, partialText = "帮我推迟会议到下周", rmsLevel = 0.4f),
            ),
        )
        val resumed = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.HEARING, resumed.stage)
        assertFalse(resumed.hearingCancelPending)
        assertEquals("帮我推迟会议到下周", resumed.hearingText)

        // Slide up again and release -> VoiceController emits Notice("已取消") then Idle.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.CancelPending(target = VoiceTarget.ASK_PANEL, partialText = "帮我推迟会议到下周"),
            ),
        )
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.Notice("已取消"),
            ),
        )
        val afterCancel = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.ASK_MENU, afterCancel.stage)
        assertEquals("", afterCancel.hearingText)
        assertFalse(afterCancel.hearingCancelPending)
        assertEquals("已取消", afterCancel.voiceGuidance?.message)
        assertEquals(0, backend.calls.size)
        assertEquals("宿主原文", editor.text)

        controller.onVoiceUiStateChanged(VoiceUiState(micVisible = true, phase = VoicePhase.Idle))
        assertNull((controller.state.panel as AskSilanPanelState.Visible).voiceGuidance)
    }

    @Test
    fun emptyVoiceTranscriptNeverTriggersGeneration() {
        val editor = FakeEditorBridge()
        val clipboard = FakeClipboardBridge(hasRecent = false)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
        )

        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onMarkTapped()

        // 1. Empty ASR flush produces Notice("没听清") and returns cleanly to ASK_MENU.
        controller.onVoiceUiStateChanged(
            VoiceUiState(micVisible = true, phase = VoicePhase.Listening(target = VoiceTarget.ASK_PANEL)),
        )
        controller.onVoiceUiStateChanged(
            VoiceUiState(micVisible = true, phase = VoicePhase.Flushing(target = VoiceTarget.ASK_PANEL)),
        )
        controller.onVoiceUiStateChanged(
            VoiceUiState(micVisible = true, phase = VoicePhase.Notice("没听清")),
        )
        val menuAfterEmpty = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.ASK_MENU, menuAfterEmpty.stage)
        assertEquals("没听清", menuAfterEmpty.voiceGuidance?.message)
        assertEquals(0, backend.calls.size)

        // 2. Direct blank calls to submitVoiceInstruction never dispatch AI and exit HEARING.
        controller.onVoiceUiStateChanged(
            VoiceUiState(micVisible = true, phase = VoicePhase.Listening(target = VoiceTarget.ASK_PANEL)),
        )
        assertTrue(controller.isHearing)
        assertFalse(controller.submitVoiceInstruction(""))
        assertEquals(AskSilanPanelState.Visible.Stage.ASK_MENU, (controller.state.panel as AskSilanPanelState.Visible).stage)
        assertFalse(controller.submitVoiceInstruction("   \n\t "))
        assertEquals(0, backend.calls.size)
    }

    @Test
    fun permissionAndModelGuidanceHandControlBackToPanelCleanly() {
        val editor = FakeEditorBridge()
        val clipboard = FakeClipboardBridge(hasRecent = false)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        var cancelVoiceCount = 0
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
            onCancelVoice = { cancelVoiceCount++ },
        )

        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onMarkTapped()

        // Permission required (first time) -> inline "[去授权]" prompt in ASK_MENU.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.PermissionRequired(
                    status = VoicePermissionStatus.NOT_REQUESTED,
                    target = VoiceTarget.ASK_PANEL,
                ),
            ),
        )
        val permPrompt = (controller.state.panel as AskSilanPanelState.Visible).voiceGuidance!!
        assertEquals("去授权", permPrompt.actionLabel)
        assertEquals(AskVoiceGuidanceAction.REQUEST_PERMISSION, permPrompt.action)
        assertTrue(permPrompt.showDismiss)

        // Permanently denied -> "[去系统设置]" prompt.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.PermissionRequired(
                    status = VoicePermissionStatus.PERMANENTLY_DENIED,
                    target = VoiceTarget.ASK_PANEL,
                ),
            ),
        )
        assertEquals("去系统设置", (controller.state.panel as AskSilanPanelState.Visible).voiceGuidance?.actionLabel)

        // Granted -> model missing on Wi-Fi -> "[去下载]" prompt.
        val modelBytes = VoiceModelManifest.DEFAULT.totalBytes
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.ModelDownloadConfirm(
                    target = VoiceTarget.ASK_PANEL,
                    modelBytes = modelBytes,
                    isMeteredNetwork = false,
                ),
            ),
        )
        val wifiPrompt = (controller.state.panel as AskSilanPanelState.Visible).voiceGuidance!!
        assertEquals("去下载", wifiPrompt.actionLabel)
        assertEquals(AskVoiceGuidanceAction.CONFIRM_DOWNLOAD, wifiPrompt.action)

        // Metered network -> "[仍要下载]".
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.ModelDownloadConfirm(
                    target = VoiceTarget.ASK_PANEL,
                    modelBytes = modelBytes,
                    isMeteredNetwork = true,
                ),
            ),
        )
        assertEquals("仍要下载", (controller.state.panel as AskSilanPanelState.Visible).voiceGuidance?.actionLabel)

        // Download in progress -> progress fraction + "[取消]".
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.ModelDownloading(
                    downloadedBytes = (modelBytes * 42L) / 100L,
                    totalBytes = modelBytes,
                    progressPercent = 42,
                    verifying = false,
                ),
            ),
        )
        val dlGuidance = (controller.state.panel as AskSilanPanelState.Visible).voiceGuidance!!
        assertTrue(dlGuidance.isDownloading)
        assertEquals(0.42f, dlGuidance.downloadProgressFraction!!, 0.001f)
        assertEquals(AskVoiceGuidanceAction.CANCEL_DOWNLOAD, dlGuidance.action)

        // Download completes -> ready notice -> Idle hands control cleanly back to panel for voice capture.
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.Notice("语音模型已就绪 · 按住麦克风说话"),
            ),
        )
        assertEquals("语音模型已就绪 · 按住麦克风说话", (controller.state.panel as AskSilanPanelState.Visible).voiceGuidance?.message)
        controller.onVoiceUiStateChanged(VoiceUiState(micVisible = true, phase = VoicePhase.Idle))
        val cleanMenu = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.ASK_MENU, cleanMenu.stage)
        assertNull(cleanMenu.voiceGuidance)

        // Immediately speaking after readiness succeeds cleanly.
        controller.onVoiceUiStateChanged(
            VoiceUiState(micVisible = true, phase = VoicePhase.Listening(target = VoiceTarget.ASK_PANEL, partialText = "帮我润色")),
        )
        assertTrue(controller.isHearing)
        assertTrue(controller.submitVoiceInstruction("帮我润色"))
        assertEquals(1, backend.calls.size)
        assertEquals(0, cancelVoiceCount)
    }

    @Test
    fun closePanelDuringHearingOrPromptCancelsVoice() {
        val editor = FakeEditorBridge()
        val clipboard = FakeClipboardBridge(hasRecent = false)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        var cancelVoiceCount = 0
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
            onCancelVoice = { cancelVoiceCount++ },
        )

        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)

        // 1. Closing while actively HEARING cancels voice immediately.
        controller.onMarkTapped()
        controller.onVoiceUiStateChanged(
            VoiceUiState(micVisible = true, phase = VoicePhase.Listening(target = VoiceTarget.ASK_PANEL, partialText = "未说完")),
        )
        assertTrue(controller.isHearing)
        controller.closePanel()
        assertEquals(1, cancelVoiceCount)
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)
        assertEquals(0, backend.calls.size)

        // 2. Closing while showing a permission prompt clears voice prompt state.
        controller.onVoiceUiStateChanged(VoiceUiState(micVisible = true, phase = VoicePhase.Idle))
        controller.onMarkTapped()
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.PermissionRequired(VoicePermissionStatus.NOT_REQUESTED, VoiceTarget.ASK_PANEL),
            ),
        )
        controller.closePanel()
        assertEquals(2, cancelVoiceCount)
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)

        // 3. Closing during background model download preserves the download (does not cancel voice).
        val modelBytes = VoiceModelManifest.DEFAULT.totalBytes
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.ModelDownloading(
                    downloadedBytes = modelBytes / 2,
                    totalBytes = modelBytes,
                    progressPercent = 50,
                ),
            ),
        )
        controller.onMarkTapped()
        assertTrue((controller.state.panel as AskSilanPanelState.Visible).voiceGuidance?.isDownloading == true)
        controller.closePanel()
        assertEquals(2, cancelVoiceCount)
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)

        // 4. onInputViewFinished while HEARING (including latched) cancels voice too.
        controller.onVoiceUiStateChanged(VoiceUiState(micVisible = true, phase = VoicePhase.Idle))
        controller.onMarkTapped()
        controller.onVoiceUiStateChanged(
            VoiceUiState(
                micVisible = true,
                phase = VoicePhase.Listening(
                    target = VoiceTarget.ASK_PANEL,
                    partialText = "半句",
                    mode = VoiceListeningMode.LATCHED,
                ),
            ),
        )
        assertEquals(
            VoiceListeningMode.LATCHED,
            (controller.state.panel as AskSilanPanelState.Visible).hearingMode,
        )
        controller.onInputViewFinished()
        assertEquals(3, cancelVoiceCount)
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)
    }

    @Test
    fun multiTurnChatPersistsWithinEditorSupportsFollowUpsPerTurnActionsAndResetsOnNewChatOrAppSwitch() {
        val editor = FakeEditorBridge(text = "", selStart = 0, selEnd = 0)
        val clipboard = FakeClipboardBridge(hasRecent = false)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val copiedTexts = mutableListOf<String>()
        val controller = AskSilanController(
            backendProvider = { backend },
            editorBridge = editor,
            clipboardBridge = clipboard,
            scheduler = scheduler,
            onCopyText = { text ->
                copiedTexts.add(text)
                true
            },
        )

        val wechatSignal = EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm")
        controller.onEditorChanged(wechatSignal, configured = true)
        controller.onMarkTapped()

        // Turn 1
        controller.selectQuickCommand("写一段约时间的消息")
        val req1 = backend.calls[0].request as AiTaskRequest.AskSilan
        assertTrue(req1.conversationHistory.isEmpty())
        backend.calls[0].listener.onComplete(
            AiCompletedResult(
                fullText = "周四下午四点半方便一起过一下方案吗？",
                citations = listOf("日程：周四 14:00–15:30 产品周会"),
                ttftMs = 60,
                totalMs = 150,
            ),
        )
        val afterTurn1 = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(2, afterTurn1.messages.size)
        assertEquals(AskChatRole.USER, afterTurn1.messages[0].role)
        assertEquals(AskChatRole.ASSISTANT, afterTurn1.messages[1].role)
        val turn1AssistantId = afterTurn1.messages[1].id

        // Turn 2 via follow-up typing right from READY (input buffer starts empty for follow-up!)
        controller.enterInstructionTyping()
        assertTrue(controller.isInstructionTyping)
        assertEquals("", controller.instructionBuffer.text)
        assertTrue(controller.commitInstructionText("语气再口语一点，改成周五"))
        assertTrue(controller.submitInstruction())

        val req2 = backend.calls[1].request as AiTaskRequest.AskSilan
        assertEquals("语气再口语一点，改成周五", req2.instruction)
        assertEquals(
            listOf(
                AskChatTurn(AskChatRole.USER, "写一段约时间的消息"),
                AskChatTurn(AskChatRole.ASSISTANT, "周四下午四点半方便一起过一下方案吗？"),
            ),
            req2.conversationHistory,
        )
        backend.calls[1].listener.onComplete(
            AiCompletedResult(fullText = "周五下午四点半有空聊聊方案不？", ttftMs = 50, totalMs = 130),
        )
        val afterTurn2 = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(4, afterTurn2.messages.size)
        assertEquals(2, afterTurn2.userTurnCount)

        // Turn 3 via voice follow-up directly from READY
        assertTrue(controller.submitVoiceInstruction("翻译成英文"))
        val req3 = backend.calls[2].request as AiTaskRequest.AskSilan
        assertEquals(4, req3.conversationHistory.size)
        assertEquals("周五下午四点半有空聊聊方案不？", req3.conversationHistory.last().text)
        backend.calls[2].listener.onComplete(
            AiCompletedResult(fullText = "Are you free at 4:30 PM on Friday to go over the proposal?", ttftMs = 50, totalMs = 120),
        )

        // Per-message copy shows transient copied badge without closing panel
        assertTrue(controller.copyMessage(turn1AssistantId))
        assertEquals(listOf("周四下午四点半方便一起过一下方案吗？"), copiedTexts)
        assertEquals(turn1AssistantId, (controller.state.panel as AskSilanPanelState.Visible).copiedMessageId)
        scheduler.advanceBy(AskSilanController.COPY_FEEDBACK_TIMEOUT_MS)
        assertNull((controller.state.panel as AskSilanPanelState.Visible).copiedMessageId)

        // Close and reopen in same editor -> conversation memory is preserved!
        controller.closePanel()
        assertEquals(AskSilanPanelState.Hidden, controller.state.panel)
        controller.onMarkTapped()
        val reopened = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.READY, reopened.stage)
        assertEquals(6, reopened.messages.size)

        // Per-message backfill of Turn 1 reply (not just latest Turn 3!)
        assertTrue(controller.applyBackfill(messageId = turn1AssistantId))
        assertEquals("周四下午四点半方便一起过一下方案吗？", editor.text)

        // Reopen & explicit "新对话" clears history
        controller.onMarkTapped()
        assertEquals(6, (controller.state.panel as AskSilanPanelState.Visible).messages.size)
        controller.startNewConversation()
        val cleared = controller.state.panel as AskSilanPanelState.Visible
        assertEquals(AskSilanPanelState.Visible.Stage.ASK_MENU, cleared.stage)
        assertTrue(cleared.messages.isEmpty())

        // Cross-app editor switch clears memory for strict privacy isolation
        controller.selectQuickCommand("写一段感谢回复")
        backend.calls[3].listener.onComplete(AiCompletedResult("非常感谢！", ttftMs = 30, totalMs = 80))
        assertEquals(2, (controller.state.panel as AskSilanPanelState.Visible).messages.size)
        controller.onEditorChanged(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.google.android.gm"),
            configured = true,
        )
        controller.onMarkTapped()
        assertTrue((controller.state.panel as AskSilanPanelState.Visible).messages.isEmpty())
    }

    private class FakeAiBackend : AiBackend {
        data class RecordedCall(
            val request: AiTaskRequest,
            val listener: AiStreamListener,
            var cancelled: Boolean = false,
        )

        override val id: String = "fake"
        override val capabilities: AiCapabilities = AiCapabilities()
        val calls = mutableListOf<RecordedCall>()

        override fun stream(request: AiTaskRequest, listener: AiStreamListener): AiCallHandle {
            val recorded = RecordedCall(request, listener)
            calls.add(recorded)
            return object : AiCallHandle {
                override fun cancel() {
                    recorded.cancelled = true
                }
            }
        }

        override fun healthCheck(onResult: (Result<AiHealthStatus>) -> Unit): AiCallHandle =
            object : AiCallHandle {
                override fun cancel() = Unit
            }
    }

    private class FakeClipboardBridge(
        var hasRecent: Boolean = false,
        var readResult: AskClipboardReadResult = AskClipboardReadResult.Empty,
    ) : AskSilanClipboardBridge {
        var metadataCheckCount = 0
        var readCount = 0

        override fun hasRecentTextClip(maxAgeMs: Long): Boolean {
            metadataCheckCount++
            return hasRecent
        }

        override fun readRecentTextClip(maxAgeMs: Long, maxChars: Int): AskClipboardReadResult {
            readCount++
            return readResult
        }
    }

    private class FakeEditorBridge(
        var text: String = "",
        var selStart: Int = 0,
        var selEnd: Int = 0,
    ) : AskSilanEditorBridge {
        var readCount = 0
        var replaceCallCount = 0
        var insertCallCount = 0

        fun setContent(newText: String, start: Int, end: Int) {
            text = newText
            selStart = start
            selEnd = end
        }

        fun moveCursor(pos: Int) {
            selStart = pos
            selEnd = pos
        }

        override fun getSelectedText(): String? {
            readCount++
            if (selStart == selEnd) return null
            val s = minOf(selStart, selEnd).coerceIn(0, text.length)
            val e = maxOf(selStart, selEnd).coerceIn(0, text.length)
            return if (s < e) text.substring(s, e) else null
        }

        override fun getTextBeforeCursor(maxChars: Int): String {
            readCount++
            val start = minOf(selStart, selEnd).coerceIn(0, text.length)
            val from = (start - maxChars).coerceAtLeast(0)
            return text.substring(from, start)
        }

        override fun getTextAfterCursor(maxChars: Int): String {
            readCount++
            val end = maxOf(selStart, selEnd).coerceIn(0, text.length)
            val to = (end + maxChars).coerceAtMost(text.length)
            return text.substring(end, to)
        }

        override fun replaceSelection(newText: String): Boolean {
            replaceCallCount++
            val s = minOf(selStart, selEnd).coerceIn(0, text.length)
            val e = maxOf(selStart, selEnd).coerceIn(0, text.length)
            text = text.substring(0, s) + newText + text.substring(e)
            selStart = s + newText.length
            selEnd = selStart
            return true
        }

        override fun insertAtCursor(text: String): Boolean {
            insertCallCount++
            val s = minOf(selStart, selEnd).coerceIn(0, this.text.length)
            val e = maxOf(selStart, selEnd).coerceIn(0, this.text.length)
            this.text = this.text.substring(0, s) + text + this.text.substring(e)
            selStart = s + text.length
            selEnd = selStart
            return true
        }

        override fun undoBackfill(insertedText: String, originalText: String): Boolean {
            val start = minOf(selStart, selEnd).coerceIn(0, text.length)
            val from = (start - insertedText.length).coerceAtLeast(0)
            if (text.substring(from, start) != insertedText) return false
            text = text.substring(0, from) + originalText + text.substring(start)
            selStart = from + originalText.length
            selEnd = selStart
            return true
        }
    }

    private class FakeScheduler : AskSilanScheduler {
        private data class ScheduledTask(
            val dueAtMs: Long,
            val token: Runnable,
            var cancelled: Boolean = false,
        )

        private var nowMs: Long = 0L
        private val tasks = mutableListOf<ScheduledTask>()

        override fun postMain(action: () -> Unit) {
            action()
        }

        override fun postDelayed(delayMs: Long, action: () -> Unit): Runnable {
            val token = Runnable { action() }
            tasks.add(ScheduledTask(dueAtMs = nowMs + delayMs, token = token))
            return token
        }

        override fun cancel(token: Runnable) {
            tasks.filter { it.token === token }.forEach { it.cancelled = true }
        }

        fun advanceBy(deltaMs: Long) {
            nowMs += deltaMs
            while (true) {
                val next = tasks
                    .filter { !it.cancelled && it.dueAtMs <= nowMs }
                    .minByOrNull { it.dueAtMs }
                    ?: break
                tasks.remove(next)
                next.token.run()
            }
        }
    }
}
