package io.github.rdilipkumar.companion.connectors.vault

import android.util.Log
import androidx.sqlite.SQLiteException
import io.github.rdilipkumar.companion.agent.AnswerCheck
import io.github.rdilipkumar.companion.agent.ChangeRecorder
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VaultConnector(
  private val openVault: () -> VaultFiles?,
  private val search: VaultSearch,
  private val clock: Clock = Clock.systemDefaultZone(),
  /** Called after the memory note changed, so the model's instructions can be read again. */
  private val memoryChanged: () -> Unit = {},
  /** Where each change to the memory note is logged, with the lines it removed and added. */
  private val changes: ChangeRecorder = ChangeRecorder.NONE,
  private val saveChats: () -> Boolean = { false },
  private val memoryStore: MemoryStore? = null,
  private val memoryConfig: () -> MemoryConfig = { MemoryConfig() },
) : Connector {
  override val id = "vault"
  override val title = "Memory"
  override val description =
    "Keeps facts about you in one memory note that goes into every chat, and searches it and your saved chats. Plain " +
      "text files in the app's own Memory folder."
  override val onByDefault = true

  override val tools = listOf(
    Tool(VaultTools.notes) {
      when (it.action(VaultTools.actions)) {
        "save" -> saveFact(it.renamed("text" to "fact"))
        "forget" -> forgetFact(it.renamed("text" to "about"))
        else -> memorySearch(it.renamed("text" to "query"))
      }
    },
  )

  override suspend fun promptAddition(): String = VaultTools.GUIDE

  override suspend fun onReplyFinished(request: String, reply: String, actions: List<String>) {
    if (!saveChats()) return
    withContext(Dispatchers.IO) {
      val vault = openVault() ?: return@withContext
      val now = LocalDateTime.now(clock)
      val path = ChatFile.pathFor(now)
      vault.writeText(path, ChatFile.appended(vault.readText(path), now, ChatFile.entry(now, request, reply, actions)))
    }
  }

  override suspend fun memoryNote(): String? = withContext(Dispatchers.IO) {
    val vault = openVault() ?: return@withContext null
    try {
      val note = readMemory(vault)
      try {
        memoryStore?.syncFromMarkdown(note)
        memoryStore?.pruneIfDue(memoryConfig())
      } catch (e: SQLiteException) {
        // The index only helps to find lines; the note itself has to be in the chat without it too.
        Log.e("Companion", "The memory index couldn't follow the note", e)
      }
      // The whole note, not only what a message's words find: a standing rule ("call me boss") must hold in every chat.
      MemoryNote.forPrompt(note, MAX_FACTS_CHARS)
    } catch (e: IOException) {
      throw IOException("The memory note couldn't be read: ${e.message}", e)
    }
  }

  /** The memory note, made on first use from the facts in the old Core.md. */
  fun readMemory(vault: VaultFiles): String =
    vault.readText(MemoryNote.PATH) ?: MemoryNote.migrated(vault.readText(MemoryNote.OLD_FACTS_PATH)).also {
      vault.writeText(MemoryNote.PATH, it)
    }

  /** Saves the note the user edited by hand, unless a chat changed it since they opened it as [opened]. */
  suspend fun writeMemory(text: String, opened: String) = withContext(Dispatchers.IO) {
    val vault = openVault() ?: throw noVault()
    if (readMemory(vault) != opened) throw IOException("A chat changed the note while you were editing, so nothing was saved. Open it again to see the new lines.")
    vault.writeText(MemoryNote.PATH, text.trimEnd() + "\n")
    // The index follows when the instructions are read again.
    memoryChanged()
  }

  suspend fun memoryText(): String? = withContext(Dispatchers.IO) { openVault()?.let { readMemory(it) } }

  /** Mirrors a structured fact learned outside `notes(action="save")` into Memory.md so the user can view/edit/delete it. */
  suspend fun mirrorFact(fact: MemoryFact) = withContext(Dispatchers.IO) {
    val vault = openVault() ?: return@withContext
    val section = MemoryFact.sectionForKind(fact.kind)
    val today = LocalDate.now(clock).format(DateTimeFormatter.ISO_LOCAL_DATE)
    val before = readMemory(vault)
    val (after, _) = MemoryNote.withFact(before, section, fact.displayText(), today)
    if (after != before) {
      vault.writeText(MemoryNote.PATH, after)
    }
  }

  private suspend fun saveFact(arguments: ToolArguments): String = withVault { vault ->
    val fact = arguments.text("fact")
    val section = MemoryNote.section(arguments.textOrNull("section"))
    val today = LocalDate.now(clock).format(DateTimeFormatter.ISO_LOCAL_DATE)
    val before = readMemory(vault)
    val (after, replaced) = MemoryNote.withFact(before, section, fact, today)
    if (after == before) return@withVault "That was already saved."
    save(vault, "memory", MemoryNote.PATH, before, after)
    MemoryParser.parseFact(fact, section, MemoryFact.SOURCE_USER, clock.millis())?.let { memoryStore?.upsertFact(it) }
    memoryChanged()
    val clean = fact.replace(Regex("\\s+"), " ").trim().trimEnd('.')
    if (replaced != null) "Saved: $clean (it replaced: $replaced)" else "Saved: $clean"
  }

  private suspend fun forgetFact(arguments: ToolArguments): String = withVault { vault ->
    val about = arguments.text("about")
    val before = readMemory(vault)
    val (after, removed) = MemoryNote.without(before, about)
    val storeRemoved = memoryStore?.forgetFact(about).orEmpty()
    if (removed.isEmpty() && storeRemoved.isEmpty()) return@withVault "Nothing in the memory note is about $about."
    if (removed.isNotEmpty()) save(vault, "memory", MemoryNote.PATH, before, after)
    memoryChanged()
    // The index holds the same lines without their dates.
    val allRemoved = removed + storeRemoved.filter { gone -> removed.none { it.startsWith(gone, ignoreCase = true) } }
    "Forgot: ${allRemoved.joinToString("; ")}"
  }

  private suspend fun memorySearch(arguments: ToolArguments): String {
    val query = arguments.text("query")
    val vault = openVault() ?: throw noVault()
    val hits = try {
      search.search(vault, query, SEARCH_RESULTS)
    } catch (e: IOException) {
      throw ToolFailure("The notes could not be searched: ${e.message}", e)
    }
    if (hits.isEmpty()) return "Found nothing about \"$query\" in the notes. If the user asked about themselves, reply only: ${AnswerCheck.UNKNOWN}"
    val text = hits.joinToString("\n") { hit ->
      val place = if (hit.heading.isEmpty()) hit.path else "${hit.path} (${hit.heading})"
      "- $place: ${hit.snippet.replace(Regex("\\s+"), " ").trim()}"
    }
    // Earlier chats are in the notes too, so a hit may only be the same question asked before.
    return "Found in the notes:\n" + text.take(MAX_RESULT_CHARS) + "\nIf none of this answers a question about the user, reply only: ${AnswerCheck.UNKNOWN}"
  }

  /** Writes [after] if the file still holds [before], and logs the lines it removed and added. */
  private suspend fun save(vault: VaultFiles, tool: String, path: String, before: String?, after: String) {
    vault.replaceText(path, before, after)
    val (removed, added) = lineChanges(before, after)
    changes.change(tool, "${vault.name}/$path", removed, added)
  }

  private suspend fun withVault(work: suspend (VaultFiles) -> String): String = withContext(Dispatchers.IO) {
    val vault = openVault() ?: throw noVault()
    try {
      work(vault)
    } catch (e: IOException) {
      throw ToolFailure("The notes folder could not be used: ${e.message}", e)
    }
  }

  private fun noVault() = ToolFailure("The app's notes folder couldn't be opened.")

  companion object {
    /** The lines [before] lost and the lines [after] gained, in words for the log. */
    fun lineChanges(before: String?, after: String): Pair<String, String> {
      val old = before?.lines().orEmpty().filter { it.isNotBlank() }
      val new = after.lines().filter { it.isNotBlank() }
      val removed = old.filter { it !in new }.joinToString("\n")
      val added = new.filter { it !in old }.joinToString("\n")
      return (if (before == null) "(new file)" else removed.ifEmpty { "(nothing removed)" }) to added.ifEmpty { "(nothing added)" }
    }

    private const val MAX_FACTS_CHARS = 1500
    private const val MAX_RESULT_CHARS = 1500
    private const val SEARCH_RESULTS = 5
  }
}
