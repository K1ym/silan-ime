package io.silan.ime.data

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.ai.EditorSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TypingSessionAccumulatorTest {

    private fun createAccumulator(
        emitted: MutableList<TypingEventRecord>,
        clockMs: AtomicLong = AtomicLong(1_765_867_200_000L),
    ): TypingSessionAccumulator {
        val seq = AtomicInteger(0)
        return TypingSessionAccumulator(
            onEventReady = { emitted.add(it) },
            clockMs = { clockMs.get() },
            idGenerator = { "evt-${seq.incrementAndGet()}" },
        )
    }

    private fun normalChatSignal(pkg: String = "com.tencent.mm"): EditorSignal =
        EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = pkg)

    @Test
    fun tierBAccumulatesCommittedChunksAndFlushesOnSendWithAppLabelByDefault() {
        val emitted = mutableListOf<TypingEventRecord>()
        val acc = createAccumulator(emitted)

        acc.onEditorStarted(
            signal = normalChatSignal(),
            appLabel = "微信",
            userExcludedPackages = emptySet(),
            captureActive = true,
            tier = TypingSyncTier.STANDARD,
            includeAppName = true,
        )
        acc.onCommittedText("周四下午")
        acc.onCommittedText("三点开会")
        assertTrue(emitted.isEmpty())

        acc.onSendOrEnter()
        assertEquals(1, emitted.size)
        val evt = emitted[0]
        assertEquals("evt-1", evt.clientEventId)
        assertEquals(TypingEventKind.COMMITTED_TEXT, evt.kind)
        assertEquals("chat", evt.scene)
        assertEquals("微信", evt.appLabel)
        assertEquals("周四下午三点开会", evt.text)
        assertEquals("com.tencent.mm", evt.localPackageName)
    }

    @Test
    fun includeAppNameFalseOmitsAppLabelWhileKeepingSceneAndLocalPackage() {
        val emitted = mutableListOf<TypingEventRecord>()
        val acc = createAccumulator(emitted)

        acc.onEditorStarted(
            signal = normalChatSignal("com.ss.android.lark"),
            appLabel = "飞书",
            userExcludedPackages = emptySet(),
            captureActive = true,
            tier = TypingSyncTier.STANDARD,
            includeAppName = false,
        )
        acc.onCommittedText("明天早上十点对齐方案")
        acc.onInputFinished()

        assertEquals(1, emitted.size)
        assertEquals("chat", emitted[0].scene)
        assertNull(emitted[0].appLabel)
        assertEquals("com.ss.android.lark", emitted[0].localPackageName)
    }

    @Test
    fun deletedDraftsAreNeverRecordedWhenUserBackspacesOrClears() {
        val emitted = mutableListOf<TypingEventRecord>()
        val acc = createAccumulator(emitted)

        acc.onEditorStarted(
            signal = normalChatSignal(),
            appLabel = "微信",
            userExcludedPackages = emptySet(),
            captureActive = true,
            tier = TypingSyncTier.STANDARD,
            includeAppName = true,
        )
        acc.onCommittedText("其实我不太想去")
        acc.onBackspace(7)
        acc.onCommittedText("好的没问题，准时到")
        acc.onSendOrEnter()

        assertEquals(1, emitted.size)
        assertEquals("好的没问题，准时到", emitted[0].text)

        // Fully deleted draft emits nothing at all.
        acc.onCommittedText("算了不发了")
        acc.onBackspace(5)
        acc.onSendOrEnter()
        assertEquals(1, emitted.size)
    }

    @Test
    fun splitsOnNewlineMaxLengthAndIdleTimeout() {
        val emitted = mutableListOf<TypingEventRecord>()
        val clock = AtomicLong(100_000L)
        val acc = createAccumulator(emitted, clock)

        acc.onEditorStarted(
            signal = normalChatSignal("md.obsidian"),
            appLabel = "Obsidian",
            userExcludedPackages = emptySet(),
            captureActive = true,
            tier = TypingSyncTier.STANDARD,
            includeAppName = true,
        )

        // Newline splits into segments.
        acc.onCommittedText("第一段会议纪要内容\n第二段行动项清单")
        assertEquals(1, emitted.size)
        assertEquals("第一段会议纪要内容", emitted[0].text)

        // Idle timeout (< 60s does not flush; >= 60s flushes).
        clock.addAndGet(59_000L)
        acc.onIdleTick()
        assertEquals(1, emitted.size)
        clock.addAndGet(1_000L)
        acc.onIdleTick()
        assertEquals(2, emitted.size)
        assertEquals("第二段行动项清单", emitted[1].text)

        // 500-char ceiling flushes automatically.
        val longChunk = "测试".repeat(260) // 520 chars
        acc.onCommittedText(longChunk)
        assertEquals(3, emitted.size)
        assertEquals(520, emitted[2].text.length)
    }

    @Test
    fun filtersShortStringsPureDigitsSymbolsAndSensitiveSecrets() {
        val emitted = mutableListOf<TypingEventRecord>()
        val acc = createAccumulator(emitted)

        acc.onEditorStarted(
            signal = normalChatSignal(),
            appLabel = "微信",
            userExcludedPackages = emptySet(),
            captureActive = true,
            tier = TypingSyncTier.STANDARD,
            includeAppName = true,
        )

        val droppedSamples = listOf(
            "好",
            "嗯嗯",
            "123",
            "123456",
            "13800138000",
            "？？？！！！",
            "   ok   ",
            "我的卡号 4532 0151 1283 0366 请查收", // valid Luhn 16-digit card
            "私钥 -----BEGIN PRIVATE KEY----- abc",
            "token sk-proj1234567890abcdef123456",
            "ghp_1234567890abcdefghij1234567890",
        )
        for (sample in droppedSamples) {
            acc.onCommittedText(sample)
            acc.onSendOrEnter()
        }
        assertTrue("Expected all noise/secret samples dropped, got $emitted", emitted.isEmpty())

        // Valid 4+ code-point sentence passes.
        acc.onCommittedText("收到，马上处理")
        acc.onSendOrEnter()
        assertEquals(1, emitted.size)
    }

    @Test
    fun tierACapturesOnlyAiInteractionsAndSkipsNormalTyping() {
        val emitted = mutableListOf<TypingEventRecord>()
        val acc = createAccumulator(emitted)

        acc.onEditorStarted(
            signal = normalChatSignal(),
            appLabel = "微信",
            userExcludedPackages = emptySet(),
            captureActive = true,
            tier = TypingSyncTier.AI_ONLY,
            includeAppName = true,
        )

        acc.onCommittedText("日常聊天这句话在档位A不应该被记录")
        acc.onSendOrEnter()
        assertTrue(emitted.isEmpty())

        acc.recordAiInteraction(
            kind = TypingEventKind.AI_ASK,
            text = "周四下午可以，不过我三点半后再过去方便吗？",
            meta = mapOf("instruction" to "回他周四可以但要晚一点"),
        )
        assertEquals(1, emitted.size)
        assertEquals(TypingEventKind.AI_ASK, emitted[0].kind)
        assertEquals("回他周四可以但要晚一点", emitted[0].meta["instruction"])
    }

    @Test
    fun zeroCaptureInPasswordIncognitoFinanceExcludedAndOffEditors() {
        val emitted = mutableListOf<TypingEventRecord>()
        val acc = createAccumulator(emitted)

        val blockedSignals = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, packageName = "com.tencent.mm"),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING,
                packageName = "org.telegram.messenger",
            ),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.eg.android.AlipayGphone"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.onepassword.android"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = "请输入短信验证码", packageName = "com.tencent.mm"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.example.excluded"),
        )

        for (signal in blockedSignals) {
            acc.onEditorStarted(
                signal = signal,
                appLabel = "Sensitive",
                userExcludedPackages = setOf("com.example.excluded"),
                captureActive = true,
                tier = TypingSyncTier.STANDARD,
                includeAppName = true,
            )
            assertFalse(acc.isCaptureActiveForCurrentEditor)
            acc.onCommittedText("这是一段绝不应该被采集的敏感内容")
            acc.recordAiInteraction(TypingEventKind.AI_REWRITE, "这是一段绝不应该被采集的改写结果")
            acc.onSendOrEnter()
            acc.onInputFinished()
        }

        // Also test captureActive = false (unpaired / paused / sync OFF).
        acc.onEditorStarted(
            signal = normalChatSignal(),
            appLabel = "微信",
            userExcludedPackages = emptySet(),
            captureActive = false,
            tier = TypingSyncTier.STANDARD,
            includeAppName = true,
        )
        acc.onCommittedText("未开启同步时零采集")
        acc.onSendOrEnter()

        assertTrue("Expected zero captured events, got $emitted", emitted.isEmpty())
    }

    @Test
    fun toStringNeverLeaksUserTextOrAppName() {
        val record = TypingEventRecord(
            clientEventId = "evt-safe",
            kind = TypingEventKind.COMMITTED_TEXT,
            scene = "chat",
            appLabel = "SecretAppName",
            text = "SuperSecretSentenceText",
            meta = mapOf("instruction" to "SecretInstruction"),
            occurredAtMs = 12345L,
            localPackageName = "com.secret.pkg",
        )
        val rendered = record.toString()
        assertFalse(rendered.contains("SecretAppName"))
        assertFalse(rendered.contains("SuperSecretSentenceText"))
        assertFalse(rendered.contains("SecretInstruction"))
        assertFalse(rendered.contains("com.secret.pkg"))
    }
}
