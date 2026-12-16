package io.silan.ime.edit

enum class EditDirection {
    LEFT,
    RIGHT,
    UP,
    DOWN,
}

data class EditKeyEventSpec(
    val keyCode: Int,
    val metaState: Int,
)

data class SelectionRange(
    val start: Int,
    val end: Int,
)

/**
 * Pure key-event and selection-fallback mapping for the edit panel cursor pad.
 * Numeric keycode and meta-state constants match `android.view.KeyEvent` so the logic stays
 * unit-testable on the JVM without Android framework stubs.
 */
object EditPadKeyMapper {
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_Z = 54

    const val META_NONE = 0
    const val META_SHIFT_ON = 1
    const val META_CTRL_ON = 4096

    fun mapDirection(direction: EditDirection, selecting: Boolean): EditKeyEventSpec {
        val keyCode = when (direction) {
            EditDirection.LEFT -> KEYCODE_DPAD_LEFT
            EditDirection.RIGHT -> KEYCODE_DPAD_RIGHT
            EditDirection.UP -> KEYCODE_DPAD_UP
            EditDirection.DOWN -> KEYCODE_DPAD_DOWN
        }
        return EditKeyEventSpec(
            keyCode = keyCode,
            metaState = if (selecting) META_SHIFT_ON else META_NONE,
        )
    }

    fun ctrlZUndoSpec(): EditKeyEventSpec =
        EditKeyEventSpec(keyCode = KEYCODE_Z, metaState = META_CTRL_ON)

    /**
     * Computes a fallback selection range from extracted editor text when DPAD key events cannot
     * be dispatched. Preserves [anchor] while extending selection and steps by code point so
     * surrogate pairs are never split.
     */
    fun computeFallbackSelection(
        text: String,
        selStart: Int,
        selEnd: Int,
        direction: EditDirection,
        selecting: Boolean,
        anchor: Int? = null,
    ): SelectionRange {
        val len = text.length
        val clampedStart = selStart.coerceIn(0, len)
        val clampedEnd = selEnd.coerceIn(0, len)
        val hasSelection = clampedStart != clampedEnd

        if (!selecting && hasSelection && (direction == EditDirection.LEFT || direction == EditDirection.RIGHT)) {
            val edge = if (direction == EditDirection.LEFT) {
                minOf(clampedStart, clampedEnd)
            } else {
                maxOf(clampedStart, clampedEnd)
            }
            return SelectionRange(edge, edge)
        }

        val resolvedAnchor = when {
            !selecting -> clampedEnd
            anchor != null && anchor in 0..len -> anchor
            else -> clampedStart
        }
        val focus = when {
            !selecting -> clampedEnd
            resolvedAnchor == clampedStart -> clampedEnd
            resolvedAnchor == clampedEnd -> clampedStart
            else -> clampedEnd
        }

        val nextFocus = moveCursor(text, focus, direction)
        return if (selecting) {
            SelectionRange(start = resolvedAnchor, end = nextFocus)
        } else {
            SelectionRange(start = nextFocus, end = nextFocus)
        }
    }

    private fun moveCursor(text: String, pos: Int, direction: EditDirection): Int {
        val len = text.length
        val cur = pos.coerceIn(0, len)
        return when (direction) {
            EditDirection.LEFT -> {
                if (cur <= 0) 0 else Character.offsetByCodePoints(text, cur, -1)
            }
            EditDirection.RIGHT -> {
                if (cur >= len) len else Character.offsetByCodePoints(text, cur, 1)
            }
            EditDirection.UP -> moveVertical(text, cur, up = true)
            EditDirection.DOWN -> moveVertical(text, cur, up = false)
        }
    }

    private fun moveVertical(text: String, pos: Int, up: Boolean): Int {
        val lineStart = findLineStart(text, pos)
        val col = pos - lineStart
        if (up) {
            if (lineStart == 0) return 0
            val prevLineEnd = lineStart - 1
            val prevLineStart = findLineStart(text, prevLineEnd)
            val prevLineLen = prevLineEnd - prevLineStart
            return clampOnCodePointBoundary(text, prevLineStart + minOf(col, prevLineLen))
        } else {
            val lineEnd = findLineEnd(text, pos)
            if (lineEnd >= text.length) return text.length
            val nextLineStart = lineEnd + 1
            val nextLineEnd = findLineEnd(text, nextLineStart)
            val nextLineLen = nextLineEnd - nextLineStart
            return clampOnCodePointBoundary(text, nextLineStart + minOf(col, nextLineLen))
        }
    }

    private fun findLineStart(text: String, pos: Int): Int {
        if (pos <= 0) return 0
        val idx = text.lastIndexOf('\n', startIndex = pos - 1)
        return if (idx < 0) 0 else idx + 1
    }

    private fun findLineEnd(text: String, pos: Int): Int {
        if (pos >= text.length) return text.length
        val idx = text.indexOf('\n', startIndex = pos)
        return if (idx < 0) text.length else idx
    }

    private fun clampOnCodePointBoundary(text: String, offset: Int): Int {
        val clamped = offset.coerceIn(0, text.length)
        if (clamped > 0 && clamped < text.length && Character.isLowSurrogate(text[clamped])) {
            return clamped - 1
        }
        return clamped
    }
}
