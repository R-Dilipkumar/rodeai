package io.github.rdilipkumar.companion.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.rdilipkumar.companion.connectors.screen.ScreenService

/** Debug builds only, from adb: `am broadcast -a ….PROBE -p … --ez on true [--ez shizuku true]`. */
class ProbeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val service = ScreenService.current.value
    running?.stop()
    running = null
    if (!intent.getBooleanExtra("on", false)) return
    if (service == null) {
      Log.e("Probe", "Screen control is off")
      return
    }
    running = Probe(service, withShizuku = intent.getBooleanExtra("shizuku", false)).also { it.start() }
  }

  private companion object {
    var running: Probe? = null
  }
}
