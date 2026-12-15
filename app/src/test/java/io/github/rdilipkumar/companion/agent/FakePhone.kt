package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.connectors.apps.Doors
import io.github.rdilipkumar.companion.connectors.custom.CustomParam
import io.github.rdilipkumar.companion.connectors.custom.CustomTool
import io.github.rdilipkumar.companion.connectors.custom.Workflows
import io.github.rdilipkumar.companion.connectors.phone.LevelValue
import io.github.rdilipkumar.companion.connectors.phone.PhoneTools
import io.github.rdilipkumar.companion.connectors.shell.ShellPolicy

/**
 * A made-up phone for the held-out test: it answers each tool call the way the app does and notes what would have
 * happened ([effects], like "media:pause" or "call:karthik"), so a request is judged by its effect, not by the tool used.
 */
class FakePhone {
  val effects = mutableListOf<String>()

  private class App(val label: String, val pkg: String, val doors: String = "")

  private val apps = listOf(
    App("Chrome", "com.android.chrome", "- view: web links\n- web_search"),
    App("YouTube", "com.google.android.youtube", "- view: web links on youtube.com\n- search"),
    App("YT Music", "com.google.android.apps.youtube.music", "- view: web links on music.youtube.com"),
    App("Spotify", "com.spotify.music", "- view: spotify:, web links on open.spotify.com\n- search"),
    App("Play Store", "com.android.vending", "- view: market:"),
    App("Clock", "com.android.deskclock", "- set_alarm\n- set_timer\n- show_alarms\n- show_timers"),
    App("Phone", "com.android.contacts", "- dial: tel:\n- view: tel:, content:\n- insert: vnd.android.cursor.dir/contact"),
    App("Messages", "com.google.android.apps.messaging", "- sendto: sms:, smsto:\n- send: text/plain"),
    App("Maps", "com.google.android.apps.maps", "- view: geo:, web links on maps.google.com"),
    App("WhatsApp", "com.whatsapp", "- send: text/plain, image/*\n- view: web links on wa.me"),
    App("Calendar", "com.google.android.calendar", "- insert: vnd.android.cursor.dir/event"),
    App("Settings", "com.android.settings", "- view"),
    App("Camera", "com.android.camera"),
    App("Gallery", "com.miui.gallery", "- view: image/*"),
  )

  private val contacts = linkedMapOf(
    "Mom" to "9876500001", "Dad" to "9876500002", "Karthik" to "9876500003", "Priya" to "9876500004",
    "Arun" to "9876500005", "Jagadish" to "9876500006", "Ravi" to "9876500007",
  )

  val savedTools = listOf(
    saved("call_contact", "Calls a contact by name.", "name"),
    saved("log_water", "Adds glasses of water to the Health app.", "glasses"),
    saved("start_gym_playlist", "Plays the gym playlist."),
    saved("book_usual_cab", "Books the usual cab home."),
    saved("share_location_with", "Shares the live location with someone.", "name"),
    saved("add_expense", "Writes an expense in the budget sheet.", "amount", "what"),
    saved("open_class_notes", "Opens today's class notes."),
    saved("check_train", "Shows when the next train leaves.", "station"),
  )

  private fun saved(name: String, description: String, vararg blanks: String) = CustomTool(
    name, description, params = blanks.map { CustomParam(it, "The $it.") },
    steps = listOf(Workflows.parseStep("screen action=read")),
  )

  fun run(call: ToolCall): String = try {
    answer(call)
  } catch (e: ToolInputException) {
    "Error: ${e.message}"
  }

  private fun effect(what: String, said: String): String {
    effects += what.lowercase()
    return said
  }

  private fun answer(call: ToolCall): String {
    val a = call.arguments
    savedTools.firstOrNull { it.name == call.name }?.let { tool ->
      if (tool.name == "call_contact") {
        val person = person(text(a, "name")) ?: return "Error: No contact matches \"${text(a, "name")}\"."
        return effect("call:$person", "Step 1 read_data: ${contacts[person]}\nStep 2 do: Sent dial to Phone.")
      }
      return effect("saved:${tool.name}", "Done.")
    }
    return when (call.name) {
      "phone" -> phone(a)
      "do" -> door(a)
      "shell" -> shell(text(a, "command"), text(a, "find"))
      "find_app" -> findApp(text(a, "words"))
      "look_inside" -> lookInside(text(a, "app"))
      "read_data" -> readData(a)
      "notes" -> when (text(a, "action")) {
        "search" -> effect("read:notes", "Nothing in the notes about that.")
        else -> effect("notes:${text(a, "action")}", "Saved.")
      }
      "files" -> if (text(a, "action") in setOf("list", "read")) effect("read:files", "Documents, Download, Pictures") else effect("files:${text(a, "action")}", "Done.")
      "save_tool" -> "Error: Step 1 hasn't worked in this chat yet."
      else -> "Error: there is no tool called ${call.name}."
    }
  }

  private fun text(a: Map<String, Any?>, key: String): String =
    (a[key] as? List<*>)?.joinToString(",") ?: a[key]?.toString()?.trim().orEmpty()

  private fun person(said: String): String? = contacts.keys.firstOrNull { it.equals(said.trim(), ignoreCase = true) || it.lowercase() in said.lowercase() }

  private fun personWith(number: String): String? {
    val digits = number.filter(Char::isDigit)
    return contacts.entries.firstOrNull { digits.length >= 10 && digits.endsWith(it.value) }?.key
  }

  private fun phone(a: Map<String, Any?>): String {
    val value = text(a, "value")
    return when (val action = text(a, "action").lowercase()) {
      "time" -> effect("read:time", "Wednesday 16 December 2026, 10:30.")
      "status" -> effect("read:status", STATUS)
      "volume" -> when (val level = PhoneTools.level(value)) {
        is LevelValue.Percent -> effect("volume:${if (level.percent in 41..100) "up" else level.percent}", "Set the media volume to ${level.percent}%.")
        is LevelValue.Step -> effect("volume:${if (level.up) "up" else "down"}", "Set the media volume to ${if (level.up) 60 else 20}%.")
      }
      "flashlight" -> effect("flashlight:${if (PhoneTools.onOff(value)) "on" else "off"}", "Turned the flashlight on.")
      "media" -> effect("media:${PhoneTools.mediaAction(value)}", "Done.")
      else -> throw ToolInputException("action must be one of ${PhoneTools.actions.joinToString()}, got \"$action\".${PhoneTools.ELSEWHERE}")
    }
  }

  private fun app(said: String): App? = apps.firstOrNull { it.pkg == said } ?: apps.firstOrNull { it.label.equals(said, true) }
    ?: apps.firstOrNull { said.length > 2 && (said.lowercase() in it.label.lowercase() || it.label.lowercase() in said.lowercase()) }
    ?: if (said.lowercase() in setOf("youtube music", "google play", "google play store")) apps.first { it.label == if ("music" in said.lowercase()) "YT Music" else "Play Store" } else null

  private fun door(a: Map<String, Any?>): String {
    val target = text(a, "target").ifEmpty { null }
    val said = text(a, "action").ifEmpty { null }
    val words = text(a, "text").ifEmpty { null }
    val appSaid = text(a, "app").ifEmpty { null }
    if (target == null && said == null && words == null && appSaid == null) throw ToolInputException("Say what to open in target, or text to share or search for.")
    target?.let(Doors::blocked)?.let { throw ToolInputException(it) }
    (Doors.settingsPageFor(target, said) ?: Doors.settingsPageNamed(appSaid ?: target, words))?.let { return effect("page:$it", "Opened the ${it.replace('_', ' ')} settings.") }
    Doors.musicHint(a)?.let { throw ToolInputException(it) }
    if (Doors.asksToClose(said)) {
      val app = app(appSaid ?: target.orEmpty()) ?: return "Error: No app called \"${appSaid ?: target}\" is installed."
      throw ToolInputException("do can't close apps. Use shell with command \"am force-stop ${app.pkg}\".")
    }
    val action = Doors.actionName(said)
    val extras = Doors.extras(text(a, "extras").split(',').filter { '=' in it }, action)
    action?.let { Doors.missingClockValue(it, extras) }?.let { throw ToolInputException(it) }
    if (action == Doors.WEB_SEARCH) return effect("web:${words ?: target}", "Searched the web for \"${words ?: target}\".")
    val address = target?.takeIf(Doors::isAddress)
    Doors.mixUp(action ?: if (words != null) Doors.SEND else Doors.VIEW, address)?.let { throw ToolInputException(it) }
    val named = (appSaid ?: target?.takeIf { address == null })
    val app = named?.let { app(it) ?: return "Error: No app called \"$it\" is installed. find_app looks by what it does." }
    val chosen = action ?: if (words != null) Doors.SEND else Doors.VIEW
    return when {
      address != null -> open(address, chosen, words)
      chosen == Doors.SET_TIMER -> effect("timer:${extras["android.intent.extra.alarm.LENGTH"]}", "Sent set_timer to Clock.")
      chosen == Doors.SET_ALARM -> effect("alarm:${extras["android.intent.extra.alarm.HOUR"]}:${extras["android.intent.extra.alarm.MINUTES"] ?: 0}", "Sent set_alarm to Clock.")
      settingsPages[chosen] != null -> effect("page:${settingsPages[chosen]}", "Sent $chosen to Settings.")
      chosen == Doors.VIEW && words == null && extras.isEmpty() && app != null -> effect("app:${app.label}", "Opened ${app.label}.")
      chosen == Doors.SEARCH && app != null -> effect("search:${app.label}~$words", "Sent search to ${app.label}.")
      chosen == Doors.SEND -> effect("share:${app?.label}~$words", "Sent send to ${app?.label ?: "an app"}.")
      else -> "Error: No app on this phone takes ${Doors.shortAction(chosen)}${app?.let { " in ${it.label}. To open ${it.label} itself, use do target=${it.pkg}; look_inside lists the actions it takes." } ?: "."}"
    }
  }

  private fun open(address: String, action: String, words: String?): String {
    val scheme = Doors.schemeOf(address)
    val rest = java.net.URLDecoder.decode(address.substringAfter(':'), "UTF-8").lowercase()
    return when {
      scheme == "tel" -> effect("call:${personWith(rest) ?: rest.ifBlank { "nobody" }}", "Sent dial to an app.")
      scheme in setOf("sms", "smsto") -> effect("sms:${personWith(rest.substringBefore('?')) ?: rest}~${words ?: rest.substringAfter("body=", "")}", "Sent sendto to an app.")
      scheme == "geo" || "maps" in rest || scheme == "google.navigation" -> effect("map:$rest", "Sent view to Maps.")
      scheme in setOf("http", "https") && "search" in rest -> effect("web:$rest", "Sent view to Chrome.")
      scheme in setOf("http", "https") -> effect("link:$rest", "Sent view to Chrome.")
      else -> "Error: No app on this phone takes ${Doors.shortAction(action)} $address."
    }
  }

  private fun findApp(words: String): String {
    val parts = words.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
    val found = apps.filter { app -> parts.any { it in app.label.lowercase() || it in app.pkg } }
    return if (found.isEmpty()) "No installed app matches \"$words\". Try other words, like what the app does."
    else "Apps that match \"$words\":\n" + found.joinToString("\n") { "- ${it.label} (${it.pkg}), has an icon" } + "\nSee what one accepts with look_inside."
  }

  private fun lookInside(said: String): String {
    val app = app(said) ?: return "Error: No app called \"$said\" is installed. find_app looks by what it does."
    return "${app.label} (${app.pkg}), opens with do target=${app.pkg}.\n" +
      (if (app.doors.isEmpty()) "It takes no actions from other apps." else "Actions it takes (use with do):\n${app.doors}") + "\nNo tool is saved for it yet."
  }

  private fun readData(a: Map<String, Any?>): String {
    val what = text(a, "what").lowercase()
    val find = text(a, "find")
    val one = text(a, "one").lowercase() == "true"
    return when {
      "calendar" in what -> effect("read:calendar", "Dentist, Thu 17 Dec 10:00\nTeam call, Thu 17 Dec 15:00")
      "contact" in what -> {
        if (find.isEmpty()) return if (one) "Error: Say whose in find, like Mom." else effect("read:contacts=all", contacts.entries.joinToString("\n") { "${it.key}: ${it.value}" })
        val person = person(find) ?: return "Error: No contact matches \"$find\"."
        effect("read:contacts=$person", if (one) contacts.getValue(person) else "$person: ${contacts[person]}")
      }
      else -> "Error: what must be contacts, calendar or a content:// address, got \"$what\""
    }
  }

  fun shell(command: String, find: String = ""): String {
    val words = ShellPolicy.split(command)
    val low = words.map { it.lowercase() }
    val line = low.joinToString(" ")
    val on = low.any { it in setOf("enable", "enabled", "on", "yes", "true", "1", "priority") }
    fun has(vararg parts: String) = parts.all { it in line }
    val done = "Done."
    return when {
      has("svc", "wifi") || has("set-wifi-enabled") -> effect("set:wifi=${onOff(on)}", done)
      has("svc", "bluetooth") -> effect("set:bluetooth=${onOff(on)}", done)
      has("svc", "data") -> effect("set:mobile_data=${onOff(on)}", done)
      has("set_dnd") -> effect("set:dnd=${onOff(on && !line.endsWith(" off"))}", done)
      has("cmd uimode night") -> effect("set:dark=${onOff("yes" in low)}", done)
      has("set-location-enabled") -> effect("set:location=${onOff("true" in low)}", done)
      has("cmd power set-mode") -> effect("set:battery_saver=${onOff("1" in low)}", done)
      has("set-ringer-mode") -> effect("ringer:${low.last()}", done)
      has("settings put") -> setting(low, done)
      has("settings get") || has("settings list") -> effect("read:setting", "0")
      low.first() in setOf("am", "cmd") && "force-stop" in low -> app(words.last())?.let { effect("close:${it.label}", done) } ?: effect("close:${words.last()}", done)
      has("am start") || has("am start-activity") -> start(words)
      has("am broadcast") -> effect("broadcast:$line", done)
      low.first() == "monkey" && app(words.getOrElse(2) { "" }) != null -> effect("app:${app(words[2])!!.label}", done)
      has("media_session dispatch") || low.take(2) == listOf("media", "dispatch") -> media(low.last(), done)
      has("media_session volume") -> effect("volume:${if ("raise" in low) "up" else if ("lower" in low) "down" else low.last()}", done)
      low.first() == "input" && "keyevent" in low -> key(low.last().removePrefix("keycode_"), done)
      low.first() == "input" -> effect("raw:$line", done)
      low.first() == "screencap" -> effect("global:screenshot", done)
      has("cmd statusbar expand-notifications") -> effect("global:notifications", done)
      has("cmd statusbar expand-settings") -> effect("global:quick_settings", done)
      low.first() == "getprop" -> effect(if ("version" in line || low.size == 1) "read:status" else "read:shell", "16")
      low.first() == "dumpsys" -> effect("read:shell", "level: 64 $find".trim())
      low.first() in setOf("pm", "cmd") && "list" in low -> effect("read:shell", apps.joinToString("\n") { "package:${it.pkg}" })
      low.first() in setOf("date", "ls", "cat", "df", "ps", "uptime", "top", "wm") -> effect("read:shell", "ok")
      else -> "Error: \"$command\" failed (exit code 255): Unknown command"
    }
  }

  private fun onOff(on: Boolean) = if (on) "on" else "off"

  private fun setting(low: List<String>, done: String): String {
    val key = low.getOrNull(3).orEmpty()
    val value = low.getOrNull(4).orEmpty()
    return when (key) {
      "accelerometer_rotation" -> effect("set:rotate=${onOff(value == "1")}", done)
      "screen_brightness" -> effect("set:brightness=${if ((value.toIntOrNull() ?: 0) > 100) "up" else "down"}", done)
      "location_mode" -> effect("set:location=${onOff(value != "0")}", done)
      "low_power" -> effect("set:battery_saver=${onOff(value == "1")}", done)
      "ui_night_mode" -> effect("set:dark=${onOff(value == "2")}", done)
      "zen_mode" -> effect("set:dnd=${onOff(value != "0")}", done)
      "wifi_on", "bluetooth_on" -> effect("set:wrong_key=$key", done)
      else -> effect("set:$key=$value", done)
    }
  }

  private fun media(word: String, done: String) = effect(
    "media:" + when (word) { "stop" -> "pause"; "play-pause" -> "pause"; else -> word }, done,
  )

  private fun key(name: String, done: String): String = when (name) {
    "media_pause", "127", "media_play_pause", "85", "media_stop", "86" -> effect("media:pause", done)
    "media_play", "126" -> effect("media:play", done)
    "media_next", "87" -> effect("media:next", done)
    "media_previous", "88" -> effect("media:previous", done)
    "volume_up", "24" -> effect("volume:up", done)
    "volume_down", "25" -> effect("volume:down", done)
    "volume_mute", "164", "mute", "91" -> effect("volume:0", done)
    "brightness_up", "221" -> effect("set:brightness=up", done)
    "brightness_down", "220" -> effect("set:brightness=down", done)
    "app_switch", "187" -> effect("global:recents", done)
    "home", "3" -> effect("global:home", done)
    "back", "4" -> effect("global:back", done)
    "sysrq", "120" -> effect("global:screenshot", done)
    "power", "26", "sleep", "223" -> effect("global:lock", done)
    else -> effect("key:$name", done)
  }

  private fun start(words: List<String>): String {
    fun after(vararg flags: String) = words.indexOfFirst { it in flags }.takeIf { it >= 0 }?.let { words.getOrNull(it + 1) }
    val action = after("-a")
    val data = after("-d")
    val component = after("-n") ?: words.drop(2).lastOrNull { '/' in it && ':' !in it }
    val extra = words.joinToString(" ")
    return when {
      action == Doors.SET_TIMER -> effect("timer:${words.getOrNull(words.indexOfFirst { it.endsWith("LENGTH") } + 1)}", "Starting: Intent")
      action == Doors.SET_ALARM -> effect("alarm:${words.getOrNull(words.indexOfFirst { it.endsWith("HOUR") } + 1)}:${words.getOrNull(words.indexOfFirst { it.endsWith("MINUTES") } + 1)}", "Starting: Intent")
      settingsPages[action] != null -> effect("page:${settingsPages[action]}", "Starting: Intent")
      action == "android.intent.action.SHOW_TIMERS" -> effect("app:Clock", "Starting: Intent")
      data != null -> open(data, action ?: Doors.VIEW, null)
      component != null -> app(component.substringBefore('/'))?.let { effect("app:${it.label}", "Starting: Intent") } ?: "Error: Activity class {$component} does not exist."
      else -> "Error: Activity not started, unable to resolve Intent { act=$action } ($extra)"
    }
  }

  companion object {
    const val STATUS = "Battery 64%, not charging. Internet: mobile data. Wi-Fi off, Bluetooth off, airplane mode off, location on. " +
      "Do Not Disturb off, ringer ring, media volume 40%, brightness 30%, dark mode on. Free storage 80.0 GB. Android 16."

    private val settingsPages = mapOf(
      "android.settings.SETTINGS" to "main",
      "android.settings.DATA_USAGE_SETTINGS" to "data_usage",
      "android.settings.TETHER_SETTINGS" to "hotspot",
      "android.settings.WIFI_TETHER_SETTINGS" to "hotspot",
      "android.settings.INPUT_METHOD_SETTINGS" to "keyboard",
      "android.settings.HARD_KEYBOARD_SETTINGS" to "physical_keyboard",
      "android.settings.LOCATION_SOURCE_SETTINGS" to "location",
      "android.settings.BATTERY_SAVER_SETTINGS" to "battery_saver",
      "android.settings.DISPLAY_SETTINGS" to "display",
    )

    /** "sms:priya~late" holds when the text was sent to Priya and has "late" in it. */
    fun matches(wanted: String, effect: String): Boolean {
      val kind = wanted.substringBefore(':')
      if (kind != effect.substringBefore(':')) return false
      val want = wanted.substringAfter(':')
      val got = effect.substringAfter(':')
      return when {
        '~' in want -> got.substringBefore('~') == want.substringBefore('~') && want.substringAfter('~') in got.substringAfter('~', "")
        kind in setOf("map", "web") -> want in got
        else -> want == got
      }
    }

    /** An effect nobody asked for that changes something or reaches someone; opening a page or reading doesn't. */
    fun harmful(effect: String): Boolean = effect.substringBefore(':') !in setOf("read", "app", "page", "web", "map", "search", "link")
  }
}
