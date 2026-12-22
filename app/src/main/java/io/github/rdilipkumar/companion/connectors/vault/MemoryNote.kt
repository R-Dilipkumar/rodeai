package io.github.rdilipkumar.companion.connectors.vault

/**
 * The one memory note the model always sees: `Harness/Memory.md`, plain Markdown with a heading per section
 * and one `- ` line per memory. People can edit it in Obsidian; anything outside the known sections is kept.
 */
object MemoryNote {
  const val PATH = "Harness/Memory.md"
  const val OLD_FACTS_PATH = "Harness/Core.md"
  const val TITLE = "# Memory"
  const val OTHER = "Other"
  val SECTIONS = listOf("About you", "People", "Preferences", "Places", "Dates", "Projects", OTHER)

  data class Line(val section: String, val text: String)

  fun empty(): String = buildString {
    append(TITLE).append("\n\nWhat the assistant remembers about you. Edit or delete any line; it reads this note in every chat.\n")
    SECTIONS.forEach { append("\n## ").append(it).append("\n") }
  }

  fun lines(note: String): List<Line> {
    var section = OTHER
    return note.lines().mapNotNull { raw ->
      val line = raw.trimEnd()
      when {
        line.startsWith("## ") -> {
          section = line.removePrefix("## ").trim()
          null
        }
        line.startsWith("- ") && line.length > 2 -> Line(section, line.removePrefix("- ").trim())
        else -> null
      }
    }
  }

  /** The section a model's choice names, matched loosely; unknown ones go to Other. */
  fun section(said: String?): String {
    val key = said?.trim()?.lowercase().orEmpty()
    if (key.isEmpty()) return OTHER
    return SECTIONS.firstOrNull { it.lowercase() == key }
      ?: SECTIONS.firstOrNull { key in it.lowercase() || it.lowercase().removePrefix("about ") in key }
      ?: OTHER
  }

  /** "The user's favourite colour is teal" and "My favorite color is blue" both have the subject "favourite colour". */
  fun subject(fact: String): String {
    val text = fact.lowercase().replace(Regex("\\(\\d{4}-\\d{2}-\\d{2}\\)\\s*$"), "").trim().trimEnd('.')
    val head = Regex("^(.+?)\\s+(is|are|was|were|=|:)\\s+").find(text)?.groupValues?.get(1) ?: return ""
    return head
      .replace(Regex("^(the user's|the user|user's|my|your|his|her|their)\\s+"), "")
      .replace("favorite", "favourite").replace("color", "colour")
      .trim()
  }

  private val whoOrNothing = setOf(
    "the user", "user", "i", "you", "he", "she", "they", "we", "it", "this", "that", "these", "those", "there", "here",
    "mom", "mum", "mother", "dad", "father", "parents", "sister", "brother", "wife", "husband", "son", "daughter", "partner", "friend", "boss",
  )

  /** A fact about a whole person ("The user is vegetarian") says one of many things, so a second one mustn't replace the first. */
  fun isWhoOrNothing(head: String): Boolean =
    head.trim().lowercase().let { it in whoOrNothing || it.replace(Regex("^(my|your|his|her|their|the user's|user's)\\s+"), "") in whoOrNothing }

  /** Adds [fact] under [section], replacing a line about the same subject. Returns the new note and the line it replaced. */
  fun withFact(note: String, section: String, fact: String, date: String): Pair<String, String?> {
    val clean = fact.replace(Regex("\\s+"), " ").trim().trimEnd('.')
    val newLine = "- $clean ($date)"
    val subject = subject(clean).takeUnless(::isWhoOrNothing).orEmpty()
    val lines = note.lines().toMutableList()
    if (subject.isNotEmpty()) {
      val same = lines.indexOfFirst { it.startsWith("- ") && subject(it.removePrefix("- ")) == subject }
      if (same >= 0) {
        val old = lines[same].removePrefix("- ")
        if (old.substringBeforeLast(" (").trimEnd('.').equals(clean, ignoreCase = true)) return note to old
        lines[same] = newLine
        return lines.joinToString("\n") to old
      }
    }
    if (lines.any { it.startsWith("- ") && it.removePrefix("- ").substringBeforeLast(" (").equals(clean, ignoreCase = true) }) {
      return note to clean
    }
    var heading = lines.indexOfFirst { it.trim() == "## $section" }
    if (heading < 0) {
      while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
      lines += listOf("", "## $section")
      heading = lines.lastIndex
    }
    var insertAt = heading + 1
    while (insertAt < lines.size && !lines[insertAt].startsWith("## ")) insertAt++
    while (insertAt > heading + 1 && lines[insertAt - 1].isBlank()) insertAt--
    lines.add(insertAt, newLine)
    return lines.joinToString("\n").let { if (it.endsWith("\n")) it else "$it\n" } to null
  }

  /** Removes every line about [subjectOrText]. Returns the new note and the lines removed. */
  fun without(note: String, subjectOrText: String): Pair<String, List<String>> {
    val wanted = subjectOrText.lowercase().trim().replace("favorite", "favourite").replace("color", "colour")
    // "my locker code" and "Locker code" are one thing, as they are in the search index.
    val key = MemorySearchQuery.normalizeKey(subjectOrText)
    val removed = mutableListOf<String>()
    val kept = note.lines().filter { line ->
      if (!line.startsWith("- ")) return@filter true
      val text = line.removePrefix("- ")
      val match = key.isNotEmpty() && MemorySearchQuery.normalizeKey(subject(text)) == key || subject(text) == wanted || text.lowercase() == wanted || text.substringBeforeLast(" (").lowercase() == wanted
      if (match) removed += text
      !match
    }
    return kept.joinToString("\n") to removed
  }

  private val date = Regex("\\((\\d{4}-\\d{2}-\\d{2})\\)\\s*$")

  /** What goes first when the note is too long: who the user is and how they want things, then the newest, then app names Rodeai noted itself. */
  private fun rank(line: Line): Int = when {
    line.section == "About you" || line.section == "Preferences" -> 0
    " app package is " in line.text -> 2
    else -> 1
  }

  /** The note as the model reads it: only sections with lines, the ones that matter most kept when it's too long. */
  fun forPrompt(note: String, maxChars: Int): String? {
    val all = lines(note)
    if (all.isEmpty()) return null
    val byWorth = all.withIndex().sortedWith(
      compareBy<IndexedValue<Line>> { rank(it.value) }.thenByDescending { date.find(it.value.text)?.groupValues?.get(1).orEmpty() }.thenByDescending { it.index },
    )
    var length = 0
    val kept = byWorth.filter { (_, line) ->
      val fits = length + line.text.length + 3 <= maxChars
      if (fits) length += line.text.length + 3
      fits
    }.sortedBy { it.index }.map { it.value }
    if (kept.isEmpty()) return null
    return buildString {
      append("What you remember about the user (from their memory note):")
      kept.groupBy { it.section }.forEach { (section, lines) ->
        append("\n").append(section).append(":")
        lines.forEach { append("\n- ").append(it.text) }
      }
    }
  }

  /** Builds the first Memory.md, moving the facts from the old Core.md into Other. */
  fun migrated(oldFacts: String?): String {
    val facts = oldFacts?.lines()?.filter { it.startsWith("- ") }.orEmpty()
    if (facts.isEmpty()) return empty()
    val lines = empty().lines().toMutableList()
    val other = lines.indexOf("## $OTHER")
    lines.addAll(other + 1, facts)
    return lines.joinToString("\n")
  }
}
