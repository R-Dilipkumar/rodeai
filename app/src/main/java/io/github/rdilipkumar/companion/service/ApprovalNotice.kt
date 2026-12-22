package io.github.rdilipkumar.companion.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.rdilipkumar.companion.MainActivity
import io.github.rdilipkumar.companion.agent.ApprovalRequest
import io.github.rdilipkumar.companion.agent.Approvals

/**
 * A question the model is waiting on, as a notification with Allow and Don't, for when nothing on screen can show it:
 * the app is in the background and screen control (with its floating panel) is off.
 */
class ApprovalNotice(private val context: Context, private val approvals: Approvals) {
  private val manager = context.getSystemService(NotificationManager::class.java)

  init {
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Questions before acting", NotificationManager.IMPORTANCE_HIGH).apply {
        description = "When the assistant needs your OK and the app isn't on screen."
      },
    )
    ContextCompat.registerReceiver(
      context,
      object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
          val id = intent.getLongExtra(EXTRA_ID, -1)
          approvals.answer(id, intent.getBooleanExtra(EXTRA_ALLOWED, false))
          hide()
        }
      },
      IntentFilter(ACTION_ANSWER),
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
  }

  /** Shows [request] unless the app is on screen, where the chat shows it already. */
  fun show(request: ApprovalRequest) {
    if (inFront()) return
    if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "A question is waiting, but notifications aren't allowed, so it can only be answered in the app")
      return
    }
    val open = PendingIntent.getActivity(
      context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
    )
    val notification = Notification.Builder(context, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_dialog_alert)
      .setContentTitle("Rodeai is waiting for your OK")
      .setContentText(request.question)
      .setStyle(Notification.BigTextStyle().bigText(request.question))
      .setContentIntent(open)
      .setAutoCancel(true)
      .setCategory(Notification.CATEGORY_REMINDER)
      .addAction(Notification.Action.Builder(null, "Allow", answer(request.id, allowed = true)).setAuthenticationRequired(true).build())
      .addAction(Notification.Action.Builder(null, "Don't", answer(request.id, allowed = false)).build())
      .build()
    manager.notify(NOTIFICATION_ID, notification)
  }

  fun hide() = manager.cancel(NOTIFICATION_ID)

  private fun answer(id: Long, allowed: Boolean): PendingIntent = PendingIntent.getBroadcast(
    context,
    if (allowed) 1 else 2,
    Intent(ACTION_ANSWER).setPackage(context.packageName).putExtra(EXTRA_ID, id).putExtra(EXTRA_ALLOWED, allowed),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )

  private fun inFront(): Boolean {
    val state = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(state)
    return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
  }

  private companion object {
    const val TAG = "Companion"
    const val CHANNEL_ID = "questions"
    const val NOTIFICATION_ID = 4108
    const val ACTION_ANSWER = "io.github.rdilipkumar.companion.ANSWER_QUESTION"
    const val EXTRA_ID = "id"
    const val EXTRA_ALLOWED = "allowed"
  }
}
