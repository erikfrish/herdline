package io.github.erikfrish.herdline.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.MainActivity

/**
 * Keeps the microphone alive while a Live voice session runs, so audio continues with the screen off or
 * the app in the background. Start it only once RECORD_AUDIO is granted. The session itself lives in
 * [io.github.erikfrish.herdline.core.live.LiveVoiceController]; this is only the foreground anchor.
 */
class LiveVoiceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            callbacks?.onStop?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.live_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LiveVoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.live_notification_title))
            .setContentText(getString(R.string.live_notification_text))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(open)
            .addAction(0, getString(R.string.live_notification_stop), stop)
            .build()
        // Always promoted, even when a stop already followed the start: Android requires it after startForegroundService.
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException or SecurityException: tell the session instead of crashing the app.
            callbacks?.onError?.invoke(e.message ?: e.javaClass.simpleName)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!wanted) stopSelf()
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "live_voice"
        private const val NOTIF_ID = 4242
        private const val ACTION_STOP = "io.github.erikfrish.herdline.LIVE_STOP"

        private class Callbacks(val token: Int, val onStop: () -> Unit, val onError: (String) -> Unit)

        private val lock = Any()
        private var counter = 0

        /** The session that owns the service now; only it may stop the service. */
        @Volatile
        private var callbacks: Callbacks? = null

        /** False once a stop followed the last start, even if the service has not yet processed that start. */
        @Volatile
        private var wanted = false

        /** Starts the service for a session; [onStop] is the notification's Stop, [onError] a refused promotion. Returns the token its [stop] needs. */
        fun start(context: Context, onStop: () -> Unit, onError: (String) -> Unit): Int = synchronized(lock) {
            val token = ++counter
            callbacks = Callbacks(token, onStop, onError)
            wanted = true
            try {
                ContextCompat.startForegroundService(context, Intent(context, LiveVoiceService::class.java))
            } catch (e: Exception) {
                callbacks = null
                wanted = false
                throw e
            }
            token
        }

        /** Stops the service only while [token]'s session still owns it; a superseded session's late stop does nothing. */
        fun stop(context: Context, token: Int) {
            synchronized(lock) {
                if (callbacks?.token != token) return
                callbacks = null
                wanted = false
                context.stopService(Intent(context, LiveVoiceService::class.java))
            }
        }
    }
}
