package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.agent.GemmaPrompt
import kotlinx.coroutines.delay

/** One recorded job, as short as it can be told. */
data class Story(
  val title: String,
  val steps: List<RecordedStep>,
  val changes: List<Change>,
  /** The app's screen at the end, and the words on it. */
  val lastScreen: String,
  val lastWords: List<String>,
  /** For each app that was used, the actions it takes from others. */
  val actions: Map<String, List<String>>,
) {
  val apps: Set<String> get() = apps(steps)

  fun tell(): String = buildString {
    append("The job is called: $title\n\nWhat the user did:\n")
    append(steps.mapIndexed { index, step -> "${index + 1}. ${line(step)}" }.ifEmpty { listOf("(nothing)") }.joinToString("\n"))
    append("\n\nWhat changed on the phone:\n")
    append(changes.map { "- $it" }.ifEmpty { listOf("(nothing)") }.joinToString("\n"))
    if (changes.isEmpty()) append("\n\nThe last screen: $lastScreen showing ${lastWords.take(MAX_WORDS).joinToString()}")
    append("\n\nCommands that could fit:\n").append(Commands.fitting(this@Story).joinToString("\n"))
  }

  companion object {
    private const val MAX_WORDS = 8
    private const val MAX_BESIDE_CHARS = 40
    /** A long note that was already in the field would fill the model's memory by itself. */
    const val MAX_TYPED_CHARS = 300

    fun apps(steps: List<RecordedStep>): Set<String> = steps.mapNotNull { step ->
      when (step) {
        is OpenApp -> step.app
        is Tap -> step.spot.app
        is Type -> step.field.app
        is UnknownTap -> step.app
        is Secret -> step.app
        is Enter -> step.app
      }.ifEmpty { null }
    }.toSet()

    private fun line(step: RecordedStep): String = when (step) {
      is OpenApp -> "opened the app ${step.app}"
      is Tap -> "pressed \"${step.spot.label.ifEmpty { step.spot.viewId.substringAfterLast('/') }}\"" +
        if (step.spot.beside.isEmpty()) "" else " (next to: ${step.spot.beside.take(3).joinToString { it.take(MAX_BESIDE_CHARS) }})"
      is Type -> "typed \"${step.text.take(MAX_TYPED_CHARS)}\""
      is UnknownTap -> "pressed something that has no name"
      is Secret -> "typed a password"
      is Enter -> "pressed Enter on the keyboard"
    }

    /**
     * The actions of [all] whose names share words with the job, the closest first: a long list (Settings has over a
     * hundred) stays short. A rare word says more than one many actions have, and where the job ended ([end]) says most.
     */
    fun fitting(all: List<String>, about: String, end: String): List<String> {
      val shared = all.flatMap { words(it).distinct() }.groupingBy { it }.eachCount()
      val (wanted, last) = plainWords(about) to plainWords(end)
      fun score(action: String): Double {
        val own = words(action)
        return own.sumOf { word -> (if (last.any { alike(it, word) }) END_WEIGHT else if (wanted.any { alike(it, word) }) 1.0 else 0.0) / shared.getValue(word) } / own.size
      }
      return all.map { it to score(it) }.filter { it.second > 0 }.sortedByDescending { it.second }.take(MAX_ACTIONS).map { it.first }.ifEmpty { all.take(FEW_ACTIONS) }
    }

    private const val MAX_ACTIONS = 8
    private const val FEW_ACTIONS = 8
    private const val END_WEIGHT = 4.0
    private const val ALIKE_LETTERS = 4
    private fun words(action: String) = action.substringAfterLast('.').lowercase().split('_').filter { it.isNotEmpty() }
    private fun plainWords(text: String) = Regex("\\p{L}{$ALIKE_LETTERS,}").findAll(text.lowercase()).map { it.value }.toSet()

    /** "tether" and "tethering", but not "internet" and "internal". */
    private fun alike(one: String, other: String) = minOf(one.length, other.length) >= ALIKE_LETTERS && (one.startsWith(other) || other.startsWith(one))
  }
}

/** Runs the lines of a script on the phone; gives back what each one said. */
interface ScriptRunner {
  suspend fun run(line: String): String

  suspend fun state(): PhoneState

  /** The words on the screen now. */
  suspend fun words(): List<String>
}

/** A script for the job, and whether the phone then looked the way it did after the recording. */
data class Written(val lines: List<String>, val works: Boolean, val tries: Int, val stillWrong: List<String>, val sure: Boolean = true)

/**
 * What the phone showed after a script. Not [sure]: what the recording made, like a running timer, was still there before
 * the script ran, so another one can't be told apart; then it only counts that no command complained.
 */
data class Checked(val answers: List<String>, val wrong: List<String>, val sure: Boolean = true)

/**
 * Has the model write the script for a recorded job, runs it, and compares the phone with the recording. The phone
 * decides whether it worked, never the model. When it didn't, the model hears what the phone said and tries again.
 */
class ScriptWriter(private val ask: suspend (prompt: String) -> String, private val runner: ScriptRunner, private val readyAgain: suspend () -> Unit = {}) {
  /** The model's first script for [story], not run yet. */
  suspend fun draft(story: Story): List<String> = Commands.certain(story) ?: lines(ask(prompt(listOf(USER to story.tell()))))

  /** Runs the script until the phone shows the result, starting with [first] when there already is one. */
  suspend fun write(story: Story, tries: Int = TRIES, first: List<String>? = null): Written {
    val said = mutableListOf(USER to story.tell())
    var last = Written(emptyList(), works = false, tries = 0, stillWrong = emptyList())
    for (attempt in 1..tries) {
      val lines = if (attempt == 1) first ?: draft(story) else lines(ask(prompt(said)))
      if (lines.isEmpty()) return last
      readyAgain()
      val (answers, wrong, sure) = check(story, lines)
      last = Written(lines, wrong.isEmpty(), attempt, wrong, sure)
      if (wrong.isEmpty()) return last
      said += MODEL to lines.joinToString("\n")
      said += USER to correction(lines, answers, wrong)
    }
    return last
  }

  /** Runs [lines] and returns what each said, and what isn't as it was after the recording. */
  suspend fun check(story: Story, lines: List<String>): Checked {
    val before = runner.state()
    val answers = mutableListOf<String>()
    for (line in lines) {
      val answer = runner.run(line)
      answers += answer
      if (stopped(answer)) break
    }
    val after = runner.state()
    val changes = after.since(before, story.apps)
    if (story.changes.isNotEmpty()) {
      val (already, toSee) = story.changes.partition { before.alreadyHas(it) }
      val complaints = if (already.isEmpty()) emptyList() else answers.filter(complaint::containsMatchIn).map { it.take(MAX_SAID) }
      val wrong = if (toSee.isEmpty()) emptyList() else stillWrong(story.copy(changes = toSee), changes, after.front, emptyList())
      return Checked(answers, wrong + complaints, sure = already.isEmpty())
    }
    // A page can take a while to load.
    repeat(LOOKS - 1) {
      if (stillWrong(story, changes, after.front, runner.words()).isEmpty()) return Checked(answers, emptyList())
      delay(LOOK_AGAIN_MS)
    }
    return Checked(answers, stillWrong(story, changes, after.front, runner.words()))
  }

  companion object {
    const val TRIES = 3
    private const val LOOKS = 5
    private const val LOOK_AGAIN_MS = 1500L
    private const val MAX_LINES = 6
    private const val MAX_SAID = 400
    private const val USER = "user"
    private const val MODEL = "model"
    private val complaint = Regex("error|exception|usage|unable|unknown|not found|invalid|not on the screen|no such|bad |didn't|can't", RegexOption.IGNORE_CASE)
    private val fatalStep = Regex(
      "^(Not on the screen|There's no field to type in|That's a password field|This phone doesn't let the shell|Error: the app's helper|Error: no such app|Error: open takes|" +
        "Enter didn't work|Typing didn't work|Pressing .+ didn't work)",
    )

    /** Whether [answer] says a step wasn't done, so the ones after it would land in the wrong place. */
    fun stopped(answer: String): Boolean = fatalStep.containsMatchIn(answer.trim())

    fun stillWrong(story: Story, changes: List<Change>, front: String, words: List<String>): List<String> {
      if (story.changes.isEmpty()) {
        // A running clock's numbers are never the same twice.
        val wanted = story.lastWords.filter { word -> word.any(Char::isLetter) }.toSet()
        val shared = words.toSet().intersect(wanted).size
        val enough = maxOf(2, wanted.size / 2)
        return if (shared >= enough) emptyList()
        else listOf("the last screen should be ${story.lastScreen} with ${story.lastWords.take(5).joinToString()}, but it is $front with ${words.take(5).joinToString()}")
      }
      val got = changes.associateBy { it.kind }
      return story.changes.mapNotNull { wanted ->
        val now = got[wanted.kind]
        when {
          now == null -> "${wanted.kind} should be ${wanted.after}, but it did not change"
          !PhoneState.same(wanted.after, now.after) -> "${wanted.kind} should be ${wanted.after}, but it is ${now.after}"
          else -> null
        }
      }
    }

    private fun correction(lines: List<String>, answers: List<String>, wrong: List<String>): String {
      val errors = lines.zip(answers).filter { complaint.containsMatchIn(it.second) }.joinToString(" | ") { (line, answer) -> "$line -> $answer" }
      return "That did not do it.\n" + (if (errors.isEmpty()) "" else "The phone said: ${errors.take(MAX_SAID)}\n") +
        "Still wrong: ${wrong.joinToString("; ").take(MAX_SAID)}\nWrite a different script."
    }

    fun prompt(said: List<Pair<String, String>>): String =
      "<|turn>system\n$RULES<turn|>\n" + said.joinToString("") { (who, text) -> "<|turn>$who\n${GemmaPrompt.asText(text)}<turn|>\n" } + "<|turn>model\n"

    /** The commands in the model's answer, without the wrapping a chat model likes to add. */
    fun lines(answer: String): List<String> = answer.lines().map { it.trim().trim('`').trim().removePrefix("adb shell ").removePrefix("$ ") }
      .filter { it.isNotEmpty() && !it.startsWith("#") && it !in setOf("bash", "sh", "shell") }.take(MAX_LINES)

    /** How to read any recording. Nothing in here is about one app: the commands are Android's own. */
    val RULES = """
      You write Android shell scripts. The user showed a job once by hand. Write the script that gets the same result without touching the screen.

      How to read it:
      - "What changed" is the result. Get that same result; it matters more than the presses.
      - "asked to be woken for X in about N seconds" means a timer or reminder of N seconds was started.
      - If nothing changed, the job was to get to the last screen.
      - Leave out detours and anything undone again.

      Under "Commands that could fit" are the commands this phone takes. Pick the one that gets the result, and copy it exactly. Words in CAPITALS are places for values: put in the value from the story. Seconds, hours and minutes are whole numbers.
      Only when no command gets the result, use the lines with open, press and type, in order.

      Answer with only the script: one command per line, at most $MAX_LINES lines, no explanation.
    """.trimIndent()
  }
}
