package io.silan.ime

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

enum class KeyFeedbackKind {
    LETTER,
    SPACE,
    DELETE,
    RETURN,
    MODIFIER,
    CURSOR_STEP,
    LONG_PRESS,
    LONG_PRESS_TICK,
    CLEAR_SWIPE,
}

fun feedbackKindForKey(code: String): KeyFeedbackKind = when (code) {
    "space" -> KeyFeedbackKind.SPACE
    "del" -> KeyFeedbackKind.DELETE
    "ret" -> KeyFeedbackKind.RETURN
    "shift", "sym", "sym_page", "numpad", "numpad_back", "lang" -> KeyFeedbackKind.MODIFIER
    else -> KeyFeedbackKind.LETTER
}

/** Dispatches tiered haptic and sound feedback differentiated by key role. */
class FeedbackController(private val context: Context) {
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)

    var hapticLevel: FeedbackLevel = FeelPrefs.hapticLevel(context)
        private set
    var soundLevel: FeedbackLevel = FeelPrefs.soundLevel(context)
        private set

    fun reload() {
        hapticLevel = FeelPrefs.hapticLevel(context)
        soundLevel = FeelPrefs.soundLevel(context)
    }

    fun play(view: View, kind: KeyFeedbackKind) {
        playHaptic(view, kind)
        playSound(kind)
    }

    private fun playHaptic(view: View, kind: KeyFeedbackKind) {
        val level = hapticLevel
        if (level == FeedbackLevel.OFF) return
        val constant = when (level) {
            FeedbackLevel.OFF -> return
            FeedbackLevel.LIGHT -> lightHapticConstant(kind)
            FeedbackLevel.MEDIUM -> mediumHapticConstant(kind)
        }
        view.performHapticFeedback(constant)
    }

    private fun lightHapticConstant(kind: KeyFeedbackKind): Int = when (kind) {
        KeyFeedbackKind.LETTER -> HapticFeedbackConstants.CLOCK_TICK
        KeyFeedbackKind.SPACE -> HapticFeedbackConstants.KEYBOARD_TAP
        KeyFeedbackKind.DELETE -> HapticFeedbackConstants.CONTEXT_CLICK
        KeyFeedbackKind.RETURN -> if (Build.VERSION.SDK_INT >= 30) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        KeyFeedbackKind.MODIFIER -> HapticFeedbackConstants.KEYBOARD_TAP
        KeyFeedbackKind.CURSOR_STEP, KeyFeedbackKind.LONG_PRESS_TICK -> when {
            Build.VERSION.SDK_INT >= 34 -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            Build.VERSION.SDK_INT >= 27 -> HapticFeedbackConstants.TEXT_HANDLE_MOVE
            else -> HapticFeedbackConstants.CLOCK_TICK
        }
        KeyFeedbackKind.LONG_PRESS -> HapticFeedbackConstants.VIRTUAL_KEY
        KeyFeedbackKind.CLEAR_SWIPE -> if (Build.VERSION.SDK_INT >= 30) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
    }

    private fun mediumHapticConstant(kind: KeyFeedbackKind): Int = when (kind) {
        KeyFeedbackKind.LETTER -> HapticFeedbackConstants.KEYBOARD_TAP
        KeyFeedbackKind.SPACE -> HapticFeedbackConstants.CONTEXT_CLICK
        KeyFeedbackKind.DELETE -> HapticFeedbackConstants.VIRTUAL_KEY
        KeyFeedbackKind.RETURN -> HapticFeedbackConstants.LONG_PRESS
        KeyFeedbackKind.MODIFIER -> HapticFeedbackConstants.CONTEXT_CLICK
        KeyFeedbackKind.CURSOR_STEP, KeyFeedbackKind.LONG_PRESS_TICK -> if (Build.VERSION.SDK_INT >= 34) {
            HapticFeedbackConstants.SEGMENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        KeyFeedbackKind.LONG_PRESS, KeyFeedbackKind.CLEAR_SWIPE -> HapticFeedbackConstants.LONG_PRESS
    }

    private fun playSound(kind: KeyFeedbackKind) {
        val level = soundLevel
        if (level == FeedbackLevel.OFF) return
        val am = audioManager ?: return
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return

        val effect = when (kind) {
            KeyFeedbackKind.LETTER, KeyFeedbackKind.MODIFIER -> AudioManager.FX_KEYPRESS_STANDARD
            KeyFeedbackKind.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
            KeyFeedbackKind.DELETE, KeyFeedbackKind.CLEAR_SWIPE -> AudioManager.FX_KEYPRESS_DELETE
            KeyFeedbackKind.RETURN -> AudioManager.FX_KEYPRESS_RETURN
            KeyFeedbackKind.CURSOR_STEP, KeyFeedbackKind.LONG_PRESS, KeyFeedbackKind.LONG_PRESS_TICK -> return
        }
        val volume = if (level == FeedbackLevel.LIGHT) {
            FeelDimens.SOUND_VOLUME_LIGHT
        } else {
            FeelDimens.SOUND_VOLUME_MEDIUM
        }
        am.playSoundEffect(effect, volume)
    }
}
