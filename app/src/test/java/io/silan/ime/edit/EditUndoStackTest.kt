package io.silan.ime.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditUndoStackTest {
    @Test
    fun boundedSizeDropsOldestEntriesBeyondLimit() {
        val stack = EditUndoStack(maxSize = EditUndoStack.DEFAULT_MAX_SIZE)
        for (i in 1..25) {
            stack.record(committedText = "t$i", expectedCursorPos = i * 2)
        }

        assertEquals(20, stack.size)
        assertEquals("t25", stack.peek()?.committedText)

        var poppedCount = 0
        var lastPoppedLen = 0
        for (i in 25 downTo 6) {
            val expected = "t$i"
            val plan = stack.popApplicableUndo(
                hasSelection = false,
                currentCursorPos = i * 2,
                textBeforeCursorProvider = { expected },
            )
            assertTrue("Expected Apply for entry $i", plan is UndoPlan.Apply)
            val apply = plan as UndoPlan.Apply
            assertEquals(expected.length, apply.deleteBeforeCursorChars)
            lastPoppedLen = apply.deleteBeforeCursorChars
            poppedCount++
        }
        assertEquals(20, poppedCount)
        assertEquals("t6".length, lastPoppedLen)
        assertTrue(stack.isEmpty())
    }

    @Test
    fun undoAppliesWhenTextBeforeCursorAndCursorMatch() {
        val stack = EditUndoStack()
        stack.record(committedText = "你好", replacedText = "", expectedCursorPos = 5)

        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 5,
            textBeforeCursorProvider = { chars ->
                assertEquals(2, chars)
                "你好"
            },
        )

        assertEquals(
            UndoPlan.Apply(deleteBeforeCursorChars = 2, restoreText = "", expectedCursorAfter = 3),
            plan,
        )
        assertTrue(stack.isEmpty())
    }

    @Test
    fun undoAppliesWhenCursorPositionIsUnknownButTextBeforeCursorMatches() {
        val stack = EditUndoStack()
        stack.record(committedText = "hello", replacedText = "", expectedCursorPos = -1)

        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = -1,
            textBeforeCursorProvider = { "hello" },
        )

        assertEquals(
            UndoPlan.Apply(deleteBeforeCursorChars = 5, restoreText = "", expectedCursorAfter = -1),
            plan,
        )
    }

    @Test
    fun undoRestoresReplacedTextForPasteOrAiRewrite() {
        val stack = EditUndoStack()
        // Replaced "旧内容" (3 chars) starting at index 4 with "新的改写内容" (6 chars) -> cursor at 10.
        stack.record(
            committedText = "新的改写内容",
            replacedText = "旧内容",
            expectedCursorPos = 10,
        )

        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 10,
            textBeforeCursorProvider = { "新的改写内容" },
        )

        assertEquals(
            UndoPlan.Apply(
                deleteBeforeCursorChars = 6,
                restoreText = "旧内容",
                expectedCursorAfter = 7,
            ),
            plan,
        )
    }

    @Test
    fun undoRestoresCutSelectionWhenCursorRemainsAtCutPosition() {
        val stack = EditUndoStack()
        stack.record(committedText = "", replacedText = "被剪切的文字", expectedCursorPos = 3)

        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 3,
            textBeforeCursorProvider = { "" },
        )

        assertEquals(
            UndoPlan.Apply(
                deleteBeforeCursorChars = 0,
                restoreText = "被剪切的文字",
                expectedCursorAfter = 9,
            ),
            plan,
        )
    }

    @Test
    fun cutUndoFallsBackAndDropsStaleWhenCursorMoved() {
        val stack = EditUndoStack()
        stack.record(committedText = "先输入", expectedCursorPos = 3)
        stack.record(committedText = "", replacedText = "被剪切", expectedCursorPos = 3)

        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 8,
            textBeforeCursorProvider = { "" },
        )

        assertEquals(UndoPlan.FallbackCtrlZ, plan)
        assertTrue(stack.isEmpty())
    }

    @Test
    fun staleTextMismatchFallsBackToCtrlZAndDropsStaleEntries() {
        val stack = EditUndoStack()
        stack.record(committedText = "第一句", expectedCursorPos = 3)
        stack.record(committedText = "第二句", expectedCursorPos = 6)

        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 6,
            textBeforeCursorProvider = { "已改动" },
        )

        assertEquals(UndoPlan.FallbackCtrlZ, plan)
        assertTrue(stack.isEmpty())
    }

    @Test
    fun staleCursorDriftFallsBackToCtrlZAndDropsStaleEntries() {
        val stack = EditUndoStack()
        stack.record(committedText = "abc", expectedCursorPos = 7)

        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 3,
            textBeforeCursorProvider = { "abc" },
        )

        assertEquals(UndoPlan.FallbackCtrlZ, plan)
        assertTrue(stack.isEmpty())
    }

    @Test
    fun activeSelectionFallsBackToCtrlZAndDropsStaleEntries() {
        val stack = EditUndoStack()
        stack.record(committedText = "abc", expectedCursorPos = 3)

        val plan = stack.popApplicableUndo(
            hasSelection = true,
            currentCursorPos = 3,
            textBeforeCursorProvider = { "abc" },
        )

        assertEquals(UndoPlan.FallbackCtrlZ, plan)
        assertTrue(stack.isEmpty())
    }

    @Test
    fun emptyStackFallsBackToCtrlZ() {
        val stack = EditUndoStack()
        val plan = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 0,
            textBeforeCursorProvider = { "" },
        )
        assertEquals(UndoPlan.FallbackCtrlZ, plan)
    }

    @Test
    fun consecutiveUndosWalkStackInLifoOrder() {
        val stack = EditUndoStack()
        stack.record(committedText = "你好", expectedCursorPos = 2)
        stack.record(committedText = "世界", expectedCursorPos = 4)

        val first = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 4,
            textBeforeCursorProvider = { "世界" },
        )
        assertEquals(
            UndoPlan.Apply(deleteBeforeCursorChars = 2, restoreText = "", expectedCursorAfter = 2),
            first,
        )

        val second = stack.popApplicableUndo(
            hasSelection = false,
            currentCursorPos = 2,
            textBeforeCursorProvider = { "你好" },
        )
        assertEquals(
            UndoPlan.Apply(deleteBeforeCursorChars = 2, restoreText = "", expectedCursorAfter = 0),
            second,
        )
        assertTrue(stack.isEmpty())
    }

    @Test
    fun clearsOnDifferentEditorOrFinishInputButPreservesSameEditorRestart() {
        val stack = EditUndoStack()
        val editorA = EditorSessionKey("com.example.chat", fieldId = 1, inputType = 1, imeOptions = 4)
        val editorB = EditorSessionKey("com.example.chat", fieldId = 2, inputType = 1, imeOptions = 4)

        stack.onEditorStarted(editorA, restarting = false)
        stack.record(committedText = "草稿", expectedCursorPos = 2)
        assertEquals(1, stack.size)

        // Same field restarting (e.g. rotation) preserves stack.
        stack.onEditorStarted(editorA, restarting = true)
        assertEquals(1, stack.size)

        // Switching to a different field clears stack even if restarting=true.
        stack.onEditorStarted(editorB, restarting = true)
        assertTrue(stack.isEmpty())

        // Recording in B, then non-restarting onStartInput clears stack.
        stack.record(committedText = "回复", expectedCursorPos = 2)
        assertEquals(1, stack.size)
        stack.onEditorStarted(editorB, restarting = false)
        assertTrue(stack.isEmpty())

        // onFinishInput clears stack.
        stack.record(committedText = "完成", expectedCursorPos = 2)
        stack.onInputFinished()
        assertTrue(stack.isEmpty())
        assertNull(stack.peek())
    }

    @Test
    fun popIfTopMatchesCommittedRemovesMatchingTopOnly() {
        val stack = EditUndoStack()
        stack.record(committedText = "AI草稿", replacedText = "原文", expectedCursorPos = 4)

        assertFalse(stack.popIfTopMatchesCommitted("别的"))
        assertEquals(1, stack.size)
        assertTrue(stack.popIfTopMatchesCommitted("AI草稿"))
        assertTrue(stack.isEmpty())
    }

    @Test
    fun ignoresEmptyEntriesAndNeverLeaksTextInToString() {
        val stack = EditUndoStack()
        stack.record(committedText = "", replacedText = "", expectedCursorPos = 0)
        assertTrue(stack.isEmpty())

        val secret = "SUPER_SECRET_USER_TEXT"
        stack.record(committedText = secret, replacedText = "OLD_SECRET", expectedCursorPos = secret.length)
        val entryString = stack.peek().toString()
        assertFalse(entryString.contains(secret))
        assertFalse(entryString.contains("OLD_SECRET"))
    }

    @Test
    fun consecutiveTypingUndoesAsOneRunUntilSentenceEnd() {
        val stack = EditUndoStack()
        stack.record("你好", expectedCursorPos = 2, isTyping = true)
        stack.record("，", expectedCursorPos = 3, isTyping = true)
        stack.record("世界", expectedCursorPos = 5, isTyping = true)
        stack.record("。", expectedCursorPos = 6, isTyping = true)
        stack.record("ok", expectedCursorPos = 8, isTyping = true)
        assertEquals(2, stack.size)
        assertEquals("ok", stack.peek()?.committedText)

        stack.popApplicableUndo(false, 8) { "ok" }
        val plan = stack.popApplicableUndo(false, 6) { "你好，世界。" } as UndoPlan.Apply
        assertEquals(6, plan.deleteBeforeCursorChars)
        assertEquals(0, plan.expectedCursorAfter)
    }

    @Test
    fun pastesAndNonContiguousTypingStaySeparateSteps() {
        val stack = EditUndoStack()
        stack.record("ab", expectedCursorPos = 2, isTyping = true)
        stack.record("粘贴", expectedCursorPos = 4)
        stack.record("c", expectedCursorPos = 5, isTyping = true)
        stack.record("d", expectedCursorPos = 9, isTyping = true)
        assertEquals(4, stack.size)
    }
}
