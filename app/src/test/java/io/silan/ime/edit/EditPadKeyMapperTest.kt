package io.silan.ime.edit

import org.junit.Assert.assertEquals
import org.junit.Test

class EditPadKeyMapperTest {
    @Test
    fun arrowsWithoutSelectionMapToPlainDpadKeyCodes() {
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_LEFT, EditPadKeyMapper.META_NONE),
            EditPadKeyMapper.mapDirection(EditDirection.LEFT, selecting = false),
        )
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_RIGHT, EditPadKeyMapper.META_NONE),
            EditPadKeyMapper.mapDirection(EditDirection.RIGHT, selecting = false),
        )
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_UP, EditPadKeyMapper.META_NONE),
            EditPadKeyMapper.mapDirection(EditDirection.UP, selecting = false),
        )
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_DOWN, EditPadKeyMapper.META_NONE),
            EditPadKeyMapper.mapDirection(EditDirection.DOWN, selecting = false),
        )
    }

    @Test
    fun arrowsWithSelectionAddMetaShiftOn() {
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_LEFT, EditPadKeyMapper.META_SHIFT_ON),
            EditPadKeyMapper.mapDirection(EditDirection.LEFT, selecting = true),
        )
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_RIGHT, EditPadKeyMapper.META_SHIFT_ON),
            EditPadKeyMapper.mapDirection(EditDirection.RIGHT, selecting = true),
        )
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_UP, EditPadKeyMapper.META_SHIFT_ON),
            EditPadKeyMapper.mapDirection(EditDirection.UP, selecting = true),
        )
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_DPAD_DOWN, EditPadKeyMapper.META_SHIFT_ON),
            EditPadKeyMapper.mapDirection(EditDirection.DOWN, selecting = true),
        )
    }

    @Test
    fun ctrlZUndoSpecMapsToKeycodeZWithMetaCtrlOn() {
        assertEquals(
            EditKeyEventSpec(EditPadKeyMapper.KEYCODE_Z, EditPadKeyMapper.META_CTRL_ON),
            EditPadKeyMapper.ctrlZUndoSpec(),
        )
    }

    @Test
    fun fallbackSelectionMovesCursorAndCollapsesExistingSelection() {
        val text = "abcdef"
        assertEquals(
            SelectionRange(2, 2),
            EditPadKeyMapper.computeFallbackSelection(text, 3, 3, EditDirection.LEFT, selecting = false),
        )
        assertEquals(
            SelectionRange(0, 0),
            EditPadKeyMapper.computeFallbackSelection(text, 0, 0, EditDirection.LEFT, selecting = false),
        )
        assertEquals(
            SelectionRange(6, 6),
            EditPadKeyMapper.computeFallbackSelection(text, 6, 6, EditDirection.RIGHT, selecting = false),
        )
        // Collapses active selection to the corresponding edge when selecting is off.
        assertEquals(
            SelectionRange(1, 1),
            EditPadKeyMapper.computeFallbackSelection(text, 1, 4, EditDirection.LEFT, selecting = false),
        )
        assertEquals(
            SelectionRange(4, 4),
            EditPadKeyMapper.computeFallbackSelection(text, 1, 4, EditDirection.RIGHT, selecting = false),
        )
    }

    @Test
    fun fallbackSelectionExtendsFromAnchorWhenSelecting() {
        val text = "你好世界"
        val step1 = EditPadKeyMapper.computeFallbackSelection(
            text = text,
            selStart = 2,
            selEnd = 2,
            direction = EditDirection.RIGHT,
            selecting = true,
            anchor = 2,
        )
        assertEquals(SelectionRange(2, 3), step1)

        val step2 = EditPadKeyMapper.computeFallbackSelection(
            text = text,
            selStart = step1.start,
            selEnd = step1.end,
            direction = EditDirection.RIGHT,
            selecting = true,
            anchor = 2,
        )
        assertEquals(SelectionRange(2, 4), step2)

        val stepLeft = EditPadKeyMapper.computeFallbackSelection(
            text = text,
            selStart = 2,
            selEnd = 2,
            direction = EditDirection.LEFT,
            selecting = true,
            anchor = 2,
        )
        assertEquals(SelectionRange(2, 1), stepLeft)
    }

    @Test
    fun fallbackSelectionMovesVerticallyAcrossLines() {
        val text = "first line\nhi\nthird line"
        // Line 0: 0..10 ("first line"), '\n' at 10
        // Line 1: 11..13 ("hi"), '\n' at 13
        // Line 2: 14..24 ("third line")
        // Column 6 on line 0 -> line 1 clamps to end of "hi" (index 13)
        assertEquals(
            SelectionRange(13, 13),
            EditPadKeyMapper.computeFallbackSelection(text, 6, 6, EditDirection.DOWN, selecting = false),
        )
        // Column 1 on line 1 (index 12) -> line 0 col 1 (index 1)
        assertEquals(
            SelectionRange(1, 1),
            EditPadKeyMapper.computeFallbackSelection(text, 12, 12, EditDirection.UP, selecting = false),
        )
        // Extending selection down from line 0 col 2 (index 2) to line 1 col 2 (index 13)
        assertEquals(
            SelectionRange(2, 13),
            EditPadKeyMapper.computeFallbackSelection(text, 2, 2, EditDirection.DOWN, selecting = true, anchor = 2),
        )
        // Clamping at boundaries
        assertEquals(
            SelectionRange(0, 0),
            EditPadKeyMapper.computeFallbackSelection(text, 3, 3, EditDirection.UP, selecting = false),
        )
        assertEquals(
            SelectionRange(text.length, text.length),
            EditPadKeyMapper.computeFallbackSelection(text, 16, 16, EditDirection.DOWN, selecting = false),
        )
    }

    @Test
    fun fallbackSelectionRespectsSurrogatePairs() {
        val text = "a😀b" // indices: 'a'=0, high=1, low=2, 'b'=3
        assertEquals(
            SelectionRange(3, 3),
            EditPadKeyMapper.computeFallbackSelection(text, 1, 1, EditDirection.RIGHT, selecting = false),
        )
        assertEquals(
            SelectionRange(1, 1),
            EditPadKeyMapper.computeFallbackSelection(text, 3, 3, EditDirection.LEFT, selecting = false),
        )
    }
}
