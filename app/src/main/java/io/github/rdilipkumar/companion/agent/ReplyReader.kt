package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.GemmaToolFormat

class ReplyReader(private val toolNames: Collection<String> = emptyList()) {
  private val raw = StringBuilder()
  private var shownLength = 0

  val callStarted: Boolean get() = raw.indexOf(GemmaToolFormat.CALL_START) >= 0

  val callFinished: Boolean get() = callText() != null

  fun add(piece: String): String {
    raw.append(piece)
    val visible = visibleText(holdBackUnfinished = true)
    if (mightBePlainCall(visible)) return ""
    return release(visible)
  }

  fun flush(): String = release(visibleText())

  fun visibleText(): String = visibleText(holdBackUnfinished = false)

  /** What the model thought before its reply or call, without the thought marks. */
  fun thoughts(): String {
    val text = raw.toString()
    val found = StringBuilder()
    var at = 0
    while (true) {
      val start = text.indexOf(THINKING_START, at)
      if (start < 0) break
      val end = text.indexOf(THINKING_END, start).let { if (it < 0) text.length else it }
      found.append(text.substring(start + THINKING_START.length, end).removePrefix("thought").trim()).append('\n')
      at = end
    }
    return found.toString().trim()
  }

  fun plainCallName(): String? {
    val lead = MoodTags.strip(visibleText()).trimStart()
    return toolNames.firstOrNull { name ->
      lead.startsWith("$name{") || lead.startsWith("$name(") || lead.startsWith("$name:") ||
        Regex("^${Regex.escape(name)}\\s+[a-z_]+=").containsMatchIn(lead)
    }
  }

  fun callText(): String? {
    val start = raw.indexOf(GemmaToolFormat.CALL_START)
    if (start < 0) return null
    val end = raw.indexOf(GemmaToolFormat.CALL_END, start)
    if (end < 0) return null
    return raw.substring(start + GemmaToolFormat.CALL_START.length, end)
  }

  private fun release(visible: String): String {
    val fresh = if (visible.length > shownLength) visible.substring(shownLength) else ""
    shownLength = maxOf(shownLength, visible.length)
    return fresh
  }

  private fun mightBePlainCall(visible: String): Boolean {
    if (MoodTags.stripWhileWriting(visible.take(shownLength)).isNotBlank()) return false
    val lead = MoodTags.stripWhileWriting(visible).trimStart()
    if (lead.isEmpty()) return false
    return toolNames.any { name ->
      listOf("$name{", "$name(", "$name:").any { opening -> opening.startsWith(lead) || lead.startsWith(opening) } ||
        // "name key=value": hold back only while what follows the name could still become key=.
        Regex("^${Regex.escape(name)}(\\s+[a-z_]*)?$|^${Regex.escape(name)}\\s+[a-z_]+=").containsMatchIn(lead)
    }
  }

  private fun visibleText(holdBackUnfinished: Boolean): String {
    val said = withoutThinking(raw.toString())
    val callStart = said.indexOf(GemmaToolFormat.CALL_START)
    var text = if (callStart >= 0) said.substring(0, callStart) else said
    if (holdBackUnfinished && callStart < 0) {
      val lastOpen = text.lastIndexOf('<')
      if (lastOpen >= 0 && unfinishedMarker.matches(text.substring(lastOpen))) {
        text = text.substring(0, lastOpen)
      }
    }
    return text.replace(controlMarker, "")
  }

  private companion object {
    // Gemma 4 can think even when not asked to (abliterated builds do): its thoughts are not part of the reply.
    const val THINKING_START = "<|channel>"
    const val THINKING_END = "<channel|>"

    fun withoutThinking(text: String): String {
      var rest = text
      val kept = StringBuilder()
      while (true) {
        val start = rest.indexOf(THINKING_START)
        if (start < 0) return kept.append(rest).toString()
        kept.append(rest, 0, start)
        val end = rest.indexOf(THINKING_END, start)
        if (end < 0) return kept.toString()
        rest = rest.substring(end + THINKING_END.length)
      }
    }

    val controlMarker = Regex("""<\|[^<>]{0,30}>|<[^<>|]{0,30}\|>""")
    val unfinishedMarker = Regex("""<\|?[\w"|]{0,30}""")
  }
}
