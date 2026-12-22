package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.connectors.custom.CustomAction
import io.github.rdilipkumar.companion.connectors.custom.CustomParam
import io.github.rdilipkumar.companion.connectors.custom.CustomTool
import io.github.rdilipkumar.companion.connectors.custom.WorkflowStep
import io.github.rdilipkumar.companion.connectors.people.CallTools
import io.github.rdilipkumar.companion.connectors.people.PeopleMatcher
import io.github.rdilipkumar.companion.connectors.people.Person
import kotlin.math.abs

/** Who was called in a recording. [word] is what the user calls them, like "mom". */
data class Called(val word: String, val person: Person, val number: String)

/** A recording made into a tool, waiting for the user's yes. */
data class Draft(
  val title: String,
  /** Null when there's nothing to run; [problem] says why. */
  val tool: CustomTool?,
  val summary: List<String>,
  val steps: List<RecordedStep>,
  /** What the script has to bring about, for checking it; null for a call, which is never tried without the user. */
  val story: Story? = null,
  val called: Called? = null,
  /** More than one contact has the number that was called: the user says which. */
  val whoWasIt: List<Called> = emptyList(),
  val problem: String? = null,
  /** The values it was recorded with, to try it. */
  val example: Map<String, String> = emptyMap(),
)

object ToolMaker {
  private const val BLANK = "name"
  private const val NAMED_OFF_S = 45
  private const val WHOLE_OFF_S = 10
  private val smallWords = setOf("my", "the", "a", "an", "for", "to", "of", "me")
  private val outgoing = Regex("number=([^,]+),.*type=2")
  private val lasting = Regex("(\\d+|[a-z]+)[ -]?(hour|minute|min|second|sec)s?\\b", RegexOption.IGNORE_CASE)
  private val numberWords = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
    .withIndex().associate { (number, word) -> word to number } + mapOf("fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "sixty" to 60)

  /** The number that was called while recording, from the phone's own call history; null when nobody was. */
  fun calledNumber(changes: List<Change>): String? = changes.filter { it.kind == "phone call" }.firstNotNullOfOrNull { outgoing.find(it.after)?.groupValues?.get(1) }

  fun draftCall(title: String, steps: List<RecordedStep>, number: String, people: List<Person>, takenNames: Set<String>): Draft {
    val owners = people.filter { person -> person.numbers.any { PeopleMatcher.sameNumber(it, number) } }.map { Called(wordFor(title, steps, it), it, number) }
    return when (owners.size) {
      0 -> call(title, steps, Called(number, Person(0, "", number, listOf(number)), number), takenNames).copy(called = null)
      1 -> call(title, steps, owners.single(), takenNames)
      else -> Draft(title, null, emptyList(), steps, whoWasIt = owners)
    }
  }

  /** The tool for a recorded call: no presses, just the person and Android's own call. */
  fun call(title: String, steps: List<RecordedStep>, called: Called, takenNames: Set<String>): Draft {
    val word = called.word
    val hasBlank = PeopleMatcher.words(word).let { it.isNotEmpty() && PeopleMatcher.words(title).containsAll(it) }
    val tool = CustomTool(
      name = nameFor(title, if (hasBlank) PeopleMatcher.words(word) else emptySet(), listOfNotNull(BLANK.takeIf { hasBlank }), takenNames),
      description = if (hasBlank) "Calls a person by name, the way the user showed for $word." else "Calls ${called.person.name}, as the user showed.",
      params = if (hasBlank) listOf(CustomParam(BLANK, "Who to call, like $word.")) else emptyList(),
      steps = listOf(WorkflowStep(CallTools.call.name, mapOf(CallTools.WHO to if (hasBlank) "{$BLANK}" else word))),
    )
    val summary = listOf(
      if (hasBlank) "Calls whoever you name." else "Calls ${called.person.name}.",
      "Finds the contact, then calls. You get 3 seconds to cancel.",
      "For \"$word\" it uses ${called.person.name}, ${called.number}.",
    )
    return Draft(title, tool, summary, steps, called = called, example = if (hasBlank) mapOf(BLANK to word) else emptyMap())
  }

  /** The tool for any other job: the script's [lines], with the parts of the tool's name that can change as blanks. */
  fun script(story: Story, lines: List<String>, takenNames: Set<String>): Draft {
    if (lines.isEmpty()) return Draft(story.title, null, emptyList(), story.steps, story, problem = "No script came out of this recording.")
    val filled = withBlanks(story, lines)
    val tool = CustomTool(
      name = nameFor(story.title, emptySet(), emptyList(), takenNames),
      description = "${story.title.replaceFirstChar(Char::uppercase)}, the way the user showed it." +
        if (filled.example.isEmpty()) "" else " The ${filled.example.keys.joinToString(" and ")} can be different each time.",
      action = CustomAction.SCRIPT,
      template = filled.lines.joinToString("\n"),
      params = filled.example.map { (blank, value) -> CustomParam(blank, "The $blank, like $value.") },
    )
    val summary = PlainWords.changes(story.changes).ifEmpty { listOf("Opens ${story.lastWords.firstOrNull() ?: "the same screen"}.") } +
      filled.example.map { (blank, value) -> if (blank == "text") "You can say something else instead of \"$value\"." else "You can ask for a different number of $blank." }
    return Draft(story.title, tool, summary, story.steps, story, example = filled.example)
  }

  private data class Time(val number: Int, val unit: String, val unitS: Int)

  private fun timeIn(title: String): Time? {
    val match = lasting.find(title) ?: return null
    val number = match.groupValues[1].lowercase().let { it.toIntOrNull() ?: numberWords[it] } ?: return null
    return when (match.groupValues[2].lowercase().take(3)) {
      "hou" -> Time(number, "hours", 3600)
      "min" -> Time(number, "minutes", 60)
      else -> Time(number, "seconds", 1)
    }
  }

  /**
   * A timer's length is worked out from when it will ring, which is some seconds off when the user waited before Stop.
   * The time in the tool's name settles it, or else the whole minute right next to it.
   */
  fun meant(title: String, changes: List<Change>): List<Change> = changes.map { change ->
    val seen = PhoneState.seconds(change.after) ?: return@map change
    val named = timeIn(title)?.let { it.number * it.unitS }?.takeIf { abs(it - seen) <= NAMED_OFF_S }
    val whole = ((seen + 30) / 60 * 60).takeIf { it > 0 && abs(it - seen) <= WHOLE_OFF_S }
    change.copy(after = "in about ${named ?: whole ?: seen} seconds")
  }

  private class Filled(val lines: List<String>, val example: Map<String, String>)

  private fun withBlanks(story: Story, lines: List<String>): Filled {
    val example = linkedMapOf<String, String>()
    var script = lines
    fun swap(value: String, blank: String, written: String, said: String) {
      val whole = Regex("(?<![\\w.])${Regex.escape(value)}(?![\\w.])", RegexOption.IGNORE_CASE)
      if (blank in example || script.none(whole::containsMatchIn)) return
      script = script.map { line -> whole.replace(line) { written } }
      example[blank] = said
    }
    // "5 minute timer" became 300 seconds in the script.
    timeIn(story.title)?.let { (number, blank, times) -> swap("${number * times}", blank, if (times == 1) "{$blank}" else "{$blank*$times}", "$number") }
    val inTitle = PeopleMatcher.words(story.title)
    story.steps.filterIsInstance<Type>().map { it.text }.filter { text -> PeopleMatcher.words(text).let { it.isNotEmpty() && inTitle.containsAll(it) } }
      .forEach { swap(it, "text", "{text}", it) }
    return Filled(script, example)
  }

  /** The part of the tool's name that means the person: what was typed or their own name, when the tool's name has it. */
  private fun wordFor(title: String, steps: List<RecordedStep>, person: Person): String {
    val inTitle = PeopleMatcher.words(title)
    val typed = steps.filterIsInstance<Type>().map { it.text }
    return (typed + person.name).firstOrNull { PeopleMatcher.words(it).isNotEmpty() && inTitle.containsAll(PeopleMatcher.words(it)) }
      ?.lowercase() ?: person.name
  }

  private fun nameFor(title: String, without: Set<String>, with: List<String>, taken: Set<String>): String {
    val words = title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in smallWords && it !in without && it.toIntOrNull() == null }
    val base = (words + with).joinToString("_").filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.trim('_').dropWhile { !it.isLetter() }.take(36).trim('_')
      .let { if (it.length < 2) "recorded_tool" else it }
    return if (base !in taken) base else generateSequence(2) { it + 1 }.map { "${base}_$it" }.first { it !in taken }
  }

  fun plain(step: RecordedStep): String = when (step) {
    is OpenApp -> "Open ${step.app}"
    is Tap -> "Press ${step.spot.label.ifEmpty { step.spot.beside.firstOrNull() ?: step.spot.kind }}"
    is Type -> "Type \"${step.text}\""
    is UnknownTap -> "A press I couldn't name" + (step.maybe?.label?.takeIf { it.isNotEmpty() }?.let { " (maybe $it)" } ?: "")
    is Secret -> "You type your password"
    is Enter -> "Press Enter"
  }
}
