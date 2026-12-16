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
import io.github.rdilipkumar.companion.CompanionApp
import io.github.rdilipkumar.companion.R

/**
 * Runs while a tool is being recorded, with a notification that says so and can stop it. Android hides other apps'
 * floating buttons in places like Settings, so there the notification is the only Stop.
 */
class RecordingService : Service() {
  override fun onCreate() {
    super.onCreate()
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Recording a tool", NotificationManager.IMPORTANCE_LOW),
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      (application as CompanionApp).recording.stop(fromNotice = true)
      return START_NOT_STICKY
    }
    val stop = PendingIntent.getService(this, 0, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    val notification = Notification.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_recording)
      .setContentTitle("Recording: ${intent?.getStringExtra(EXTRA_TITLE).orEmpty()}")
      .setContentText("Tap here when you're done.")
      .setContentIntent(stop)
      .addAction(Notification.Action.Builder(null, "Stop", stop).build())
      .setOngoing(true)
      .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
      .build()
    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val TAG = "Companion"
    private const val CHANNEL_ID = "recording"
    private const val NOTIFICATION_ID = 5
    private const val ACTION_STOP = "stop"
    private const val EXTRA_TITLE = "title"

    /** False when Android doesn't allow it now, which is when the app isn't on screen. */
    fun start(context: Context, title: String): Boolean = try {
      context.startForegroundService(Intent(context, RecordingService::class.java).putExtra(EXTRA_TITLE, title))
      true
    } catch (e: ForegroundServiceStartNotAllowedException) {
      Log.e(TAG, "Android didn't let the recording notification start", e)
      false
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, RecordingService::class.java))
    }
  }
}
