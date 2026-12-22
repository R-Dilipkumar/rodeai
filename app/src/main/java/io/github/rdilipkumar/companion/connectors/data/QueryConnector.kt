package io.github.rdilipkumar.companion.connectors.data

import android.content.Context
import android.database.Cursor
import android.net.Uri
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.connectors.people.PeopleMatcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object QueryTools {
  const val MAX_ROWS = 20L
  const val MAX_CHARS = 1500
  private const val MAX_NAMES = 5

  val readData = ToolSpec(
    name = "read_data",
    description = "Reads the phone's data: contacts (names and numbers), calendar events, or another app's shared data " +
      "at a content:// address from look_inside. With one=true it gives back just the one value, like a contact's " +
      "number, ready for the next step.",
    params = listOf(
      ToolParam("what", ParamType.TEXT, "contacts, calendar, or a content:// address."),
      ToolParam("find", ParamType.TEXT, "What to look for: for contacts the person's name, like Mom; for calendar words in the title.", required = false),
      ToolParam(
        "one",
        ParamType.YES_NO,
        "true when exactly one match is wanted, like one person: gives back only its value, or fails naming the matches.",
        required = false,
      ),
      ToolParam("columns", ParamType.TEXT_LIST, "For a content:// address only: the columns to give back.", required = false),
      ToolParam("limit", ParamType.WHOLE_NUMBER, "At most this many rows, $MAX_ROWS if not said.", required = false),
    ),
    risk = Risk.READ,
    bringsOutsideText = OutsideText.KEPT,
  )

  /** Rows as `column=value` lines; one row with one column gives back just the value, ready for the next step. */
  fun render(columns: List<String>, rows: List<List<String?>>): String {
    if (rows.size == 1 && columns.size == 1) return rows.single().single().orEmpty()
    return cut(rows.joinToString("\n") { row -> columns.zip(row).joinToString("; ") { (column, value) -> "$column=${value.orEmpty()}" } })
  }

  fun cut(text: String): String = if (text.length > MAX_CHARS) text.take(MAX_CHARS) + "\n… cut; ask for fewer rows." else text

  /** [rows] must be one thing: rows that share their first column (one person with the same number twice) count as one. */
  fun single(rows: List<List<String?>>): String {
    val things = rows.distinctBy { it.firstOrNull()?.trim()?.lowercase() }
    if (things.size > 1) {
      throw ToolFailure("Several match: ${things.take(MAX_NAMES).joinToString { it.firstOrNull().orEmpty() }}. Ask the user which one.")
    }
    return things.single().lastOrNull().orEmpty().ifEmpty { throw ToolFailure("The match has no value.") }
  }

  /**
   * The number of the one contact [said] names. [rows] are name, number and contact id. Someone called exactly that wins
   * over longer names; two people with one name are never mixed up, but one person's first number stands for them.
   */
  fun contactNumber(said: String, rows: List<List<String?>>): String {
    val named = rows.filter { PeopleMatcher.words(it[0].orEmpty()) == PeopleMatcher.words(said) }.ifEmpty { rows }
    val people = named.distinctBy { it[2] }
    val apart = people.filterIndexed { index, one ->
      people.take(index).none { it[0].equals(one[0], ignoreCase = true) && PeopleMatcher.sameNumber(it[1].orEmpty(), one[1].orEmpty()) }
    }
    if (apart.size > 1) throw ToolFailure("Several match: ${apart.take(MAX_NAMES).joinToString { "${it[0]} (${it[1]})" }}. Ask the user which one.")
    return apart.single()[1].orEmpty().ifEmpty { throw ToolFailure("The match has no value.") }
  }

  /** An all-day event starts at midnight UTC, whatever the phone's own time zone. */
  fun eventTime(beginMs: Long, allDay: Boolean, locale: Locale = Locale.getDefault()): String =
    SimpleDateFormat(if (allDay) "EEE d MMM" else "EEE d MMM HH:mm", locale).apply { if (allDay) timeZone = TimeZone.getTimeZone("UTC") }.format(Date(beginMs)) +
      if (allDay) " (all day)" else ""

  /** Contacts as `Name: number` lines, each person and number once. */
  fun contactLines(rows: List<List<String?>>): String =
    cut(rows.distinctBy { row -> row.map { it.orEmpty().filter(Char::isLetterOrDigit).lowercase() } }
      .joinToString("\n") { "${it[0].orEmpty()}: ${it[1].orEmpty()}" })

  /** The [what] the model wrote, as a known kind or a content:// address. */
  fun kind(what: String): AndroidDataKind? {
    val word = what.trim().lowercase()
    AndroidData.named(word)?.let { return it }
    if (word.startsWith("content://")) return null
    return AndroidData.all.firstOrNull { word in it.words }
      ?: throw ToolInputException("what must be ${AndroidData.all.joinToString { it.what }} or a content:// address, got \"$what\"")
  }
}

class QueryConnector(private val context: Context) : Connector {
  override val id = "data"
  override val title = "Phone data"
  override val description =
    "Reads the phone's contacts and calendar, and data other apps share, so a tool can look something up, like a " +
      "contact's number. Contacts need Contacts access, the calendar needs Calendar access."
  override val onByDefault = true

  override val tools = listOf(Tool(QueryTools.readData) { read(it) })

  private suspend fun read(arguments: ToolArguments): String = withContext(Dispatchers.IO) {
    val what = arguments.text("what")
    val find = arguments.textOrNull("find")
    val one = arguments.yesNoOrNull("one") == true
    val limit = (arguments.wholeNumberOrNull("limit") ?: QueryTools.MAX_ROWS).coerceIn(1, QueryTools.MAX_ROWS).toInt()
    try {
      when (QueryTools.kind(what)) {
        AndroidData.contacts -> contacts(find, one, limit)
        AndroidData.calendar -> calendar(find, one, limit)
        else -> address(what, arguments.textListOrEmpty("columns").ifEmpty { null }, one, limit)
      }
    } catch (e: SecurityException) {
      throw ToolFailure(
        "This app isn't allowed to read $what. Contacts and Calendar need the user's OK once, in the Tools tab under What it can reach.",
        e,
      )
    } catch (e: IllegalArgumentException) {
      if (e is ToolInputException) throw e
      throw ToolInputException("$what didn't take that: ${e.message}")
    }
  }

  private fun contacts(find: String?, one: Boolean, limit: Int): String {
    if (one && find == null) throw ToolInputException("Say whose in find, like Mom.")
    val uri = if (find == null) Uri.parse("content://com.android.contacts/data/phones")
    else Uri.parse("content://com.android.contacts/data/phones/filter/" + Uri.encode(find))
    val rows = rows(uri, arrayOf("display_name", "data1", "contact_id"), null, null, "display_name ASC, is_super_primary DESC", if (one) QueryTools.MAX_ROWS.toInt() else limit)
    if (rows.isEmpty()) throw ToolFailure(if (find == null) "There are no contacts with a number." else "No contact matches \"$find\".")
    return if (one) QueryTools.contactNumber(find.orEmpty(), rows) else QueryTools.contactLines(rows.map { it.take(2) })
  }

  private fun calendar(find: String?, one: Boolean, limit: Int): String {
    val now = System.currentTimeMillis()
    val until = now + (if (find == null) WEEK_MS else MONTH_MS)
    val uri = Uri.parse("content://com.android.calendar/instances/when/$now/$until")
    val rows = rows(uri, arrayOf("title", "begin", "allDay"), find?.let { "title LIKE ?" }, find?.let { arrayOf("%$it%") }, "begin ASC", limit)
    if (rows.isEmpty()) throw ToolFailure(if (find == null) "Nothing is on the calendar in the next 7 days." else "No event in the next 30 days matches \"$find\".")
    val lines = rows.map { row -> listOf(row[0].orEmpty(), "${row[0].orEmpty()}, ${row[1]?.toLongOrNull()?.let { QueryTools.eventTime(it, allDay = row[2] == "1") }.orEmpty()}") }
    return if (one) QueryTools.single(lines) else QueryTools.cut(lines.joinToString("\n") { it[1] })
  }

  private fun address(address: String, columns: List<String>?, one: Boolean, limit: Int): String {
    val uri = Uri.parse(address)
    if (uri.authority.orEmpty().startsWith(context.packageName)) throw ToolInputException("This app's own data can't be read this way.")
    val (names, rows) = context.contentResolver.query(uri, columns?.toTypedArray(), null, null, null)?.use { cursor ->
      cursor.columnNames.toList() to read(cursor, limit)
    } ?: throw ToolFailure("Nothing answers at $address.")
    if (rows.isEmpty()) throw ToolFailure("Nothing found at $address.")
    return if (one) QueryTools.single(rows) else QueryTools.render(names, rows)
  }

  private fun rows(uri: Uri, columns: Array<String>, selection: String?, args: Array<String>?, order: String, limit: Int): List<List<String?>> =
    context.contentResolver.query(uri, columns, selection, args, order)?.use { read(it, limit) } ?: emptyList()

  private fun read(cursor: Cursor, limit: Int): List<List<String?>> = buildList {
    while (size < limit && cursor.moveToNext()) {
      add((0 until cursor.columnCount).map { index -> if (cursor.getType(index) == Cursor.FIELD_TYPE_BLOB) "(binary)" else cursor.getString(index) })
    }
  }.distinct()

  private companion object {
    const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    const val MONTH_MS = 30L * 24 * 60 * 60 * 1000
  }
}
