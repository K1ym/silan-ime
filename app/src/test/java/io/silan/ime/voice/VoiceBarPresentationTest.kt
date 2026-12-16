package io.silan.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceBarPresentationTest {

    @Test
    fun idleReturnsNullStripAndIdleMic() {
        assertNull(VoiceBarPresentation.resolveStrip(VoicePhase.Idle))
        assertEquals(VoiceMicVisualState.IDLE, VoiceBarPresentation.resolveMicVisualState(VoicePhase.Idle))
    }

    @Test
    fun listeningCopyReflectsPolishModePartialAndWarnings() {
        val polishIdle = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(target = VoiceTarget.EDITOR, partialText = "", rmsLevel = 0.2f, willPolish = true),
        )!!
        assertEquals("正在听…松手整理 · 上滑取消", polishIdle.primaryText)
        assertNull(polishIdle.secondaryHint)
        assertTrue(polishIdle.showLevelMeter)
        assertEquals(VoiceTextTone.MUTED, polishIdle.textTone)

        val offlineIdle = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(target = VoiceTarget.EDITOR, partialText = "", rmsLevel = 0.2f, willPolish = false),
        )!!
        assertEquals("正在听…松手上屏 · 上滑取消", offlineIdle.primaryText)

        val withPartial = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "周四下午可以",
                rmsLevel = 0.7f,
                willPolish = true,
            ),
        )!!
        assertEquals("周四下午可以", withPartial.primaryText)
        assertEquals("上滑取消", withPartial.secondaryHint)
        assertEquals(VoiceTextTone.LIVE_PARTIAL, withPartial.textTone)
        assertTrue(withPartial.ellipsizeStart)
        assertFalse(withPartial.toString().contains("周四下午可以"))

        val nearingMax = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "快到上限了",
                rmsLevel = 0.5f,
                nearingMaxDuration = true,
            ),
        )!!
        assertEquals("即将到达单次上限 · 松手结束", nearingMax.primaryText)
        assertEquals(VoiceTextTone.WARNING, nearingMax.textTone)

        val zeroAudio = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                zeroAudioWarning = true,
            ),
        )!!
        assertEquals("未检测到声音，请检查麦克风", zeroAudio.primaryText)
        assertEquals(VoiceTextTone.WARNING, zeroAudio.textTone)
        assertEquals(
            VoiceMicVisualState.LISTENING,
            VoiceBarPresentation.resolveMicVisualState(VoicePhase.Listening(VoiceTarget.EDITOR)),
        )
    }

    @Test
    fun pressingModeOmitsHoldOnlyHintsAndLatchedShowsTapToFinishAndDismiss() {
        val pressingEmpty = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "",
                rmsLevel = 0.2f,
                willPolish = true,
                mode = VoiceListeningMode.PRESSING,
            ),
        )!!
        assertEquals("正在听…", pressingEmpty.primaryText)
        assertNull(pressingEmpty.secondaryHint)
        assertFalse(pressingEmpty.showDismiss)
        assertFalse(pressingEmpty.primaryText.contains("松手"))
        assertFalse(pressingEmpty.primaryText.contains("上滑"))

        val pressingPartial = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "测试",
                rmsLevel = 0.4f,
                mode = VoiceListeningMode.PRESSING,
            ),
        )!!
        assertEquals("测试", pressingPartial.primaryText)
        assertNull(pressingPartial.secondaryHint)
        assertEquals(
            VoiceMicVisualState.LISTENING,
            VoiceBarPresentation.resolveMicVisualState(
                VoicePhase.Listening(VoiceTarget.EDITOR, mode = VoiceListeningMode.PRESSING),
            ),
        )

        val latchedEmptyZh = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "",
                rmsLevel = 0.3f,
                willPolish = true,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = true,
        )!!
        assertEquals("正在听…", latchedEmptyZh.primaryText)
        assertEquals("点一下结束", latchedEmptyZh.secondaryHint)
        assertTrue(latchedEmptyZh.showDismiss)
        assertTrue(latchedEmptyZh.showLevelMeter)

        val latchedPartialEn = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "hello world",
                rmsLevel = 0.6f,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = false,
        )!!
        assertEquals("hello world", latchedPartialEn.primaryText)
        assertEquals("Tap to finish", latchedPartialEn.secondaryHint)
        assertTrue(latchedPartialEn.showDismiss)
        assertTrue(latchedPartialEn.ellipsizeStart)

        val latchedNearingMax = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                nearingMaxDuration = true,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = true,
        )!!
        assertEquals("即将到达单次上限", latchedNearingMax.primaryText)
        assertEquals("点一下结束", latchedNearingMax.secondaryHint)
        assertEquals(VoiceTextTone.WARNING, latchedNearingMax.textTone)
        assertTrue(latchedNearingMax.showDismiss)

        assertEquals(
            VoiceMicVisualState.LATCHED,
            VoiceBarPresentation.resolveMicVisualState(
                VoicePhase.Listening(VoiceTarget.EDITOR, mode = VoiceListeningMode.LATCHED),
            ),
        )
    }

    @Test
    fun latchedSilenceWarningRendersLocalizedHintAndRespectsWarningPriority() {
        val emptyZh = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "",
                rmsLevel = 0.05f,
                silenceWarning = true,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = true,
        )!!
        assertEquals("没听到声音，即将结束", emptyZh.primaryText)
        assertNull(emptyZh.secondaryHint)
        assertEquals(VoiceTextTone.MUTED, emptyZh.textTone)
        assertTrue(emptyZh.showDismiss)
        assertTrue(emptyZh.showLevelMeter)

        val emptyEn = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "",
                rmsLevel = 0.05f,
                silenceWarning = true,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = false,
        )!!
        assertEquals("No speech, finishing soon", emptyEn.primaryText)
        assertNull(emptyEn.secondaryHint)
        assertEquals(VoiceTextTone.MUTED, emptyEn.textTone)

        val partialZh = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "周四下午三点开会",
                rmsLevel = 0.05f,
                silenceWarning = true,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = true,
        )!!
        assertEquals("周四下午三点开会", partialZh.primaryText)
        assertEquals("没听到声音，即将结束", partialZh.secondaryHint)
        assertEquals(VoiceTextTone.LIVE_PARTIAL, partialZh.textTone)
        assertTrue(partialZh.ellipsizeStart)

        val partialEn = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "Let's meet tomorrow",
                rmsLevel = 0.05f,
                silenceWarning = true,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = false,
        )!!
        assertEquals("Let's meet tomorrow", partialEn.primaryText)
        assertEquals("No speech, finishing soon", partialEn.secondaryHint)

        // Cap warning takes precedence over silence warning.
        val capOverridesSilence = VoiceBarPresentation.resolveStrip(
            VoicePhase.Listening(
                target = VoiceTarget.EDITOR,
                partialText = "快到了",
                nearingMaxDuration = true,
                silenceWarning = true,
                mode = VoiceListeningMode.LATCHED,
            ),
            isZh = true,
        )!!
        assertEquals("即将到达单次上限", capOverridesSilence.primaryText)
        assertEquals(VoiceTextTone.WARNING, capOverridesSilence.textTone)
    }

    @Test
    fun cancelPendingAndFlushingRenderExpectedStates() {
        val cancelPhase = VoicePhase.CancelPending(VoiceTarget.EDITOR, "abc")
        val cancel = VoiceBarPresentation.resolveStrip(cancelPhase)!!
        assertEquals("松手取消语音", cancel.primaryText)
        assertEquals(VoiceTextTone.ERROR_BOLD, cancel.textTone)
        assertFalse(cancel.showLevelMeter)
        assertEquals(VoiceMicVisualState.CANCEL_PENDING, VoiceBarPresentation.resolveMicVisualState(cancelPhase))

        val flushPhase = VoicePhase.Flushing(VoiceTarget.EDITOR, "abc")
        val flush = VoiceBarPresentation.resolveStrip(flushPhase)!!
        assertEquals("正在识别…", flush.primaryText)
        assertEquals(VoiceMicVisualState.DISABLED, VoiceBarPresentation.resolveMicVisualState(flushPhase))
    }

    @Test
    fun polishingTidiedToggleAndRawUndoStripsMatchSpec() {
        val polishing = VoiceBarPresentation.resolveStrip(VoicePhase.Polishing("原始口语"))!!
        assertEquals("正在整理成书面文字…", polishing.primaryText)
        assertEquals("用原话", polishing.actionLabel)
        assertEquals(VoiceChipTone.NEUTRAL, polishing.actionTone)
        assertEquals(VoiceBarAction.USE_RAW_DURING_POLISH, polishing.action)

        val polished = VoiceBarPresentation.resolveStrip(
            VoicePhase.TidiedToggle(rawText = "原话", polishedText = "整理版", showingPolished = true),
        )!!
        assertEquals("已整理", polished.primaryText)
        assertEquals("看原话", polished.actionLabel)
        assertEquals(VoiceChipTone.NEUTRAL, polished.actionTone)
        assertEquals(VoiceBarAction.TOGGLE_POLISHED_RAW, polished.action)

        val raw = VoiceBarPresentation.resolveStrip(
            VoicePhase.TidiedToggle(rawText = "原话", polishedText = "整理版", showingPolished = false),
        )!!
        assertEquals("这是你的原话", raw.primaryText)
        assertEquals("用整理版", raw.actionLabel)
        assertEquals(VoiceChipTone.ACCENT, raw.actionTone)
        assertEquals(VoiceBarAction.TOGGLE_POLISHED_RAW, raw.action)

        val undo = VoiceBarPresentation.resolveStrip(
            VoicePhase.RawCommittedUndo(rawText = "原话"),
        )!!
        assertEquals("语音已上屏", undo.primaryText)
        assertEquals("撤销", undo.actionLabel)
        assertEquals(VoiceBarAction.UNDO_RAW_COMMIT, undo.action)
    }

    @Test
    fun downloadConfirmAndProgressFormatMiBAccurately() {
        val total = VoiceModelManifest.DEFAULT.totalBytes // 169,227,953 B ≈ 161 MiB
        assertEquals(161L, VoiceBarPresentation.formatWholeMiB(total, allowZero = false))
        assertEquals(68L, VoiceBarPresentation.formatWholeMiB((total * 42L) / 100L))

        val wifi = VoiceBarPresentation.resolveStrip(
            VoicePhase.ModelDownloadConfirm(
                target = VoiceTarget.EDITOR,
                modelBytes = total,
                isMeteredNetwork = false,
            ),
        )!!
        assertEquals("语音需下载离线模型（161 MB）", wifi.primaryText)
        assertEquals("下载", wifi.actionLabel)
        assertEquals(VoiceBarAction.CONFIRM_DOWNLOAD, wifi.action)
        assertTrue(wifi.showDismiss)

        val metered = VoiceBarPresentation.resolveStrip(
            VoicePhase.ModelDownloadConfirm(
                target = VoiceTarget.EDITOR,
                modelBytes = total,
                isMeteredNetwork = true,
            ),
        )!!
        assertEquals("当前为流量，模型约 161 MB", metered.primaryText)
        assertEquals("仍要下载", metered.actionLabel)
        assertTrue(metered.showDismiss)

        val resumed = VoiceBarPresentation.resolveStrip(
            VoicePhase.ModelDownloadConfirm(
                target = VoiceTarget.EDITOR,
                modelBytes = total,
                isMeteredNetwork = false,
                hasPartialCache = true,
                cachedBytes = 68L * 1024L * 1024L,
            ),
        )!!
        assertEquals("语音离线模型（已下 68/161 MB）", resumed.primaryText)
        assertEquals("继续下载", resumed.actionLabel)

        val progress = VoiceBarPresentation.resolveStrip(
            VoicePhase.ModelDownloading(
                downloadedBytes = (total * 42L) / 100L,
                totalBytes = total,
                progressPercent = 42,
                verifying = false,
            ),
        )!!
        assertEquals("下载语音模型 42%（68/161 MB）", progress.primaryText)
        assertEquals(0.42f, progress.downloadProgressFraction!!, 0.001f)
        assertEquals("取消", progress.actionLabel)
        assertEquals(VoiceBarAction.CANCEL_DOWNLOAD, progress.action)
        assertTrue(progress.isBackgroundDownload)

        val verifying = VoiceBarPresentation.resolveStrip(
            VoicePhase.ModelDownloading(
                downloadedBytes = total,
                totalBytes = total,
                progressPercent = 100,
                verifying = true,
            ),
        )!!
        assertEquals("正在校验语音模型…", verifying.primaryText)
        assertEquals(1f, verifying.downloadProgressFraction!!, 0.001f)
    }

    @Test
    fun permissionAndNoticeStatesMapCorrectly() {
        val first = VoiceBarPresentation.resolveStrip(
            VoicePhase.PermissionRequired(VoicePermissionStatus.NOT_REQUESTED, VoiceTarget.EDITOR),
        )!!
        assertEquals("需要麦克风权限才能语音输入", first.primaryText)
        assertEquals("去授权", first.actionLabel)
        assertTrue(first.showDismiss)

        val retry = VoiceBarPresentation.resolveStrip(
            VoicePhase.PermissionRequired(VoicePermissionStatus.DENIED_RETRYABLE, VoiceTarget.EDITOR),
        )!!
        assertEquals("未授予麦克风权限", retry.primaryText)
        assertEquals("重试", retry.actionLabel)

        val permDenied = VoiceBarPresentation.resolveStrip(
            VoicePhase.PermissionRequired(VoicePermissionStatus.PERMANENTLY_DENIED, VoiceTarget.EDITOR),
        )!!
        assertEquals("麦克风权限已关闭", permDenied.primaryText)
        assertEquals("去系统设置", permDenied.actionLabel)

        val okNotice = VoiceBarPresentation.resolveStrip(VoicePhase.Notice("已取消", isError = false))!!
        assertEquals(VoiceTextTone.MUTED, okNotice.textTone)
        assertFalse(okNotice.showDismiss)

        val errNotice = VoiceBarPresentation.resolveStrip(VoicePhase.Notice("录音异常", isError = true))!!
        assertEquals(VoiceTextTone.ERROR, errNotice.textTone)
        assertTrue(errNotice.showDismiss)
    }

    @Test
    fun levelBarFractionsAreBoundedAndSilentAtZero() {
        val silent = VoiceBarPresentation.computeLevelBarFractions(0f)
        assertEquals(3, silent.size)
        assertTrue(silent.all { it == 0f })

        val mid = VoiceBarPresentation.computeLevelBarFractions(0.5f)
        assertTrue(mid[1] > mid[2] && mid[2] > mid[0])
        assertTrue(mid.all { it in 0f..1f })

        val clipped = VoiceBarPresentation.computeLevelBarFractions(2.5f)
        assertEquals(1f, clipped[1], 0.001f)
    }

    @Test
    fun micDragUpDpComputesUpwardDistanceInDp() {
        assertEquals(48f, VoiceBarPresentation.computeMicDragUpDp(500f, 404f, 2f), 0.001f)
        assertEquals(-10f, VoiceBarPresentation.computeMicDragUpDp(500f, 520f, 2f), 0.001f)
        assertEquals(0f, VoiceBarPresentation.computeMicDragUpDp(500f, 404f, 0f), 0.001f)
    }

    @Test
    fun selectionReactionIgnoresOwnComposingAndCancelsOnUserCursorMove() {
        val listening = VoicePhase.Listening(VoiceTarget.EDITOR, partialText = "你好")
        // Self setComposingText("你好", 1) moves cursor to candidatesEnd: must NOT cancel.
        assertEquals(
            VoiceSelectionReaction.NONE,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = listening,
                oldSelStart = 3,
                oldSelEnd = 3,
                newSelStart = 5,
                newSelEnd = 5,
                candidatesStart = 3,
                candidatesEnd = 5,
            ),
        )
        // User taps elsewhere in editor (no composing span or cursor outside): MUST cancel.
        assertEquals(
            VoiceSelectionReaction.CANCEL_CAPTURE,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = listening,
                oldSelStart = 5,
                oldSelEnd = 5,
                newSelStart = 1,
                newSelEnd = 1,
                candidatesStart = -1,
                candidatesEnd = -1,
            ),
        )
        // User selects text while recording: MUST cancel.
        assertEquals(
            VoiceSelectionReaction.CANCEL_CAPTURE,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = listening,
                oldSelStart = 5,
                oldSelEnd = 5,
                newSelStart = 0,
                newSelEnd = 4,
                candidatesStart = -1,
                candidatesEnd = -1,
            ),
        )
        // Unchanged cursor does nothing.
        assertEquals(
            VoiceSelectionReaction.NONE,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = listening,
                oldSelStart = 5,
                oldSelEnd = 5,
                newSelStart = 5,
                newSelEnd = 5,
                candidatesStart = -1,
                candidatesEnd = -1,
            ),
        )
        // Polishing finalizes raw on external cursor move, ignores own composing ack.
        val polishing = VoicePhase.Polishing("原始文本")
        assertEquals(
            VoiceSelectionReaction.NONE,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = polishing,
                oldSelStart = 0,
                oldSelEnd = 0,
                newSelStart = 4,
                newSelEnd = 4,
                candidatesStart = 0,
                candidatesEnd = 4,
            ),
        )
        assertEquals(
            VoiceSelectionReaction.FINALIZE_POLISH,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = polishing,
                oldSelStart = 4,
                oldSelEnd = 4,
                newSelStart = 1,
                newSelEnd = 1,
                candidatesStart = -1,
                candidatesEnd = -1,
            ),
        )
        // Toggle & undo forward to VoiceController.onSelectionChanged.
        assertEquals(
            VoiceSelectionReaction.FORWARD_TO_CONTROLLER,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = VoicePhase.TidiedToggle("a", "b", true),
                oldSelStart = 1,
                oldSelEnd = 1,
                newSelStart = 0,
                newSelEnd = 0,
                candidatesStart = -1,
                candidatesEnd = -1,
            ),
        )
        assertEquals(
            VoiceSelectionReaction.FORWARD_TO_CONTROLLER,
            VoiceBarPresentation.resolveSelectionReaction(
                phase = VoicePhase.RawCommittedUndo("a"),
                oldSelStart = 1,
                oldSelEnd = 1,
                newSelStart = 0,
                newSelEnd = 0,
                candidatesStart = -1,
                candidatesEnd = -1,
            ),
        )
    }
}
