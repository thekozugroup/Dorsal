package dev.dorsal

import android.app.*
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableSharedFlow

/** Raises process priority while the user has explicitly put the physical display in control.
 * A killed process must never resurrect an old task, pairing or virtual display. */
class DisplayService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopRequested.tryEmit(Unit)
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Flipper controls", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, DisplayService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.fin_silhouette)
            .setContentTitle("Dorsal is using your Flipper display")
            .setContentText("Use the buttons on your Flipper to run checks.")
            .setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
        try { startForeground(14, notification) }
        catch (_: SecurityException) { stopRequested.tryEmit(Unit); stopSelf() }
        catch (_: IllegalStateException) { stopRequested.tryEmit(Unit); stopSelf() }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "display"
        private const val STOP = "dev.dorsal.STOP"
        internal val stopRequested = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        internal fun start(context: Context) = context.startForegroundService(Intent(context, DisplayService::class.java))
        internal fun stop(context: Context) {
            val service = Intent(context, DisplayService::class.java)
            context.stopService(service)
        }
    }
}
