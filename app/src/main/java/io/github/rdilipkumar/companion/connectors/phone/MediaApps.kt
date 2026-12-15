package io.github.rdilipkumar.companion.connectors.phone

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.connectors.apps.AppMatch
import io.github.rdilipkumar.companion.connectors.apps.AppNameMatcher
import io.github.rdilipkumar.companion.connectors.apps.InstalledApp

/**
 * Presses a media key in one named app. Android's own media key goes to whichever app played last, so "play Spotify"
 * could start YouTube.
 */
class MediaApps(private val context: Context) {
  /** Returns the app's own name. */
  fun send(appName: String, keyCode: Int): String {
    val receivers = context.packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON), 0).map { it.activityInfo }
    val apps = receivers.map { InstalledApp(it.applicationInfo.loadLabel(context.packageManager).toString(), it.packageName) }.distinct()
    val app = when (val match = AppNameMatcher.match(appName, apps)) {
      is AppMatch.Found -> match.app
      is AppMatch.Several -> throw ToolFailure("Several music apps match \"$appName\": ${match.apps.joinToString { it.label }}.")
      AppMatch.None -> throw ToolFailure("No music app called \"$appName\" takes play and pause. Open it with do instead.")
    }
    val receiver = receivers.first { it.packageName == app.packageName }
    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
      context.sendBroadcast(
        Intent(Intent.ACTION_MEDIA_BUTTON)
          .setComponent(ComponentName(receiver.packageName, receiver.name))
          .addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
          .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, keyCode)),
      )
    }
    return app.label
  }
}
