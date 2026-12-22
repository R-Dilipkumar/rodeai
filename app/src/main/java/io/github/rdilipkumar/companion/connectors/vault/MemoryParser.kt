package io.github.rdilipkumar.companion.connectors.vault

/** Parses structured facts from plain sentences/answers and spots uncertainty or teaching cues. */
object MemoryParser {
  private val triplePattern = Regex("""^(.+?)\s+(?:is|are|was|were|=|:)\s+(.+)$""", RegexOption.IGNORE_CASE)
  private val usePattern = Regex("""^(?:for|to)\s+(.+?),?\s+use\s+(.+)$""", RegexOption.IGNORE_CASE)
  private val teachingPrefix = Regex(
    """^(?:please\s+)?(?:remember(?:\s+that)?|note(?:\s+that)?|actually[,\s]+|no[,\s]+|FYI[,\s]+|from\s+now\s+on[,\s]+|next\s+time[,\s]+)""",
    RegexOption.IGNORE_CASE,
  )
  private val uncertaintyPattern = Regex(
    """\b(?:don't know|do not know|not sure|no idea|(?:do not|don't) have\b|no information|could not find|couldn't find|found nothing|couldn't find|can't find|don't have that|don't remember|can't remember|i haven't been told|no matching|don't know which|don't know its|tell me what|can you tell me)\b""",
    RegexOption.IGNORE_CASE,
  )
  private val aboutUser = Regex("""\b(?:my|mine|our|i|i'm|i've|me)\b""", RegexOption.IGNORE_CASE)
  /** How a new request, a thank-you or small talk starts, rather than an answer. */
  private val notAnAnswer = Regex(
    """^(?:ok|okay|thanks|thank|never\s?mind|no|nope|yes|yeah|skip|cancel|forget|leave|drop|good|great|nice|cool|fine|hi|hello|hey|bye|sorry|lol|ha(?:ha)*|wow|hmm|oh|well|""" +
      """tell|show|open|play|turn|switch|set|call|text|send|write|give|let|lets|let's|find|search|look|check|start|stop|pause|close|make|create|add|remove|delete|""" +
      """remind|explain|help|sing|say|read|go|take|try|please|you|i\s+(?:want|need|don't|do\s+not|am|have|think|will|just)|i'm|i'll|i've|just)\b""",
    RegexOption.IGNORE_CASE,
  )
  private const val MAX_ANSWER_CHARS = 100
  private val broadMemoryPattern = Regex(
    """\b(?:what do you remember|what do you know about me|tell me about myself|my facts|my preferences|everything you remember)\b""",
    RegexOption.IGNORE_CASE,
  )
  private val questionLead = Regex("""^(?:what|who|where|when|why|how|which|is|are|can|could|do|does|did|will|would|should)\b""", RegexOption.IGNORE_CASE)

  /** Parses a natural fact line into (kind, subject, value, aliases). Returns null for blank input. */
  fun parseFact(raw: String, sectionHint: String? = null, source: String = MemoryFact.SOURCE_USER, nowMs: Long = 0L): MemoryFact? {
    val clean = raw.replace(Regex("""\s+"""), " ")
      .trim()
      .replace(Regex("""\s*\(\d{4}-\d{2}-\d{2}\)\s*$"""), "")
      .trimEnd('.')
    if (clean.isEmpty()) return null
    val body = clean.replace(teachingPrefix, "").trim()
    val candidate = body.ifEmpty { clean }
    val kind = inferKind(candidate, sectionHint)
    val (subject, value) = extractPair(candidate)
    return MemoryFact(
      kind = kind,
      subject = subject,
      value = value,
      aliases = aliasesFor(subject),
      source = source,
      verified = source != MemoryFact.SOURCE_OUTSIDE && source != MemoryFact.SOURCE_IMPORTED,
      salience = if (kind == MemoryFact.KIND_PROFILE || kind == MemoryFact.KIND_PERSON) 0.8 else 0.65,
      createdMs = nowMs,
      updatedMs = nowMs,
      lastUsedMs = nowMs,
    )
  }

  /** Builds a fact directly when Rodeai asked [pendingSubject] and the user answered [reply]. */
  fun fromPendingAnswer(pendingSubject: String, reply: String, nowMs: Long = 0L): MemoryFact? {
    val trimmed = reply.trim()
    if (trimmed.isEmpty() || trimmed.endsWith('?') || questionLead.containsMatchIn(trimmed)) return null
    if (trimmed.length > MAX_ANSWER_CHARS) return null
    val cleaned = trimmed.replace(teachingPrefix, "").trim().replace(Regex("""^(?:it's|it’s|it is|that's|that’s|that is)\s+""", RegexOption.IGNORE_CASE), "").trimEnd('.')
    if (notAnAnswer.containsMatchIn(cleaned)) return null
    val parsed = triplePattern.matchEntire(cleaned)
    val (subject, value) = if (parsed != null) {
      MemorySearchQuery.normalizeKey(parsed.groupValues[1]) to parsed.groupValues[2].trim()
    } else {
      MemorySearchQuery.normalizeKey(pendingSubject) to cleaned
    }
    if (subject.isBlank() || value.isBlank()) return null
    return MemoryFact(
      kind = inferKind("$subject is $value", null),
      subject = subject,
      value = value,
      aliases = aliasesFor(subject),
      source = MemoryFact.SOURCE_USER,
      verified = true,
      salience = 0.75,
      createdMs = nowMs,
      updatedMs = nowMs,
      lastUsedMs = nowMs,
    )
  }

  fun looksUncertain(reply: String): Boolean = uncertaintyPattern.containsMatchIn(reply)

  fun asksAboutMemory(message: String): Boolean = broadMemoryPattern.containsMatchIn(message)

  fun isTeachingCue(message: String): Boolean = teachingPrefix.containsMatchIn(message.trim())

  fun isQuestion(message: String): Boolean = message.trim().let { it.endsWith('?') || questionLead.containsMatchIn(it) }

  /** What the user asked about, kept for 1 turn when Rodeai couldn't answer; null when [userMessage] wasn't a question. */
  fun pendingSubjectFor(userMessage: String): String? {
    if (!isQuestion(userMessage) || !aboutUser.containsMatchIn(userMessage)) return null
    val key = MemorySearchQuery.extractQuestionSubject(userMessage)
    return key.takeIf { it.length in 2..60 }
  }

  private fun extractPair(text: String): Pair<String, String> {
    usePattern.matchEntire(text)?.let { match ->
      return MemorySearchQuery.normalizeKey(match.groupValues[1]) to match.groupValues[2].trim()
    }
    triplePattern.matchEntire(text)?.let { match ->
      val head = if (MemoryNote.isWhoOrNothing(match.groupValues[1])) "" else MemorySearchQuery.normalizeKey(match.groupValues[1])
      val tail = match.groupValues[2].trim()
      if (head.isNotEmpty() && tail.isNotEmpty()) return head to tail
    }
    return MemoryNote.subject(text) to text
  }

  private fun inferKind(text: String, sectionHint: String?): String {
    if (!sectionHint.isNullOrBlank()) return MemoryFact.kindForSection(sectionHint)
    val lower = text.lowercase()
    return when {
      Regex("""\b(package|com\.[a-z0-9_.]+|app id)\b""").containsMatchIn(lower) -> MemoryFact.KIND_DEVICE
      Regex("""\b(birthday|anniversary|deadline|due on|exam|march|april|may|june|july|august|september|october|november|december|january|february)\b""").containsMatchIn(lower) -> MemoryFact.KIND_DATE
      Regex("""\b(mom|mother|dad|father|sister|brother|friend|wife|husband|partner|boss|doctor)\b""").containsMatchIn(lower) -> MemoryFact.KIND_PERSON
      Regex("""\b(prefer|favourite|favorite|like|love|hate|always|never use)\b""").containsMatchIn(lower) -> MemoryFact.KIND_PREFERENCE
      Regex("""\b(live|park|home|office|address|city|floor|level|gym)\b""").containsMatchIn(lower) -> MemoryFact.KIND_PLACE
      Regex("""\b(name is|i am|my name|language|pronoun)\b""").containsMatchIn(lower) -> MemoryFact.KIND_PROFILE
      else -> MemoryFact.KIND_GENERAL
    }
  }

  private fun aliasesFor(subject: String): String {
    val parts = linkedSetOf<String>()
    val us = subject.replace("favourite", "favorite").replace("colour", "color")
    if (us != subject) parts += us
    if ("favourite" in subject) parts += subject.replace("favourite", "favorite")
    if ("colour" in subject) parts += subject.replace("colour", "color")
    if ("mother" in subject) parts += subject.replace("mother", "mom")
    if ("father" in subject) parts += subject.replace("father", "dad")
    if ("wi-fi" in subject) parts += subject.replace("wi-fi", "wifi")
    return parts.joinToString(" | ")
  }
}
