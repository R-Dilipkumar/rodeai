package io.github.rdilipkumar.companion.record

import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

/** The shell a script runs in: Shizuku in the app, adb in the PC test. */
interface PhoneShell {
  /** Runs one of this app's own fixed scripts and gives back what it printed, errors included. */
  suspend fun sh(script: String): String

  /** Runs a line the model or the user wrote, with every safety check a shell command gets. */
  suspend fun checked(line: String): String = sh(line)

  /** Calls [number] after the countdown the user can cancel. */
  suspend fun call(number: String): String = sh("am start -a android.intent.action.CALL -d tel:$number")

  /** Asks or counts down first when pressing [label] can't be undone or reaches someone, like Send or Delete. */
  suspend fun beforePress(label: String) = Unit

  /** Runs this app's helper in the shell (screen, press, type); see ShellHands. */
  suspend fun hands(vararg arguments: String): String
}

/**
 * Runs recorded tools line by line: plain shell, plus `open PACKAGE`, `press "words"`, `type "text"`, `enter`,
 * `back` and `wait SECONDS` for what has no command of its own.
 */
class PhoneScript(private val shell: PhoneShell, private val settleMs: Long = SETTLE_MS) : ScriptRunner {
  override suspend fun run(line: String): String {
    val (verb, rest) = helper.matchEntire(line.trim())?.destructured ?: return plain(line).trim().also { delay(BETWEEN_MS) }
    val said = when (verb) {
      "open" -> open(rest.trim().removeSurrounding("\""))
      "press" -> press(rest)
      "type" -> shell.hands("type", rest.trim().removeSurrounding("\""))
      "enter" -> shell.hands("enter")
      "back" -> shell.sh("input keyevent BACK")
      else -> {
        delay(((rest.trim().toDoubleOrNull() ?: 1.0).coerceIn(0.0, MAX_WAIT_S) * 1000).toLong())
        ""
      }
    }
    delay(BETWEEN_MS)
    return said.trim()
  }

  private suspend fun plain(line: String): String {
    val number = if (callAction in line) callTo.find(line)?.groupValues?.get(1) else null
    return if (number != null) shell.call(number) else shell.checked(line)
  }

  override suspend fun state(): PhoneState {
    delay(settleMs)
    return stateNow()
  }

  /** The state without waiting for a command to finish its work first. */
  suspend fun stateNow(): PhoneState = PhoneState.read(shell.sh(PhoneState.SCRIPT))

  /** The app and screen in front, like `com.example.clock/.Main`. */
  suspend fun front(): String = PhoneState.read("#front\n" + shell.sh(PhoneState.FRONT)).front

  override suspend fun words(): List<String> = screen().words

  suspend fun screen(): FrontScreen {
    val said = shell.hands("screen").lineSequence().firstOrNull { it.startsWith("{") } ?: return FrontScreen("", emptyList())
    return Json.decodeFromString(FrontScreen.serializer(), said)
  }

  private suspend fun open(app: String): String {
    if (!packageName.matches(app)) return "Error: open takes a package name, got $app"
    val said = shell.sh("monkey -p $app -c android.intent.category.LAUNCHER 1 2>&1 | grep -iE 'aborted|no activities' | head -1")
    return if (said.isBlank()) "Opened $app." else "Error: no such app on this phone: $app"
  }

  /** `press "OK"`, or a whole recorded [Spot] as JSON with where it was. */
  private suspend fun press(rest: String): String {
    val spot = rest.trim()
    if (!spot.startsWith("{")) {
      val label = spot.removeSurrounding("\"")
      shell.beforePress(label)
      return shell.hands("press", label)
    }
    val end = spot.lastIndexOf('}') + 1
    shell.beforePress(Json.decodeFromString(Spot.serializer(), spot.substring(0, end)).label)
    return shell.hands("press", spot.substring(0, end), *spot.substring(end).trim().split(' ').filter { it.isNotEmpty() }.toTypedArray())
  }

  companion object {
    private val helper = Regex("(open|press|type|enter|back|wait)\\b(?:\\s+(.*))?")
    private val packageName = Regex("[A-Za-z][\\w]*(\\.[\\w]+)+")
    private const val callAction = "android.intent.action.CALL"
    private val callTo = Regex("tel:([+0-9*#]+)")
    private const val BETWEEN_MS = 700L
    private const val SETTLE_MS = 3000L
    private const val MAX_WAIT_S = 10.0

    /** The recorded presses themselves as a script, for a job no command can do. Null when one of them has no name. */
    fun ofPresses(steps: List<RecordedStep>): List<String>? = steps.map { step ->
      when (step) {
        is OpenApp -> "open ${step.app}"
        is Tap -> "press ${Json.encodeToString(Spot.serializer(), step.spot)}"
        is Type -> "type \"${step.text}\""
        is Enter -> "enter"
        is UnknownTap, is Secret -> return null
      }
    }
  }
}
