package io.github.rdilipkumar.companion.connectors.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.Settings
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.connectors.data.AndroidData
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MIN_WORD = 3
private const val MAX_FOUND = 8
private const val MIN_NAME_WORD = 4
private const val MAX_SUBFOLDERS = 40
private const val MAX_FOLDERS = 5
private const val MAX_AUTHORITIES = 6
// Not a public constant, but HyperOS and stock Android both open their Do Not Disturb page with it.
private const val DO_NOT_DISTURB_SETTINGS = "android.settings.ZEN_MODE_SETTINGS"

class AppsConnector(
  private val context: Context,
  private val opener: ScreenOpener,
  /** The tools already saved for an app (by its name or package). */
  private val savedFor: (label: String, packageName: String) -> List<String> = { _, _ -> emptyList() },
  private val hasAllFiles: () -> Boolean = { false },
  /** The name of the folder the notes tool searches, like an Obsidian vault's. */
  private val notesFolder: () -> String? = { null },
) : Connector {
  override val id = "apps"
  override val title = "Apps"
  override val description =
    "Finds apps, looks inside them to see what they accept from other apps, and opens apps, links, settings pages and " +
      "what an app accepts. Needs no special permission. A web search sends what you search for to Google through your browser."
  override val onByDefault = true

  private val manifest = AppManifest(context)

  override val tools = listOf(
    Tool(AppsTools.findApp) { findApp(it.text("words")) },
    Tool(AppsTools.lookInside) { lookInside(it.text("app")) },
    Tool(AppsTools.doIt) { doIt(it) },
  )

  private class Found(val app: InstalledApp, val hasIcon: Boolean, val authorities: List<String>, val score: Int)

  private suspend fun findApp(said: String): String = withContext(Dispatchers.IO) {
    val words = said.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= MIN_WORD }
    if (words.isEmpty()) throw ToolInputException("words must have a word of at least $MIN_WORD letters, got \"$said\"")
    val pm = context.packageManager
    val authoritiesByApp = providerAuthorities()
    val data = AndroidData.forWords(words)
    val dataOwners = data.associateBy { kind -> pm.resolveContentProvider(kind.authority, 0)?.packageName }
    val found = allApps().mapNotNull { app ->
      val label = app.label.lowercase()
      val authorities = authoritiesByApp[app.packageName].orEmpty()
      val score = (if (label == said.trim().lowercase()) 5 else 0) +
        words.count { it in label } * 3 + words.count { it in app.packageName.lowercase() } +
        words.count { word -> authorities.any { word in it.lowercase() } } + (if (app.packageName in dataOwners) 4 else 0)
      if (score == 0) null else Found(app, pm.getLaunchIntentForPackage(app.packageName) != null, authorities, score)
    }.sortedWith(compareByDescending<Found> { it.score }.thenByDescending { it.hasIcon }).take(MAX_FOUND)
    if (found.isEmpty()) return@withContext "No installed app matches \"$said\". Try other words, like what the app does."
    buildString {
      append("Apps that match \"$said\":")
      found.forEach { f ->
        append("\n- ${f.app.label} (${f.app.packageName}), ${if (f.hasIcon) "has an icon" else "no icon"}")
        dataOwners[f.app.packageName]?.let { kind -> append(", holds ${kind.label}: ${kind.howToRead}") }
      }
      append("\nSee what one accepts with look_inside.")
    }
  }

  private suspend fun lookInside(said: String): String = withContext(Dispatchers.IO) {
    val app = findApp(said, allApps())
    val pkg = app.packageName
    val parts = manifest.read(pkg) ?: manifest.probe(pkg)
    val hasIcon = context.packageManager.getLaunchIntentForPackage(pkg) != null
    val doors = AppDoors.summarize(parts.doors)
    val data = parts.authorities.mapNotNull(AndroidData::forAuthority).distinct()
    val otherData = parts.authorities.filter { AndroidData.forAuthority(it) == null }
      .filter { !it.endsWith(".fileprovider") && !it.contains("androidx-startup") && !it.endsWith(".provider.bugreport") }
    val folders = folders(app)
    val saved = savedFor(app.label, pkg)
    buildString {
      append("${app.label} ($pkg), ${if (hasIcon) "opens with do target=$pkg" else "no icon, so it can't be opened"}.")
      if (doors.isEmpty()) {
        append("\nIt takes no actions from other apps.")
      } else {
        append("\nActions it takes (use with do):\n").append(doors.joinToString("\n"))
        AppDoors.example(pkg, parts.doors)?.let { append("\nLike: $it") }
      }
      if (parts.services.isNotEmpty()) append("\nServices other apps can start: ${parts.services.take(MAX_AUTHORITIES).joinToString()}.")
      data.forEach { kind -> append("\nIt holds ${kind.label}: ${kind.howToRead}") }
      if (otherData.isNotEmpty()) {
        append("\nData it shares (its layout isn't published, so try read_data what=content://NAME): ")
          .append(otherData.take(MAX_AUTHORITIES).joinToString())
      }
      notesFolder()?.takeIf { folder -> app.label.lowercase().split(Regex("[^a-z0-9]+")).any { it.length >= MIN_NAME_WORD && it in folder.lowercase() } }?.let { folder ->
        append("\nYour notes folder ($folder) is this app's: search it with notes, read or write it with files.")
      }
      when {
        folders.isNotEmpty() -> append("\nIts folders on the phone (use with files): ").append(folders.joinToString())
        !hasAllFiles() -> append("\nIts folders can't be looked for without All files access.")
      }
      if (hasIcon) append("\nThe screen tool can work it like a person would.")
      append("\n").append(if (saved.isEmpty()) "No tool is saved for it yet." else "Tools saved for it: ${saved.joinToString()}.")
    }
  }

  private suspend fun doIt(arguments: ToolArguments): String {
    val target = arguments.textOrNull("target")
    val text = arguments.textOrNull("text")
    val said = arguments.textOrNull("action")
    val type = arguments.textOrNull("type")
    if (target == null && text == null && said == null && arguments.textOrNull("app") == null) {
      throw ToolInputException("Say what to open in target, or text to share or search for.")
    }
    target?.let(Doors::blocked)?.let { throw ToolInputException(it) }
    Doors.settingsPageFor(target, said)?.let { return openSettings(it) }
    Doors.settingsPageNamed(arguments.textOrNull("app") ?: target, text)?.let { return openSettings(it) }
    Doors.musicHint(mapOf("action" to said, "app" to arguments.textOrNull("app"), "target" to target))?.let { throw ToolInputException(it) }
    if (Doors.asksToClose(said)) {
      val name = arguments.textOrNull("app") ?: target ?: throw ToolInputException("Say which app to close in app.")
      refuseToClose(findApp(name, allApps()))
    }
    val action = Doors.actionName(said)
    val extras = Doors.extras(arguments.textListOrEmpty("extras"), action)
    action?.let { Doors.missingClockValue(it, extras) }?.let { throw ToolInputException(it) }
    if (action == Doors.WEB_SEARCH) return webSearch(text ?: target ?: throw ToolInputException("Say what to search for in text."))
    val isClockIntent = action == Doors.SET_TIMER || action == Doors.SET_ALARM
    val targetApp = target?.takeIf { !Doors.isAddress(it) && !(isClockIntent && it.lowercase() in clockPlaceholders) }?.let { findApp(it, allApps()) }
    val app = arguments.textOrNull("app")?.takeIf { !(isClockIntent && it.lowercase() in clockPlaceholders) }?.let { findApp(it, allApps()) } ?: targetApp
    if (app?.packageName == context.packageName) throw ToolInputException("do can't point back into this app.")
    val plainOpen = (action == null || action == Doors.VIEW) && text == null && extras.isEmpty() && type == null
    if (plainOpen && targetApp != null) return openApp(targetApp)
    if (plainOpen && app != null && target == null) return openApp(app)
    val chosen = action ?: if (text != null) Doors.SEND else Doors.VIEW
    val address = target?.takeIf(Doors::isAddress)
    Doors.mixUp(chosen, address)?.let { throw ToolInputException(it) }
    val intent = Intent(chosen)
    if (address != null && Uri.parse(address).authority?.startsWith(context.packageName) == true) {
      throw ToolInputException("do can't open this app's own data.")
    }
    when {
      address != null && type != null -> intent.setDataAndType(Uri.parse(address), type)
      address != null -> intent.data = Uri.parse(address)
      type != null -> intent.type = type
      chosen == Doors.SEND -> intent.type = "text/plain"
    }
    text?.let { intent.putExtra(Doors.textExtra(chosen), it) }
    extras.forEach { (key, value) ->
      when (value) {
        is Int -> intent.putExtra(key, value)
        is Boolean -> intent.putExtra(key, value)
        else -> intent.putExtra(key, value.toString())
      }
    }
    app?.let { intent.setPackage(it.packageName) }
    // HyperOS Clock ignores a timer or alarm sent to its open screen; a fresh task makes it read the values.
    if (chosen == Doors.SET_TIMER || chosen == Doors.SET_ALARM) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
    val where = app?.label ?: "an app"
    val instead = app?.let { " To open ${it.label} itself, use do target=${it.packageName}; look_inside lists the actions it takes." } ?: ""
    opener.start(intent, "No app on this phone takes ${Doors.shortAction(chosen)}${address?.let { " $it" } ?: ""}${app?.let { " in ${it.label}" } ?: ""}.$instead", expectScreen = true)
    return "Sent ${Doors.shortAction(chosen)}${address?.let { " $it" } ?: ""} to $where." +
      if (said?.trim()?.lowercase() == "call") " The dialer is open with the number; the user presses call." else ""
  }

  private fun providerAuthorities(): Map<String, List<String>> = try {
    context.packageManager.queryContentProviders(null as String?, 0, 0).orEmpty()
      .filter { it.exported }
      .groupBy({ it.packageName }, { it.authority.orEmpty() })
      .mapValues { (_, list) -> list.flatMap { it.split(';') }.filter { it.isNotBlank() } }
  } catch (e: RuntimeException) {
    // Too many providers for one answer on some phones: find_app still matches names and packages.
    emptyMap()
  }

  /**
   * Folders in shared storage that belong to the app: named like it, or holding its own hidden folder (an Obsidian
   * vault holds `.obsidian`). Paths are relative to the top of shared storage.
   */
  private fun folders(app: InstalledApp): List<String> {
    if (!hasAllFiles()) return emptyList()
    val top = android.os.Environment.getExternalStorageDirectory()
    val words = (app.label.lowercase().split(Regex("[^a-z0-9]+")) + app.packageName.substringAfterLast('.').lowercase())
      .filter { it.length >= MIN_NAME_WORD }.distinct()
    if (words.isEmpty()) return emptyList()
    val candidates = buildList {
      top.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") && it.name != "Android" }.forEach { folder ->
        add(folder)
        folder.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.take(MAX_SUBFOLDERS).forEach(::add)
      }
      java.io.File(top, "Android/media/${app.packageName}").takeIf { it.isDirectory }?.let(::add)
    }
    return candidates.filter { folder ->
      val name = folder.name.lowercase()
      words.any { it in name } || words.any { java.io.File(folder, ".$it").isDirectory }
    }.map { it.relativeTo(top).invariantSeparatorsPath }.distinct().take(MAX_FOLDERS)
  }

  private val settingsActions = mapOf(
    "main" to Settings.ACTION_SETTINGS,
    "wifi" to Settings.ACTION_WIFI_SETTINGS,
    "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
    "mobile_network" to Settings.ACTION_DATA_ROAMING_SETTINGS,
    "airplane_mode" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
    "display" to Settings.ACTION_DISPLAY_SETTINGS,
    "sound" to Settings.ACTION_SOUND_SETTINGS,
    "do_not_disturb" to DO_NOT_DISTURB_SETTINGS,
    "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
    "apps" to Settings.ACTION_APPLICATION_SETTINGS,
    "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
    "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
    "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
    "date_time" to Settings.ACTION_DATE_SETTINGS,
    "language" to Settings.ACTION_LOCALE_SETTINGS,
    "security" to Settings.ACTION_SECURITY_SETTINGS,
    "developer_options" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
    "nfc" to Settings.ACTION_NFC_SETTINGS,
  )

  init {
    check(settingsActions.keys == AppsTools.settingsPages.toSet()) { "Settings pages and their actions don't match" }
  }

  private suspend fun openApp(app: InstalledApp): String {
    val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
      ?: throw ToolFailure("${app.label} has no screen to open. look_inside shows what it accepts.")
    opener.start(launch, "${app.label} could not be opened.", expectScreen = true)
    return "Opened ${app.label}."
  }

  private suspend fun webSearch(query: String): String {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(SEARCH_URL + URLEncoder.encode(query, "UTF-8")))
    opener.start(intent, "No browser on this phone can open web pages.", expectScreen = true)
    return "Searched the web for \"$query\"."
  }

  private fun refuseToClose(app: InstalledApp): Nothing {
    if (app.packageName == context.packageName) throw ToolInputException("do can't close this app.")
    ShizukuShell.state(context).tellUser?.let { throw ToolFailure(it) }
    throw ToolInputException("do can't close apps. Use shell with command \"am force-stop ${app.packageName}\".")
  }

  private suspend fun openSettings(page: String): String {
    val words = page.replace('_', ' ')
    opener.start(Intent(settingsActions.getValue(page)), "This phone has no $words settings page.", expectScreen = true)
    return "Opened the $words settings."
  }

  /** An app by its package, else by its name: apps with an icon first, then hidden ones. */
  private fun findApp(spokenName: String, apps: List<InstalledApp>): InstalledApp {
    apps.firstOrNull { it.packageName == spokenName.trim() }?.let { return it }
    val match = AppNameMatcher.match(spokenName, launcherApps()).takeIf { it != AppMatch.None } ?: AppNameMatcher.match(spokenName, apps)
    return when (match) {
      is AppMatch.Found -> match.app
      is AppMatch.Several ->
        throw ToolFailure("Several apps match \"$spokenName\": ${match.apps.joinToString { "${it.label} (${it.packageName})" }}. Use the package name.")
      AppMatch.None -> throw ToolFailure("No app called \"$spokenName\" is installed. find_app looks by what it does.")
    }
  }

  @Suppress("DEPRECATION")
  private fun launcherApps(): List<InstalledApp> {
    val pm = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0).map { InstalledApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
  }

  private fun allApps(): List<InstalledApp> {
    val pm = context.packageManager
    return pm.getInstalledApplications(0).map { info: ApplicationInfo -> InstalledApp(info.loadLabel(pm).toString(), info.packageName) }
  }

  private companion object {
    const val SEARCH_URL = "https://www.google.com/search?q="
    val clockPlaceholders = setOf("timer", "timers", "alarm", "alarms", "clock app", "timer app", "alarm app", "system", "default", "android")
  }
}
