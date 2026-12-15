package io.github.rdilipkumar.companion.connectors.phone

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.view.KeyEvent
import io.github.rdilipkumar.companion.agent.ChangeRecorder
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

class PhoneConnector(
  private val context: Context,
  private val changes: ChangeRecorder = ChangeRecorder.NONE,
) : Connector {
  private val mediaApps = MediaApps(context)

  override val id = "phone"
  override val title = "Phone"
  override val description =
    "Tells the time and how the phone is, sets the media volume, switches the flashlight and plays, pauses or skips " +
      "music. Other settings (Wi-Fi, Do Not Disturb…) are tools the chat makes with the shell or settings pages."
  override val onByDefault = true

  override val tools = listOf(Tool(PhoneTools.phone) { phone(it) })

  private suspend fun phone(arguments: ToolArguments): String = when (arguments.action(PhoneTools.actions, PhoneTools.ELSEWHERE)) {
    "time" -> dateTime()
    "status" -> status()
    "volume" -> volume(arguments.text("value"))
    "flashlight" -> {
      val on = PhoneTools.onOff(arguments.text("value"))
      torch(on)
      changes.change("device", "flashlight", if (on) "off" else "on", if (on) "on" else "off")
      "Turned the flashlight ${if (on) "on" else "off"}."
    }
    else -> {
      val action = PhoneTools.mediaAction(arguments.text("value"))
      arguments.textOrNull("app")?.let { mediaIn(it, action) } ?: media(action)
    }
  }

  private suspend fun volume(said: String): String {
    val audio = context.getSystemService(AudioManager::class.java)
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val before = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
    val wanted = when (val level = PhoneTools.level(said)) {
      is LevelValue.Percent -> level.percent
      is LevelValue.Step -> (before + if (level.up) PhoneTools.STEP_PERCENT else -PhoneTools.STEP_PERCENT).coerceIn(0, 100)
    }
    try {
      audio.setStreamVolume(AudioManager.STREAM_MUSIC, (wanted * max + 50) / 100, 0)
    } catch (e: SecurityException) {
      throw ToolFailure("Android didn't allow the volume change: ${e.message}", e)
    }
    val after = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
    changes.change("device", "media volume", "$before%", "$after%")
    return "Set the media volume to $after%."
  }

  private suspend fun mediaIn(appName: String, action: String): String {
    val audio = context.getSystemService(AudioManager::class.java)
    val otherMusicWasOn = audio.isMusicActive
    val resolved = if (action == "toggle") "play" else action
    val app = mediaApps.send(appName, keyCode(resolved))
    return when (resolved) {
      "play" -> if (otherMusicWasOn) "Asked $app to play." else if (musicBecomes(audio, active = true)) "Playing in $app." else throw ToolFailure("$app didn't start playing. Open it with do, then try play again.")
      "pause" -> if (musicBecomes(audio, active = false)) "Paused." else throw ToolFailure("$app didn't pause.")
      else -> "Asked $app for the $action track."
    }
  }

  private suspend fun media(action: String): String {
    val audio = context.getSystemService(AudioManager::class.java)
    val resolved = if (action == "toggle") (if (audio.isMusicActive) "pause" else "play") else action
    if (resolved == "pause" && !audio.isMusicActive) return "Nothing is playing."
    if (resolved == "play" && audio.isMusicActive) return "Something is already playing."
    val keyCode = keyCode(resolved)
    audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
    audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    return when (resolved) {
      "pause" -> if (musicBecomes(audio, active = false)) "Paused." else throw ToolFailure("The media app didn't pause.")
      "play" -> if (musicBecomes(audio, active = true)) "Playing." else throw ToolFailure("Nothing started playing. A music app may need to be opened first.")
      "next" -> "Asked the media app for the next track."
      else -> "Asked the media app for the previous track."
    }
  }

  private fun keyCode(action: String): Int = when (action) {
    "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
    "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
    else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
  }

  private suspend fun musicBecomes(audio: AudioManager, active: Boolean): Boolean {
    repeat(STATE_CHECKS) {
      if (audio.isMusicActive == active) return true
      delay(STATE_CHECK_MS)
    }
    return audio.isMusicActive == active
  }

  private fun torch(on: Boolean) {
    val camera = context.getSystemService(CameraManager::class.java)
    try {
      val id = camera.cameraIdList.firstOrNull { camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        ?: throw ToolFailure("This phone has no flashlight.")
      camera.setTorchMode(id, on)
    } catch (e: CameraAccessException) {
      throw ToolFailure("The flashlight couldn't be switched: ${e.message}", e)
    }
  }

  private fun dateTime(): String {
    val clock = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm a"
    return ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, $clock, zzzz", Locale.ENGLISH)) + "."
  }

  private fun status(): String {
    val resolver = context.contentResolver
    val battery = context.getSystemService(BatteryManager::class.java)
    val audio = context.getSystemService(AudioManager::class.java)
    val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }?.let { "$it%" } ?: "level unknown"
    val dnd = when (context.getSystemService(NotificationManager::class.java).currentInterruptionFilter) {
      NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
      NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> "unknown"
      else -> "on"
    }
    val ringer = when (audio.ringerMode) {
      AudioManager.RINGER_MODE_SILENT -> "silent"
      AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
      else -> "ring"
    }
    val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val rawBrightness = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1)
    val brightness = when {
      Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC -> "auto"
      rawBrightness in 0..MAX_BRIGHTNESS_SETTING -> "${rawBrightness * 100 / MAX_BRIGHTNESS_SETTING}%"
      else -> "unknown"
    }
    val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val freeGb = StatFs(Environment.getDataDirectory().path).availableBytes / BYTES_PER_GB
    val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
    val name = Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME) ?: "${Build.MANUFACTURER} ${Build.MODEL}"
    return "Battery $level, ${charging()}. Internet: ${connection()}. " +
      "Wi-Fi ${onOff(context.getSystemService(WifiManager::class.java).isWifiEnabled)}, " +
      "Bluetooth ${onOff(globalOn(Settings.Global.BLUETOOTH_ON))}, airplane mode ${onOff(globalOn(Settings.Global.AIRPLANE_MODE_ON))}, " +
      "location ${onOff(context.getSystemService(LocationManager::class.java).isLocationEnabled)}. " +
      "Do Not Disturb $dnd, ringer $ringer, media volume $volume%, brightness $brightness, dark mode ${onOff(dark)}. " +
      "Free storage ${String.format(Locale.ROOT, "%.1f", freeGb)} GB. Free memory (RAM) " +
      "${String.format(Locale.ROOT, "%.1f", memory.availMem / BYTES_PER_GB)} of ${String.format(Locale.ROOT, "%.1f", memory.totalMem / BYTES_PER_GB)} GB. $name, Android ${Build.VERSION.RELEASE}, " +
      "on for ${describeUptime(SystemClock.elapsedRealtime())} since it restarted."
  }

  // BatteryManager.isCharging says false on HyperOS while the phone is plugged in and its battery status says charging.
  private fun charging(): String {
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    return PhoneTools.charging(
      status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1,
      pluggedIn = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
    )
  }

  private fun connection(): String {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
    return when {
      network == null -> "none"
      network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
      network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
      network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "a cable"
      else -> "some other connection"
    }
  }

  private fun globalOn(key: String): Boolean = Settings.Global.getInt(context.contentResolver, key, 0) != 0

  private fun onOff(on: Boolean): String = if (on) "on" else "off"

  private fun describeUptime(ms: Long): String {
    val minutes = ms / 60_000L
    val hours = minutes / 60
    val days = hours / 24
    return when {
      days > 0 -> "$days days and ${hours % 24} hours"
      hours > 0 -> "$hours hours and ${minutes % 60} minutes"
      else -> "$minutes minutes"
    }
  }

  private companion object {
    const val MAX_BRIGHTNESS_SETTING = 255
    const val BYTES_PER_GB = 1_000_000_000.0
    const val STATE_CHECKS = 30
    const val STATE_CHECK_MS = 150L
  }
}
