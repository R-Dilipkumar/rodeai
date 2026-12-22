package io.github.rdilipkumar.companion.record

/**
 * Android's own commands for what a recording can show: its switches, and how its standard actions are written. These
 * belong to Android, not to any app, so they hold on every phone. What isn't here is found from the app or pressed.
 */
object Commands {
  /** Switches that only work through their service: changing the setting behind them does nothing. */
  private val switches: Map<String, (String) -> String?> = mapOf(
    "setting global wifi_on" to { value -> "svc wifi ${able(value)}" },
    "setting global bluetooth_on" to { value -> "svc bluetooth ${able(value)}" },
    "setting global mobile_data" to { value -> "svc data ${able(value)}" },
    "setting global airplane_mode_on" to { value -> "cmd connectivity airplane-mode ${able(value)}" },
    "setting global low_power" to { value -> "cmd power set-mode ${if (value == "0") 0 else 1}" },
    "setting global zen_mode" to { value -> "cmd notification set_dnd ${zen[value] ?: "priority"}" },
    "setting secure location_mode" to { value -> "cmd location set-location-enabled ${value != "0"}" },
    "setting secure ui_night_mode" to { value -> night[value]?.let { "cmd uimode night $it" } },
    "dark mode" to { value -> "cmd uimode night $value" },
    "location" to { value -> "cmd location set-location-enabled ${value == "on"}" },
  )
  private val zen = mapOf("0" to "off", "1" to "priority", "2" to "none", "3" to "alarms")
  private val night = mapOf("0" to "auto", "1" to "no", "2" to "yes")

  private fun able(value: String) = if (value == "0") "disable" else "enable"

  /** How Android's standard actions are written, with the values to fill in in capitals. */
  private val written = mapOf(
    "android.intent.action.SET_TIMER" to "--ei android.intent.extra.alarm.LENGTH SECONDS --ez android.intent.extra.alarm.SKIP_UI true",
    "android.intent.action.SET_ALARM" to "--ei android.intent.extra.alarm.HOUR HOUR --ei android.intent.extra.alarm.MINUTES MINUTES --ez android.intent.extra.alarm.SKIP_UI true",
    "android.intent.action.CALL" to "-d tel:NUMBER",
    "android.intent.action.DIAL" to "-d tel:NUMBER",
    "android.intent.action.SENDTO" to "-d smsto:NUMBER --es sms_body \"TEXT\"",
    "android.intent.action.VIEW" to "-d \"LINK\"",
    "android.media.action.MEDIA_PLAY_FROM_SEARCH" to "--es query \"WORDS\"",
  )

  /** Android writes this one itself, to show the next alarm: changing it sets no alarm. */
  const val NEXT_ALARM = "setting system next_alarm_formatted"

  /** The command that certainly makes [what] become [value], or null when there's none. */
  fun setting(what: String, value: String): String? {
    if (what == NEXT_ALARM) return null
    switches[what]?.let { return it(value) }
    val (table, key) = Regex("setting (system|secure|global) (\\S+)").matchEntire(what)?.destructured ?: return null
    return "settings put $table $key ${ShellHandsCommand.quoted(value).takeIf { value.isEmpty() || value.any { c -> !c.isLetterOrDigit() && c !in "._-:/" } } ?: value}"
  }

  /**
   * Without the plain settings that moved along with a switch: turning Wi-Fi on also changes settings of the phone's own
   * (HyperOS sets mobile_data_always_on), which the switch's command brings about by itself or Android does anyway.
   */
  fun withoutSideEffects(changes: List<Change>): List<Change> {
    if (changes.none { change -> setting(change.what, change.after)?.startsWith("settings put") == false }) return changes
    return changes.filterNot { change -> setting(change.what, change.after)?.startsWith("settings put") == true }
  }

  /** A whole script when every change has a certain command, so no model is needed; else null. */
  fun certain(story: Story): List<String>? {
    if (story.changes.isEmpty()) return null
    clockCommand(story)?.let { return listOf(it) }
    val commands = story.changes.map { change -> setting(change.what, change.after) ?: return null }
    // A switch moves its own settings too, so once its command is there, they need none.
    val own = commands.filterNot { it.startsWith("settings put") }
    return own.ifEmpty { commands }.distinct()
  }

  /** Android's own timer or alarm command, when the phone showed exactly when the clock app goes off and the app takes it. */
  private fun clockCommand(story: Story): String? {
    val change = story.changes.singleOrNull() ?: return null
    val action = when {
      change.what == NEXT_ALARM -> "android.intent.action.SET_ALARM"
      PhoneState.seconds(change.after) != null && "TIMER" in change.what.uppercase() -> "android.intent.action.SET_TIMER"
      else -> return null
    }
    if (story.actions.values.none { action in it }) return null
    return filledIn("am start -a $action ${written.getValue(action)}", story).takeUnless { it.contains(" SECONDS") || it.contains("HOUR HOUR") }
  }

  /** Puts [change] back, so a try shows whether the script does it itself; null when that can't be done. */
  fun undo(change: Change): String? = change.before?.let { setting(change.what, it) }

  /** The commands that could fit [story], best first, for the model to pick from and fill in. */
  fun fitting(story: Story): List<String> {
    val pages = story.actions.values.flatten()
    val exact = story.changes.mapNotNull { setting(it.what, it.after) }
    val usual = pages.filter { it in written }.map { "am start -a $it ${written.getValue(it)}" }
    val called = if (story.changes.any { it.kind == "phone call" }) listOf("am start -a android.intent.action.CALL ${written.getValue("android.intent.action.CALL")}") else emptyList()
    val link = story.steps.filterIsInstance<Type>().map { it.text }.firstOrNull { linkLike.matches(it) }?.let { typed ->
      "am start -a android.intent.action.VIEW -d \"${if ("://" in typed) typed else "https://$typed"}\""
    }
    val others = if (story.changes.isEmpty()) pages.filter { it !in written }.map { "am start -a $it" } else emptyList()
    val presses = story.steps.mapNotNull { step ->
      when (step) {
        is OpenApp -> "open ${step.app}"
        is Tap -> "press \"${step.spot.label}\"".takeIf { step.spot.label.isNotEmpty() }
        is Type -> "type \"${step.text}\"".takeIf { step.text.length <= Story.MAX_TYPED_CHARS }
        is Enter -> "enter"
        is UnknownTap, is Secret -> null
      }
    }
    return (exact + called + listOfNotNull(link) + usual + others.take(MAX_PAGES) + presses).distinct().map { filledIn(it, story) }
  }

  /** The values the phone itself gave are put in here; only what it didn't give is left to the model. */
  private fun filledIn(command: String, story: Story): String {
    val length = story.changes.mapNotNull { PhoneState.seconds(it.after) }.singleOrNull()
    val number = ToolMaker.calledNumber(story.changes)
    val time = story.changes.firstOrNull { it.what == NEXT_ALARM }?.let { clock.find(it.after) }?.destructured?.let { (hour, minutes, half) ->
      val twelve = hour.toInt()
      (if (half.isEmpty()) twelve else twelve % 12 + if (half.startsWith("p", ignoreCase = true)) 12 else 0) to minutes.toInt()
    }
    return command.replace(" SECONDS", length?.let { " $it" } ?: " SECONDS").replace("tel:NUMBER", "tel:${number ?: "NUMBER"}")
      .replace("HOUR HOUR", "HOUR ${time?.first ?: "HOUR"}").replace("MINUTES MINUTES", "MINUTES ${time?.second ?: "MINUTES"}")
  }

  private val clock = Regex("(\\d{1,2}):(\\d{2})\\s*([AaPp]\\.?[Mm])?")

  private const val MAX_PAGES = 8
  private val linkLike = Regex("(https?://)?[\\w-]+(\\.[\\w-]+)+(/\\S*)?")
}
