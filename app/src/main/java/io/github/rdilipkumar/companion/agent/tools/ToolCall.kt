package io.github.rdilipkumar.companion.agent.tools

data class ToolCall(val name: String, val arguments: Map<String, Any?>)

class ToolInputException(message: String) : IllegalArgumentException(message)

class ToolFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

class ToolArguments(private val values: Map<String, Any?>) {
  /** The action a tool with several actions was asked for, checked against [choices]. */
  fun action(choices: List<String>, otherwise: String = ""): String {
    val said = text(ToolSpec.ACTION).lowercase().replace(' ', '_')
    if (said !in choices) throw ToolInputException("action must be one of ${choices.joinToString()}, got \"$said\".$otherwise")
    return said
  }

  fun with(name: String, value: Any?): ToolArguments = ToolArguments(values + (name to value))

  /** The same values, also under other names, so a merged tool can hand them to the code of the tool it replaced. */
  fun renamed(vararg names: Pair<String, String>): ToolArguments =
    ToolArguments(values + names.mapNotNull { (from, to) -> values[from]?.let { to to it } })

  fun text(name: String): String = textOrNull(name) ?: throw ToolInputException("$name is missing")

  fun textOrNull(name: String): String? = when (val value = values[name]) {
    null -> null
    is String -> value.trim().ifEmpty { null }
    is List<*>, is Map<*, *> -> throw ToolInputException("$name must be plain text")
    else -> value.toString()
  }

  fun textList(name: String): List<String> = textListOrEmpty(name).ifEmpty { throw ToolInputException("$name is missing") }

  fun textListOrEmpty(name: String): List<String> {
    return when (val value = values[name]) {
      null -> emptyList()
      is List<*> -> value.map { it?.toString()?.trim().orEmpty() }
      is Map<*, *> -> value.entries.map { (k, v) -> "${k?.toString()?.trim().orEmpty()}=${v?.toString()?.trim().orEmpty()}" }
      is String -> value.trim().let { if (it.startsWith('[') && it.endsWith(']')) it.substring(1, it.length - 1) else it }
        .split(',', '\n').map { it.trim().removeSurrounding("\"").trim() }
      else -> throw ToolInputException("$name must be a list of text")
    }.filter { it.isNotEmpty() }
  }

  fun yesNoOrNull(name: String): Boolean? = when (val value = values[name]) {
    null -> null
    is Boolean -> value
    is String -> when (value.trim().lowercase()) {
      "true", "yes" -> true
      "false", "no" -> false
      else -> throw ToolInputException("$name must be true or false, got \"$value\"")
    }
    else -> throw ToolInputException("$name must be true or false")
  }

  fun wholeNumber(name: String): Long = wholeNumberOrNull(name) ?: throw ToolInputException("$name is missing")

  fun wholeNumberOrNull(name: String): Long? = when (val value = values[name]) {
    null -> null
    is Long -> value
    is Int -> value.toLong()
    is Double -> if (value % 1.0 == 0.0) value.toLong() else throw ToolInputException("$name must be a whole number, got $value")
    is String -> value.trim().toLongOrNull() ?: throw ToolInputException("$name must be a whole number, got \"$value\"")
    else -> throw ToolInputException("$name must be a whole number")
  }
}
