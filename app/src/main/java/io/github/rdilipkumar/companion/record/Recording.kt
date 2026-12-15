package io.github.rdilipkumar.companion.record

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.connectors.people.People
import io.github.rdilipkumar.companion.connectors.people.Picks
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import io.github.rdilipkumar.companion.connectors.phone.ShizukuState
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import java.io.File
import java.io.IOException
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
  data object Reading : RecordingState
  data class Review(val draft: Draft, val note: String?) : RecordingState
}

/**
 * One recording from the Record button to Save or Throw away. What was seen is written to [file] as it happens, so it
 * survives the app being closed, and deleted once the tool is saved or thrown away.
 */
class Recording(
  private val context: Context,
  private val scope: CoroutineScope,
  private val file: File,
  private val people: People,
  private val picks: Picks,
  private val takenNames: () -> Set<String>,
  /** Frees the model's memory: HyperOS closes the app when it's big and in the background. */
  private val freeMemory: suspend () -> Unit,
  private val showStop: (ScreenService) -> Boolean,
  private val hideStop: () -> Unit,
  private val openApp: () -> Unit,
) {
  private val _state = MutableStateFlow<RecordingState>(RecordingState.Off)
  val state: StateFlow<RecordingState> = _state.asStateFlow()
  private var recorder: Recorder? = null
  private var endNote: String? = null

  private val lockWatcher = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = stop("The screen locked, so the recording stopped there.")
  }

  init {
    if (file.exists()) scope.launch { review("The app was closed while recording, so the end may be missing.") }
  }

  /** Starts recording; returns why it can't, or null. */
  fun start(title: String): String? {
    val service = ScreenService.current.value ?: return "Turn on Screen control first."
    if (recorder != null) return "It's already recording."
    file.parentFile?.mkdirs()
    try {
      file.writeText("$title\n")
    } catch (e: IOException) {
      Log.e(TAG, "The recording can't be written", e)
      return "The phone couldn't store the recording: ${e.message}"
    }
    if (!showStop(service)) return "The Stop button couldn't be shown, so nothing is recorded."
    endNote = null
    val started = Recorder(
      service,
      withTouches = ShizukuShell.state(context) == ShizukuState.READY,
      onSeen = ::write,
      onTouchesLost = { endNote = "Shizuku stopped ($it), so some taps may be unknown." },
      onIncomingCall = { stop("Someone called you, so the recording stopped there.") },
    )
    recorder = started
    _state.value = RecordingState.On(title)
    ContextCompat.registerReceiver(context, lockWatcher, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_EXPORTED)
    scope.launch {
      freeMemory()
      service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
      delay(HOME_MS)
      if (recorder === started) started.start()
    }
    return null
  }

  fun stop(why: String? = null) {
    val running = recorder ?: return
    recorder = null
    running.stop()
    hideStop()
    context.unregisterReceiver(lockWatcher)
    _state.value = RecordingState.Reading
    scope.launch {
      review(why ?: endNote)
      openApp()
    }
  }

  /** Settles which contact was called, when the recording couldn't tell. */
  fun itWas(called: Called) {
    val review = _state.value as? RecordingState.Review ?: return
    show(ToolMaker.call(review.draft.title, review.draft.steps, called, takenNames()), review.note)
  }

  /** Saved or thrown away: either way what was seen goes. */
  fun finish(saved: Boolean) {
    val draft = (_state.value as? RecordingState.Review)?.draft
    if (!saved) draft?.called?.let { picks.forget(it.word) }
    if (file.exists() && !file.delete()) Log.e(TAG, "The recording ${file.path} couldn't be deleted")
    _state.value = RecordingState.Off
  }

  private fun write(seen: Seen) {
    synchronized(file) { file.appendText(Json.encodeToString(Seen.serializer(), seen) + "\n") }
  }

  private suspend fun review(note: String?) {
    val (title, seen) = withContext(Dispatchers.IO) { read() }
    val homes = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL)
    val steps = RecordedSteps(context.packageName, homes.map { it.activityInfo.packageName }.toSet()).of(seen)
    val called = seen.any { it is CallBegan }
    val draft = try {
      ToolMaker.draft(title, steps, called, if (called) withContext(Dispatchers.IO) { people.all() } else emptyList(), takenNames())
    } catch (e: ToolFailure) {
      Draft(title, null, emptyList(), steps, problem = e.message)
    }
    show(draft, note)
  }

  private fun show(draft: Draft, note: String?) {
    // Already now, so Try it calls the one that was picked.
    draft.called?.let { picks.remember(it.word, it.person, it.number) }
    _state.value = RecordingState.Review(draft, note)
  }

  private fun read(): Pair<String, List<Seen>> {
    val lines = try {
      file.readLines()
    } catch (e: IOException) {
      Log.e(TAG, "The recording couldn't be read", e)
      return "" to emptyList()
    }
    val seen = lines.drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
      try {
        Json.decodeFromString(Seen.serializer(), line)
      } catch (e: SerializationException) {
        // The app was closed in the middle of writing this line.
        Log.w(TAG, "A line of the recording was cut off", e)
        null
      }
    }
    return lines.firstOrNull().orEmpty() to seen
  }

  private companion object {
    const val HOME_MS = 700L
  }
}
