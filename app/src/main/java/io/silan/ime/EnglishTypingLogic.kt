package io.silan.ime

/** Visual and behavioral state of the Shift key. */
enum class ShiftState {
    OFF,
    ONE_SHOT,
    CAPS_LOCK,
}

/**
 * Pure Kotlin state machine for single-tap Shift, double-tap Caps Lock, and auto-capitalization.
 * Zero Android imports so all transitions are directly JVM-unit-testable.
 */
class ShiftStateMachine(
    private val doubleTapTimeoutMs: Long = DOUBLE_TAP_TIMEOUT_MS,
) {
    var state: ShiftState = ShiftState.OFF
        private set

    var isFromAutoCap: Boolean = false
        private set

    private var lastManualOnTapMs: Long? = null
    private var lastAutoCapCancelMs: Long? = null

    val isUpperCase: Boolean
        get() = state != ShiftState.OFF

    val isLocked: Boolean
        get() = state == ShiftState.CAPS_LOCK

    fun onShiftTap(nowMs: Long): ShiftState {
        when (state) {
            ShiftState.CAPS_LOCK -> {
                state = ShiftState.OFF
                isFromAutoCap = false
                lastManualOnTapMs = null
                lastAutoCapCancelMs = null
            }
            ShiftState.ONE_SHOT -> {
                if (isFromAutoCap) {
                    state = ShiftState.OFF
                    isFromAutoCap = false
                    lastManualOnTapMs = null
                    lastAutoCapCancelMs = nowMs
                } else {
                    val prev = lastManualOnTapMs
                    if (prev != null && nowMs >= prev && nowMs - prev <= doubleTapTimeoutMs) {
                        state = ShiftState.CAPS_LOCK
                        isFromAutoCap = false
                        lastManualOnTapMs = null
                        lastAutoCapCancelMs = null
                    } else {
                        state = ShiftState.OFF
                        isFromAutoCap = false
                        lastManualOnTapMs = null
                        lastAutoCapCancelMs = null
                    }
                }
            }
            ShiftState.OFF -> {
                val cancelTs = lastAutoCapCancelMs
                if (cancelTs != null && nowMs >= cancelTs && nowMs - cancelTs <= doubleTapTimeoutMs) {
                    state = ShiftState.CAPS_LOCK
                    isFromAutoCap = false
                    lastManualOnTapMs = null
                    lastAutoCapCancelMs = null
                } else {
                    state = ShiftState.ONE_SHOT
                    isFromAutoCap = false
                    lastManualOnTapMs = nowMs
                    lastAutoCapCancelMs = null
                }
            }
        }
        return state
    }

    /** Consumes one-shot shift after a letter commits while preserving caps lock. */
    fun onLetterCommitted(): ShiftState {
        lastManualOnTapMs = null
        lastAutoCapCancelMs = null
        if (state == ShiftState.ONE_SHOT) {
            state = ShiftState.OFF
            isFromAutoCap = false
        }
        return state
    }

    /** Clears pending double-tap timestamps when any non-shift key is pressed. */
    fun onNonShiftKey() {
        lastManualOnTapMs = null
        lastAutoCapCancelMs = null
    }

    /**
     * Applies an auto-capitalization recommendation without ever overriding [ShiftState.CAPS_LOCK]
     * or clearing a manual [ShiftState.ONE_SHOT]. Returns true if [state] changed.
     */
    fun applyAutoCap(shouldCap: Boolean): Boolean {
        if (state == ShiftState.CAPS_LOCK) return false
        val before = state
        if (shouldCap) {
            if (state == ShiftState.OFF) {
                state = ShiftState.ONE_SHOT
                isFromAutoCap = true
                lastManualOnTapMs = null
                lastAutoCapCancelMs = null
            }
        } else if (state == ShiftState.ONE_SHOT && isFromAutoCap) {
            state = ShiftState.OFF
            isFromAutoCap = false
        }
        return state != before
    }

    fun reset() {
        state = ShiftState.OFF
        isFromAutoCap = false
        lastManualOnTapMs = null
        lastAutoCapCancelMs = null
    }

    companion object {
        const val DOUBLE_TAP_TIMEOUT_MS = 300L
    }
}

/**
 * Pure Kotlin decision helpers for English direct-entry auto-capitalization and double-space period.
 */
object EnglishAutoAssist {
    const val DOUBLE_SPACE_TIMEOUT_MS = 400L

    const val CAP_FLAGS_MASK: Int =
        InputTypeMasks.TEXT_FLAG_CAP_CHARACTERS or
            InputTypeMasks.TEXT_FLAG_CAP_WORDS or
            InputTypeMasks.TEXT_FLAG_CAP_SENTENCES

    /**
     * Returns true for editors where auto-capitalization and double-space period must never run:
     * non-text classes (number, phone, datetime, null), email, URL, and password fields.
     */
    fun isFieldExcluded(inputType: Int): Boolean {
        val cls = inputType and InputTypeMasks.MASK_CLASS
        if (cls != InputTypeMasks.CLASS_TEXT) return true
        val variation = inputType and InputTypeMasks.MASK_VARIATION
        return variation == InputTypeMasks.VARIATION_EMAIL_ADDRESS ||
            variation == InputTypeMasks.VARIATION_WEB_EMAIL_ADDRESS ||
            variation == InputTypeMasks.VARIATION_URI ||
            variation == InputTypeMasks.VARIATION_PASSWORD ||
            variation == InputTypeMasks.VARIATION_VISIBLE_PASSWORD ||
            variation == InputTypeMasks.VARIATION_WEB_PASSWORD
    }

    /** Returns the active Android TYPE_TEXT_FLAG_CAP_* bits for an eligible field, or 0 if excluded/none. */
    fun requiredCapsMask(inputType: Int): Int {
        if (isFieldExcluded(inputType)) return 0
        return inputType and CAP_FLAGS_MASK
    }

    /**
     * Decides whether Shift should auto-engage before the next English letter.
     * [cursorCapsMode] is the value returned by `InputConnection.getCursorCapsMode(editorInfo.inputType)`.
     */
    fun shouldAutoCapitalize(
        enabled: Boolean,
        isEnglishDirectEntry: Boolean,
        inputType: Int,
        cursorCapsMode: Int,
    ): Boolean {
        if (!enabled || !isEnglishDirectEntry) return false
        val mask = requiredCapsMask(inputType)
        if (mask == 0) return false
        return (cursorCapsMode and mask) != 0
    }

    /**
     * Decides whether tapping space should replace the immediately preceding space with `". "`.
     * Only fires in English direct-entry mode, outside excluded fields, within [timeoutMs] of the
     * previous space tap, and when [textBeforeCursor] ends with `<letter-or-digit><space>`.
     */
    fun shouldInsertDoubleSpacePeriod(
        enabled: Boolean,
        isEnglishDirectEntry: Boolean,
        isComposing: Boolean,
        inputType: Int,
        lastSpaceTapMs: Long?,
        nowMs: Long,
        textBeforeCursor: String?,
        timeoutMs: Long = DOUBLE_SPACE_TIMEOUT_MS,
    ): Boolean {
        if (!enabled || !isEnglishDirectEntry || isComposing) return false
        if (isFieldExcluded(inputType)) return false
        if (lastSpaceTapMs == null || nowMs < lastSpaceTapMs || nowMs - lastSpaceTapMs > timeoutMs) {
            return false
        }
        if (textBeforeCursor == null || textBeforeCursor.length < 2) return false
        if (textBeforeCursor.last() != ' ') return false
        val charBeforeSpace = textBeforeCursor[textBeforeCursor.length - 2]
        return charBeforeSpace.isLetterOrDigit()
    }
}
