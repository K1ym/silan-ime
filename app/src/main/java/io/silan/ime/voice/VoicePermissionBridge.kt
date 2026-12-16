package io.silan.ime.voice

import java.util.concurrent.atomic.AtomicReference

/**
 * In-process unicast callback bridge between transparent [VoicePermissionActivity]
 * and [io.silan.ime.SilanImeService] / [VoiceController].
 *
 * Uses in-process memory only (never sends cross-process broadcasts).
 */
object VoicePermissionBridge {
    private val listenerRef = AtomicReference<((VoicePermissionStatus) -> Unit)?>(null)
    private val lastResultRef = AtomicReference<VoicePermissionStatus?>(null)

    val lastResult: VoicePermissionStatus?
        get() = lastResultRef.get()

    /** Registers or replaces the single active in-process permission result listener. */
    fun setListener(listener: ((VoicePermissionStatus) -> Unit)?) {
        listenerRef.set(listener)
    }

    /** Clears [listener] only if it is still the registered listener. */
    fun clearListener(listener: (VoicePermissionStatus) -> Unit) {
        listenerRef.compareAndSet(listener, null)
    }

    /** Delivers a permission outcome from [VoicePermissionActivity] to the active listener. */
    fun dispatchResult(status: VoicePermissionStatus) {
        lastResultRef.set(status)
        listenerRef.get()?.invoke(status)
    }

    internal fun resetForTest() {
        listenerRef.set(null)
        lastResultRef.set(null)
    }
}
