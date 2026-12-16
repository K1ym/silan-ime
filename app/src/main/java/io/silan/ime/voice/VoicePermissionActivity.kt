package io.silan.ime.voice

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle

/**
 * Ultra-lightweight transparent trampoline Activity (zero AndroidX dependency) that requests
 * `RECORD_AUDIO` on behalf of [io.silan.ime.SilanImeService], reports the outcome via in-process
 * [VoicePermissionBridge], and finishes immediately with no transition animation so focus returns
 * seamlessly to the host editor.
 */
class VoicePermissionActivity : Activity() {
    private var resultDispatched: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (VoicePermissionState.isRecordAudioGranted(this)) {
            VoicePrefs.setMicPermissionPermanentlyDenied(this, false)
            finishWithResult(VoicePermissionStatus.GRANTED)
            return
        }

        if (savedInstanceState == null) {
            VoicePrefs.setHasRequestedMicPermission(this, true)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return

        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        val rationale = !granted && shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        val status = VoicePermissionState.onRequestResult(
            granted = granted,
            shouldShowRationale = rationale,
        )
        VoicePrefs.setMicPermissionPermanentlyDenied(
            this,
            status == VoicePermissionStatus.PERMANENTLY_DENIED,
        )
        finishWithResult(status)
    }

    private fun finishWithResult(status: VoicePermissionStatus) {
        if (resultDispatched) return
        resultDispatched = true
        VoicePermissionBridge.dispatchResult(status)
        finish()
        disableExitTransition()
    }

    private fun disableExitTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val REQ_MIC = 4002

        fun launchIntent(context: Context): Intent =
            Intent(context, VoicePermissionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
