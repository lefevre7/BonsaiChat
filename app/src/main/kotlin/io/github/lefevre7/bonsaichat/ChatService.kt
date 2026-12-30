package io.github.lefevre7.bonsaichat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * A foreground service while the engine writes or reads, or a model downloads, so Android keeps
 * the app running in the background (owner's answer 20). Its notification's Stop button stops
 * the answer and the downloads (owner's answer 4A).
 */
class ChatService : Service() {
  private var wake: PowerManager.WakeLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val app = application as BonsaiApp
    when (intent?.action) {
      ACTION_STOP -> {
        app.engine.stop()
        app.models.cancelAll()
        return START_NOT_STICKY
      }
      ACTION_IDLE -> {
        // Asked when the engine or the downloads go idle; the service ends once both are.
        if (!app.engine.busy && !app.models.busy) {
          stopForeground(STOP_FOREGROUND_REMOVE)
          wake?.let { if (it.isHeld) it.release() }
          stopSelf()
        }
        return START_NOT_STICKY
      }
    }
    val title = intent?.getStringExtra("title") ?: "Working"
    // Android 14 added the special-use type; before it, the manifest's type applies.
    if (Build.VERSION.SDK_INT >= 34) startForeground(ID, notification(title), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    else startForeground(ID, notification(title))
    if (wake == null) {
      wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bonsaichat:work")
    }
    wake?.let { if (!it.isHeld) it.acquire(3 * 60 * 60 * 1000L) }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    wake?.let { if (it.isHeld) it.release() }
    super.onDestroy()
  }

  private fun notification(title: String): Notification {
    channels(this)
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val stop = PendingIntent.getService(this, 1, Intent(this, ChatService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    return Notification.Builder(this, CH_WORK)
      .setSmallIcon(R.drawable.ic_launcher)
      .setContentTitle("Bonsai Chat")
      .setContentText(title)
      .setContentIntent(open)
      .addAction(Notification.Action.Builder(null, "Stop", stop).build())
      .setOngoing(true)
      .build()
  }

  companion object {
    private const val ID = 1
    private const val CH_WORK = "work"
    private const val CH_DONE = "done"
    private const val ACTION_STOP = "stop"
    private const val ACTION_IDLE = "idle"

    private fun channels(c: Context) {
      val nm = c.getSystemService(NotificationManager::class.java)
      nm.createNotificationChannel(NotificationChannel(CH_WORK, "Writing and downloading", NotificationManager.IMPORTANCE_LOW))
      nm.createNotificationChannel(NotificationChannel(CH_DONE, "Answers ready", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun start(c: Context, title: String) {
      ContextCompat.startForegroundService(c, Intent(c, ChatService::class.java).putExtra("title", title))
    }

    /** The engine or the downloads went idle: the service ends if nothing else runs. */
    fun idle(c: Context) {
      runCatching { c.startService(Intent(c, ChatService::class.java).setAction(ACTION_IDLE)) }
    }

    /** "Your answer is ready", when it finished while the app was in the background. */
    fun answerReady(c: Context, chatTitle: String) {
      channels(c)
      val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
      val n = Notification.Builder(c, CH_DONE)
        .setSmallIcon(R.drawable.ic_launcher)
        .setContentTitle("Answer ready")
        .setContentText(chatTitle.ifBlank { "Bonsai Chat" })
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
      runCatching { c.getSystemService(NotificationManager::class.java).notify(2, n) }
    }
  }
}
