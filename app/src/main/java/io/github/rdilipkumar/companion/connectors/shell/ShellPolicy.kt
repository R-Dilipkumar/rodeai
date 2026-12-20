package io.github.rdilipkumar.companion.connectors.shell

import io.github.rdilipkumar.companion.agent.tools.ToolInputException

enum class ShellRisk { READ, CHANGE, DANGER, BLOCKED }

data class ShellVerdict(val risk: ShellRisk, val reason: String, val alwaysAsk: Boolean = false) {
  val warning: String get() = if (alwaysAsk) "Risky: $reason." else "${reason.replaceFirstChar(Char::uppercase)}."
}

interface PackageFacts {
  fun keepsPhoneWorking(packageName: String): Boolean

  fun isPreinstalled(packageName: String): Boolean

  fun isInstalled(packageName: String): Boolean = true
}

object ShellPolicy {
  private const val OPERATORS = "|;&<>`"
  /** Names this short, like su and dd, sit inside ordinary words. */
  private const val SHORT_NAME = 5

  private val multicall = setOf("toybox", "busybox")

  private val readPrograms = setOf(
    "dumpsys", "getprop", "ls", "cat", "head", "tail", "stat", "df", "du", "uptime", "id", "whoami", "ps", "uname",
    "getenforce", "wc", "grep", "echo", "date", "which", "pidof",
  )

  private val blockedPrograms = mapOf(
    "locksettings" to "it changes the lock screen",
    "su" to "it asks for root",
    "dd" to "it writes raw disk data",
    "kill" to "it can stop Shizuku itself",
    "killall" to "it can stop Shizuku itself",
    "pkill" to "it can stop Shizuku itself",
    "start" to "it starts or stops Android's own system services",
    "stop" to "it starts or stops Android's own system services",
    "sm" to "it can format the phone's storage",
    "vdc" to "it manages the phone's storage encryption",
  )

  /** Programs that run others, or reach the internet: what they'll do can't be read off the command. */
  private val wrappers = setOf("sh", "bash", "env", "nohup", "timeout", "time", "nice", "xargs", "exec", "run-as", "app_process", "chroot", "nsenter",
    "eval", "source", ".", "trap", "alias", "command", "builtin", "mksh", "nc", "netcat", "telnet", "ping", "ping6", "curl", "wget")

  private val cutsOffShizuku = setOf("adb_enabled", "adb_wifi_enabled", "development_settings_enabled")
  private val safetyChecks = setOf("package_verifier_enable", "verifier_verify_adb_installs", "package_verifier_user_consent")
  private val accessSettings = setOf("enabled_accessibility_services", "accessibility_enabled", "enabled_notification_listeners", "install_non_market_apps")

  private val blockedServices = mapOf(
    "lock_settings" to "it changes the lock screen",
    "device_policy" to "it changes device management rules",
  )
  private val dangerServices = setOf("overlay", "role", "user", "accessibility", "account", "permissionmgr", "webviewupdate", "sensor_privacy", "deviceidle")

  private val pmReads = setOf("path", "dump", "resolve-activity", "query-activities", "query-services", "query-receivers")
  private val pmRemoves = setOf("uninstall", "disable", "disable-user", "disable-until-used", "clear", "suspend", "hide", "uninstall-system-updates")

  private val callActions = setOf("android.intent.action.call", "android.intent.action.call_privileged", "android.intent.action.call_emergency")
  private val resetActions = setOf(
    "android.intent.action.master_clear", "android.intent.action.factory_reset", "android.intent.action.reboot",
    "android.intent.action.action_shutdown", "com.android.internal.intent.action.request_shutdown",
  )

  private val inputCommands = setOf("text", "keyevent", "key", "tap", "swipe", "draganddrop", "press", "roll", "motionevent", "keycombination")
  private val harmlessKeys = setOf(
    "VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE", "MUTE", "MEDIA_PLAY_PAUSE", "MEDIA_PLAY", "MEDIA_PAUSE", "MEDIA_NEXT",
    "MEDIA_PREVIOUS", "MEDIA_STOP", "MEDIA_FAST_FORWARD", "MEDIA_REWIND", "HOME", "BACK", "APP_SWITCH", "WAKEUP",
    "BRIGHTNESS_UP", "BRIGHTNESS_DOWN", "NOTIFICATION",
    "24", "25", "164", "91", "85", "126", "127", "87", "88", "86", "90", "89", "3", "4", "187", "224", "221", "220", "83",
  )

  /** dumpsys words that change a service's state instead of printing it, like dumpsys battery set level 5. */
  val dumpsysChangeWords = setOf("set", "unplug", "reset", "enable", "disable", "force-idle", "unforce", "step", "put", "clear")

  private const val CUTS_OFF_INTERNET = "it can take the phone, and devices on its hotspot, offline"
  private val networkSettings = setOf("airplane_mode_on", "mobile_data", "wifi_on")

  private const val CUTS_OFF_WIRELESS = "it can cut off Shizuku when it was started over wireless debugging, and the companion can't switch it back"

  private val wholeFolders = setOf("", "/sdcard", "/storage", "/storage/emulated", "/storage/emulated/0", "/storage/self/primary", "/data", "/system", "/mnt", "/vendor")

  private val readWord = Regex("(get|list|status|query|dump|print|is|has|show)([-_].*)?")
  private val packageName = Regex("[A-Za-z][\\w]*(\\.[A-Za-z][\\w]*)+")

  fun split(command: String): List<String> {
    val words = mutableListOf<String>()
    val word = StringBuilder()
    var quote: Char? = null
    var inWord = false
    for (c in command.trim()) {
      val open = quote
      when {
        open != null -> if (c == open) quote = null else word.append(c)
        c == '"' || c == '\'' -> {
          quote = c
          inWord = true
        }
        c.isWhitespace() -> if (inWord) {
          words += word.toString()
          word.clear()
          inWord = false
        }
        c in OPERATORS -> throw ToolInputException(
          "pipes, ;, &&, > and < don't work in a saved one-line command. Save it as a step with the shell tool instead.",
        )
        c == '$' -> throw ToolInputException("\$ variables don't work here: write the value itself.")
        else -> {
          word.append(c)
          inWord = true
        }
      }
    }
    if (quote != null) throw ToolInputException("a quote in the command is never closed")
    if (inWord) words += word.toString()
    return command(words)
  }

  private fun command(words: List<String>): List<String> {
    var rest = words
    if (rest.firstOrNull().equals("adb", ignoreCase = true)) rest = rest.drop(1)
    if (rest.firstOrNull().equals("shell", ignoreCase = true)) rest = rest.drop(1)
    if (rest.size > 1 && rest.first().lowercase() in multicall) rest = rest.drop(1)
    if (rest.isEmpty()) throw ToolInputException("command is empty")
    return rest
  }

  private val quickSwitches = listOf(
    "cmd notification set_dnd", "cmd uimode night", "cmd audio set-ringer-mode", "svc wifi enable", "svc bluetooth enable", "svc bluetooth disable",
  ).map { it.split(' ') }

  /** True for the everyday switches that can't send, delete or cut the phone off, so they may work while it's locked. */
  fun isQuickSwitch(command: String): Boolean {
    val words = try {
      split(command).map { it.lowercase() }
    } catch (_: ToolInputException) {
      return false
    }
    return quickSwitches.any { words.take(it.size) == it }
  }

  private val closesApps = setOf("force-stop", "kill")

  /** Android's `am force-stop` exits 0 for unknown packages and for app names like Clock; return the missing name so callers can fail loudly. */
  fun missingStopPackage(words: List<String>, packages: PackageFacts): String? {
    val program = words.firstOrNull()?.substringAfterLast('/')?.lowercase() ?: return null
    val subAt = when {
      program == "am" -> 1
      program == "cmd" && words.getOrNull(1)?.equals("activity", ignoreCase = true) == true -> 2
      else -> return null
    }
    if (words.getOrNull(subAt)?.lowercase() != "force-stop") return null
    val pkg = words.drop(subAt + 1).firstOrNull { !it.startsWith("-") } ?: return null
    return if (packageName.matches(pkg) && packages.isInstalled(pkg)) null else pkg
  }

  /** True when [command] hands data to another app (am start, a broadcast, a content write), which can carry it off the phone. */
  fun sendsOut(command: String): Boolean = try {
    if (ShellScript.isScript(command)) ShellScript.sendsOut(command) else sendsOut(split(command))
  } catch (_: ToolInputException) {
    false  // it won't run either
  }

  fun sendsOut(words: List<String>): Boolean {
    val program = words.first().substringAfterLast('/').lowercase()
    val sub = words.getOrNull(1)?.lowercase()
    val activity = if (program == "am") sub else if (program == "cmd" && sub == "activity") words.getOrNull(2)?.lowercase().orEmpty() else null
    return (activity != null && activity !in closesApps) || (program == "content" && sub != "query") ||
      program in wrappers
  }

  /** A name no command may change, when one of [words] holds it; for scripts that put a command together as they run. */
  fun protectedName(words: List<String>): String? {
    val lower = words.map { it.lowercase() }
    return (cutsOffShizuku + safetyChecks + blockedPrograms.keys.filter { it.length > SHORT_NAME } + blockedServices.keys).firstOrNull { name -> lower.any { name in it } }
  }

  fun judge(words: List<String>, packages: PackageFacts): ShellVerdict {
    val program = words.first().substringAfterLast('/').lowercase()
    val args = words.drop(1)
    val sub = args.firstOrNull()?.lowercase().orEmpty()
    return when {
      program == "dumpsys" && args.any { it.lowercase() in dumpsysChangeWords } -> change()
      program in readPrograms -> read()
      program in blockedPrograms -> blocked(blockedPrograms.getValue(program))
      program.startsWith("mkfs") -> blocked("it formats storage")
      program in wrappers -> alwaysAsk("it runs another command, which can't be checked first")
      program == "logcat" -> if ("-d" in args) read() else throw ToolInputException("logcat never ends without -d: add -d, and find to keep only some lines")
      program == "top" -> if ("-n" in args) read() else throw ToolInputException("top never ends without -n: add -n 1")
      program == "settings" -> settings(args)
      program == "cmd" -> cmd(args, packages)
      program == "pm" -> pm(sub, args, packages)
      program == "appops" -> if (isRead(sub)) read() else danger("it changes what an app is allowed to do")
      program == "am" -> am(sub, args, packages)
      program == "svc" -> svc(sub, args)
      program == "input" -> input(args)
      program == "wm" -> if (args.size <= 1) read() else danger("it changes the screen size or density, which can make the phone hard to use")
      program == "content" -> if (sub == "query") read() else alwaysAsk("it changes data inside another app or Android's settings")
      program in setOf("media", "screencap", "touch", "mkdir") -> change()
      program == "monkey" -> if ("-p" in args && args.lastOrNull() == "1") change() else danger("monkey sends random taps and keys")
      program in setOf("rm", "rmdir") -> removal(args)
      program in setOf("cp", "mv", "chmod", "ln", "truncate") -> danger("it can overwrite or change files")
      program == "reboot" -> danger("it restarts the phone, and Shizuku must be started again after that")
      program == "setprop" -> alwaysAsk("it changes a system property")
      program == "screenrecord" -> danger("it records the screen")
      else -> alwaysAsk("it isn't a command the companion knows")
    }
  }

  private fun settings(args: List<String>): ShellVerdict {
    val words = withoutFlags(args)
    val at = words.indexOfFirst { it.lowercase() in setOf("get", "list", "put", "delete", "reset") }
    if (at < 0) return alwaysAsk("it isn't a settings command the companion knows")
    val lower = words.map { it.lowercase() }
    if (lower[at] != "get" && lower[at] != "list") {
      if (lower.any { it in cutsOffShizuku }) return blocked("it turns off adb or USB debugging, which stops Shizuku and cuts the companion off")
      if (lower.any { it.startsWith("lockscreen") || it.startsWith("lock_screen") }) return blocked("it changes the lock screen")
      if (lower.any { it in safetyChecks }) return blocked("it turns off the checks that keep harmful apps off the phone")
    }
    return when (lower[at]) {
      "get", "list" -> read()
      "put" -> {
        val key = lower.getOrNull(at + 2) ?: return change()
        when {
          key in accessSettings -> danger("it changes which apps can read and control the screen")
          key in networkSettings || key.startsWith("mobile_data") -> danger(CUTS_OFF_INTERNET)
          else -> change()
        }
      }
      else -> danger("it deletes or resets settings")
    }
  }

  private fun cmd(args: List<String>, packages: PackageFacts): ShellVerdict {
    val service = args.firstOrNull()?.lowercase() ?: return read()
    val rest = args.drop(1)
    val sub = rest.firstOrNull()?.lowercase().orEmpty()
    return when (service) {
      in blockedServices -> blocked(blockedServices.getValue(service))
      "settings" -> settings(rest)
      "package" -> pm(sub, rest, packages)
      "activity" -> am(sub, rest, packages)
      "appops" -> if (isRead(sub)) read() else danger("it changes what an app is allowed to do")
      // The input and wm programs are these services under another name.
      "input" -> input(rest)
      "window" -> if (rest.size <= 1) read() else danger("it changes the screen size or density, which can make the phone hard to use")
      "wifi" -> if (rest.any { it.lowercase() == "disabled" }) danger(CUTS_OFF_WIRELESS) else if (isRead(sub)) read() else change()
      "connectivity" -> when {
        sub == "airplane-mode" && rest.any { it.lowercase() == "enable" } -> danger(CUTS_OFF_WIRELESS)
        sub in setOf("tether", "stop-tethering") -> danger(CUTS_OFF_INTERNET)
        isRead(sub) -> read()
        else -> change()
      }
      "phone" -> if (isRead(sub)) read() else danger(CUTS_OFF_INTERNET)
      "power" -> when {
        rest.any { it.lowercase() in setOf("reboot", "shutdown") } -> danger("it restarts or shuts down the phone, and Shizuku must be started again after that")
        isRead(sub) -> read()
        else -> change()
      }
      in dangerServices -> if (isRead(sub)) read() else danger("it changes $service settings for apps or users")
      else -> if (isRead(sub)) read() else change()
    }
  }

  private fun pm(sub: String, args: List<String>, packages: PackageFacts): ShellVerdict {
    if (isRead(sub) || sub in pmReads) return read()
    val named = args.drop(1).filter { packageName.matches(it) }
    if (sub in pmRemoves) {
      if (named.any(packages::keepsPhoneWorking)) return blocked("the phone or this app needs that app")
      if (sub != "clear" && named.any(packages::isPreinstalled)) {
        return danger("that app came with the phone, and removing or disabling it can stop the phone from starting")
      }
    }
    return when (sub) {
      "uninstall" -> alwaysAsk("it uninstalls an app")
      "clear" -> alwaysAsk("it deletes that app's data for good")
      else -> danger("it changes installed apps or their permissions")
    }
  }

  private fun am(sub: String, args: List<String>, packages: PackageFacts): ShellVerdict {
    val lower = args.map { it.lowercase() }
    return when (sub) {
      "start", "start-activity", "startservice", "start-service", "start-foreground-service", "startforegroundservice" ->
        if (lower.any { it in callActions }) danger("it places a phone call") else change()
      "broadcast" -> if (lower.any { it in resetActions }) blocked("it resets, restarts or shuts down the phone") else change()
      "force-stop", "kill" ->
        if (args.drop(1).any { packageName.matches(it) && packages.keepsPhoneWorking(it) }) blocked("the phone or this app needs that app running") else change()
      "kill-all" -> danger("it stops every app in the background")
      else -> if (isRead(sub) || sub == "stack" || sub == "task") read() else danger("it changes how Android runs apps")
    }
  }

  private fun svc(sub: String, args: List<String>): ShellVerdict = when {
    sub == "power" && args.getOrNull(1)?.lowercase() in setOf("reboot", "shutdown") ->
      danger("it restarts or shuts down the phone, and Shizuku must be started again after that")
    sub == "usb" -> danger("it changes the USB connection, which can cut off Shizuku when it was started over USB")
    sub == "wifi" && args.getOrNull(1)?.lowercase() == "disable" -> danger(CUTS_OFF_WIRELESS)
    sub == "data" && args.getOrNull(1)?.lowercase() == "disable" -> danger(CUTS_OFF_INTERNET)
    else -> change()
  }

  private fun input(args: List<String>): ShellVerdict {
    val at = args.indexOfFirst { it.lowercase() in inputCommands }
    if (at < 0) return danger("it isn't an input command the companion knows")
    val keys = args.drop(at + 1).filterNot { it.startsWith("-") }.map { it.uppercase().removePrefix("KEYCODE_") }
    val onlyHarmlessKeys = args[at].lowercase() in setOf("keyevent", "key") && keys.isNotEmpty() && keys.all { it in harmlessKeys }
    return if (onlyHarmlessKeys) change() else danger("a raw tap, swipe, key or typed text can't be checked for buttons like Send or Pay")
  }

  private fun removal(args: List<String>): ShellVerdict {
    val targets = args.filterNot { it.startsWith("-") }.map { normalizedPath(it).lowercase() }
    return if (targets.any { it in wholeFolders }) blocked("it would delete everything in that folder") else alwaysAsk("it deletes files for good")
  }

  private fun withoutFlags(args: List<String>): List<String> = buildList {
    var skipValue = false
    for (arg in args) {
      when {
        skipValue -> skipValue = false
        arg == "--user" -> skipValue = true
        arg.startsWith("-") -> Unit
        else -> add(arg)
      }
    }
  }

  private fun normalizedPath(path: String): String {
    val parts = ArrayDeque<String>()
    for (part in path.split('/')) {
      when (part) {
        "", "." -> Unit
        ".." -> parts.removeLastOrNull()
        else -> parts.addLast(part)
      }
    }
    return parts.joinToString("/").let { if (it.isEmpty()) "" else "/$it" }
  }

  private fun isRead(sub: String): Boolean = sub.isEmpty() || sub == "-h" || sub == "help" || readWord.matches(sub)

  private fun read() = ShellVerdict(ShellRisk.READ, "it only reads")

  private fun change() = ShellVerdict(ShellRisk.CHANGE, "it changes something you can change back")

  private fun danger(reason: String) = ShellVerdict(ShellRisk.DANGER, reason)

  private fun alwaysAsk(reason: String) = ShellVerdict(ShellRisk.DANGER, reason, alwaysAsk = true)

  private fun blocked(reason: String) = ShellVerdict(ShellRisk.BLOCKED, reason)
}
