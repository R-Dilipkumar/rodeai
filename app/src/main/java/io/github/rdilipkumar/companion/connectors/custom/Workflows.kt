package io.github.rdilipkumar.companion.connectors.custom

import io.github.rdilipkumar.companion.agent.ToolRunner
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolResults
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.connectors.apps.Doors
import io.github.rdilipkumar.companion.connectors.apps.Links
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class WorkflowStep(val tool: String, val values: Map<String, String> = emptyMap())

object Workflows {
  const val MAX_STEPS = 10
  private const val MAX_DEPTH = 3
  private const val STEP_RESULT_CHARS = 1500
  private const val RESULT_CHARS = 3000
  private val stepLine = Regex("\\nStep \\d+ \\w+: ")

  /** Whether a failed tool's error also holds what its earlier steps gave back. */
  fun repeatsSteps(error: String): Boolean = stepLine.containsMatchIn(error)

  private val placeholder = Regex("\\{([^{}]*)\\}")
  /** In a shell command, awk's {print $2} and the shell's ${name} aren't blanks. */
  private val shellPlaceholder = Regex("(?<!\\$)\\{([a-z][a-z0-9_]{0,29})\\}")

  private fun blanksIn(tool: String, key: String): Regex = if (tool == "shell" && key == "command") shellPlaceholder else placeholder

  private fun blanks(step: WorkflowStep): List<String> =
    step.values.flatMap { (key, value) -> blanksIn(step.tool, key).findAll(value).map { it.groupValues[1] }.toList() }

  private val stepRef = Regex("step([1-9][0-9]?)")
  private val builtInValues = setOf("today", "now")
  private val keyAt = Regex("(?:^|\\s)([a-z_][a-z0-9_]*)=")

  // `tool key=value key=value`: a value runs up to the next ` key=`, or is "quoted" when it holds one itself.
  fun parseStep(line: String): WorkflowStep {
    val text = line.trim()
    val tool = text.substringBefore(' ').trim()
    if (tool.isEmpty()) throw ToolInputException("a step is empty")
    val rest = text.substringAfter(' ', "")
    val values = linkedMapOf<String, String>()
    var at = 0
    while (at < rest.length) {
      val key = keyAt.find(rest, at) ?: break
      if (values.isEmpty() && rest.substring(0, key.range.first).isNotBlank()) break
      val start = key.range.last + 1
      if (rest.startsWith("\"", start)) {
        val (value, end) = quoted(rest, start) ?: throw ToolInputException("step \"$text\": a quote is never closed")
        values[key.groupValues[1]] = value
        at = end
      } else {
        val next = keyAt.find(rest, start)
        val end = next?.range?.first ?: rest.length
        values[key.groupValues[1]] = unbracket(rest.substring(start, end).trim())
        at = end
      }
    }
    if (values.isEmpty() && rest.isNotBlank()) throw ToolInputException("step \"$text\": write its values as key=value")
    return WorkflowStep(tool, values)
  }

  /** The value in quotes from [start] and where it ends. A quote inside it is written \", or left as it is when more of the value follows. */
  private fun quoted(text: String, start: Int): Pair<String, Int>? {
    val value = StringBuilder()
    var at = start + 1
    while (at < text.length) {
      val next = text.getOrNull(at + 1)
      when {
        text[at] == '\\' && (next == '"' || next == '\\') -> {
          value.append(next)
          at += 2
        }
        text[at] == '"' && (next == null || keyAt.matchesAt(text, at + 1) || text.substring(at + 1).isBlank()) -> return value.toString() to at + 1
        else -> value.append(text[at++])
      }
    }
    return null
  }

  /** One step per line, except where a quoted value goes on over several lines. */
  fun parseSteps(text: String): List<WorkflowStep> {
    val steps = mutableListOf<WorkflowStep>()
    var open = ""
    for (line in text.lines()) {
      val soFar = if (open.isEmpty()) line else "$open\n$line"
      if (soFar.isBlank()) continue
      open = if (openingQuote.containsMatchIn(soFar) && !closed(soFar)) soFar else ""
      if (open.isEmpty()) steps += parseStep(soFar)
    }
    if (open.isNotEmpty()) steps += parseStep(open)
    return steps
  }

  private val openingQuote = Regex("(?:^|\\s)[a-z_][a-z0-9_]*=\"")

  private fun closed(step: String): Boolean = try {
    parseStep(step)
    true
  } catch (_: ToolInputException) {
    false
  }

  /** `[a=1, "b=2"]` as a small model writes a list becomes `a=1,b=2`, the way the call that worked holds it. */
  fun unbracket(value: String): String {
    if (value.length < 2 || !value.startsWith('[') || !value.endsWith(']') || value.startsWith("[ ")) return value
    return value.substring(1, value.length - 1).split(',').map { it.trim().removeSurrounding("\"").trim() }.filter { it.isNotEmpty() }.joinToString(",")
  }

  fun formatStep(step: WorkflowStep): String =
    (listOf(step.tool) + step.values.map { (key, value) -> "$key=${if (needsQuotes(value)) "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else value}" })
      .joinToString(" ")

  private fun needsQuotes(value: String) = keyAt.containsMatchIn(" $value") || '"' in value || '\n' in value || value.startsWith('[')

  fun valuesUsed(steps: List<WorkflowStep>): List<String> =
    steps.flatMap(::blanks)
      .filter { it !in builtInValues && !stepRef.matches(it) }
      .distinct()

  fun problems(steps: List<WorkflowStep>): List<String> = buildList {
    if (steps.isEmpty()) add("A tool needs at least one step.")
    if (steps.size > MAX_STEPS) add("A tool can have at most $MAX_STEPS steps.")
    steps.forEachIndexed { index, step ->
      if (step.tool.isBlank()) add("Step ${index + 1} names no tool.")
      blanks(step)
        .mapNotNull { stepRef.matchEntire(it)?.groupValues?.get(1)?.toInt() }
        .filter { it > index }
        .forEach { add("Step ${index + 1} uses {step$it}, which hasn't run yet.") }
    }
  }

  suspend fun run(workflow: CustomTool, values: Map<String, String>, runStep: suspend (ToolCall) -> String): String {
    val depth = currentCoroutineContext()[Depth]?.value ?: 0
    if (depth >= MAX_DEPTH) throw ToolFailure("Tools call each other too deep (more than $MAX_DEPTH), so ${workflow.name} stopped.")
    val results = mutableListOf<String>()
    val lines = mutableListOf<String>()
    withContext(Depth(depth + 1)) {
      for ((index, step) in workflow.steps.withIndex()) {
        val filled = step.values.mapValues { (key, value) -> fill(blanksIn(step.tool, key), value, values, results, encoderFor(step.tool, key, value)) }
        val result = runStep(ToolCall(step.tool, filled))
        val shown = ToolResults.forHistory(result).take(STEP_RESULT_CHARS)
        lines += "Step ${index + 1} ${step.tool}: $shown"
        if (ToolRunner.isRefused(result)) {
          // Reads as the user's no to the whole tool, so the reply can't claim it was done.
          throw ToolFailure("${ToolRunner.REFUSED.removePrefix(ToolRunner.ERROR).trim()} ${workflow.name} stopped at step ${index + 1} (${step.tool}).")
        }
        if (ToolRunner.failed(result)) {
          throw ToolFailure("${workflow.name} stopped at step ${index + 1} (${step.tool}): ${result.removePrefix(ToolRunner.ERROR).trim()}\n${lines.dropLast(1).joinToString("\n")}".trim())
        }
        results += result
      }
    }
    return lines.joinToString("\n").take(RESULT_CHARS)
  }

  private fun fill(blank: Regex, text: String, values: Map<String, String>, results: List<String>, encode: (String) -> String): String =
    blank.replace(text) { match ->
      val name = match.groupValues[1]
      encode(
        when {
          name == "today" -> LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
          name == "now" -> LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
          stepRef.matches(name) -> results.getOrNull(name.removePrefix("step").toInt() - 1)?.let { ToolResults.forHistory(it).trim() }
            ?: throw ToolInputException("{$name} isn't there yet")
          else -> values[name] ?: throw ToolInputException("$name is missing")
        },
      )
    }

  /**
   * How a value goes into a step: inside a link it's encoded, so a name with & or / can't change the link; inside a
   * shell command it's quoted as one word, so it can't add words to the command.
   */
  fun encoderFor(tool: String, key: String, template: String): (String) -> String = when {
    tool == "do" && key == "target" && Doors.schemeOf(template) != null -> Links::encode
    tool == "shell" && key == "command" -> ::shellWord
    else -> { value -> value }
  }

  private fun shellWord(value: String): String = when {
    value.isNotEmpty() && value.none { it.isWhitespace() || it in "'\"\\;&|<>()\$`*?[]{}#~" } -> value
    '\'' !in value -> "'$value'"
    '"' !in value -> "\"$value\""
    else -> throw ToolInputException("a value for a shell command can't hold both kinds of quotes")
  }

  /**
   * The steps that haven't worked in this chat yet: each step must match a call in [tried] that worked, with every
   * value the same except where the step has a {blank} or an earlier step's result.
   */
  fun untried(steps: List<WorkflowStep>, tried: List<ToolCall>): List<Int> =
    steps.indices.filter { index -> tried.none { call -> matches(steps[index], call) } }

  /** The newest call of the step's tool that worked, written as a step, so a wrong value can be copied right. */
  fun workedCallLike(step: WorkflowStep, tried: List<ToolCall>): String? =
    tried.lastOrNull { it.name == step.tool }?.let { call ->
      formatStep(WorkflowStep(call.name, call.arguments.mapValues { (_, value) -> if (value is List<*>) value.joinToString(",") else value.toString() }))
    }

  fun matches(step: WorkflowStep, call: ToolCall): Boolean {
    if (step.tool != call.name) return false
    return step.values.all { (key, value) ->
      val called = call.arguments[key]?.let { if (it is List<*>) it.joinToString(",") { item -> item.toString().trim() } else it.toString() } ?: return@all false
      pattern(value, blanksIn(step.tool, key)).matches(commas(called))
    }
  }

  private fun pattern(value: String, blank: Regex): Regex {
    val parts = blank.split(commas(value))
    return Regex(parts.joinToString(".+") { Regex.escape(it) }, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  }

  private fun commas(text: String): String = text.trim().replace(Regex("\\s*,\\s*"), ",")

  private class Depth(val value: Int) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Depth>
  }

  val saveTool = ToolSpec(
    name = "save_tool",
    description = "Saves steps that worked in this chat as a new tool of the user's, so next time one call does them " +
      "all. Write each step as the tool and values that worked, with a {blank} for what changes each time and {step1} " +
      "for what step 1 gave back, like: read_data what=contacts find={name} one=true, then do action=dial target=tel:{step1}.",
    params = listOf(
      ToolParam("name", ParamType.TEXT, "Small letters and _, like call_contact."),
      ToolParam("description", ParamType.TEXT, "One sentence on what it does, like Calls a contact by name."),
      ToolParam("steps", ParamType.TEXT_LIST, "The steps in order, each one line: tool key=value key=value."),
      ToolParam("app", ParamType.TEXT, "The app it mainly uses, like Phone.", required = false),
    ),
    risk = Risk.CHANGE,
    // Its description goes into the instructions of every later chat.
    sendsOut = { true },
  )
}
