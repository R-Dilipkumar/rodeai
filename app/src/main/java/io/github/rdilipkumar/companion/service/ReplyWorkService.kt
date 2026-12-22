package io.github.rdilipkumar.companion.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import io.github.rdilipkumar.companion.MainActivity

/**
 * Runs only while a reply is being worked on. When a step opens another app (Clock for a timer), Rodeai goes to the
 * background, and HyperOS then slows it to a crawl: the rest of the reply took minutes. While this runs, the app counts
 * as in use until the reply is done.
 */
class ReplyWorkService : Service() {
  override fun onCreate() {
    super.onCreate()
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Working on a request", NotificationManager.IMPORTANCE_LOW),
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val notification = Notification.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_popup_sync)
      .setContentTitle("Rodeai is working on your request")
      .setContentIntent(open)
      .setOngoing(true)
      .build()
    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    inFront = true
    if (!wanted) stopSelf()
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    inFront = false
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val TAG = "Companion"
    private const val CHANNEL_ID = "reply_work"
    private const val NOTIFICATION_ID = 3
    private var wanted = false
    private var inFront = false

    /** Returns false when Android doesn't allow it now (a reply started while the app was already in the background). */
    fun start(context: Context): Boolean = try {
      wanted = true
      context.startForegroundService(Intent(context, ReplyWorkService::class.java))
      true
    } catch (e: ForegroundServiceStartNotAllowedException) {
      Log.w(TAG, "Android didn't let the reply service start, so this reply may slow down if another app comes in front", e)
      false
    }

    fun stop(context: Context) {
      wanted = false
      // Android closes the app when a service is stopped before it could show its notification; then it stops itself.
      if (inFront) context.stopService(Intent(context, ReplyWorkService::class.java))
    }
  }
}
