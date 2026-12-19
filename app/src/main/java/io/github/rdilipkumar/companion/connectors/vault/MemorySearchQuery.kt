package io.github.rdilipkumar.companion.connectors.vault

import kotlin.math.min

/** Query normalization, synonym folding, AND->OR FTS5 builders, and lightweight hybrid scoring. */
object MemorySearchQuery {
  private val synonyms = mapOf(
    "favorite" to "favourite",
    "color" to "colour",
    "colors" to "colours",
    "mom" to "mother",
    "mum" to "mother",
    "dad" to "father",
    "wifi" to "wi-fi",
    "dnd" to "do not disturb",
    "pkg" to "package",
    "bday" to "birthday",
    "tel" to "phone",
    "number" to "number",
  )

  private val exactQuestionLead = Regex(
    """^(?:what(?:'s| is| are| was| were)?|who(?:'s| is| are)?|where(?:'s| is| are)?|when(?:'s| is| was)?|which|tell me|do you know|can you tell me)\s+(?:my|the|our|their|his|her)?\s*""",
    RegexOption.IGNORE_CASE,
  )

  fun normalizeKey(text: String): String =
    foldSynonyms(text.lowercase())
      .replace(Regex("""\([^)]*\)\s*$"""), "")
      .replace(Regex("""^(?:the user's|the user|user's|my|your|his|her|their)\s+"""), "")
      .replace(Regex("""[^a-z0-9\s'-]+"""), " ")
      .replace(Regex("""\s+"""), " ")
      .trim()

  /** Strips question lead-ins to extract a likely exact subject ("what is my favourite colour?" -> "favourite colour"). */
  fun extractQuestionSubject(query: String): String =
    normalizeKey(query.trim().trimEnd('?', '.', '!').replace(exactQuestionLead, ""))

  fun foldSynonyms(text: String): String {
    var out = text.lowercase()
    synonyms.forEach { (from, to) ->
      out = out.replace(Regex("""\b${Regex.escape(from)}\b"""), to)
    }
    return out
  }

  /** Normalized content tokens (keeps digits/short identifiers when useful). */
  fun tokens(query: String): List<String> = SearchWords.of(foldSynonyms(query))

  fun ftsAndQuery(query: String): String? =
    tokens(query).takeIf { it.isNotEmpty() }?.joinToString(" AND ") { "\"$it\"*" }

  fun ftsOrQuery(query: String): String? =
    tokens(query).takeIf { it.isNotEmpty() }?.joinToString(" OR ") { "\"$it\"*" }

  fun jaccard(a: String, b: String): Double {
    val ta = tokens(a).toSet()
    val tb = tokens(b).toSet()
    if (ta.isEmpty() || tb.isEmpty()) return 0.0
    val inter = ta.intersect(tb).size.toDouble()
    return inter / ta.union(tb).size.toDouble()
  }

  fun factScore(bm25Positive: Double, salience: Double, accessCount: Int, lastUsedMs: Long, nowMs: Long): Double {
    val days = ((nowMs - lastUsedMs).coerceAtLeast(0L)).toDouble() / 86_400_000.0
    val recency = 1.0 / (1.0 + days / 90.0)
    val freq = 1.0 + 0.1 * min(accessCount, 10)
    return bm25Positive.coerceAtLeast(0.01) * (0.5 + 0.5 * salience.coerceIn(0.0, 1.0)) * recency * freq
  }

  fun recipeScore(bm25Positive: Double, reliability: Double, active: Boolean): Double =
    if (!active) 0.0 else bm25Positive.coerceAtLeast(0.01) * reliability.coerceIn(0.05, 1.0)
}
