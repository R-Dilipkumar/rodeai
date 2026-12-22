package io.github.rdilipkumar.companion.voice

/**
 * Models write actions in many ways: <deep breath>, *sighs*, (laughs softly). A voice would read those
 * out as words, so they become the plain <sigh>, <laugh> or <breath> tags, or go away if there's no
 * sound for them. Whether the tags are then used depends on the voice and on Settings.
 */
object StageDirections {
  private const val MAX_WORDS = 5
  private val marked = Regex("""<([^<>]{1,40})>|\*([^*]{1,40})\*|\(([^()]{1,40})\)""")
  // Whole words, so "(humidity 70%)" and "(The Beatles)" are still read out.
  private val silentActions = Regex(
    "\\b(?:smil(?:es?|ing)|grin(?:s|ning)?|paus(?:es?|ing)|nod(?:s|ding)?|wink(?:s|ing)?|shrug(?:s|ging)?|clears|whisper(?:s|ing)?|gasp(?:s|ing)?|hum(?:s|ming)?|beat|silence)\\b",
  )
  private val breath = Regex("breath(?:s|e|es|ing)?\\b|\\b(?:in|ex)hal")

  fun normalize(text: String): String = marked.replace(text) { match ->
    val isAngle = match.groupValues[1].isNotEmpty()
    val content = match.groupValues.drop(1).first { it.isNotEmpty() }.lowercase().trim()
    val isShort = content.split(' ').size <= MAX_WORDS
    val sound = soundIn(content)
    when {
      sound != null && isShort -> "<$sound>"
      isAngle -> ""
      isShort && silentActions.containsMatchIn(content) -> ""
      else -> match.value  // ordinary brackets or *emphasis*, part of what's being said
    }
  }

  private fun soundIn(content: String): String? = when {
    "sigh" in content -> "sigh"
    "laugh" in content || "chuckl" in content || "giggl" in content || "haha" in content -> "laugh"
    breath.containsMatchIn(content) -> "breath"
    else -> null
  }
}
