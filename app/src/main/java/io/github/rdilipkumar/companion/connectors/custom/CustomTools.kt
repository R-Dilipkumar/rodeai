package io.github.rdilipkumar.companion.connectors.custom

import io.github.rdilipkumar.companion.agent.tools.Need
import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.connectors.apps.Doors
import io.github.rdilipkumar.companion.connectors.apps.Links
import io.github.rdilipkumar.companion.connectors.shell.ShellPolicy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How a saved tool runs. New tools are always [STEPS]; the other kinds are one-step tools saved by earlier versions. */
@Serializable
enum class CustomAction {
  @SerialName("shell") SHELL,
  @SerialName("link") LINK,
  /** An Android intent, written as an intent: URI. */
  @SerialName("intent") INTENT,
  /** A bash command run in the Termux app. */
  @SerialName("termux") TERMUX,
  /** Steps in order: each runs a built-in tool or another saved tool, and can use the results of the ones before it. */
  @SerialName("workflow") STEPS,
  /** Lines for the phone's shell, plus open, press and type; see PhoneScript. */
  @SerialName("script") SCRIPT,
}

@Serializable
data class CustomParam(val name: String, val description: String)

/** A tool the user or the chat made: [steps] with {blanks} filled in each time it's used. */
@Serializable
data class CustomTool(
  val name: String,
  val description: String,
  val action: CustomAction = CustomAction.STEPS,
  val template: String = "",
  val params: List<CustomParam> = emptyList(),
  /** The app it mainly uses, like Phone; look_inside lists it for that app. */
  val app: String = "",
  val steps: List<WorkflowStep> = emptyList(),
)

object CustomTools {
  const val MAX_PARAMS = 5
  const val MAX_DESCRIPTION_CHARS = 300
  const val MAX_TEMPLATE_CHARS = 500

  private val toolName = Regex("[a-z][a-z0-9_]{1,39}")
  private val paramName = Regex("[a-z][a-z0-9_]{0,29}")
  private val placeholder = Regex("\\{([^{}]*)\\}")
  private val scheme = Regex("[a-z][a-z0-9+.\\-]*")
  private val unsafeSchemes = setOf("file", "content", "intent", "javascript", "data", "android-app", "jar")
  private val json = Json { ignoreUnknownKeys = true }

  fun placeholders(template: String): List<String> = placeholder.findAll(template).map { it.groupValues[1] }.distinct().toList()

  /** Everything wrong with [tool], in plain words; empty when it can be saved. [takenNames] are the other tools' names. */
  fun problems(tool: CustomTool, takenNames: Set<String>): List<String> = buildList {
    if (!toolName.matches(tool.name)) add("The name must be 2 to 40 small letters, digits or _, starting with a letter.")
    if (tool.name in takenNames) add("Another tool is already called ${tool.name}.")
    if (tool.description.isBlank()) add("Say what the tool does: the chat reads this to decide when to use it.")
    if (tool.description.length > MAX_DESCRIPTION_CHARS) add("Keep the description under $MAX_DESCRIPTION_CHARS characters.")
    if (tool.action == CustomAction.STEPS) addAll(Workflows.problems(tool.steps))
    if (tool.action != CustomAction.STEPS && tool.template.isBlank()) add("The command or link is empty.")
    if (tool.action != CustomAction.SCRIPT && tool.template.length > MAX_TEMPLATE_CHARS) add("Keep the command or link under $MAX_TEMPLATE_CHARS characters.")
    if (tool.params.size > MAX_PARAMS) add("A tool can take at most $MAX_PARAMS values.")
    val names = tool.params.map { it.name }
    names.filter { !paramName.matches(it) }.forEach { add("The blank \"$it\" must be small letters, digits or _, starting with a letter.") }
    names.groupBy { it }.filter { it.value.size > 1 }.keys.forEach { add("Two blanks are called $it.") }
    tool.params.filter { it.description.isBlank() }.forEach { add("Say what ${it.name.ifBlank { "each blank" }} is, so the chat knows what to give.") }
    val used = when (tool.action) {
      CustomAction.STEPS -> Workflows.valuesUsed(tool.steps)
      CustomAction.SCRIPT -> scriptBlanks(tool.template)
      else -> placeholders(tool.template)
    }
    used.filter { it !in names }.forEach { add("{$it} is in the ${what(tool)}, but there's no blank called $it.") }
    names.filter { it.isNotBlank() && it !in used }.forEach { add("The blank $it isn't used: put {$it} in the ${what(tool)}.") }
    if (tool.template.isNotBlank()) {
      when (tool.action) {
        CustomAction.SHELL -> addAll(shellProblems(tool.template))
        CustomAction.LINK -> addAll(linkProblems(tool.template))
        CustomAction.INTENT -> addAll(intentProblems(tool.template))
        CustomAction.TERMUX -> addAll(termuxProblems(tool.template))
        CustomAction.STEPS, CustomAction.SCRIPT -> Unit
      }
    }
  }

  private fun what(tool: CustomTool): String = when (tool.action) {
    CustomAction.SHELL, CustomAction.TERMUX -> "command"
    CustomAction.LINK -> "link"
    CustomAction.INTENT -> "intent"
    CustomAction.STEPS -> "steps"
    CustomAction.SCRIPT -> "script"
  }

  private fun intentProblems(template: String): List<String> = when {
    !template.startsWith("intent:") || !template.trimEnd().endsWith(";end") ->
      listOf("An intent is written like intent:#Intent;action=android.intent.action.SEND;type=text/plain;S.android.intent.extra.TEXT={text};package=com.google.android.keep;end")
    "SEL;" in template || ";selector" in template -> listOf("An intent can't carry a second hidden intent (SEL).")
    else -> emptyList()
  }

  private fun termuxProblems(template: String): List<String> =
    if (Regex("'[^']*\\{[^{}]*\\}[^']*'|\"[^\"]*\\{[^{}]*\\}[^\"]*\"").containsMatchIn(template)) {
      listOf("Don't put quotes around a {value}: the app quotes each value itself.")
    } else {
      emptyList()
    }

  /** The intent: URI with each {value} filled in, encoded so a value can't change the intent's shape. */
  fun intentUri(tool: CustomTool, values: Map<String, String>): String = fill(tool.template, values, Links::encode)

  /** The Termux command as one bash line: the template as written, each {value} put in as one single-quoted word. */
  fun termuxCommand(tool: CustomTool, values: Map<String, String>): String =
    fill(tool.template, values) { "'" + it.replace("'", "'\\''") + "'" }

  private fun shellProblems(template: String): List<String> {
    val words = try {
      ShellPolicy.split(template)
    } catch (e: ToolInputException) {
      return listOf("The command can't be used: ${e.message}.")
    }
    return if (placeholder.containsMatchIn(words.first())) listOf("The command's first word must be fixed, not a value.") else emptyList()
  }

  private fun linkProblems(template: String): List<String> {
    val head = template.substringBefore(':')
    return when {
      ':' !in template || !scheme.matches(head) -> listOf("The link must start with its kind, like https:, tel: or geo:.")
      head in unsafeSchemes -> listOf("$head: links can open private files or code, so they can't be used.")
      else -> emptyList()
    }
  }

  private val breaksOut = Regex("[\"'`$\\\\;|&<>(){}\\n\\r]")
  /** `type "…"` and `press "…"` never reach a shell unquoted, so "Guns N' Roses" and "rock & roll" are fine there. */
  private val breaksOutOfText = Regex("[\"`$\\\\;|<>{}\\n\\r]")

  /** The script's lines with each {blank} filled in; {minutes*60} is the number the user gave, times 60. */
  fun script(tool: CustomTool, values: Map<String, String>): List<String> = tool.template.lines().filter { it.isNotBlank() }.map { line ->
    scriptBlank.replace(line) { match ->
      val value = values[match.groupValues[1]] ?: throw ToolInputException("${match.groupValues[1]} is missing")
      val breaks = if (line.startsWith("type ") || line.startsWith("press ")) breaksOutOfText else breaksOut
      if (breaks.containsMatchIn(value)) throw ToolInputException("${match.groupValues[1]} can't hold quotes or signs like $ ; |")
      val times = match.groupValues[2].toIntOrNull() ?: return@replace value
      (value.trim().toIntOrNull() ?: throw ToolInputException("${match.groupValues[1]} must be a whole number, got \"$value\"")).times(times).toString()
    }
  }

  private val scriptBlank = Regex("\\{([a-z][a-z0-9_]*)(?:\\*(\\d+))?\\}")

  fun scriptBlanks(template: String): List<String> = scriptBlank.findAll(template).map { it.groupValues[1] }.distinct().toList()

  fun spec(tool: CustomTool): ToolSpec = ToolSpec(
    name = tool.name,
    description = tool.description,
    params = tool.params.map { ToolParam(it.name, ParamType.TEXT, it.description) },
    risk = Risk.CHANGE,
    // Asks the first time it runs (the question offers Always allow), so a tool nobody has seen yet never runs unseen.
    askFirstByDefault = true,
    bringsOutsideText = if (tool.action == CustomAction.LINK || tool.action == CustomAction.INTENT) OutsideText.NONE else OutsideText.KEPT,
    sendsOut = when (tool.action) {
      // Termux runs any bash, curl included; steps can do anything their tools can.
      CustomAction.LINK, CustomAction.INTENT, CustomAction.TERMUX, CustomAction.STEPS, CustomAction.SCRIPT -> { _ -> true }
      CustomAction.SHELL -> { _ -> ShellPolicy.sendsOut(tool.template) }
    },
    needs = when (tool.action) {
      CustomAction.SHELL, CustomAction.SCRIPT -> setOf(Need.SHIZUKU)
      CustomAction.TERMUX -> setOf(Need.TERMUX)
      CustomAction.LINK, CustomAction.INTENT, CustomAction.STEPS -> emptySet()
    },
    explain = { arguments ->
      val filled = arguments.mapValues { it.value?.toString().orEmpty() }
      plainSteps(tool).joinToString(", then ") { step ->
        placeholder.replace(step) { match -> filled[match.groupValues[1]]?.takeIf { it.isNotEmpty() } ?: match.value }
          .replaceFirstChar(Char::lowercase)
      } + "."
    },
  )

  /** What the tool does, one plain line per step, with its {blanks} as they are. */
  fun plainSteps(tool: CustomTool): List<String> = when (tool.action) {
    CustomAction.STEPS -> tool.steps.map(::plainStep)
    CustomAction.LINK -> listOf("Open ${tool.template}")
    CustomAction.INTENT -> listOf("Send ${Regex("package=([\\w.]+)").find(tool.template)?.groupValues?.get(1) ?: "an app"} an intent: ${tool.template}")
    CustomAction.SHELL -> listOf("Run the shell command: ${tool.template}")
    CustomAction.TERMUX -> listOf("Run in Termux: ${tool.template}")
    CustomAction.SCRIPT -> tool.template.lines().filter { it.isNotBlank() }
  }

  fun plainStep(step: WorkflowStep): String {
    val v = step.values
    fun value(key: String) = v[key]?.trim()?.ifEmpty { null }
    return when (step.tool) {
      "read_data" -> "Read ${value("what") ?: "data"}" + (value("find")?.let { " matching $it" } ?: "") +
        if (value("one") == "true") " (one match)" else ""
      "do" -> "Do " + Doors.describe(v).removeSuffix(".")
      "phone_button" -> "Press ${value("button").orEmpty()}".trimEnd()
      "screen" -> "On the screen, ${value("action") ?: "read"}" + listOfNotNull(value("number")?.let { "item $it" }, value("text")?.let { "\"$it\"" }, value("direction"))
        .joinToString(" ").let { if (it.isEmpty()) "" else " $it" }
      "shell" -> "Run the shell command: ${value("command").orEmpty()}"
      "files" -> "Files: ${value("action").orEmpty()} ${value("path").orEmpty()}".trimEnd()
      "notes" -> "Notes: ${value("action").orEmpty()} ${value("text").orEmpty()}".trimEnd()
      "phone" -> "Phone: ${value("action").orEmpty()} ${value("value").orEmpty()}".trimEnd()
      else -> "Use ${step.tool}" + if (v.isEmpty()) "" else " (${v.entries.joinToString { "${it.key}: ${it.value}" }})"
    }
  }

  /** The template's words with each {value} filled in inside its own word, so a value can never add words. */
  fun shellCommand(tool: CustomTool, values: Map<String, String>): List<String> =
    ShellPolicy.split(tool.template).map { word -> fill(word, values) { it } }

  /** The link with each {value} filled in, encoded so a value can't change the link's shape. */
  fun link(tool: CustomTool, values: Map<String, String>): String = fill(tool.template, values, Links::encode)

  private fun fill(text: String, values: Map<String, String>, encode: (String) -> String): String =
    placeholder.replace(text) { match ->
      val name = match.groupValues[1]
      encode(values[name] ?: throw ToolInputException("$name is missing"))
    }

  /** The app a tool belongs to: its own [CustomTool.app], else what it points at. */
  fun appOf(tool: CustomTool): String {
    if (tool.app.isNotBlank()) return tool.app.trim()
    val template = tool.template
    Regex("package=([\\w.]+)").find(template)?.let { return it.groupValues[1] }
    return when (tool.action) {
      CustomAction.SHELL -> "Phone (shell)"
      CustomAction.TERMUX -> "Termux"
      CustomAction.SCRIPT -> ""
      CustomAction.STEPS -> tool.steps.firstNotNullOfOrNull { it.values["app"] ?: it.values["target"]?.takeIf { t -> !Doors.isAddress(t) } } ?: ""
      CustomAction.LINK, CustomAction.INTENT -> {
        val afterScheme = template.substringAfter("://", "")
        if (afterScheme.isNotEmpty()) afterScheme.substringBefore('/').substringBefore('?').removePrefix("www.").removePrefix("m.")
        else template.substringBefore(':').ifEmpty { "Links" }
      }
    }
  }

  fun encodeAll(tools: List<CustomTool>): String = prettyJson.encodeToString(tools)

  fun decodeAll(text: String): List<CustomTool> = json.decodeFromString(text)

  private val prettyJson = Json {
    prettyPrint = true
    encodeDefaults = true
  }
}
