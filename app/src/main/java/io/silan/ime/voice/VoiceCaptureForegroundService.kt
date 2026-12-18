package io.silan.ime.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.silan.ime.R

/**
 * Abstraction allowing [AndroidAudioCapture] to start/stop the short-lived microphone foreground
 * service fallback without coupling pure-JVM unit tests to Android Service APIs.
 */
interface VoiceCaptureFgsBridge {
    fun shouldUseFallback(): Boolean
    fun startForCapture(): Boolean
    fun stopAfterCapture()
    fun onZeroAudioObserved()

    companion object {
        val NOOP: VoiceCaptureFgsBridge = object : VoiceCaptureFgsBridge {
            override fun shouldUseFallback(): Boolean = false
            override fun startForCapture(): Boolean = false
            override fun stopAfterCapture() = Unit
            override fun onZeroAudioObserved() = Unit
        }

        fun forContext(context: Context): VoiceCaptureFgsBridge {
            val appCtx = context.applicationContext
            return object : VoiceCaptureFgsBridge {
                override fun shouldUseFallback(): Boolean =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                        VoicePrefs.isFgsFallbackEnabled(appCtx)

                override fun startForCapture(): Boolean =
                    VoiceCaptureForegroundService.start(appCtx)

                override fun stopAfterCapture() {
                    VoiceCaptureForegroundService.stop(appCtx)
                }

                override fun onZeroAudioObserved() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        VoicePrefs.setFgsFallbackEnabled(appCtx, true)
                    }
                }
            }
        }
    }
}

/**
 * Short-lived `microphone` foreground service fallback for Android 14-16 OEM devices that mute
 * direct IME [android.media.AudioRecord] streams with silent zero-audio or SecurityException.
 *
 * Started only during an active voice capture session when fallback is enabled, and stopped
 * immediately inside [AndroidAudioCapture]'s `releaseRecordOnce()`.
 */
class VoiceCaptureForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        val notification = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "语音输入录音",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "仅在按住或点按语音输入期间短时运行，结束后自动关闭"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_voice_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("正在语音输入…")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "silan_voice_capture"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_START = "io.silan.ime.voice.ACTION_START_FGS"
        private const val ACTION_STOP = "io.silan.ime.voice.ACTION_STOP_FGS"

        fun start(context: Context): Boolean = runCatching {
            val intent = Intent(context, VoiceCaptureForegroundService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true
        }.getOrDefault(false)

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, VoiceCaptureForegroundService::class.java))
            }
        }
    }
}
