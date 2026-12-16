package io.github.rdilipkumar.companion.record

/** What a recorded job did, the way a person would say it. */
object PlainWords {
  /** Android's own names for its switches that don't read as words. */
  private val names = mapOf(
    "wifi_on" to "Wi-Fi", "bluetooth_on" to "Bluetooth", "zen_mode" to "Do Not Disturb", "low_power" to "battery saver",
    "location_mode" to "location", "ui_night_mode" to "dark mode", "accelerometer_rotation" to "auto-rotate", "airplane_mode_on" to "airplane mode",
  )
  private val turned = mapOf("yes" to "on", "no" to "off", "on" to "on", "off" to "off", "0" to "off", "1" to "on")
  private val clock = Regex("\\d{1,2}:\\d{2}(\\s?[AaPp]\\.?[Mm])?$")
  private const val MINUTE_S = 60
  private const val HOUR_S = 3600

  fun changes(all: List<Change>): List<String> = all.map(::change).distinct()

  private fun change(change: Change): String {
    val seconds = PhoneState.seconds(change.after)
    val name = change.kind.substringAfterLast(' ')
    val newRow = change.after.substringAfter('=').substringBefore(", ")
    return when {
      seconds != null && "TIMER" in change.what.uppercase() -> "Starts a timer for ${lasting(seconds)}."
      seconds != null -> "Sets something to happen in about ${lasting(seconds)}."
      change.what == Commands.NEXT_ALARM -> clock.find(change.after)?.let { "Sets an alarm for ${it.value}." } ?: "Turns the alarm off."
      change.what == "music" -> if (change.after == "not playing") "Stops the music." else "Plays music."
      change.what == "music title" -> "Plays \"${change.after}\"."
      name == "ui_night_mode" -> turn("dark mode", if (change.after == "2") "on" else "off")
      name == "zen_mode" || name == "location_mode" -> turn(names.getValue(name), if (change.after == "0") "off" else "on")
      !change.what.startsWith("setting ") && change.before == null -> "Adds a ${change.kind}: $newRow."
      change.after in turned && change.before.orEmpty().let { it.isEmpty() || it in turned } -> turn(names[name] ?: if (change.what.startsWith("setting ")) readable(name) else change.kind, turned.getValue(change.after))
      else -> "Sets ${readable(name)} to ${change.after.ifEmpty { "nothing" }}."
    }
  }

  private fun turn(what: String, onOrOff: String) = "Turns $what $onOrOff."

  private fun readable(setting: String) = setting.removeSuffix("_on").removeSuffix("_enabled").replace('_', ' ')

  fun lasting(seconds: Int): String = listOf(seconds / HOUR_S to "hour", seconds % HOUR_S / MINUTE_S to "minute", seconds % MINUTE_S to "second")
    .filter { it.first > 0 }.joinToString(" ") { (number, unit) -> "$number $unit${if (number == 1) "" else "s"}" }.ifEmpty { "0 seconds" }
}
