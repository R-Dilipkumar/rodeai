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
import io.github.rdilipkumar.companion.MainActivity

/**
 * While it runs, Android treats the app as in use, so it isn't killed or slowed down when another app is in front and
 * the model stays loaded. A power feature: it holds the model's memory (about 6 GB with E4B) until switched off.
 */
class ModelReadyService : Service() {
  override fun onCreate() {
    super.onCreate()
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Model kept ready", NotificationManager.IMPORTANCE_LOW),
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      (application as CompanionApp).settings.setKeepModelReady(false)
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }
    try {
      startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } catch (e: ForegroundServiceStartNotAllowedException) {
      Log.w(TAG, "Android restarted the keep-ready service but doesn't let it run from the background", e)
      stopSelf()
      return START_NOT_STICKY
    }
    // After Android restarted the app nothing has loaded the model yet, and the notification says it's loaded.
    (application as CompanionApp).conversation.wake()
    return START_STICKY
  }

  private fun notification(): Notification {
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val stop = PendingIntent.getService(
      this,
      1,
      Intent(this, ModelReadyService::class.java).setAction(ACTION_STOP),
      PendingIntent.FLAG_IMMUTABLE,
    )
    return Notification.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_menu_manage)
      .setContentTitle("Rodeai is ready")
      .setContentText("The model stays loaded, so it answers at once from any app.")
      .setContentIntent(open)
      .setOngoing(true)
      .addAction(Notification.Action.Builder(null, "Turn off", stop).build())
      .build()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val TAG = "Companion"
    private const val CHANNEL_ID = "model_ready"
    private const val NOTIFICATION_ID = 2
    private const val ACTION_STOP = "io.github.rdilipkumar.companion.STOP_MODEL_READY"

    /** Returns false when Android doesn't allow it now: it may only start while the app is on screen. */
    fun start(context: Context): Boolean = try {
      context.startForegroundService(Intent(context, ModelReadyService::class.java))
      true
    } catch (e: ForegroundServiceStartNotAllowedException) {
      Log.w(TAG, "Android didn't let the keep-ready service start from the background", e)
      false
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, ModelReadyService::class.java))
    }
  }
}
