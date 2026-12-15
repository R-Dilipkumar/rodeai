package io.github.rdilipkumar.companion.connectors.phone

import android.os.BatteryManager
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

sealed interface LevelValue {
  data class Percent(val percent: Int) : LevelValue
  data class Step(val up: Boolean) : LevelValue
}

/** The few phone abilities that need Android's own APIs; every other setting is a shell action the user adds. */
object PhoneTools {
  const val STEP_PERCENT = 20
  const val ELSEWHERE = " Anything else is done in an app: a timer with do action=set_timer extras=length=SECONDS, an alarm with do action=set_alarm extras=hour=H,minutes=M, the rest with find_app then look_inside."

  val deviceActions = listOf("volume", "flashlight", "media")
  val actions = listOf("time", "status") + deviceActions
  val mediaActions = listOf("play", "pause", "next", "previous")

  val phone = ToolSpec(
    name = "phone",
    description = "The phone itself: time tells the date, time and day; status reads battery, charging, internet, Wi-Fi, " +
      "Bluetooth, Do Not Disturb, volume, storage and Android version; volume, flashlight and media change them. " +
      "Timers and alarms aren't here: they're do actions.",
    params = listOf(
      ToolParam("action", ParamType.TEXT, "What to read or change.", choices = actions),
      ToolParam(
        "value",
        ParamType.TEXT,
        "volume: a percent from 0 to 100, or up or down. flashlight: on or off. media: play, pause, next or previous.",
        required = false,
      ),
      ToolParam("app", ParamType.TEXT, "media: the music app to use, like Spotify, when the user names one.", required = false),
    ),
    risk = Risk.CHANGE,
    worksLocked = { true },
    actionRisks = mapOf("time" to Risk.READ, "status" to Risk.READ),
  )

  val all = listOf(phone)

  fun level(said: String): LevelValue {
    val word = said.trim().lowercase().removeSuffix("%").trim()
    return when (word) {
      "up", "higher", "louder", "increase" -> LevelValue.Step(up = true)
      "down", "lower", "quieter", "decrease" -> LevelValue.Step(up = false)
      "max", "full" -> LevelValue.Percent(100)
      "off", "min", "mute" -> LevelValue.Percent(0)
      else -> {
        val percent = word.toDoubleOrNull()?.toInt()
          ?: throw ToolInputException("value for volume must be a percent from 0 to 100, up or down, got \"$said\"")
        if (percent !in 0..100) throw ToolInputException("value for volume must be from 0 to 100, got $percent")
        LevelValue.Percent(percent)
      }
    }
  }

  fun charging(status: Int, pluggedIn: Boolean): String = when {
    status == BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
    status == BatteryManager.BATTERY_STATUS_FULL && pluggedIn -> "full and plugged in"
    pluggedIn -> "plugged in but not charging"
    else -> "not charging"
  }

  fun onOff(said: String): Boolean = when (said.trim().lowercase()) {
    "on", "true", "yes", "enable", "enabled", "start" -> true
    "off", "false", "no", "disable", "disabled", "stop" -> false
    else -> throw ToolInputException("value for flashlight must be on or off, got \"$said\"")
  }

  fun mediaAction(said: String): String = when (val word = said.trim().lowercase().replace(' ', '_')) {
    "play", "resume", "start" -> "play"
    "pause", "stop" -> "pause"
    "next", "skip", "next_track" -> "next"
    "previous", "prev", "back", "previous_track" -> "previous"
    "play_pause", "toggle" -> "toggle"
    else -> throw ToolInputException("value for media must be one of ${mediaActions.joinToString()}, got \"$word\"")
  }
}
