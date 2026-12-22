package io.github.rdilipkumar.companion.connectors.shell

/** Tells whether a sed command only prints. What it can't follow counts as writing, so it asks. */
object SedScript {
  private val longOptions = setOf("--quiet", "--silent", "--regexp-extended", "--null-data")
  private const val PLAIN_COMMANDS = "pPdDgGhHxnNqQ=lz"
  private const val TO_LINE_END = "aicrR"
  private const val WITH_LABEL = "btT:"

  /** [arguments]: the words after `sed`. */
  fun onlyReads(arguments: List<String>): Boolean {
    val scripts = mutableListOf<String>()
    val operands = mutableListOf<String>()
    var at = 0
    while (at < arguments.size) {
      val word = arguments[at++]
      when {
        word.startsWith("--expression=") -> scripts += word.substringAfter('=')
        word.startsWith("--") -> if (word !in longOptions) return false
        word.startsWith("-") && word.length > 1 -> {
          val end = word.indexOfFirst { it !in "-nErsuz" }
          if (end >= 0) {
            if (word[end] != 'e') return false
            scripts += word.substring(end + 1).ifEmpty { arguments.getOrNull(at++) ?: return false }
          }
        }
        else -> operands += word
      }
    }
    if (scripts.isEmpty()) scripts += operands.firstOrNull() ?: return false
    return scripts.all { Script(it).onlyReads() }
  }

  private class Script(private val text: String) {
    private var at = 0

    fun onlyReads(): Boolean {
      while (true) {
        while (peek()?.let { it in " \t\n;{}" } == true) at++
        if (peek() == null) return true
        if (!address()) return false
        if (peek() == ',') {
          at++
          if (peek() == '+' || peek() == '~') at++
          if (!address()) return false
        }
        while (peek()?.let { it in " \t!" } == true) at++
        when (val command = peek() ?: return false) {
          '{' -> Unit
          's' -> if (!parts() || !skipWhile { it in "gpiIm0123456789" }) return false
          'y' -> if (!parts()) return false
          in PLAIN_COMMANDS -> {
            at++
            skipWhile { it.isDigit() }
          }
          in WITH_LABEL -> {
            at++
            skipWhile { it.isLetterOrDigit() || it == '_' || it == ' ' }
          }
          in TO_LINE_END -> {
            val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            if (text.substring(at, end).any { it in ";}" }) return false
            at = end
          }
          else -> return command == '}'
        }
        // Whatever follows has to be the next command: a w after s/// writes a file.
        while (peek() == ' ' || peek() == '\t') at++
        if (peek()?.let { it !in "\n;{}" } == true) return false
      }
    }

    private fun peek(): Char? = text.getOrNull(at)

    private fun skipWhile(test: (Char) -> Boolean): Boolean {
      while (peek()?.let(test) == true) at++
      return true
    }

    /** A line number, `$` or `/words/`, or none at all. */
    private fun address(): Boolean {
      when (peek()) {
        '$' -> at++
        '/' -> if (!upTo('/')) return false
        '\\' -> {
          val mark = text.getOrNull(++at) ?: return false
          if (!upTo(mark)) return false
        }
        else -> skipWhile { it.isDigit() || it == '~' }
      }
      skipWhile { it == 'I' }
      return true
    }

    private fun parts(): Boolean {
      val mark = text.getOrNull(++at) ?: return false
      return upTo(mark) && run { at--; upTo(mark) }
    }

    /** From the [mark] at the current place to past the next one. */
    private fun upTo(mark: Char): Boolean {
      at++
      while (true) {
        when (peek() ?: return false) {
          '\\' -> at += 2
          // Versions of sed differ on a mark inside [ ].
          '[' -> if (text.indexOf(']', at + 2).let { it > 0 && mark in text.substring(at, it) }) return false else at++
          mark -> {
            at++
            return true
          }
          else -> at++
        }
      }
    }
  }
}
