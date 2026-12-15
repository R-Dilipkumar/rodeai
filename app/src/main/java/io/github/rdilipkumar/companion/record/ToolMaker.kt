package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.connectors.custom.CustomParam
import io.github.rdilipkumar.companion.connectors.custom.CustomTool
import io.github.rdilipkumar.companion.connectors.custom.WorkflowStep
import io.github.rdilipkumar.companion.connectors.people.CallTools
import io.github.rdilipkumar.companion.connectors.people.PeopleMatcher
import io.github.rdilipkumar.companion.connectors.people.Person

/** Who was called in a recording. [word] is what the user calls them, like "mom". */
data class Called(val word: String, val person: Person, val number: String)

/** A recording made into a tool, waiting for the user's yes. */
data class Draft(
  val title: String,
  /** Null when it can't be run yet; [problem] says why. */
  val tool: CustomTool?,
  val summary: List<String>,
  val steps: List<RecordedStep>,
  val called: Called? = null,
  /** More than one contact could have been the one called: the user says which. */
  val whoWasIt: List<Called> = emptyList(),
  val problem: String? = null,
  /** The values it was recorded with, to try it. */
  val example: Map<String, String> = emptyMap(),
)

object ToolMaker {
  private const val BLANK = "name"
  private val smallWords = setOf("my", "the", "a", "an")

  fun draft(title: String, steps: List<RecordedStep>, calledSomeone: Boolean, people: List<Person>, takenNames: Set<String>): Draft {
    if (steps.isEmpty()) return Draft(title, null, emptyList(), steps, problem = "Nothing was recorded.")
    if (!calledSomeone) return Draft(title, null, steps.map(::plain), steps, problem = "So far only calls can be turned into a tool.")
    val candidates = whoWasCalled(title, steps, people)
    return when (candidates.size) {
      0 -> Draft(title, null, steps.map(::plain), steps, problem = "A call was made, but not to anyone in your contacts.")
      1 -> call(title, steps, candidates.single(), takenNames)
      else -> Draft(title, null, steps.map(::plain), steps, whoWasIt = candidates)
    }
  }

  /** The tool for a recorded call: no taps, just the person and Android's own call. */
  fun call(title: String, steps: List<RecordedStep>, called: Called, takenNames: Set<String>): Draft {
    val word = called.word
    val hasBlank = PeopleMatcher.words(title).containsAll(PeopleMatcher.words(word))
    val rest = title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in smallWords && (!hasBlank || it !in PeopleMatcher.words(word)) }
    val tool = CustomTool(
      name = freeName((rest + listOfNotNull(BLANK.takeIf { hasBlank })).joinToString("_"), takenNames),
      description = if (hasBlank) "Calls a person by name, the way the user showed for $word." else "Calls ${called.person.name}, as the user showed.",
      params = if (hasBlank) listOf(CustomParam(BLANK, "Who to call, like $word.")) else emptyList(),
      steps = listOf(WorkflowStep(CallTools.call.name, mapOf(CallTools.WHO to if (hasBlank) "{$BLANK}" else word))),
    )
    val summary = listOfNotNull(
      if (hasBlank) "Call {name}." else "Call ${called.person.name}.",
      "Finds the contact, then calls. You get 3 seconds to cancel.",
      "For \"$word\" it uses ${called.person.name}, ${called.number}.",
    )
    return Draft(title, tool, summary, steps, called, example = if (hasBlank) mapOf(BLANK to word) else emptyMap())
  }

  /** From the last tap back: a number on the row that was tapped tells two contacts with one name apart. */
  private fun whoWasCalled(title: String, steps: List<RecordedStep>, people: List<Person>): List<Called> {
    val taps = steps.filterIsInstance<Tap>().asReversed()
    for (tap in taps) {
      for (text in listOf(tap.spot.label) + tap.spot.beside) {
        val byNumber = PeopleMatcher.numbersIn(text).flatMap { seen ->
          people.mapNotNull { person -> person.numbers.firstOrNull { PeopleMatcher.sameNumber(it, seen) }?.let { person to it } }
        }.distinct()
        if (byNumber.size == 1) return byNumber.map { (person, number) -> Called(wordFor(title, steps, person), person, number) }
      }
    }
    val names = taps.flatMap { it.spot.label.split(" / ") + it.spot.beside }.map(PeopleMatcher::words).toSet()
    return people.filter { PeopleMatcher.words(it.name) in names }
      .flatMap { person -> person.numbers.map { Called(wordFor(title, steps, person), person, it) } }
  }

  /** The part of the tool's name that means the person: what was typed or their own name, when the tool's name has it. */
  private fun wordFor(title: String, steps: List<RecordedStep>, person: Person): String {
    val inTitle = PeopleMatcher.words(title)
    val typed = steps.filterIsInstance<Type>().map { it.text }
    return (typed + person.name).firstOrNull { PeopleMatcher.words(it).isNotEmpty() && inTitle.containsAll(PeopleMatcher.words(it)) }
      ?.lowercase() ?: person.name
  }

  private fun freeName(wanted: String, taken: Set<String>): String {
    val base = wanted.filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.trim('_').dropWhile { !it.isLetter() }.take(36).ifEmpty { "recorded_tool" }
    return if (base !in taken) base else generateSequence(2) { it + 1 }.map { "${base}_$it" }.first { it !in taken }
  }

  fun plain(step: RecordedStep): String = when (step) {
    is OpenApp -> "Open ${step.app}"
    is Tap -> "Tap ${step.spot.label.ifEmpty { step.spot.beside.firstOrNull() ?: step.spot.kind }}"
    is Type -> "Type \"${step.text}\""
    is UnknownTap -> "A tap I couldn't make out" + (step.maybe?.label?.takeIf { it.isNotEmpty() }?.let { " (maybe $it)" } ?: "")
    is Secret -> "You type your password"
  }
}
