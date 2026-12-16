package io.github.rdilipkumar.companion.record

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** One thing about the phone that's different after a job: [what] went from [before] (null when it's new) to [after]. */
data class Change(val what: String, val before: String?, val after: String) {
  /** The same kind of thing in any run: rows of calls and messages have a new number each time. */
  val kind: String get() = what.replace(rowNumber, "")

  override fun toString(): String = if (before == null) "new $kind: $after" else "$kind: ${before.ifEmpty { "nothing" }} -> $after"

  private companion object {
    val rowNumber = Regex(" #\\d+$")
  }
}

/**
 * What the shell can say about the phone's state, read before and after a job. The difference is what the job did, the
 * same way for every app.
 */
class PhoneState private constructor(val values: Map<String, String>, val front: String) {
  /**
   * What changed since [earlier] because of a job done in [apps], without what moves by itself on an idle phone.
   * [doneAgoS]: how long ago the last press was, so a timer counts from when it was started, not from now.
   */
  fun since(earlier: PhoneState, apps: Set<String>, doneAgoS: Int = 0): List<Change> {
    val changes = values.entries
      .filter { (what, after) -> earlier.values[what] != after && counts(what, apps) && !onlyTimePassed(earlier.values[what], after) }
      .map { (what, after) -> Change(what, earlier.values[what], seconds(after)?.let { "in about ${((it + doneAgoS) / ROUND_S.toDouble()).roundToInt() * ROUND_S} seconds" } ?: after) }
    // Apps also plan chores and show notices of their own, so those only count when nothing firmer changed.
    val own = if (changes.any { it.what == AIRPLANE }) changes.filterNot { radios.containsMatchIn(it.what) } else changes
    return own.filter { WOKEN !in it.what && NOTIFIES !in it.what }.ifEmpty { own.filter { WOKEN in it.what } }.ifEmpty { own }
  }

  /** Whether what [change] brought about is there already. An app only tells Android about its next timer, so one that runs hides the others. */
  fun alreadyHas(change: Change): Boolean {
    val now = values[change.what] ?: return false
    return seconds(change.after) != null || same(change.after, now)
  }

  private fun counts(what: String, apps: Set<String>): Boolean = when {
    what.startsWith(SETTING) -> !byItself.containsMatchIn(what)
    WOKEN in what -> apps.any { what.startsWith("$it ") } && !chore.containsMatchIn(what.substringAfter(WOKEN))
    NOTIFIES in what -> apps.any { what.startsWith("$it ") }
    else -> true
  }

  /** An alarm set earlier is simply closer now. */
  private fun onlyTimePassed(before: String?, after: String): Boolean {
    val (then, now) = (seconds(before ?: return false) ?: return false) to (seconds(after) ?: return false)
    return now <= then && then - now < MAX_JOB_S
  }

  companion object {
    private const val SETTING = "setting "
    private const val WOKEN = " asked to be woken for "
    private const val NOTIFIES = " shows a notification "
    private const val MAX_JOB_S = 600

    /** Airplane mode moves the radios' own settings along; they aren't part of what the user asked for. */
    private const val AIRPLANE = "setting global airplane_mode_on"
    private val radios = Regex("^setting global (wifi_on|cell_on|bluetooth_on|mobile_data\\d*|uwb_enabled|satellite\\w*)$")
    private const val ROUND_S = 5

    /** Settings Android keeps for itself: times, counters, copies of the same switch, and the trace of our own watching. */
    private val byItself = Regex(
      "next_alarm(?!_formatted)|_time$|timestamp|count|usage|last_|boot|token|uuid|nitz|config|navbar|update|version|dropbox|stats|_id$|etag|hash|synced|" +
        "location_changer|recommendation|accessibility_enabled|lockscreen|_ms$|stylus|hearing|suggest",
      RegexOption.IGNORE_CASE,
    )
    /** What apps plan for themselves, whatever the user does. */
    private val chore = Regex("job|update|sync|refresh|periodic|logging|logger|cleanup|fetch|upload|check|midnight|maintenance", RegexOption.IGNORE_CASE)
    private val clock = Regex("\\d{1,2}:\\d{2}(\\s?[AaPp]\\.?[Mm])?$")
    private val playing = Regex("state=(PLAYING|3)\\b")
    private val inSeconds = Regex("in about (\\d+) seconds")

    fun seconds(value: String): Int? = inSeconds.find(value)?.groupValues?.get(1)?.toInt()

    /** Whether two values mean the same result; a timer started a moment later has a little less or more to go. */
    fun same(wanted: String, got: String): Boolean {
      // "Wed 6:00 AM" and "Thu 6:00 AM" are one alarm, set on different days.
      val (hour, otherHour) = clock.find(wanted)?.value to clock.find(got)?.value
      if (hour != null && otherHour != null) return hour == otherHour
      val (one, other) = (seconds(wanted) ?: return wanted == got) to (seconds(got) ?: return false)
      return abs(one - other) <= max(60, one / 5)
    }

    const val FRONT = "dumpsys activity activities | grep -m1 topResumedActivity"

    /** Prints every part of the state under a `#name` line; takes a few seconds, so the running clocks come first. */
    val SCRIPT = """
      echo "#alarms"; dumpsys alarm | grep -E 'Alarm\{|tag=|whenElapsed=\+'
      for t in system secure global; do echo "#setting ${'$'}t"; settings list ${'$'}t; done
      echo "#dark mode"; cmd uimode night
      echo "#location"; cmd location is-location-enabled
      echo "#notifications"; dumpsys notification | grep -E 'NotificationRecord\('
      echo "#music"; dumpsys media_session | grep -E ' package=|state=PlaybackState|description='
      echo "#phone call"; content query --uri content://call_log/calls --projection number:name:type:_id --sort '_id DESC' | head -4
      echo "#text message"; content query --uri content://sms --projection address:body:type:_id --sort '_id DESC' | head -4
      echo "#contact"; content query --uri content://com.android.contacts/data --projection display_name:data1:_id --sort '_id DESC' | head -6
      echo "#calendar event"; content query --uri content://com.android.calendar/events --projection title:dtstart:_id --sort '_id DESC' | head -4
      echo "#photo or video"; content query --uri content://media/external/images/media --projection _display_name:_id --sort '_id DESC' | head -3
      echo "#front"; $FRONT
    """.trimIndent()

    fun read(printed: String): PhoneState {
      val values = linkedMapOf<String, String>()
      var front = ""
      printed.replace("\r", "").split(Regex("(?m)^#")).drop(1).forEach { part ->
        val name = part.substringBefore('\n').trim()
        val lines = part.substringAfter('\n', "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        when {
          name.startsWith(SETTING) -> lines.filter { '=' in it }.forEach { values["$name ${it.substringBefore('=')}"] = it.substringAfter('=') }
          name == "dark mode" -> lines.firstOrNull()?.let { values[name] = it.substringAfterLast(' ') }
          name == "location" -> lines.firstOrNull()?.let { values[name] = if (it == "true") "on" else "off" }
          name == "alarms" -> alarms(lines, values)
          name == "notifications" -> lines.mapNotNull(showing::find).forEach { values["${it.groupValues[1]}$NOTIFIES\"${it.groupValues[2]}\""] = "yes" }
          name == "music" -> music(lines, values)
          name == "front" -> front = component.find(lines.firstOrNull().orEmpty())?.value.orEmpty()
          else -> lines.mapNotNull(row::matchEntire).forEach { values["$name #${it.groupValues[2]}"] = it.groupValues[1] }
        }
      }
      return PhoneState(values, front)
    }

    private val row = Regex("Row: \\d+ (.*), _id=(\\d+)")
    private val component = Regex("[\\w.]+/[\\w.$]+")
    private val showing = Regex("pkg=([\\w.]+).*Notification\\(channel=(.+?) shortcut=")
    private val alarmOf = Regex("Alarm\\{.* ([\\w.]+)\\}")
    private val inTime = Regex("whenElapsed=\\+(?:(\\d+)d)?(?:(\\d+)h)?(?:(\\d+)m(?!s))?(?:(\\d+)s)?")

    private fun alarms(lines: List<String>, values: MutableMap<String, String>) {
      var app: String? = null
      var tag = ""
      for (line in lines) {
        alarmOf.find(line)?.let { app = it.groupValues[1] }
        if (line.startsWith("tag=")) tag = line.substringAfterLast(':').substringAfterLast('.').trim()
        val time = inTime.find(line) ?: continue
        val owner = app ?: continue
        val (days, hours, minutes, seconds) = time.groupValues.drop(1).map { it.toLongOrNull() ?: 0L }
        val total = ((days * 24 + hours) * 60 + minutes) * 60 + seconds
        values.putIfAbsent("$owner$WOKEN$tag", "in about $total seconds")
        app = null
      }
    }

    /** What plays and where. An app that only has a player ready, as many do once opened, plays nothing. */
    private fun music(lines: List<String>, values: MutableMap<String, String>) {
      values["music"] = "not playing"
      var app = ""
      var plays = false
      for (line in lines) {
        when {
          line.startsWith("package=") -> app = line.removePrefix("package=")
          "PlaybackState" in line -> {
            plays = playing.containsMatchIn(line)
            if (plays) values["music"] = "playing in $app"
          }
          "description=" in line && plays -> line.substringAfter("description=").take(120).takeIf { title -> title.any(Char::isLetter) && !title.startsWith("null") }?.let { values["music title"] = it }
        }
      }
    }
  }
}
