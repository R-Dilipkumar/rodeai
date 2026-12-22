package io.github.rdilipkumar.companion.connectors.files

import io.github.rdilipkumar.companion.agent.Approvals
import io.github.rdilipkumar.companion.agent.ChangeRecorder
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.Need
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object FileTools {
  val writeModes = listOf("replace", "add_to_end")

  val actions = listOf("list", "read", "write", "delete")

  val files = ToolSpec(
    name = "files",
    description = "Lists a folder, reads or writes a text file, or deletes a file or empty folder in the phone's storage, " +
      "like Download or Documents.",
    params = listOf(
      ToolParam("action", ParamType.TEXT, "What to do.", choices = actions),
      ToolParam("path", ParamType.TEXT, "The file or folder, like Download/notes.txt. Leave it out to list the top folder.", required = false),
      ToolParam("text", ParamType.TEXT, "The text to write.", required = false),
      ToolParam("mode", ParamType.TEXT, "replace the file's text, or add_to_end. replace if not said.", required = false, choices = writeModes),
    ),
    risk = Risk.DANGER,
    actionRisks = mapOf("list" to Risk.READ, "read" to Risk.READ, "write" to Risk.CHANGE),
    onByDefault = false,
    needs = setOf(Need.ALL_FILES),
    bringsOutsideText = OutsideText.KEPT,
    // Shared storage is readable by other apps, so a write can carry data off as surely as a link.
    sendsOut = ToolSpec.whenActionIs("write"),
    permanent = ToolSpec.whenActionIs("delete"),
  )

  val all = listOf(files)
}

/** Files in shared storage (/sdcard). Needs All files access. Paths can't leave [root] or enter other apps' folders. */
class FilesConnector(
  private val approvals: Approvals,
  private val root: File,
  private val hasAccess: () -> Boolean,
  private val changes: ChangeRecorder = ChangeRecorder.NONE,
) : Connector {
  override val id = "files"
  override val title = "Files"
  override val description =
    "Lists, reads, writes and deletes files in the phone's shared storage, like Download and Documents. Needs All files " +
      "access (Tools tab). Deleting a file or replacing its text always asks you first."
  override val onByDefault = true

  override val tools = listOf(
    Tool(FileTools.files) { arguments ->
      when (arguments.action(FileTools.actions)) {
        "list" -> list(arguments.renamed("path" to "folder"))
        "read" -> read(arguments)
        "write" -> write(arguments)
        else -> delete(arguments)
      }
    },
  )

  private val top = root.canonicalFile

  fun resolve(said: String): File {
    val path = said.trim().removePrefix("/sdcard").removePrefix("/storage/emulated/0").trim('/')
    val file = File(top, path).canonicalFile
    if (file != top && !file.path.startsWith(top.path + File.separator)) {
      throw ToolInputException("$said is outside the phone's shared storage")
    }
    val inside = file.relativeTo(top).invariantSeparatorsPath.lowercase(Locale.ROOT)
    if (PRIVATE_FOLDERS.any { inside == it || inside.startsWith("$it/") }) throw ToolFailure("$said belongs to other apps, so it can't be used.")
    return file
  }

  private fun shown(file: File): String = file.relativeTo(top).invariantSeparatorsPath.ifEmpty { "the top folder" }

  private suspend fun <T> withFiles(work: () -> T): T = withContext(Dispatchers.IO) {
    if (!hasAccess()) throw ToolFailure("The app needs All files access for this. The user can allow it in the Tools tab.")
    try {
      work()
    } catch (e: IOException) {
      throw ToolFailure("The file couldn't be used: ${e.message}", e)
    }
  }

  private suspend fun list(arguments: ToolArguments): String = withFiles {
    val folder = resolve(arguments.textOrNull("folder").orEmpty())
    if (!folder.isDirectory) throw ToolFailure("There's no folder called ${shown(folder)}.")
    val entries = folder.listFiles().orEmpty().filter { !it.name.startsWith(".") }
      .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
    if (entries.isEmpty()) return@withFiles "${shown(folder)} is empty."
    val lines = entries.take(MAX_LISTED).map { if (it.isDirectory) "${it.name}/" else "${it.name} (${size(it.length())})" }
    val more = if (entries.size > MAX_LISTED) "\nand ${entries.size - MAX_LISTED} more." else ""
    "${shown(folder)} has:\n" + lines.joinToString("\n") + more
  }

  private suspend fun read(arguments: ToolArguments): String = withFiles {
    val file = resolve(arguments.text("path"))
    if (!file.isFile) throw ToolFailure("There's no file called ${shown(file)}.")
    val bytes = readStart(file)
    if (bytes.any { it == 0.toByte() }) throw ToolFailure("${shown(file)} isn't a text file.")
    val decoded = bytes.decodeToString()
    val text = decoded.take(MAX_READ_CHARS)
    when {
      text.isEmpty() -> "${shown(file)} is empty."
      file.length() > bytes.size || decoded.length > MAX_READ_CHARS -> "$text\n(The file is longer: this is its start.)"
      else -> text
    }
  }

  private fun readStart(file: File): ByteArray = file.inputStream().use { input ->
    val buffer = ByteArray(MAX_READ_BYTES)
    var filled = 0
    while (filled < buffer.size) {
      val count = input.read(buffer, filled, buffer.size - filled)
      if (count < 0) break
      filled += count
    }
    buffer.copyOf(filled)
  }

  private suspend fun write(arguments: ToolArguments): String {
    val file = withFiles { resolve(arguments.text("path")) }
    val text = arguments.text("text")
    val adding = when (val mode = arguments.textOrNull("mode")?.lowercase()?.trim() ?: "replace") {
      "replace" -> false
      "add_to_end", "append", "add" -> true
      else -> throw ToolInputException("mode must be one of ${FileTools.writeModes.joinToString()}, got \"$mode\"")
    }
    if (file.isDirectory) throw ToolFailure("${shown(file)} is a folder.")
    if (!adding && file.isFile && file.length() > 0 && !approvals.ask("Replace the text in ${shown(file)}? Its old text will be lost for good.", always = true)) {
      throw ToolFailure("The user said no, so ${shown(file)} wasn't changed.")
    }
    val before = withFiles { snapshot(file) }
    val done = withFiles {
      file.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("its folder couldn't be made") }
      if (adding) file.appendText(if (file.length() > 0 && !endsWithNewline(file)) "\n$text" else text) else file.writeText(text)
      "${if (adding) "Added to" else "Wrote"} ${shown(file)}."
    }
    changes.change("files", shown(file), before, withFiles { snapshot(file) })
    return done
  }

  private suspend fun delete(arguments: ToolArguments): String {
    val (file, before) = withFiles {
      val file = resolve(arguments.text("path"))
      if (file == top) throw ToolFailure("The top folder can't be deleted.")
      if (!file.exists()) throw ToolFailure("There's no file or folder called ${shown(file)}.")
      if (file.isDirectory && file.list().orEmpty().isNotEmpty()) throw ToolFailure("${shown(file)} isn't empty, so it wasn't deleted.")
      val before = snapshot(file)
      if (!file.delete()) throw ToolFailure("Android didn't delete ${shown(file)}.")
      file to before
    }
    changes.change("files", shown(file), before, "deleted")
    return "Deleted ${shown(file)}."
  }

  /** The file as the log shows it: missing, a folder, or its size and the start of its text. */
  private fun snapshot(file: File): String = when {
    !file.exists() -> "no file"
    file.isDirectory -> "a folder"
    else -> "${size(file.length())}: " + readStart(file).decodeToString().take(SNAPSHOT_CHARS)
  }

  private fun endsWithNewline(file: File): Boolean = java.io.RandomAccessFile(file, "r").use { raf ->
    raf.seek(file.length() - 1)
    raf.read() == '\n'.code
  }

  private fun size(bytes: Long): String = when {
    bytes >= 1_000_000 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes bytes"
  }

  private companion object {
    const val MAX_LISTED = 60
    const val SNAPSHOT_CHARS = 500
    const val MAX_READ_CHARS = 1500
    const val MAX_READ_BYTES = 6000
    val PRIVATE_FOLDERS = listOf("android/data", "android/obb")
  }
}
