package io.github.rdilipkumar.companion.connectors.apps

import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

object AppsTools {
  val settingsPages = listOf(
    "main", "wifi", "bluetooth", "mobile_network", "airplane_mode", "display", "sound", "do_not_disturb", "battery",
    "apps", "location", "storage", "accessibility", "date_time", "language", "security", "developer_options", "nfc",
  )

  val findApp = ToolSpec(
    name = "find_app",
    description = "Finds installed apps by name, package or what they hold, hidden system apps included (like the one " +
      "that holds the contacts). Use it first when you don't know which app or data does what's asked.",
    params = listOf(ToolParam("words", ParamType.TEXT, "A name or what it does, like contacts, notes or Keep.")),
    risk = Risk.READ,
  )

  val lookInside = ToolSpec(
    name = "look_inside",
    description = "Shows what one app does for other apps: the actions it accepts and with what (use them with do), the " +
      "data it shares (read it with read_data), its folders, and the tools already saved for it.",
    params = listOf(ToolParam("app", ParamType.TEXT, "The app's name or package, like Phone or com.android.contacts.")),
    risk = Risk.READ,
  )

  val doIt = ToolSpec(
    name = "do",
    description = "Opens an app, a link or address, or a settings page, or sends an app one of the actions it accepts, " +
      "with text or extras. It never searches the web. Use it to get a job done and to try a way before saving it.",
    params = listOf(
      ToolParam(
        "target",
        ParamType.TEXT,
        "An app's name or package; a link or address like https://example.com, tel:123 or smsto:123; geo:0,0?q=a place " +
          "for a map or directions; or a settings page: settings:${settingsPages.joinToString("|")}.",
        required = false,
      ),
      ToolParam(
        "action",
        ParamType.TEXT,
        "What to do: view (the default), dial, send (share text), search (inside the app named in app), insert, edit, set_alarm, " +
          "set_timer, or a full action name from look_inside.",
        required = false,
      ),
      ToolParam("app", ParamType.TEXT, "The app that should do it, by name or package, when several could.", required = false),
      ToolParam("text", ParamType.TEXT, "Text to share or send, or to search for inside the app.", required = false),
      ToolParam("type", ParamType.TEXT, "The kind of data, like text/plain.", required = false),
      ToolParam("extras", ParamType.TEXT_LIST, "More values the app takes, each key=value. A timer takes length=seconds; an alarm hour=7,minutes=30.", required = false),
    ),
    risk = Risk.CHANGE,
    // Runs nothing: it only tells the model which call works the music, and that one is allowed on a locked phone.
    worksLocked = { arguments -> Doors.musicHint(arguments) != null },
    sendsOut = Doors::sendsOut,
    explain = { arguments -> Doors.describe(arguments) },
  )

  val all = listOf(findApp, lookInside, doIt)
}

/** The parts of `do` that don't need Android: names, extras and addresses as the model writes them. */
object Doors {
  const val VIEW = "android.intent.action.VIEW"
  const val SEND = "android.intent.action.SEND"
  const val SENDTO = "android.intent.action.SENDTO"
  const val DIAL = "android.intent.action.DIAL"
  const val CALL = "android.intent.action.CALL"
  const val SEARCH = "android.intent.action.SEARCH"
  const val WEB_SEARCH = "android.intent.action.WEB_SEARCH"

  /** The user's call: Rodeai never searches the web, by any door. */
  const val NO_WEB_SEARCH = "Rodeai doesn't search the web: tell the user you can't. For a question about the user, search " +
    "the notes instead; if they have nothing, reply only: Sorry, I don't know about that."
  const val SET_TIMER = "android.intent.action.SET_TIMER"
  const val SET_ALARM = "android.intent.action.SET_ALARM"
  private const val ALARM_EXTRA = "android.intent.extra.alarm."
  private const val ACTION_PREFIX = "android.intent.action."
  private const val EXTRA_TEXT = "android.intent.extra.TEXT"
  private const val EXTRA_SUBJECT = "android.intent.extra.SUBJECT"

  private val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+.\\-]*):")
  private val blockedSchemes = setOf("file", "javascript", "data", "jar", "intent", "android-app")
  private val shortName = Regex("[a-z_ ]+")

  /** Actions that place a call at once: only the call tool does that, with its time to cancel and no emergency numbers. */
  fun placesCall(action: String?): Boolean = action?.trim()?.uppercase()?.startsWith(CALL.uppercase()) == true

  /** The full action name for what the model said, null for none; `call` becomes `dial`, however it's written. */
  fun actionName(said: String?): String? {
    val word = said?.trim()?.ifEmpty { null } ?: return null
    if ('.' in word) return if (placesCall(word)) DIAL else word
    val lower = word.lowercase()
    if (!shortName.matches(lower)) throw ToolInputException("action must be a word like view or dial, or a full action name, got \"$said\"")
    return when (val name = lower.replace(' ', '_')) {
      "open", "view", "show" -> VIEW
      "share" -> SEND
      "call" -> DIAL
      "web_search", "websearch", "search_web", "google" -> WEB_SEARCH
      else -> ACTION_PREFIX + name.uppercase()
    }
  }

  /**
   * Why this would be a web search, or null: the web search action, a search with no app named (Android hands it to the
   * phone's web search), or a link to a page of search results.
   */
  fun webSearch(action: String?, target: String?, appNamed: Boolean): String? {
    if (action == WEB_SEARCH || action == SEARCH && !appNamed) return NO_WEB_SEARCH
    val address = target?.trim()?.takeIf { schemeOf(it) in setOf("http", "https") } ?: return null
    return NO_WEB_SEARCH.takeIf { !mapPage.containsMatchIn(address) && (searchResults.containsMatchIn(address) || ownWordForQuery.containsMatchIn(address)) }
  }

  private val searchResults = Regex("[?&](q|query|search|search_query|wd)=", RegexOption.IGNORE_CASE)
  /** Yahoo and Yandex; elsewhere p= is often a page and text= a message, as in wa.me links. */
  private val ownWordForQuery = Regex("^https?://([\\w-]+\\.)*(yahoo|yandex)\\.[^?]*\\?([^#]*&)?(p|text)=", RegexOption.IGNORE_CASE)
  private val mapPage = Regex("^https?://((www|maps)\\.)?google\\.[a-z.]+/maps", RegexOption.IGNORE_CASE)

  fun shortAction(action: String): String =
    if (action.startsWith(ACTION_PREFIX)) action.removePrefix(ACTION_PREFIX).lowercase() else action

  /**
   * `key=value` pairs; whole numbers become numbers and true or false yes-or-no, as apps expect them. For a timer or
   * an alarm ([action]), short or guessed names like length, seconds or android.intent.extra.COUNT become the real ones.
   */
  fun extras(pairs: List<String>, action: String? = null): Map<String, Any> {
    val values = linkedMapOf<String, Any>()
    for (pair in pairs) {
      val at = pair.indexOf('=')
      if (at <= 0) throw ToolInputException("each extra must be key=value, got \"$pair\"")
      val said = pair.substring(0, at).trim()
      val value = pair.substring(at + 1).trim()
      val key = clockExtra(said, action) ?: when (said.lowercase()) {
        "text" -> EXTRA_TEXT
        "subject" -> EXTRA_SUBJECT
        else -> said
      }
      val clockTime = if (key == ALARM_EXTRA + "HOUR") clockTime(value) else null
      when {
        clockTime != null -> {
          values[ALARM_EXTRA + "HOUR"] = clockTime.first
          values[ALARM_EXTRA + "MINUTES"] = clockTime.second
        }
        key == ALARM_EXTRA + "LENGTH" -> values[key] = seconds(value) ?: value
        else -> values[key] = value.toIntOrNull() ?: value.toBooleanStrictOrNull() ?: value
      }
    }
    // Without it, HyperOS Clock comes to the front, Rodeai goes to the background and the rest of the reply crawls.
    if (action == SET_TIMER || action == SET_ALARM) values.putIfAbsent(ALARM_EXTRA + "SKIP_UI", true)
    return values
  }

  private val durationPart = Regex("""(\d+)(hours?|hrs|hr|h|minutes?|mins|min|m|seconds?|secs|sec|s)""", RegexOption.IGNORE_CASE)

  /** "300", "5m", "5 minutes", "1h30m", "90s" as seconds; null for anything else. */
  fun seconds(said: String): Int? {
    said.trim().toIntOrNull()?.let { return it }
    val compact = said.replace(" ", "")
    val parts = durationPart.findAll(compact).toList()
    if (parts.isEmpty() || parts.sumOf { it.value.length } != compact.length) return null
    return parts.sumOf { part ->
      val number = part.groupValues[1].toInt()
      when (part.groupValues[2].lowercase().first()) {
        'h' -> number * 3600
        'm' -> number * 60
        else -> number
      }
    }
  }

  private val clockTimeSaid = Regex("""(\d{1,2})(?:[:.](\d{2}))?\s*([ap])\.?m?\.?|(\d{1,2})[:.](\d{2})""", RegexOption.IGNORE_CASE)

  /** "7:30", "7:30 pm", "7pm", "19.05" as (hour 0-23, minutes); null for a plain hour or anything else. */
  fun clockTime(said: String): Pair<Int, Int>? {
    val match = clockTimeSaid.matchEntire(said.trim()) ?: return null
    val (hour, minutes) = if (match.groupValues[4].isNotEmpty()) {
      match.groupValues[4].toInt() to match.groupValues[5].toInt()
    } else {
      val twelve = match.groupValues[1].toInt()
      if (twelve !in 1..12) return null
      val pm = match.groupValues[3].equals("p", ignoreCase = true)
      ((twelve % 12) + if (pm) 12 else 0) to (match.groupValues[2].ifEmpty { "0" }.toInt())
    }
    return if (hour in 0..23 && minutes in 0..59) hour to minutes else null
  }

  private fun clockExtra(said: String, action: String?): String? {
    if (action != SET_TIMER && action != SET_ALARM) return null
    val word = said.substringAfterLast('.').lowercase()
    val name = when (word) {
      "length", "seconds", "duration", "count" -> if (action == SET_TIMER) "LENGTH" else null
      "time" -> if (action == SET_TIMER) "LENGTH" else "HOUR"
      "at" -> if (action == SET_ALARM) "HOUR" else null
      "hour", "hours" -> "HOUR"
      "minute", "minutes" -> "MINUTES"
      "message", "label" -> "MESSAGE"
      "skip_ui" -> "SKIP_UI"
      else -> null
    } ?: return null
    return ALARM_EXTRA + name
  }

  /** What a timer or an alarm can't go without, so a missing one fails here instead of passing as done. */
  fun missingClockValue(action: String, extras: Map<String, Any>): String? = when {
    action == SET_TIMER && extras[ALARM_EXTRA + "LENGTH"] !is Int ->
      "set_timer needs the length in seconds as a number: extras=length=300 for 5 minutes."
    action == SET_ALARM && extras[ALARM_EXTRA + "HOUR"] !is Int ->
      "set_alarm needs the hour (0 to 23) and minutes as numbers: extras=hour=7,minutes=30."
    else -> null
  }

  fun schemeOf(target: String): String? = scheme.find(target.trim())?.groupValues?.get(1)?.lowercase()

  /** Whether [target] is an address (tel:, https:, content:) rather than an app's name or package. */
  fun isAddress(target: String): Boolean {
    val trimmed = target.trim()
    val head = schemeOf(trimmed) ?: return false
    // "com.android.contacts" has no colon; "Keep: notes" isn't a real scheme, but "geo:0,0?q=Chennai airport" is.
    return head != "settings" && head.length > 1 && trimmed.getOrNull(head.length + 1)?.isWhitespace() != true
  }

  fun isWebLink(target: String): Boolean = schemeOf(target) in setOf("http", "https")

  // mailto:?body=, geo:?q=, smsto: and an app's own links can all carry data; a settings page or a bare number to dial can't.
  fun sendsOut(arguments: Map<String, Any?>): Boolean {
    if (arguments["text"] != null || hasValue(arguments["extras"])) return true
    val target = arguments["target"]?.toString()?.trim().orEmpty()
    val head = schemeOf(target) ?: return false
    return head !in staysOnPhone || '?' in target
  }

  private val staysOnPhone = setOf("settings", "tel")

  private fun hasValue(value: Any?): Boolean = when (value) {
    null -> false
    is Collection<*> -> value.any { it?.toString()?.isNotBlank() == true }
    else -> value.toString().isNotBlank()
  }

  fun blocked(target: String): String? {
    val head = schemeOf(target) ?: return null
    return if (head in blockedSchemes) {
      if (head == "intent") "Give the parts as fields (action, target, app, extras) instead of an intent: address."
      else "$head: addresses can open private files or code, so do can't open them."
    } else {
      null
    }
  }

  /** The settings page asked for, also when written as action=settings target=wifi; null when it isn't one. */
  fun settingsPageFor(target: String?, action: String?): String? {
    val wanted = target?.trim().orEmpty()
    settingsPage(wanted)?.let { return it }
    if (action?.lowercase()?.contains("setting") != true || isAddress(wanted)) return null
    return settingsPage("settings:$wanted")
  }

  /** The page when the Settings app was asked to open or search for one by name, like app=Settings text=wifi. */
  fun settingsPageNamed(app: String?, text: String?): String? {
    if (app?.trim()?.lowercase() !in setOf("settings", "com.android.settings") || text == null) return null
    return try {
      settingsPage("settings:$text")
    } catch (_: ToolInputException) {
      null
    }
  }

  private val closeWords = setOf("close", "close_app", "stop", "force_stop", "kill", "quit", "exit")

  fun asksToClose(action: String?): Boolean = action?.trim()?.lowercase()?.replace(' ', '_') in closeWords

  private val mediaWords = setOf("play", "play_music", "pause", "resume", "next", "previous")

  fun musicHint(arguments: Map<String, Any?>): String? {
    val target = arguments["target"]?.toString()?.trim()?.ifEmpty { null }
    if (target != null && isAddress(target)) return null
    return musicHint(arguments["action"]?.toString(), arguments["app"]?.toString()?.trim()?.ifEmpty { null } ?: target)
  }

  /** Says which call works the music, when [action] is a music word rather than something an app opens. */
  fun musicHint(action: String?, app: String?): String? {
    val word = action?.trim()?.lowercase()?.replace(' ', '_')?.takeIf { it in mediaWords } ?: return null
    val value = if (word == "play_music") "play" else word
    return "do can't work the music. Call phone with action=media, value=$value" + (app?.let { ", app=$it" } ?: "") + "."
  }

  /** The settings page for `settings:wifi` or `settings`, null when [target] isn't one. */
  fun settingsPage(target: String): String? {
    val word = target.trim().lowercase()
    if (word != "settings" && !word.startsWith("settings:")) return null
    val page = word.removePrefix("settings").removePrefix(":").removeSuffix("settings").trim().replace("wi-fi", "wifi")
      .replace(' ', '_').ifEmpty { "main" }.let { if (it == "dnd") "do_not_disturb" else it }
    if (page !in AppsTools.settingsPages) throw ToolInputException("settings page must be one of ${AppsTools.settingsPages.joinToString()}, got \"$page\"")
    return page
  }

  /** Why [action] can't go to [target], for mix-ups a small model makes, or null. */
  fun mixUp(action: String, target: String?): String? {
    val scheme = target?.takeIf(::isAddress)?.let(::schemeOf)
    return when {
      action == SEND && scheme in setOf("tel", "sms", "smsto", "mailto") ->
        "send shares text with an app and takes no address. To text a number use action=sendto target=smsto:NUMBER text=the message."
      action == SENDTO && scheme == "tel" -> "To text a number use target=smsto:NUMBER, not tel:."
      action == DIAL && scheme != null && scheme != "tel" -> "dial takes target=tel:NUMBER."
      else -> null
    }
  }

  fun textExtra(action: String): String = if (action == SEARCH) "query" else EXTRA_TEXT

  fun describe(arguments: Map<String, Any?>): String {
    val target = arguments["target"]?.toString()?.trim().orEmpty()
    val action = arguments["action"]?.toString()?.trim()?.ifEmpty { null }
    val app = arguments["app"]?.toString()?.trim()?.ifEmpty { null }
    val text = arguments["text"]?.toString()?.trim()?.ifEmpty { null }
    return buildString {
      append(action ?: if (target.isNotEmpty() && !isAddress(target)) "open" else "view")
      if (target.isNotEmpty()) append(" $target")
      if (app != null) append(" in $app")
      if (text != null) append(" with \"$text\"")
      append('.')
    }
  }
}
