package io.github.rdilipkumar.companion.record

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.connectors.custom.CustomTools
import io.github.rdilipkumar.companion.connectors.people.People
import io.github.rdilipkumar.companion.connectors.people.Picks
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val TAG = "Companion"

sealed interface RecordingState {
  data object Off : RecordingState
  data class On(val title: String) : RecordingState

  /** After Stop, while the script is being worked out. [doing] says how far it is. */
  data class Reading(val doing: String) : RecordingState

  /** [tried]: what the last Try it came to. */
  data class Review(val draft: Draft, val note: String?, val tried: String? = null) : RecordingState
}

/** What a recording needs from the rest of the app. */
interface RecordingHelp {
  /** Frees the model's memory: HyperOS closes the app when it's big and in the background. */
  suspend fun freeMemory()

  /** The model's answer to one prompt, or null when no model can answer. */
  suspend fun ask(prompt: String): String?

  /** Puts the Stop button over every app; false when that isn't possible. */
  suspend fun showStop(): Boolean

  fun hideStop()

  fun goHome()

  fun openApp()

  fun takenNames(): Set<String>
}

/**
 * One recording from the Record button to Save or Throw away, all through Shizuku: what was pressed and typed, and the
 * phone's state before and after. It's kept in [folder] as it happens and deleted once the tool is saved or thrown away.
 */
class Recording(
  private val context: Context,
  private val scope: CoroutineScope,
  private val folder: File,
  private val people: People,
  private val picks: Picks,
  private val shell: PhoneShell,
  private val help: RecordingHelp,
) {
  private val _state = MutableStateFlow<RecordingState>(RecordingState.Off)
  val state: StateFlow<RecordingState> = _state.asStateFlow()
  private val seenFile = File(folder, "seen.jsonl")
  private val beforeFile = File(folder, "before.txt")
  private val script = PhoneScript(shell)
  private var watch: ShellWatch? = null
  private var endNote: String? = null

  private val lockWatcher = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = stop("The screen locked, so the recording stopped there.")
  }

  init {
    if (seenFile.exists()) scope.launch { review("The app was closed while recording, so the end may be missing.", justEnded = false) }
  }

  /** Starts recording; returns why it can't, or null. */
  suspend fun start(title: String): String? {
    if (watch != null) return "It's already recording."
    ShizukuShell.state(context).tellUser?.let { return it }
    try {
      withContext(Dispatchers.IO) {
        folder.mkdirs()
        seenFile.writeText("$title\n")
        beforeFile.writeText(shell.sh(PhoneState.SCRIPT))
      }
    } catch (e: IOException) {
      Log.e(TAG, "The recording can't be written", e)
      return "The phone couldn't store the recording: ${e.message}"
    } catch (e: ToolFailure) {
      return e.message
    }
    // The button means it's recording, so it only comes up once the phone's starting state is written down.
    if (!help.showStop()) {
      folder.deleteRecursively()
      return "The Stop button couldn't be shown over other apps, so nothing is recorded."
    }
    endNote = null
    val started = ShellWatch(context, ::write) { reason -> endNote = "The recording ended early: $reason." }
    watch = started
    started.start()
    _state.value = RecordingState.On(title)
    ContextCompat.registerReceiver(context, lockWatcher, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_EXPORTED)
    help.goHome()
    // Not waited for: the model may still be reading, and the user is already doing the job.
    scope.launch { help.freeMemory() }
    return null
  }

  fun stop(why: String? = null) {
    val running = watch ?: return
    watch = null
    help.hideStop()
    context.unregisterReceiver(lockWatcher)
    _state.value = RecordingState.Reading("Looking at what changed…")
    scope.launch {
      delay(LAST_EVENTS_MS)
      running.stop()
      review(why ?: endNote, justEnded = true)
    }
  }

  /** Runs the draft's script and lets the model correct it until the phone shows the same result as the recording. */
  suspend fun tryOut() {
    val review = _state.value as? RecordingState.Review ?: return
    val story = review.draft.story ?: return
    val first = review.draft.tool?.let { CustomTools.script(it, review.draft.example) } ?: return
    val (lines, said) = workOut(story, first)
    help.openApp()
    val draft = if (lines == first) review.draft else ToolMaker.script(story, lines, help.takenNames())
    _state.value = review.copy(draft = draft, tried = said)
  }

  /** The script that does it, [first] when none did, and what to tell the user. */
  private suspend fun workOut(story: Story, first: List<String>): Pair<List<String>, String> {
    val writer = ScriptWriter({ help.ask(it).orEmpty() }, script) { putBack(story) }
    val written = try {
      writer.write(story, first = first)
    } catch (e: ToolFailure) {
      return first to (e.message ?: "It stopped.")
    }
    if (!written.sure && written.works) return written.lines to "It ran without an error. What you made while recording is still there, so check in the app that it's there again."
    if (written.works) {
      return written.lines to if (written.tries == 1) "It works: the phone ended up the same as when you did it." else "It works now: the script was corrected ${written.tries - 1} times."
    }
    val presses = PhoneScript.ofPresses(story.steps)
    if (presses != null) {
      putBack(story)
      if (writer.check(story, presses).wrong.isEmpty()) {
        return presses to "No command could do it, so it presses the same buttons you did. That works."
      }
    }
    return first to "It didn't work: ${written.stillWrong.joinToString("; ")}."
  }

  /** Settles which contact was called, when the number belongs to more than one. */
  fun itWas(called: Called) {
    val review = _state.value as? RecordingState.Review ?: return
    show(ToolMaker.call(review.draft.title, review.draft.steps, called, help.takenNames()), review.note)
  }

  /** Saved or thrown away: either way what was seen goes. */
  fun finish(saved: Boolean) {
    val draft = (_state.value as? RecordingState.Review)?.draft
    if (!saved) draft?.called?.let { picks.forget(it.word) }
    if (folder.exists() && !folder.deleteRecursively()) Log.e(TAG, "The recording in ${folder.path} couldn't be deleted")
    _state.value = RecordingState.Off
  }

  /** The switches and settings the job changed go back to what they were, so a try shows whether the script changes them itself. */
  private suspend fun putBack(story: Story) {
    story.changes.mapNotNull(Commands::undo).distinct().forEach { shell.sh(it) }
  }

  private fun write(seen: Seen) {
    synchronized(seenFile) { seenFile.appendText(Json.encodeToString(Seen.serializer(), seen) + "\n") }
  }

  /** [justEnded]: the screen the job ended on is still there. It's read first; then the app comes back, as the rest takes a while. */
  private suspend fun review(note: String?, justEnded: Boolean) {
    val title = withContext(Dispatchers.IO) { seenFile.useLines { it.firstOrNull() }.orEmpty() }
    try {
      val last = if (!justEnded) LastScreen("", emptyList()) else try {
        LastScreen(script.front(), script.words())
      } finally {
        help.openApp()
      }
      show(draft(title, last), note)
    } catch (e: CancellationException) {
      throw e
    } catch (e: ToolFailure) {
      show(Draft(title, null, emptyList(), emptyList(), problem = e.message), note)
    } catch (e: IOException) {
      Log.e(TAG, "The recording couldn't be read", e)
      show(Draft(title, null, emptyList(), emptyList(), problem = "The recording couldn't be read: ${e.message}"), note)
    }
  }

  private class LastScreen(val front: String, val words: List<String>)

  private suspend fun draft(title: String, last: LastScreen): Draft {
    val homes = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL)
    val seen = withContext(Dispatchers.IO) { read() }
    val recorded = RecordedSteps(context.packageName, homes.map { it.activityInfo.packageName }.toSet())
    val steps = recorded.of(seen)
    val apps = Story.apps(steps)
    // Taken before the state is read: the clocks are the first thing in it, and the rest takes seconds.
    val doneAgoS = recorded.lastAtMs(seen)?.let { (SystemClock.uptimeMillis() - it) / 1000 }?.coerceIn(0, MAX_AGO_S) ?: 0
    val after = script.stateNow()
    val changes = ToolMaker.meant(title, after.since(withContext(Dispatchers.IO) { PhoneState.read(beforeFile.readText()) }, apps, doneAgoS.toInt()))
    if (steps.isEmpty() && changes.isEmpty()) {
      return Draft(title, null, emptyList(), steps, problem = "Nothing was recorded.")
    }
    ToolMaker.calledNumber(changes)?.let { number ->
      return ToolMaker.draftCall(title, steps, number, withContext(Dispatchers.IO) { people.all() }, help.takenNames())
    }
    val about = title + " " + steps.joinToString(" ", transform = ToolMaker::plain)
    val end = listOfNotNull(steps.lastOrNull()?.let(ToolMaker::plain), last.words.firstOrNull()).joinToString(" ")
    val story = Story(title, steps, changes, last.front, last.words, apps.associateWith { Story.fitting(AppActions.of(shell, it), about, end) })
    _state.value = RecordingState.Reading("Writing the script…")
    val lines = ScriptWriter({ help.ask(it).orEmpty() }, script).draft(story).ifEmpty { PhoneScript.ofPresses(steps).orEmpty() }
    return ToolMaker.script(story, lines, help.takenNames())
  }

  private fun show(draft: Draft, note: String?) {
    // Already now, so Try it calls the one that was picked.
    draft.called?.let { picks.remember(it.word, it.person, it.number) }
    _state.value = RecordingState.Review(draft, note)
  }

  private fun read(): List<Seen> = seenFile.readLines().drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
    try {
      Json.decodeFromString(Seen.serializer(), line)
    } catch (e: SerializationException) {
      // The app was closed in the middle of writing this line.
      Log.w(TAG, "A line of the recording was cut off", e)
      null
    }
  }

  private companion object {
    const val LAST_EVENTS_MS = 400L
    const val MAX_AGO_S = 600L
  }
}
