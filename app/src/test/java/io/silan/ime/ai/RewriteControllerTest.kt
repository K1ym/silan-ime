package io.silan.ime.ai

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RewriteControllerTest {

    @Test
    fun unconfiguredAiNeverShowsRewriteEntry() {
        val editor = FakeEditorBridge(text = "今天天气很好", selStart = 0, selEnd = 6)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )

        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"), configured = false)
        controller.onSelectionChanged(0, 6, "今天天气很好")

        assertEquals(RewriteBarState.Hidden, controller.state.bar)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)

        controller.startRewrite(RewriteAction.POLISH)
        assertEquals(0, backend.calls.size)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
    }

    @Test
    fun sensitiveAndNumericEditorsBlockRewriteCompletely() {
        val blockedSignals = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, imeOptions = EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.onepassword.android"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = "请输入短信验证码"),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER),
            EditorSignal(inputType = InputType.TYPE_CLASS_PHONE),
            EditorSignal(inputType = InputType.TYPE_CLASS_DATETIME),
        )

        val editor = FakeEditorBridge(text = "这是一段选中文字", selStart = 0, selEnd = 8)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )

        for (signal in blockedSignals) {
            controller.onEditorChanged(signal, configured = true)
            controller.onSelectionChanged(0, 8, "这是一段选中文字")
            assertEquals("Expected bar hidden for $signal", RewriteBarState.Hidden, controller.state.bar)
            assertEquals("Expected panel hidden for $signal", RewritePanelState.Hidden, controller.state.panel)
        }
    }

    @Test
    fun selectionLengthBoundsAndNullSelectedTextAreHandled() {
        val editor = FakeEditorBridge()
        val scheduler = FakeScheduler()
        val controller = RewriteController(
            backendProvider = { FakeAiBackend() },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)

        // Single char or whitespace-only -> hidden
        controller.onSelectionChanged(0, 1, "好")
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
        controller.onSelectionChanged(0, 4, "   \n")
        assertEquals(RewriteBarState.Hidden, controller.state.bar)

        // WebView quirk: selStart != selEnd but getSelectedText returns null -> hidden
        controller.onSelectionChanged(0, 10, null)
        assertEquals(RewriteBarState.Hidden, controller.state.bar)

        // Valid 2..1000 chars -> Actions
        controller.onSelectionChanged(0, 2, "你好")
        assertEquals(RewriteBarState.Actions(), controller.state.bar)

        // Exceeds 1000 chars -> SelectionTooLong notice
        val tooLong = "字".repeat(1001)
        controller.onSelectionChanged(0, 1001, tooLong)
        assertEquals(RewriteBarState.SelectionTooLong(1000), controller.state.bar)

        // Collapsing selection clears bar
        controller.onSelectionChanged(5, 5, null)
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
    }

    @Test
    fun streamingReplaceAndUndoFullLifecycle() {
        val editor = FakeEditorBridge(
            text = "前言：我觉得这个方案有点太复杂了。后文",
            selStart = 3,
            selEnd = 16,
        )
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val metrics = mutableListOf<String>()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
            metricsLogger = AiMetricsLogger(enabled = true) { _, msg -> metrics.add(msg) },
        )

        controller.onEditorChanged(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"),
            configured = true,
        )
        controller.onSelectionChanged(3, 16, editor.getSelectedText())
        assertEquals(RewriteBarState.Actions(), controller.state.bar)

        controller.startRewrite(RewriteAction.POLISH)
        assertEquals(1, backend.calls.size)
        val call = backend.calls[0]
        val req = call.request as AiTaskRequest.Rewrite
        assertEquals(AppScene.CHAT, req.context.scene)
        assertNull(req.context.localPackageHint)
        assertEquals("前言：", req.context.textBeforeCursor)
        assertEquals("。后文", req.context.textAfterCursor)

        // Initial LOADING state
        val loadingPanel = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewritePanelState.Visible.Phase.LOADING, loadingPanel.phase)
        assertFalse(loadingPanel.canReplace)

        // Streaming deltas
        call.listener.onDelta("我觉得这个")
        call.listener.onDelta("方案略复杂")
        val streamingPanel = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewritePanelState.Visible.Phase.STREAMING, streamingPanel.phase)
        assertEquals("我觉得这个方案略复杂", streamingPanel.streamingText)
        assertFalse(streamingPanel.canReplace)

        // Complete with formatting drift -> sanitized
        call.listener.onComplete(
            AiCompletedResult(
                fullText = "改写如下：\n\"我觉得这个方案略复杂，可以再简化\"",
                ttftMs = 120,
                totalMs = 450,
            ),
        )
        val readyPanel = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewritePanelState.Visible.Phase.READY, readyPanel.phase)
        assertEquals("我觉得这个方案略复杂，可以再简化", readyPanel.currentDraft)
        assertTrue(readyPanel.canReplace)

        // Apply replacement
        assertTrue(controller.applyPrimaryAction())
        assertEquals("前言：我觉得这个方案略复杂，可以再简化。后文", editor.text)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
        assertEquals(RewriteBarState.UndoAvailable("润色"), controller.state.bar)
        assertTrue(metrics.any { it.contains("accepted=true") && it.contains("action=polish") })

        // Host app fires async onUpdateSelection matching post-commit cursor -> undo bar must stay!
        val postCommitCursor = 3 + "我觉得这个方案略复杂，可以再简化".length
        controller.onSelectionChanged(postCommitCursor, postCommitCursor, null)
        assertEquals(RewriteBarState.UndoAvailable("润色"), controller.state.bar)

        // Undo restores exact original text
        assertTrue(controller.undoReplacement())
        assertEquals("前言：我觉得这个方案有点太复杂了。后文", editor.text)
        assertEquals(RewriteBarState.Notice("已恢复原文"), controller.state.bar)

        // Host async selection callback after undo does not clear the 2s notice prematurely
        val postUndoCursor = 3 + "我觉得这个方案有点太复杂了".length
        controller.onSelectionChanged(postUndoCursor, postUndoCursor, null)
        assertEquals(RewriteBarState.Notice("已恢复原文"), controller.state.bar)

        // After 2s notice clears automatically
        scheduler.advanceBy(RewriteController.NOTICE_TIMEOUT_MS)
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
    }

    @Test
    fun undoExpiresAfter15SecondsOrBeforeNextKeystroke() {
        val editor = FakeEditorBridge(text = "旧句子", selStart = 0, selEnd = 3)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 3, "旧句子")
        controller.startRewrite(RewriteAction.SHORTEN)
        backend.calls.last().listener.onComplete(AiCompletedResult("新句", ttftMs = 50, totalMs = 100))

        assertTrue(controller.applyPrimaryAction())
        assertEquals(RewriteBarState.UndoAvailable("缩短"), controller.state.bar)

        // 14.9s -> still available
        scheduler.advanceBy(RewriteController.UNDO_TIMEOUT_MS - 100)
        assertEquals(RewriteBarState.UndoAvailable("缩短"), controller.state.bar)

        // 15.0s -> expired
        scheduler.advanceBy(100)
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
        assertFalse(controller.undoReplacement())

        // Repeat and test expiry on next keystroke
        editor.setContent("第二句原文", 0, 5)
        controller.onSelectionChanged(0, 5, "第二句原文")
        controller.startRewrite(RewriteAction.POLISH)
        backend.calls.last().listener.onComplete(AiCompletedResult("第二句润色", ttftMs = 50, totalMs = 100))
        assertTrue(controller.applyPrimaryAction())
        assertEquals(RewriteBarState.UndoAvailable("润色"), controller.state.bar)

        controller.onUserTypingAction()
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
        assertFalse(controller.undoReplacement())
    }

    @Test
    fun selectionChangeMidRequestDegradesSafelyToInsertOrCopy() {
        val editor = FakeEditorBridge(text = "你好世界测试", selStart = 0, selEnd = 6)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 6, "你好世界测试")
        controller.startRewrite(RewriteAction.TRANSLATE)

        // User taps elsewhere in host app while streaming
        editor.moveCursor(2)
        controller.onSelectionChanged(2, 2, null)
        val midPanel = controller.state.panel as RewritePanelState.Visible
        assertTrue(midPanel.selectionChanged)

        backend.calls.last().listener.onComplete(AiCompletedResult("Hello world test", ttftMs = 80, totalMs = 150))
        val readyPanel = controller.state.panel as RewritePanelState.Visible
        assertTrue(readyPanel.selectionChanged)
        assertTrue(readyPanel.canReplace)

        // Copy works as safe fallback without overwriting host text
        assertTrue(controller.copyCurrentDraft())
        assertEquals("Hello world test", editor.clipboard)
        assertTrue((controller.state.panel as RewritePanelState.Visible).copiedNotice)
        scheduler.advanceBy(RewriteController.COPIED_NOTICE_MS)
        assertFalse((controller.state.panel as RewritePanelState.Visible).copiedNotice)

        // Primary action in degraded mode inserts at cursor instead of replacing selection
        assertTrue(controller.applyPrimaryAction())
        assertEquals("你好Hello world test世界测试", editor.text)
        assertEquals(0, editor.replaceCallCount)
        assertEquals(1, editor.insertCallCount)
    }

    @Test
    fun liveSelectionMismatchAtReplaceClickRefusesBlindOverwrite() {
        val editor = FakeEditorBridge(text = "原始段落内容", selStart = 0, selEnd = 6)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 6, "原始段落内容")
        controller.startRewrite(RewriteAction.POLISH)
        backend.calls.last().listener.onComplete(AiCompletedResult("润色后的段落", ttftMs = 50, totalMs = 100))

        // Host selection silently changed without onUpdateSelection reaching controller first
        editor.setContent("别的无关文字", 0, 6)

        // Clicking Replace MUST refuse overwrite and switch panel to degraded mode
        assertFalse(controller.applyPrimaryAction())
        assertEquals("别的无关文字", editor.text)
        assertEquals(0, editor.replaceCallCount)
        val panel = controller.state.panel as RewritePanelState.Visible
        assertTrue(panel.selectionChanged)
    }

    @Test
    fun requestSeqDropsStaleOutOfOrderResponses() {
        val editor = FakeEditorBridge(text = "测试防乱序句子", selStart = 0, selEnd = 7)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 7, "测试防乱序句子")

        // Start request #1 (Polish)
        controller.startRewrite(RewriteAction.POLISH)
        val call1 = backend.calls[0]

        // Switch immediately to request #2 (Shorten)
        controller.startRewrite(RewriteAction.SHORTEN)
        val call2 = backend.calls[1]
        assertTrue("First call must be cancelled immediately", call1.cancelled)

        // Request #2 completes first
        call2.listener.onComplete(AiCompletedResult("缩短结果", ttftMs = 40, totalMs = 90))
        val panelAfter2 = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewriteAction.SHORTEN, panelAfter2.action)
        assertEquals("缩短结果", panelAfter2.currentDraft)

        // Stale delayed delta/complete/error from call #1 arrive late -> must be completely ignored!
        call1.listener.onDelta("过期流式片段")
        call1.listener.onComplete(AiCompletedResult("过期完整结果", ttftMs = 300, totalMs = 500))
        call1.listener.onError(AiError.Timeout("read"))

        val panelFinal = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewritePanelState.Visible.Phase.READY, panelFinal.phase)
        assertEquals(RewriteAction.SHORTEN, panelFinal.action)
        assertEquals("缩短结果", panelFinal.currentDraft)
        assertNull(panelFinal.error)
    }

    @Test
    fun regenerateKeepsMaxThreeDraftsAndSupportsVersionNavigation() {
        val editor = FakeEditorBridge(text = "周四下午有空吗", selStart = 0, selEnd = 7)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 7, "周四下午有空吗")

        // Tone menu expand & pick
        controller.startRewrite(RewriteAction.TONE)
        assertTrue((controller.state.bar as RewriteBarState.Actions).toneExpanded)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)

        controller.startRewrite(RewriteAction.TONE, TonePreset.POLITE)
        backend.calls.last().listener.onComplete(AiCompletedResult("版本一", ttftMs = 50, totalMs = 90))

        // Regenerate 3 more times -> 4 total generated, latest 3 kept
        controller.regenerate()
        assertEquals("版本一", (backend.calls.last().request as AiTaskRequest.Rewrite).previousDraft)
        backend.calls.last().listener.onComplete(AiCompletedResult("版本二", ttftMs = 50, totalMs = 90))

        controller.regenerate()
        assertEquals("版本二", (backend.calls.last().request as AiTaskRequest.Rewrite).previousDraft)
        backend.calls.last().listener.onComplete(AiCompletedResult("版本三", ttftMs = 50, totalMs = 90))

        controller.regenerate()
        assertEquals("版本三", (backend.calls.last().request as AiTaskRequest.Rewrite).previousDraft)
        backend.calls.last().listener.onComplete(AiCompletedResult("版本四", ttftMs = 50, totalMs = 90))

        val panel = controller.state.panel as RewritePanelState.Visible
        assertEquals(listOf("版本二", "版本三", "版本四"), panel.drafts)
        assertEquals(2, panel.currentDraftIndex)
        assertEquals("版本四", panel.currentDraft)

        // Navigate back without issuing new network calls
        val callsBeforeNav = backend.calls.size
        controller.switchDraft(-1)
        assertEquals("版本三", (controller.state.panel as RewritePanelState.Visible).currentDraft)
        controller.switchDraft(-1)
        assertEquals("版本二", (controller.state.panel as RewritePanelState.Visible).currentDraft)
        controller.switchDraft(+1)
        assertEquals("版本三", (controller.state.panel as RewritePanelState.Visible).currentDraft)
        assertEquals(callsBeforeNav, backend.calls.size)
    }

    @Test
    fun errorStateShowsHumanMessageSupportsRetryAndCancelOnFinish() {
        val editor = FakeEditorBridge(text = "帮我改写这句话", selStart = 0, selEnd = 7)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 7, "帮我改写这句话")

        controller.startRewrite(RewriteAction.POLISH)
        backend.calls.last().listener.onError(AiError.QuotaExceeded())

        val errPanel = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewritePanelState.Visible.Phase.ERROR, errPanel.phase)
        assertEquals("账户额度不足或余额已耗尽，请检查账单", errPanel.error?.userMessage)
        assertFalse(errPanel.canReplace)

        // Retry re-dispatches request
        controller.retry()
        assertEquals(2, backend.calls.size)
        val retryCall = backend.calls.last()
        assertEquals(RewritePanelState.Visible.Phase.LOADING, (controller.state.panel as RewritePanelState.Visible).phase)

        // Closing keyboard mid-request cancels immediately
        controller.onInputViewFinished()
        assertTrue(retryCall.cancelled)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
        assertEquals(RewriteBarState.Hidden, controller.state.bar)

        // Late callback after finish is dropped
        retryCall.listener.onComplete(AiCompletedResult("迟到结果", ttftMs = 10, totalMs = 20))
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
    }

    @Test
    fun undoFailsGracefullyWhenHostTextWasModifiedExternally() {
        val editor = FakeEditorBridge(text = "旧句子", selStart = 0, selEnd = 3)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 3, "旧句子")
        controller.startRewrite(RewriteAction.POLISH)
        backend.calls.last().listener.onComplete(AiCompletedResult("新句子", ttftMs = 30, totalMs = 60))
        assertTrue(controller.applyPrimaryAction())

        // External app mutation replaces content before user taps undo
        editor.setContent("外部改了", 4, 4)
        assertFalse(controller.undoReplacement())
        assertEquals("外部改了", editor.text)
        assertEquals(RewriteBarState.Notice("原文位置已变，无法撤销"), controller.state.bar)
    }

    @Test
    fun cancelPanelCancelsCallAndRestoresQuickBarWhenSelectionStillActive() {
        val editor = FakeEditorBridge(text = "周四下午开会", selStart = 0, selEnd = 6)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 6, "周四下午开会")

        controller.startRewrite(RewriteAction.POLISH)
        val call = backend.calls.single()
        controller.cancelPanel()

        assertTrue(call.cancelled)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
        assertEquals(RewriteBarState.Actions(), controller.state.bar)

        // If selection is gone when cancelling, bar hides cleanly.
        controller.startRewrite(RewriteAction.SHORTEN)
        editor.moveCursor(6)
        controller.cancelPanel()
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
    }

    @Test
    fun regenerateErrorKeepsPreviousDraftRecoverable() {
        val editor = FakeEditorBridge(text = "麻烦看一下这个接口", selStart = 0, selEnd = 9)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)
        controller.onSelectionChanged(0, 9, "麻烦看一下这个接口")

        controller.startRewrite(RewriteAction.POLISH)
        backend.calls.last().listener.onComplete(AiCompletedResult("麻烦帮我看一下这个接口。", ttftMs = 40, totalMs = 80))

        controller.regenerate()
        backend.calls.last().listener.onError(AiError.Timeout("ttft"))
        val errPanel = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewritePanelState.Visible.Phase.ERROR, errPanel.phase)
        assertTrue(errPanel.canReturnToDraftFromError)

        // Returning to previous draft restores READY without network call.
        controller.switchDraft(-1)
        val recovered = controller.state.panel as RewritePanelState.Visible
        assertEquals(RewritePanelState.Visible.Phase.READY, recovered.phase)
        assertEquals("麻烦帮我看一下这个接口。", recovered.currentDraft)
        assertTrue(recovered.canReplace)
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

    private class FakeEditorBridge(
        var text: String = "",
        var selStart: Int = 0,
        var selEnd: Int = 0,
    ) : RewriteEditorBridge {
        var clipboard: String? = null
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
            if (selStart == selEnd) return null
            val s = minOf(selStart, selEnd).coerceIn(0, text.length)
            val e = maxOf(selStart, selEnd).coerceIn(0, text.length)
            return if (s < e) text.substring(s, e) else null
        }

        override fun getTextBeforeCursor(maxChars: Int): String {
            val start = minOf(selStart, selEnd).coerceIn(0, text.length)
            val from = (start - maxChars).coerceAtLeast(0)
            return text.substring(from, start)
        }

        override fun getTextAfterCursor(maxChars: Int): String {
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

        override fun undoReplacement(insertedText: String, originalText: String): Boolean {
            val before = getTextBeforeCursor(insertedText.length)
            if (before != insertedText) return false
            val cursor = minOf(selStart, selEnd)
            val from = cursor - insertedText.length
            text = text.substring(0, from) + originalText + text.substring(cursor)
            selStart = from + originalText.length
            selEnd = selStart
            return true
        }

        override fun copyToClipboard(text: String): Boolean {
            clipboard = text
            return true
        }
    }

    @Test
    fun clipboardAiActionStreamsInsertsAtCursorAndCancelsCleanly() {
        val editor = FakeEditorBridge(text = "回复：", selStart = 3, selEnd = 3)
        val scheduler = FakeScheduler()
        val backend = FakeAiBackend()
        val controller = RewriteController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = scheduler,
        )
        controller.onEditorChanged(EditorSignal(inputType = InputType.TYPE_CLASS_TEXT), configured = true)

        controller.startClipboardAction(
            clipText = "Let's move the sync to Thursday 3pm.",
            action = RewriteAction.CLIPBOARD_TRANSLATE,
            targetLanguage = "zh",
        )
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
        val loading = controller.state.panel as RewritePanelState.Visible
        assertTrue(loading.insertOnly)
        assertEquals("翻译", loading.actionTitle)
        assertEquals(RewritePanelState.Visible.Phase.LOADING, loading.phase)

        val req = backend.calls.single().request as AiTaskRequest.Rewrite
        assertEquals(RewriteAction.CLIPBOARD_TRANSLATE, req.action)
        assertEquals("zh", req.targetLanguage)

        // Selection changes while insert-only preview is open must NOT trigger selectionChanged warning.
        controller.onSelectionChanged(1, 1, null)
        assertFalse((controller.state.panel as RewritePanelState.Visible).selectionChanged)

        backend.calls.single().listener.onComplete(
            AiCompletedResult(fullText = "我们把同步会改到周四下午三点吧。", ttftMs = 90, totalMs = 200),
        )
        assertTrue(controller.applyPrimaryAction())
        assertEquals("回复：我们把同步会改到周四下午三点吧。", editor.text)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
        assertEquals(RewriteBarState.UndoAvailable("翻译"), controller.state.bar)

        // Starting another clipboard action and cancelling returns cleanly to Hidden bar + panel.
        controller.startClipboardAction(
            clipText = "A".repeat(140),
            action = RewriteAction.CLIPBOARD_SUMMARIZE,
            targetLanguage = "zh",
        )
        controller.cancelPanel()
        assertEquals(RewriteBarState.Hidden, controller.state.bar)
        assertEquals(RewritePanelState.Hidden, controller.state.panel)
    }

    private class FakeScheduler : RewriteScheduler {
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
