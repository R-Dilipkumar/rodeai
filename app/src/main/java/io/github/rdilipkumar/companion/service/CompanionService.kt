package io.github.rdilipkumar.companion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.content.ContextCompat
import io.github.rdilipkumar.companion.CompanionApp
import io.github.rdilipkumar.companion.MainActivity
import io.github.rdilipkumar.companion.voice.VoiceStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the voice loop alive with the screen off. Android only lets a mic service start while the
 * app is on screen, so it's started from the Listen button and doesn't restart by itself.
 */
class CompanionService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

  private val voice get() = (application as CompanionApp).voice

  override fun onCreate() {
    super.onCreate()
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Listening", NotificationManager.IMPORTANCE_LOW),
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }
    startForeground(NOTIFICATION_ID, notification(voice.status.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    voice.start()
    scope.launch {
      voice.status.collect { status ->
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(status))
      }
    }
    return START_NOT_STICKY
  }

  private fun notification(status: VoiceStatus): Notification {
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val stop = PendingIntent.getService(
      this,
      0,
      Intent(this, CompanionService::class.java).setAction(ACTION_STOP),
      PendingIntent.FLAG_IMMUTABLE,
    )
    return Notification.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_btn_speak_now)
      .setContentTitle("Rodeai")
      .setContentText(describe(status))
      .setContentIntent(open)
      .setOngoing(true)
      .addAction(Notification.Action.Builder(null, "Stop", stop).build())
      .build()
  }

  override fun onDestroy() {
    scope.cancel()
    voice.stop()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val CHANNEL_ID = "listening"
    private const val NOTIFICATION_ID = 1
    private const val ACTION_STOP = "stop"

    fun start(context: Context) {
      ContextCompat.startForegroundService(context, Intent(context, CompanionService::class.java))
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, CompanionService::class.java))
    }

    fun describe(status: VoiceStatus): String = when (status) {
      VoiceStatus.Off -> "Off"
      VoiceStatus.Preparing -> "Getting ready…"
      VoiceStatus.WaitingForWakeWord -> "Say your wake phrase"
      VoiceStatus.Resting -> "Resting. Say your wake phrase"
      VoiceStatus.Waking -> "Initializing…"
      VoiceStatus.Listening -> "Listening…"
      VoiceStatus.Thinking -> "Thinking…"
      VoiceStatus.Speaking -> "Speaking…"
      is VoiceStatus.Failed -> status.message
    }
  }
}
