package app.ailocale

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps the voice conversation alive with the screen locked or the app in the background.
 * Android only lets an app use the microphone in the background while it shows a
 * "foreground service" notification, like a phone call. The real work stays in ChatViewModel;
 * this service just keeps the process (and the CPU) awake and offers a Stop button.
 */
class VoiceService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            onStopRequested?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Voice conversation", NotificationManager.IMPORTANCE_LOW))

        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, VoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)

        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Local AI is listening")
            .setContentText("Talk any time. Everything stays on the phone.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Stop", stop).build())
            .build()

        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalAI:voice").apply { acquire(4 * 60 * 60 * 1000L) } // max 4 h
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "voice"
        private const val ACTION_STOP = "app.ailocale.STOP"
        /** Set by the ViewModel: called when the user taps Stop in the notification. */
        @Volatile var onStopRequested: (() -> Unit)? = null

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, VoiceService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, VoiceService::class.java))
    }
}
