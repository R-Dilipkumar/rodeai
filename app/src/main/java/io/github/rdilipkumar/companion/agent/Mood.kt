package io.github.rdilipkumar.companion.agent

/** How a sentence should sound. The model picks one with a tag like [happy] at the start of its reply. */
enum class Mood {
  NEUTRAL, HAPPY, SAD, CALM, EXCITED, PLAYFUL, SERIOUS;

  companion object {
    fun fromTag(tag: String): Mood? = entries.firstOrNull { it.name.equals(tag, ignoreCase = true) }
  }
}

object MoodTags {
  /** [happy], <sigh> or an invented <deep breath>, but not List<String>, 3 < 5 or a [link](address). */
  private val anyTag = Regex("""(\[(?:${Mood.entries.joinToString("|") { it.name }})]|(?<!\w)<[a-z]+(?: [a-z]+){0,4}>)\s*""", RegexOption.IGNORE_CASE)
  private val unfinishedTag = Regex("""(\[[a-z]*|(?<!\w)<[a-z ]{0,40})$""", RegexOption.IGNORE_CASE)

  /** The finished reply as a person should read it. */
  fun strip(text: String): String = text.replace(anyTag, "")

  /** The same while it's still being written: a tag may only have begun. */
  fun stripWhileWriting(text: String): String = strip(text).replace(unfinishedTag, "")
}
