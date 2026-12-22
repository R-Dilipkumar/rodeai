package io.github.rdilipkumar.companion.connectors.vault

/** What has to change in the index so it holds just what the memory note says, after the user edited or deleted lines. */
object MemorySync {
  data class Plan(val new: List<MemoryFact>, val changed: List<MemoryFact>, val gone: List<MemoryFact>)

  fun plan(lines: List<MemoryNote.Line>, indexed: List<MemoryFact>, nowMs: Long): Plan {
    val left = indexed.toMutableList()
    val new = mutableListOf<MemoryFact>()
    val changed = mutableListOf<MemoryFact>()
    val unmatched = lines.mapNotNull { line ->
      val same = left.firstOrNull { plain(it.displayText()) == plain(line.text) }
      if (same != null) left -= same
      line.takeIf { same == null }
    }
    for (line in unmatched) {
      val parsed = MemoryParser.parseFact(line.text, line.section, MemoryFact.SOURCE_USER, nowMs) ?: continue
      val edited = left.firstOrNull { parsed.subject.isNotEmpty() && it.kind == parsed.kind && it.subject == parsed.subject }
      if (edited == null) {
        new += parsed
      } else {
        left -= edited
        changed += edited.copy(value = parsed.value, updatedMs = nowMs)
      }
    }
    return Plan(new, changed, left)
  }

  /** Without the date and the words that differ between the note and the index ("My favorite color", "Favourite colour"). */
  private fun plain(text: String): String = MemorySearchQuery.foldSynonyms(text.replace(Regex("\\s*\\(\\d{4}-\\d{2}-\\d{2}\\)\\s*$"), ""))
    .replace(Regex("^(?:the user's|user's|my|your|his|her|their)\\s+"), "").replace(Regex("\\s+"), " ").trim().trimEnd('.')
}
