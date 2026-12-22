package io.github.rdilipkumar.companion.agent

import android.util.Log
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

enum class LogKind {
  /** What the user asked in a chat; the tool calls of its reply point back to it. */
  REQUEST,

  /** A tool the model or the user ran, with what it was given and what it gave back. */
  TOOL,

  /** A shell command that ran through Shizuku and may have changed something. */
  COMMAND,

  /** One Android setting changed, with its value before and after. */
  SETTING,

  /** Something else a tool changed (a file, a note, the volume), with what it was before and after. */
  CHANGE,
}

/** How a tool call ended. */
enum class LogOutcome { DONE, FAILED, REFUSED, STOPPED }

@Serializable
data class LogEntry(
  val timeMs: Long,
  val kind: LogKind,
  /** Who started it: chat, voice, Try it, put back, Memory screen, test. */
  val source: String,
  val name: String,
  val detail: String,
  val result: String,
  /** True when it could have changed something on the phone. */
  val changes: Boolean,
  val namespace: String? = null,
  val key: String? = null,
  val before: String? = null,
  val after: String? = null,
  val id: Long = 0,
  /** The chat it happened in: one per app start. */
  val chatId: String? = null,
  /** The [LogKind.REQUEST] entry it answered. */
  val requestId: Long? = null,
  /** The [LogKind.TOOL] entry that caused it, for commands, settings and changes. */
  val parentId: Long? = null,
  val outcome: LogOutcome? = null,
  val durationMs: Long? = null,
  /** What the user was asked before it ran and what they said, if they were asked. */
  val approval: String? = null,
)

/** Where in the log the work running now belongs, carried by the coroutine so deep code can log under it. */
class LogPlace(
  val chatId: String?,
  val requestId: Long?,
  val callId: Long?,
  val source: String,
  /** Outside text was read before this call or by an earlier step inside it, so the next steps that send out ask. */
  @Volatile var outsideTextSeen: Boolean = false,
  /** What the user wrote for this request, when a person asked for it. */
  val userWords: String? = null,
) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<LogPlace>
}

/** Something a tool changed that isn't a shell command, so the log can show it before and after. */
fun interface ChangeRecorder {
  suspend fun change(name: String, target: String, before: String, after: String)

  companion object {
    val NONE = ChangeRecorder { _, _, _, _ -> }
  }
}

/**
 * Every request, tool call, changing shell command, setting change and other change the app makes, kept on the phone
 * in one file (newest last) so the user can see who asked for what, what each tool was given and gave back, and what
 * changed from what to what, and put a setting back. Writing happens off the main thread, in order.
 */
class ActionLog(private val file: File) : ChangeRecorder {
  private val json = Json { ignoreUnknownKeys = true }
  private val lock = Any()
  private val writer = Executors.newSingleThreadExecutor { task -> Thread(task, "action-log") }
  private val nextId: AtomicLong
  private var linesInFile = 0
  private val _entries: MutableStateFlow<List<LogEntry>>
  val entries: StateFlow<List<LogEntry>>

  init {
    val loaded = load()
    linesInFile = loaded.size
    nextId = AtomicLong(maxOf(loaded.maxOfOrNull { it.id } ?: 0L, System.currentTimeMillis() * 1000))
    _entries = MutableStateFlow(loaded.takeLast(MAX_ENTRIES))
    entries = _entries.asStateFlow()
  }

  fun newId(): Long = nextId.incrementAndGet()

  fun add(entry: LogEntry): LogEntry {
    val stored = if (entry.id == 0L) entry.copy(id = newId()) else entry
    val kept = synchronized(lock) {
      (_entries.value + stored).takeLast(MAX_ENTRIES).also { _entries.value = it }
    }
    writer.execute { write(stored, kept) }
    return stored
  }

  /** Adds [entry] under the tool call running now, if any. */
  suspend fun addHere(entry: LogEntry): LogEntry {
    val place = currentCoroutineContext()[LogPlace]
    return add(
      entry.copy(
        chatId = entry.chatId ?: place?.chatId,
        requestId = entry.requestId ?: place?.requestId,
        parentId = entry.parentId ?: place?.callId,
        source = if (entry.source.isEmpty()) place?.source.orEmpty() else entry.source,
      ),
    )
  }

  override suspend fun change(name: String, target: String, before: String, after: String) {
    addHere(
      LogEntry(
        System.currentTimeMillis(), LogKind.CHANGE, "", name, target, if (before == after) "No change." else "Changed.",
        changes = before != after, before = before, after = after,
      ),
    )
  }

  fun clear() {
    synchronized(lock) { _entries.value = emptyList() }
    writer.execute {
      linesInFile = 0
      if (file.exists() && !file.delete()) Log.e(TAG, "The action log file couldn't be deleted")
    }
  }

  /** Waits until everything added so far is on disk. */
  fun flush() {
    writer.submit {}.get(FLUSH_WAIT_S, TimeUnit.SECONDS)
  }

  private fun write(entry: LogEntry, kept: List<LogEntry>) {
    try {
      linesInFile++
      if (linesInFile > MAX_ENTRIES + TRIM_SLACK) {
        val part = File(file.parentFile, "${file.name}.part")
        part.writeText(kept.joinToString("\n", postfix = "\n") { json.encodeToString(LogEntry.serializer(), it) })
        if (!part.renameTo(file)) throw IOException("couldn't replace ${file.name}")
        linesInFile = kept.size
      } else {
        file.appendText(json.encodeToString(LogEntry.serializer(), entry) + "\n")
      }
    } catch (e: IOException) {
      Log.e(TAG, "The action log couldn't be written", e)
    }
  }

  private fun load(): List<LogEntry> = try {
    if (!file.isFile) {
      emptyList()
    } else {
      file.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
        try {
          json.decodeFromString(LogEntry.serializer(), line)
        } catch (e: SerializationException) {
          Log.w(TAG, "Skipped an unreadable action log line", e)
          null
        } catch (e: IllegalArgumentException) {
          Log.w(TAG, "Skipped an unreadable action log line", e)
          null
        }
      }
    }
  } catch (e: IOException) {
    Log.e(TAG, "The action log couldn't be read", e)
    emptyList()
  }

  companion object {
    private const val TAG = "Companion"
    const val MAX_ENTRIES = 3000
    private const val TRIM_SLACK = 300
    private const val FLUSH_WAIT_S = 5L
    /** What a tool gave back is kept up to this long. */
    const val MAX_RESULT_CHARS = 4000

    /** The whole log as plain text, oldest first, to save or share. */
    fun asText(entries: List<LogEntry>): String {
      val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
      return entries.joinToString("\n\n") { entry ->
        buildString {
          append(time.format(Date(entry.timeMs))).append("  ").append(entry.kind).append("  ").append(entry.name)
          entry.chatId?.let { append("  chat ").append(it) }
          append("  #").append(entry.id)
          entry.requestId?.let { append("  request #").append(it) }
          entry.parentId?.let { append("  by #").append(it) }
          append("\n  from: ").append(entry.source)
          if (entry.detail.isNotEmpty()) append("\n  given: ").append(entry.detail)
          if (entry.before != null || entry.after != null) append("\n  before: ").append(entry.before).append("\n  after: ").append(entry.after)
          entry.approval?.let { append("\n  asked: ").append(it) }
          entry.outcome?.let { append("\n  outcome: ").append(it) }
          entry.durationMs?.let { append("\n  took: ").append(it).append(" ms") }
          if (entry.result.isNotEmpty()) append("\n  result: ").append(entry.result.replace("\n", "\n    "))
        }
      }
    }
  }
}
