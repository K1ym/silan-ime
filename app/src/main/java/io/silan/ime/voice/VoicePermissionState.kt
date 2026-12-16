package io.silan.ime.voice

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings

/**
 * Fine-grained microphone permission states for inline IME prompting (Section 4.1):
 * - [GRANTED]: ready to capture audio while the IME window is visible.
 * - [NOT_REQUESTED]: never prompted yet; tapping "去授权" launches [VoicePermissionActivity].
 * - [DENIED_RETRYABLE]: user denied once (`shouldShowRationale == true`); can retry system dialog.
 * - [PERMANENTLY_DENIED]: "Don't ask again" / denied twice; must deep-link to system app settings.
 */
enum class VoicePermissionStatus {
    GRANTED,
    NOT_REQUESTED,
    DENIED_RETRYABLE,
    PERMANENTLY_DENIED,
}

object VoicePermissionState {
    /** Pure resolver used by activities and JVM unit tests. */
    fun resolve(
        granted: Boolean,
        hasRequestedBefore: Boolean,
        shouldShowRationale: Boolean,
    ): VoicePermissionStatus = when {
        granted -> VoicePermissionStatus.GRANTED
        !hasRequestedBefore -> VoicePermissionStatus.NOT_REQUESTED
        shouldShowRationale -> VoicePermissionStatus.DENIED_RETRYABLE
        else -> VoicePermissionStatus.PERMANENTLY_DENIED
    }

    /** Transition immediately after `onRequestPermissionsResult` completes. */
    fun onRequestResult(
        granted: Boolean,
        shouldShowRationale: Boolean,
    ): VoicePermissionStatus = resolve(
        granted = granted,
        hasRequestedBefore = true,
        shouldShowRationale = shouldShowRationale,
    )

    /**
     * Service-side resolver (`InputMethodService` cannot invoke `shouldShowRequestPermissionRationale`).
     * Uses the last recorded permanent-denial flag persisted by [VoicePermissionActivity] or [io.silan.ime.SetupActivity].
     */
    fun resolveWithoutRationale(
        granted: Boolean,
        hasRequestedBefore: Boolean,
        permanentlyDeniedRecorded: Boolean,
    ): VoicePermissionStatus = when {
        granted -> VoicePermissionStatus.GRANTED
        !hasRequestedBefore -> VoicePermissionStatus.NOT_REQUESTED
        permanentlyDeniedRecorded -> VoicePermissionStatus.PERMANENTLY_DENIED
        else -> VoicePermissionStatus.DENIED_RETRYABLE
    }

    fun isRecordAudioGranted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun currentForService(context: Context): VoicePermissionStatus {
        val granted = isRecordAudioGranted(context)
        if (granted) {
            if (VoicePrefs.isMicPermissionPermanentlyDenied(context)) {
                VoicePrefs.setMicPermissionPermanentlyDenied(context, false)
            }
            return VoicePermissionStatus.GRANTED
        }
        return resolveWithoutRationale(
            granted = false,
            hasRequestedBefore = VoicePrefs.hasRequestedMicPermission(context),
            permanentlyDeniedRecorded = VoicePrefs.isMicPermissionPermanentlyDenied(context),
        )
    }

    fun currentForActivity(activity: Activity): VoicePermissionStatus {
        val granted = isRecordAudioGranted(activity)
        val status = resolve(
            granted = granted,
            hasRequestedBefore = VoicePrefs.hasRequestedMicPermission(activity),
            shouldShowRationale = !granted &&
                activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO),
        )
        VoicePrefs.setMicPermissionPermanentlyDenied(
            activity,
            status == VoicePermissionStatus.PERMANENTLY_DENIED,
        )
        return status
    }

    fun appPermissionSettingsIntent(packageName: String): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
