package io.silan.ime.ai

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletionControllerTest {

    @Test
    fun unconfiguredDisabledAndBlockedEditorsNeverTrigger() {
        val env = TestEnv(before = "明天下午三点在")

        // Unconfigured AI
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = false, enabled = true)
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(0, env.backend.calls.size)
        assertEquals(0, env.editor.readCount)

        // Configured but completion toggle OFF
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = false)
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(0, env.backend.calls.size)

        // Blocked editors: passwords, incognito, password manager, sensitive hints, email/URI/number/search/no-suggestions
        val blocked = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, imeOptions = EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.onepassword.android"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = "请输入短信验证码"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, imeOptions = EditorInfo.IME_ACTION_SEARCH),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER),
            EditorSignal(inputType = InputType.TYPE_CLASS_PHONE),
        )
        for (signal in blocked) {
            env.controller.onEditorChanged(signal, configured = true, enabled = true)
            env.controller.onTextCommitted()
            env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
            assertEquals("Expected 0 calls for $signal", 0, env.backend.calls.size)
        }
    }

    @Test
    fun debounceWaits600msAndResetsOnRapidTypingWithZeroRequests() {
        val env = TestEnv(before = "明天下午三点")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // Rapid typing every 200ms should never read editor IPC or dispatch a network call.
        repeat(6) { idx ->
            env.controller.onUserKeyOrAction()
            env.editor.before = "明天下午三点" + "在".repeat(idx + 1)
            env.controller.onTextCommitted()
            env.clock.advanceBy(200L)
        }
        assertEquals(0, env.backend.calls.size)
        assertEquals(0, env.editor.readCount)

        // At 599ms since last commit: still nothing.
        env.clock.advanceBy(399L)
        assertEquals(0, env.backend.calls.size)

        // At 600ms: triggers exactly one request with coarse scene and no package name / afterCursor.
        env.clock.advanceBy(1L)
        assertEquals(1, env.backend.calls.size)
        val req = env.backend.calls.single().request as AiTaskRequest.Complete
        assertEquals(AppScene.CHAT, req.context.scene)
        assertEquals("", req.context.textAfterCursor)
        assertNull(req.context.localPackageHint)
        assertEquals(env.editor.before, req.prefixBeforeCursor)
    }

    @Test
    fun contextThresholdChecksCjkAsciiMixedAndDecimalNumbers() {
        // Below threshold
        assertFalse(CompletionController.meetsContextThreshold(""))
        assertFalse(CompletionController.meetsContextThreshold("   "))
        assertFalse(CompletionController.meetsContextThreshold("明天见"))
        assertFalse(CompletionController.meetsContextThreshold("Hi there"))
        assertFalse(CompletionController.meetsContextThreshold("Hello world"))
        assertFalse(CompletionController.meetsContextThreshold("看看 PR"))
        assertFalse(CompletionController.meetsContextThreshold(",,,,,,,,,,,,"))

        // Meets threshold
        assertTrue(CompletionController.meetsContextThreshold("明天下午"))
        assertTrue(CompletionController.meetsContextThreshold("明天下午三点在"))
        assertTrue(CompletionController.meetsContextThreshold("Could you please take a look at"))
        assertTrue(CompletionController.meetsContextThreshold("Could you pl"))
        assertTrue(CompletionController.meetsContextThreshold("这个 API 很"))
        assertTrue(CompletionController.meetsContextThreshold("版本升级到 2.5 之后"))

        // Verify via controller end-to-end
        val env = TestEnv(before = "明天见")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(0, env.backend.calls.size)

        env.editor.before = "明天下午"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)
    }

    @Test
    fun sentenceEndingPunctuationBlocksTriggerWhileCommaAllows() {
        val blockedPrefixes = listOf(
            "好的收到，辛苦了！",
            "明天下午三点见。",
            "你好吗？",
            "你好吗？   ",
            "Sounds good.",
            "Sounds good! ",
            "Are you free?",
            "明天下午三点\n",
            "今天开会。\n明天",
        )
        for (prefix in blockedPrefixes) {
            assertFalse("Expected '$prefix' to be blocked", CompletionController.meetsContextThreshold(prefix))
        }

        val allowedPrefixes = listOf(
            "不好意思刚才在开会，没看到",
            "不好意思刚才在开会，",
            "今天开会。\n明天下午",
            "Done. Could you please",
        )
        for (prefix in allowedPrefixes) {
            assertTrue("Expected '$prefix' to be allowed", CompletionController.meetsContextThreshold(prefix))
        }

        val env = TestEnv(before = "好的收到，辛苦了！")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(0, env.backend.calls.size)

        env.editor.before = "不好意思刚才在开会，没看到"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)
    }

    @Test
    fun midSentenceCursorBlocksWhileLineEndAndClosingBracketAllow() {
        val env = TestEnv(before = "明天下午三点在", after = "会议室见")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(0, env.backend.calls.size)

        // Trailing newline or closing bracket is allowed.
        env.editor.after = "\n第二行"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)

        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "明天下午三点在三楼"
        env.editor.after = "）"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(2, env.backend.calls.size)
    }

    @Test
    fun cooldownEnforcesThreeSecondsAndIncrementalNetTwoChars() {
        val env = TestEnv(before = "明天下午三点在")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // Trigger #1 at t = 600ms
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)
        env.backend.calls.last().listener.onComplete(AiCompletedResult("会议室见", ttftMs = 40, totalMs = 90))
        env.controller.acceptSuggestion()

        // Within 3s cooldown even with >= 2 new chars -> blocked.
        env.editor.before = "明天下午三点在会议室见顺便"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)

        // Advance past 3s cooldown, but delete back instead of growing -> blocked.
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "明天下午三点在"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)

        // Only +1 char beyond last triggered -> blocked.
        env.editor.before = "明天下午三点在会议室见，顺"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)

        // +2 non-whitespace chars -> triggers!
        env.editor.before = "明天下午三点在会议室见，顺便"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(2, env.backend.calls.size)

        // Brand-new sentence after clearing the field -> triggers after cooldown.
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "帮我看一下这个"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(3, env.backend.calls.size)
    }

    @Test
    fun threeConsecutiveIgnoresBackOffSessionAndResetOnAcceptOrNewEditor() {
        val env = TestEnv(before = "明天下午三点在")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        fun triggerAndShow(text: String, suggestion: String) {
            env.editor.before = text
            env.controller.onTextCommitted()
            env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
            env.backend.calls.last().listener.onComplete(AiCompletedResult(suggestion, ttftMs = 40, totalMs = 80))
            assertEquals(CompletionBarState.Suggestion(suggestion), env.controller.state)
        }

        // Ignore #1 via [×] dismiss
        triggerAndShow("明天下午三点在", "会议室见")
        env.controller.dismissSuggestion()
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        // Ignore #2 by continuing to type
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        triggerAndShow("明天下午三点在三楼", "过一下方案")
        env.controller.onUserKeyOrAction()
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        // Accept resets the ignore streak back to 0!
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        triggerAndShow("明天下午三点在三楼开会", "记得带电脑")
        assertTrue(env.controller.acceptSuggestion())

        // Now 3 consecutive ignores MUST pause the rest of this editor session.
        val prompts = listOf(
            "帮我看一下这个接口",
            "帮我看一下这个接口文档",
            "帮我看一下这个接口文档问题",
        )
        for (prompt in prompts) {
            env.clock.advanceBy(CompletionController.COOLDOWN_MS)
            triggerAndShow(prompt, "有没有遗漏")
            env.controller.dismissSuggestion()
        }
        val callsAtPause = env.backend.calls.size

        // Further commits in the same editor session are completely paused.
        env.clock.advanceBy(CompletionController.COOLDOWN_MS * 2)
        env.editor.before = "帮我看一下这个接口文档问题，顺便改一下"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(callsAtPause, env.backend.calls.size)

        // Switching to a new editor session resets the pause.
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "新会话明天下午三点"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(callsAtPause + 1, env.backend.calls.size)
    }

    @Test
    fun dailySoftCapStopsAt150AndResetsOnNextLocalDate() {
        val quota = InMemoryCompletionDailyQuotaStore()
        val env = TestEnv(
            before = "今天天气真好",
            quotaStore = quota,
            dailyLimit = AiPrefs.DEFAULT_COMPLETION_DAILY_LIMIT,
        )
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // Pre-populate 149 requests already used today.
        repeat(149) { quota.incrementForDate(env.clock.localDateKey()) }

        // 150th request succeeds.
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)
        assertEquals(150, quota.countForDate(env.clock.localDateKey()))

        // 151st request on the same date is blocked.
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "今天天气真好，出去走走"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)

        // Next local calendar day resets the counter automatically.
        env.clock.advanceDate("2026-12-17")
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "今天天气真好，出去走走吧"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(2, env.backend.calls.size)
        assertEquals(1, quota.countForDate("2026-12-17"))
    }

    @Test
    fun keypressCancelsDebounceInFlightRequestAndHidesSuggestionImmediately() {
        val env = TestEnv(before = "明天下午三点在")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // 1. Keypress during debounce cancels timer before any request fires.
        env.controller.onTextCommitted()
        env.clock.advanceBy(300L)
        env.controller.onUserKeyOrAction()
        env.clock.advanceBy(1_000L)
        assertEquals(0, env.backend.calls.size)

        // 2. Keypress during in-flight request cancels handle immediately and drops stale responses.
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        val inFlight = env.backend.calls.single()
        assertFalse(inFlight.cancelled)

        env.controller.onUserKeyOrAction()
        assertTrue("In-flight call must cancel in 0ms", inFlight.cancelled)
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        // Late completion from cancelled call is dropped.
        inFlight.listener.onComplete(AiCompletedResult("迟到的建议", ttftMs = 100, totalMs = 200))
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        // 3. Keypress while suggestion is visible hides it immediately in 0ms.
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "明天下午三点在三楼"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.last().listener.onComplete(AiCompletedResult("会议室过一下方案", ttftMs = 50, totalMs = 90))
        assertEquals(CompletionBarState.Suggestion("会议室过一下方案"), env.controller.state)

        env.controller.onUserKeyOrAction()
        assertEquals(CompletionBarState.Hidden, env.controller.state)
    }

    @Test
    fun prefixOverlapTrimmingFullEchoDiscardAndEnglishLeadingSpace() {
        val env = TestEnv(before = "明天下午三点在")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // Overlapping prefix is trimmed before showing capsule.
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.last().listener.onComplete(
            AiCompletedResult("下午三点在会议室过一下方案\n顺便带上电脑", ttftMs = 50, totalMs = 100),
        )
        assertEquals(CompletionBarState.Suggestion("会议室过一下方案"), env.controller.state)
        env.controller.acceptSuggestion()
        assertEquals("明天下午三点在会议室过一下方案", env.editor.before)

        // Pure echo collapses to empty and stays hidden.
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "不好意思刚才在开会"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.last().listener.onComplete(
            AiCompletedResult("不好意思刚才在开会", ttftMs = 50, totalMs = 90),
        )
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        // English suggestion keeps leading space for commit while trimming displayText cleanly.
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "Could you please take a look at"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.last().listener.onComplete(
            AiCompletedResult(" this PR when you have a moment?", ttftMs = 60, totalMs = 120),
        )
        val suggestion = env.controller.state as CompletionBarState.Suggestion
        assertEquals(" this PR when you have a moment?", suggestion.text)
        assertEquals("this PR when you have a moment?", suggestion.displayText)
        assertTrue(env.controller.acceptSuggestion())
        assertEquals("Could you please take a look at this PR when you have a moment?", env.editor.before)
    }

    @Test
    fun silentTimeoutAndNetworkErrorsNeverShowUiAndBackOffAfterTwoFailures() {
        val env = TestEnv(before = "明天下午三点在")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // Failure #1: Timeout -> silently discarded
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.last().listener.onError(AiError.Timeout("ttft"))
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        // Failure #2: NetworkOffline -> triggers 60s silent backoff
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "明天下午三点在三楼"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.last().listener.onError(AiError.NetworkOffline())
        assertEquals(CompletionBarState.Hidden, env.controller.state)
        assertEquals(2, env.backend.calls.size)

        // During 60s backoff -> suppressed silently
        env.clock.advanceBy(30_000L)
        env.editor.before = "明天下午三点在三楼会议"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(2, env.backend.calls.size)

        // After 60s backoff expires -> probes again
        env.clock.advanceBy(30_000L)
        env.editor.before = "明天下午三点在三楼会议室"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(3, env.backend.calls.size)
    }

    @Test
    fun liveCursorDriftBeforeResponseDiscardsResultSilently() {
        val env = TestEnv(before = "明天下午三点在")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        val call = env.backend.calls.single()

        // Host editor text mutated externally while request was in flight
        env.editor.before = "别的完全不同的文本"
        call.listener.onComplete(AiCompletedResult("会议室见", ttftMs = 40, totalMs = 80))

        assertEquals(CompletionBarState.Hidden, env.controller.state)
    }

    @Test
    fun commitSelectionEchoPreservesDebounceWhileSelectionOrCursorMoveCancels() {
        val env = TestEnv(before = "明天下午三点在")
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // Simulate Rime replacing 25-char pinyin preedit with 7-char Hanzi: cursor index shrinks 25 -> 7.
        env.controller.onTextCommitted()
        env.clock.advanceBy(50L)
        env.controller.onSelectionChanged(oldSelStart = 25, oldSelEnd = 25, newSelStart = 7, newSelEnd = 7)
        // Duplicate no-op callback from finishComposingText
        env.controller.onSelectionChanged(oldSelStart = 7, oldSelEnd = 7, newSelStart = 7, newSelEnd = 7)
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS - 50L)
        assertEquals(1, env.backend.calls.size)

        // Active selection cancels immediately
        env.backend.calls.last().listener.onComplete(AiCompletedResult("会议室见", ttftMs = 40, totalMs = 80))
        assertEquals(CompletionBarState.Suggestion("会议室见"), env.controller.state)
        env.controller.onSelectionChanged(oldSelStart = 7, oldSelEnd = 7, newSelStart = 0, newSelEnd = 7)
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        // Second explicit cursor tap during debounce cancels the pending timer
        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "明天下午三点在三楼"
        env.controller.onTextCommitted()
        env.controller.onSelectionChanged(oldSelStart = 7, oldSelEnd = 7, newSelStart = 9, newSelEnd = 9) // ack
        env.controller.onSelectionChanged(oldSelStart = 9, oldSelEnd = 9, newSelStart = 2, newSelEnd = 2) // user tap
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)
    }

    @Test
    fun acceptSuggestionLogsRedactedMetricAndNeverLogsUserText() {
        val logged = mutableListOf<String>()
        val env = TestEnv(
            before = "秘密计划明天下午三点",
            metricsLogger = AiMetricsLogger(enabled = true) { _, msg -> logged.add(msg) },
        )
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.single().listener.onComplete(
            AiCompletedResult("在三楼会议室讨论", ttftMs = 40, totalMs = 80),
        )

        assertTrue(env.controller.acceptSuggestion())
        assertEquals(1, logged.size)
        val line = logged.single()
        assertTrue(line.contains("task=complete"))
        assertTrue(line.contains("scene=chat"))
        assertTrue(line.contains("accepted=true"))
        assertFalse(line.contains("秘密计划"))
        assertFalse(line.contains("会议室"))
        assertFalse(line.contains("com.tencent.mm"))
    }

    @Test
    fun suppressionAndQuickDisableFlowsWorkCleanly() {
        var suppressed = true
        var disabledPersisted = false
        val env = TestEnv(
            before = "明天下午三点在",
            isSuppressed = { suppressed },
            onDisablePermanently = { disabledPersisted = true },
        )
        env.controller.onEditorChanged(CHAT_SIGNAL, configured = true, enabled = true)

        // While suppressed (composing / rewrite active): never schedules or triggers.
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(0, env.backend.calls.size)

        // Once unsuppressed: triggers normally.
        suppressed = false
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        env.backend.calls.single().listener.onComplete(AiCompletedResult("会议室过一下方案", ttftMs = 30, totalMs = 60))
        val suggestion = CompletionBarState.Suggestion("会议室过一下方案")
        assertEquals(suggestion, env.controller.state)

        // Long-press reveals quick-disable strip, back restores suggestion.
        env.controller.openQuickDisable()
        assertEquals(CompletionBarState.QuickDisable(suggestion), env.controller.state)
        env.controller.closeQuickDisable()
        assertEquals(suggestion, env.controller.state)

        // Disable permanently hides and persists callback.
        env.controller.openQuickDisable()
        env.controller.disablePermanently()
        assertTrue(disabledPersisted)
        assertEquals(CompletionBarState.Hidden, env.controller.state)

        env.clock.advanceBy(CompletionController.COOLDOWN_MS)
        env.editor.before = "明天下午三点在三楼会议"
        env.controller.onTextCommitted()
        env.clock.advanceBy(CompletionController.DEBOUNCE_MS)
        assertEquals(1, env.backend.calls.size)
    }

    private class TestEnv(
        before: String = "",
        after: String = "",
        quotaStore: CompletionDailyQuotaStore = InMemoryCompletionDailyQuotaStore(),
        dailyLimit: Int = AiPrefs.DEFAULT_COMPLETION_DAILY_LIMIT,
        isSuppressed: () -> Boolean = { false },
        onDisablePermanently: () -> Unit = {},
        metricsLogger: AiMetricsLogger = AiMetricsLogger.NOOP,
    ) {
        val editor = FakeCompletionEditorBridge(before = before, after = after)
        val clock = FakeClockAndScheduler()
        val backend = FakeAiBackend()
        val controller = CompletionController(
            backendProvider = { backend },
            editorBridge = editor,
            scheduler = clock,
            clock = clock,
            quotaStore = quotaStore,
            dailyLimitProvider = { dailyLimit },
            isSuppressed = isSuppressed,
            onDisableCompletionPermanently = onDisablePermanently,
            metricsLogger = metricsLogger,
        )
    }

    private class FakeCompletionEditorBridge(
        var before: String = "",
        var after: String = "",
    ) : CompletionEditorBridge {
        var readCount: Int = 0

        override fun getTextBeforeCursor(maxChars: Int): String {
            readCount++
            return if (before.length <= maxChars) before else before.substring(before.length - maxChars)
        }

        override fun getTextAfterCursor(maxChars: Int): String {
            readCount++
            return after.take(maxChars)
        }

        override fun commitText(text: String): Boolean {
            before += text
            return true
        }
    }

    private class FakeClockAndScheduler(
        private var currentMs: Long = 10_000L,
        private var currentDate: String = "2026-12-16",
    ) : CompletionClock, CompletionScheduler {
        private data class ScheduledTask(
            val dueAtMs: Long,
            val token: Runnable,
            var cancelled: Boolean = false,
        )

        private val tasks = mutableListOf<ScheduledTask>()

        override fun nowMs(): Long = currentMs

        override fun localDateKey(): String = currentDate

        fun advanceDate(nextDate: String) {
            currentDate = nextDate
        }

        override fun postMain(action: () -> Unit) {
            action()
        }

        override fun postDelayed(delayMs: Long, action: () -> Unit): Runnable {
            val token = Runnable { action() }
            tasks.add(ScheduledTask(dueAtMs = currentMs + delayMs, token = token))
            return token
        }

        override fun cancel(token: Runnable) {
            tasks.filter { it.token === token }.forEach { it.cancelled = true }
        }

        fun advanceBy(deltaMs: Long) {
            val target = currentMs + deltaMs
            while (true) {
                val next = tasks
                    .filter { !it.cancelled && it.dueAtMs <= target }
                    .minByOrNull { it.dueAtMs }
                    ?: break
                tasks.remove(next)
                currentMs = next.dueAtMs
                next.token.run()
            }
            currentMs = target
        }
    }

    private class FakeAiBackend : AiBackend {
        data class RecordedCall(
            val request: AiTaskRequest,
            val listener: AiStreamListener,
            var cancelled: Boolean = false,
        )

        override val id: String = "fake-completion"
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

    private companion object {
        val CHAT_SIGNAL = EditorSignal(
            inputType = InputType.TYPE_CLASS_TEXT,
            packageName = "com.tencent.mm",
        )
    }
}
