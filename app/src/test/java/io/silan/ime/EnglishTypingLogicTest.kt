package io.silan.ime

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishTypingLogicTest {
    @Test
    fun shiftStateMachineSingleTapAndSlowSecondTapToggleOff() {
        val sm = ShiftStateMachine(doubleTapTimeoutMs = 300L)
        assertEquals(ShiftState.OFF, sm.state)
        assertFalse(sm.isUpperCase)
        assertFalse(sm.isLocked)

        assertEquals(ShiftState.ONE_SHOT, sm.onShiftTap(1000L))
        assertTrue(sm.isUpperCase)
        assertFalse(sm.isLocked)

        // Second tap after timeout (> 300 ms) turns shift off instead of locking.
        assertEquals(ShiftState.OFF, sm.onShiftTap(1301L))
        assertFalse(sm.isUpperCase)
        assertFalse(sm.isLocked)
    }

    @Test
    fun shiftStateMachineDoubleTapLocksAndSingleTapUnlocks() {
        val sm = ShiftStateMachine(doubleTapTimeoutMs = 300L)
        assertEquals(ShiftState.ONE_SHOT, sm.onShiftTap(1000L))
        assertEquals(ShiftState.CAPS_LOCK, sm.onShiftTap(1300L))
        assertTrue(sm.isUpperCase)
        assertTrue(sm.isLocked)

        // Committing letters preserves caps lock.
        assertEquals(ShiftState.CAPS_LOCK, sm.onLetterCommitted())
        assertEquals(ShiftState.CAPS_LOCK, sm.onLetterCommitted())

        // Single tap while locked immediately unlocks, even within 300 ms.
        assertEquals(ShiftState.OFF, sm.onShiftTap(1400L))
        assertFalse(sm.isUpperCase)
        assertFalse(sm.isLocked)
    }

    @Test
    fun shiftStateMachineLetterCommitClearsOneShotAndResetsDoubleTapWindow() {
        val sm = ShiftStateMachine(doubleTapTimeoutMs = 300L)
        assertEquals(ShiftState.ONE_SHOT, sm.onShiftTap(1000L))
        assertEquals(ShiftState.OFF, sm.onLetterCommitted())

        // Tapping shift again right after typing a letter enters ONE_SHOT, not CAPS_LOCK.
        assertEquals(ShiftState.ONE_SHOT, sm.onShiftTap(1150L))
        sm.onNonShiftKey()
        // After an intervening non-shift key, tapping shift turns ONE_SHOT off rather than locking.
        assertEquals(ShiftState.OFF, sm.onShiftTap(1200L))
    }

    @Test
    fun shiftStateMachineAutoCapInteraction() {
        val sm = ShiftStateMachine(doubleTapTimeoutMs = 300L)

        // Auto-cap engages ONE_SHOT from OFF.
        assertTrue(sm.applyAutoCap(true))
        assertEquals(ShiftState.ONE_SHOT, sm.state)
        assertTrue(sm.isFromAutoCap)

        // Single tap cancels auto-cap; immediate second tap enters CAPS_LOCK.
        assertEquals(ShiftState.OFF, sm.onShiftTap(2000L))
        assertEquals(ShiftState.CAPS_LOCK, sm.onShiftTap(2200L))

        // Auto-cap false never overrides CAPS_LOCK.
        assertFalse(sm.applyAutoCap(false))
        assertEquals(ShiftState.CAPS_LOCK, sm.state)

        // Unlock, then verify auto-cap false clears auto-cap ONE_SHOT but leaves manual ONE_SHOT intact.
        assertEquals(ShiftState.OFF, sm.onShiftTap(2500L))
        assertTrue(sm.applyAutoCap(true))
        assertTrue(sm.applyAutoCap(false))
        assertEquals(ShiftState.OFF, sm.state)

        assertEquals(ShiftState.ONE_SHOT, sm.onShiftTap(3000L))
        assertFalse(sm.applyAutoCap(false))
        assertEquals(ShiftState.ONE_SHOT, sm.state)
    }

    @Test
    fun autoCapitalizeRespectsCapFlagsAndCursorCapsMode() {
        val sentences = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val words = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        val chars = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS

        assertTrue(
            EnglishAutoAssist.shouldAutoCapitalize(
                enabled = true,
                isEnglishDirectEntry = true,
                inputType = sentences,
                cursorCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            ),
        )
        assertTrue(
            EnglishAutoAssist.shouldAutoCapitalize(
                enabled = true,
                isEnglishDirectEntry = true,
                inputType = words,
                cursorCapsMode = InputType.TYPE_TEXT_FLAG_CAP_WORDS,
            ),
        )
        assertTrue(
            EnglishAutoAssist.shouldAutoCapitalize(
                enabled = true,
                isEnglishDirectEntry = true,
                inputType = chars,
                cursorCapsMode = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS,
            ),
        )

        // Mid-sentence (cursorCapsMode == 0) does not capitalize.
        assertFalse(
            EnglishAutoAssist.shouldAutoCapitalize(
                enabled = true,
                isEnglishDirectEntry = true,
                inputType = sentences,
                cursorCapsMode = 0,
            ),
        )

        // Plain text field with no CAP flags does not auto-capitalize.
        assertFalse(
            EnglishAutoAssist.shouldAutoCapitalize(
                enabled = true,
                isEnglishDirectEntry = true,
                inputType = InputType.TYPE_CLASS_TEXT,
                cursorCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            ),
        )

        // Disabled setting or zh/rime mode never auto-capitalizes.
        assertFalse(
            EnglishAutoAssist.shouldAutoCapitalize(
                enabled = false,
                isEnglishDirectEntry = true,
                inputType = sentences,
                cursorCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            ),
        )
        assertFalse(
            EnglishAutoAssist.shouldAutoCapitalize(
                enabled = true,
                isEnglishDirectEntry = false,
                inputType = sentences,
                cursorCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            ),
        )
    }

    @Test
    fun autoCapitalizeExcludesEmailUrlPasswordAndNonTextFields() {
        val capFlag = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val excluded = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or capFlag,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS or capFlag,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or capFlag,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or capFlag,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or capFlag,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD or capFlag,
            InputType.TYPE_CLASS_NUMBER or capFlag,
            InputType.TYPE_CLASS_PHONE or capFlag,
            InputType.TYPE_CLASS_DATETIME or capFlag,
            0,
        )
        for (type in excluded) {
            assertFalse(
                "Expected no auto-cap for inputType 0x${type.toString(16)}",
                EnglishAutoAssist.shouldAutoCapitalize(
                    enabled = true,
                    isEnglishDirectEntry = true,
                    inputType = type,
                    cursorCapsMode = capFlag,
                ),
            )
        }
    }

    @Test
    fun doubleSpacePeriodTriggersAfterLetterOrDigitWithinTimeout() {
        val textField = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        for (before in listOf("a ", "Z ", "9 ", "hello ", "2026 ")) {
            assertTrue(
                "Expected double-space period for '$before'",
                EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                    enabled = true,
                    isEnglishDirectEntry = true,
                    isComposing = false,
                    inputType = textField,
                    lastSpaceTapMs = 1000L,
                    nowMs = 1250L,
                    textBeforeCursor = before,
                ),
            )
        }

        // Exact timeout boundary succeeds; 1 ms past timeout fails.
        assertTrue(
            EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                enabled = true,
                isEnglishDirectEntry = true,
                isComposing = false,
                inputType = textField,
                lastSpaceTapMs = 1000L,
                nowMs = 1000L + EnglishAutoAssist.DOUBLE_SPACE_TIMEOUT_MS,
                textBeforeCursor = "a ",
            ),
        )
        assertFalse(
            EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                enabled = true,
                isEnglishDirectEntry = true,
                isComposing = false,
                inputType = textField,
                lastSpaceTapMs = 1000L,
                nowMs = 1001L + EnglishAutoAssist.DOUBLE_SPACE_TIMEOUT_MS,
                textBeforeCursor = "a ",
            ),
        )
    }

    @Test
    fun doubleSpacePeriodRejectsNonAlnumContextModesAndExcludedFields() {
        val textField = InputType.TYPE_CLASS_TEXT

        // Must only fire after a letter or digit followed by a single space.
        for (before in listOf(null, "", " ", "  ", ". ", ", ", "! ", "? ", "- ", "\n ", "abc")) {
            assertFalse(
                "Expected no double-space period for '$before'",
                EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                    enabled = true,
                    isEnglishDirectEntry = true,
                    isComposing = false,
                    inputType = textField,
                    lastSpaceTapMs = 1000L,
                    nowMs = 1200L,
                    textBeforeCursor = before,
                ),
            )
        }

        // Disabled, zh/rime mode, composing, or no prior space tap.
        assertFalse(
            EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                enabled = false,
                isEnglishDirectEntry = true,
                isComposing = false,
                inputType = textField,
                lastSpaceTapMs = 1000L,
                nowMs = 1200L,
                textBeforeCursor = "a ",
            ),
        )
        assertFalse(
            EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                enabled = true,
                isEnglishDirectEntry = false,
                isComposing = false,
                inputType = textField,
                lastSpaceTapMs = 1000L,
                nowMs = 1200L,
                textBeforeCursor = "a ",
            ),
        )
        assertFalse(
            EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                enabled = true,
                isEnglishDirectEntry = true,
                isComposing = true,
                inputType = textField,
                lastSpaceTapMs = 1000L,
                nowMs = 1200L,
                textBeforeCursor = "a ",
            ),
        )
        assertFalse(
            EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                enabled = true,
                isEnglishDirectEntry = true,
                isComposing = false,
                inputType = textField,
                lastSpaceTapMs = null,
                nowMs = 1200L,
                textBeforeCursor = "a ",
            ),
        )

        // Excluded fields: email, URL, password, visible-password, number, phone, datetime.
        val excluded = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME,
        )
        for (type in excluded) {
            assertFalse(
                "Expected no double-space period for inputType 0x${type.toString(16)}",
                EnglishAutoAssist.shouldInsertDoubleSpacePeriod(
                    enabled = true,
                    isEnglishDirectEntry = true,
                    isComposing = false,
                    inputType = type,
                    lastSpaceTapMs = 1000L,
                    nowMs = 1200L,
                    textBeforeCursor = "a ",
                ),
            )
        }
    }
}
