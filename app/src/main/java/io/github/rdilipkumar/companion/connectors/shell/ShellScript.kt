package io.github.rdilipkumar.companion.connectors.shell

import io.github.rdilipkumar.companion.agent.tools.ToolInputException

/**
 * A script for Android's own sh (pipes, loops, variables, functions), taken apart into the plain commands it runs, so
 * [ShellPolicy] can judge every one before any of it starts. What can't be taken apart is refused, never guessed.
 */
object ShellScript {
  /** [expands]: part of it is only known once the script runs, like a variable. */
  data class Word(val text: String, val expands: Boolean = false)

  /** [writes]: files its output goes into. */
  data class Command(val words: List<Word>, val writes: List<Word> = emptyList())

  private const val SPECIAL = "|;&<>`\n$"
  private val name = Regex("[A-Za-z_][A-Za-z0-9_]*")
  private val assignment = Regex("([A-Za-z_][A-Za-z0-9_]*)(\\[[^]]*])?\\+?=.*", RegexOption.DOT_MATCHES_ALL)
  private val leadIns = setOf("if", "then", "elif", "else", "while", "until", "do", "!", "{", "time")
  private val ends = setOf("fi", "done", "}", "esac")

  /** These decide which programs run, so a script that sets them can't be checked. */
  private val steeringVariables = setOf("PATH", "IFS", "ENV", "LD_PRELOAD", "LD_LIBRARY_PATH", "CLASSPATH", "BOOTCLASSPATH")

  /** Only work on text and numbers they're given, so a value known late can't make them change anything. */
  private val textPrograms = setOf(
    "echo", "printf", "grep", "egrep", "fgrep", "sort", "uniq", "cut", "tr", "wc", "head", "tail", "cat", "ls", "seq", "expr", "basename", "dirname",
    "test", "[", "[[", ":", "true", "false", "read", "sleep", "let", "date", "nl", "rev", "tac", "paste", "fold", "md5sum", "sha1sum", "sha256sum",
    "base64", "diff", "cmp", "comm", "stat", "pwd", "cd", "local", "typeset", "export", "unset", "set", "shift", "return", "break", "continue",
    "exit", "wait", "pidof", "which",
  )

  fun isScript(text: String): Boolean {
    var quote: Char? = null
    for (c in text.trim()) {
      when {
        quote == '\'' -> if (c == '\'') quote = null
        c == quote -> quote = null
        quote == null && (c == '\'' || c == '"') -> quote = c
        c in (if (quote == null) SPECIAL else "`$") -> return true
      }
    }
    return false
  }

  fun commands(script: String): List<Command> = Reader(script).also { it.read() }.commandsToJudge()

  fun judge(script: String, packages: PackageFacts): ShellVerdict {
    val commands = commands(script)
    val verdicts = commands.map { judge(it, packages) }
    val changes = verdicts.any { it.risk != ShellRisk.READ }
    if (changes && commands.any { command -> command.words.any(Word::expands) }) {
      ShellPolicy.protectedName(commands.flatMap { it.words }.map { it.text })?.let { return ShellVerdict(ShellRisk.BLOCKED, "it puts a command together around $it") }
    }
    return verdicts.maxWithOrNull(compareBy({ it.risk }, { it.alwaysAsk })) ?: ShellVerdict(ShellRisk.READ, "it only reads")
  }

  /** Whether any command in it hands data to another app. */
  fun sendsOut(script: String): Boolean = commands(script).any { command -> command.words.isNotEmpty() && ShellPolicy.sendsOut(command.words.map { it.text }) }

  private fun judge(command: Command, packages: PackageFacts): ShellVerdict {
    val written = command.writes.filter { it.text != "/dev/null" }
    val writing = if (written.isEmpty()) null else ShellVerdict(ShellRisk.DANGER, "it writes to ${written.joinToString { it.text }}, replacing what's there", alwaysAsk = true)
    val first = command.words.firstOrNull() ?: return writing ?: ShellVerdict(ShellRisk.READ, "it only reads")
    if (first.expands) return unknownUntilRun()
    val program = first.text.substringAfterLast('/').lowercase()
    val verdict = when (program) {
      in textPrograms -> ShellVerdict(ShellRisk.READ, "it only reads")
      "awk", "sed", "find" -> textEditor(program, command.words.drop(1).map { it.text })
      else -> {
        if (command.words.any(Word::expands)) return unknownUntilRun()
        // The shell fills in * itself, so rm /sdcard/* is the whole folder.
        ShellPolicy.judge(command.words.map { if (program == "rm") it.text.removeSuffix("*") else it.text }, packages)
      }
    }
    return listOfNotNull(verdict, writing).maxWith(compareBy({ it.risk }, { it.alwaysAsk }))
  }

  /** These three read, unless told to run something, delete or write. */
  private fun textEditor(program: String, arguments: List<String>): ShellVerdict {
    val risky = when (program) {
      "find" -> arguments.any { it in setOf("-delete", "-exec", "-execdir", "-ok", "-okdir", "-fprint", "-fls") }
      "awk" -> arguments.any { text -> listOf("system", "getline", "|", ">").any { it in text } }
      else -> arguments.any { it.startsWith("-i") || it.startsWith("--in-place") || it == "-f" || Regex("(^|[;{/0-9\\s])[we]\\s*(/|\\S+\\.|$)").containsMatchIn(it) }
    }
    return if (risky) ShellVerdict(ShellRisk.DANGER, "$program is told to run, write or delete something", alwaysAsk = true) else ShellVerdict(ShellRisk.READ, "it only reads")
  }

  private fun unknownUntilRun() = ShellVerdict(ShellRisk.DANGER, "part of a command is only known once it runs, so it can't be checked first", alwaysAsk = true)

  private class Reader(private val text: String) {
    private val commands = mutableListOf<Command>()
    private val functions = mutableSetOf<String>()
    private val words = mutableListOf<Word>()
    private val writes = mutableListOf<Word>()
    private val word = StringBuilder()
    private var inWord = false
    private var expands = false
    private var at = 0
    private var parens = 0
    private var cases = 0
    private var inPattern = false

    fun commandsToJudge(): List<Command> = commands.map { if (it.words.firstOrNull()?.text in functions) it.copy(words = emptyList()) else it }
      .filter { it.words.isNotEmpty() || it.writes.isNotEmpty() }

    fun read() {
      while (at < text.length) step(text[at])
      endCommand()
      if (parens != 0 || cases != 0) tangled("a ( or case is never closed")
    }

    private fun step(c: Char) {
      when {
        c == '\\' -> {
          if (text.getOrNull(at + 1) != '\n') add(text.getOrNull(at + 1) ?: '\\')
          at += 2
        }
        c == '\'' -> {
          val close = text.indexOf('\'', at + 1)
          if (close < 0) throw ToolInputException("a quote in the script is never closed")
          inWord = true
          word.append(text, at + 1, close)
          at = close + 1
        }
        c == '"' -> doubleQuoted()
        c == '$' || c == '`' -> expansion()
        c == '#' && !inWord -> at = text.indexOf('\n', at).let { if (it < 0) text.length else it }
        c == '<' || c == '>' -> redirect()
        c == '(' -> openParen()
        c == ')' -> closeParen()
        c == ';' || c == '|' || c == '&' || c == '\n' -> {
          if (inPattern && c == '|') {
            at++
            return
          }
          endCommand()
          if (c == ';' && text.getOrNull(at + 1) == ';') {
            inPattern = cases > 0
            at++
          }
          at++
        }
        c.isWhitespace() -> {
          endWord()
          at++
        }
        else -> {
          add(c)
          at++
        }
      }
    }

    private fun add(c: Char) {
      inWord = true
      word.append(c)
    }

    private fun doubleQuoted() {
      inWord = true
      at++
      while (true) {
        when (val c = text.getOrNull(at) ?: throw ToolInputException("a quote in the script is never closed")) {
          '"' -> {
            at++
            return
          }
          '\\' -> {
            word.append(text.getOrNull(at + 1) ?: "")
            at += 2
          }
          '$', '`' -> expansion()
          else -> {
            word.append(c)
            at++
          }
        }
      }
    }

    /** `$name`, `${…}`, `$(…)`, `$((…))` or backticks. A command inside one is judged like any other. */
    private fun expansion() {
      inWord = true
      if (text[at] == '`') {
        val close = text.indexOf('`', at + 1)
        if (close < 0) tangled("a ` is never closed")
        inner(text.substring(at + 1, close))
        at = close + 1
        return
      }
      when (val next = text.getOrNull(at + 1)) {
        '(' -> {
          val close = closing(at + 1, '(', ')')
          val inside = text.substring(at + 2, close)
          if (inside.startsWith("(") && inside.endsWith(")")) {
            if ("$(" in inside || '`' in inside) tangled("a command is inside a sum")
            expands = true
            word.append("$")
          } else {
            inner(inside)
          }
          at = close + 1
        }
        '{' -> {
          val close = closing(at + 1, '{', '}')
          if ("$(" in text.substring(at, close) || '`' in text.substring(at, close)) tangled("a command is inside \${}")
          expands = true
          word.append("$")
          at = close + 1
        }
        '\'' -> tangled("$'…' is used")
        else -> if (next != null && (next.isLetterOrDigit() || next in "_?#@*!$-")) {
          expands = true
          word.append("$")
          at += 2
          if (next.isLetter() || next == '_') while (at < text.length && (text[at].isLetterOrDigit() || text[at] == '_')) at++
        } else {
          word.append('$')
          at++
        }
      }
    }

    private fun inner(script: String) {
      val reader = Reader(script).also { it.read() }
      commands += reader.commands
      functions += reader.functions
      expands = true
      word.append("$")
    }

    private fun closing(from: Int, open: Char, close: Char): Int {
      var depth = 0
      var quote: Char? = null
      for (index in from until text.length) {
        val c = text[index]
        when {
          quote != null -> if (c == quote) quote = null
          c == '\'' || c == '"' -> quote = c
          c == open -> depth++
          c == close && --depth == 0 -> return index
        }
      }
      tangled("a $open is never closed")
    }

    private fun redirect() {
      // The number in 2> belongs to the arrow, not to the command.
      if (inWord && word.all(Char::isDigit)) {
        word.clear()
        inWord = false
      } else {
        endWord()
      }
      val output = text[at] == '>'
      at++
      if (text.getOrNull(at) == '(' || text.getOrNull(at) == '<') tangled("<<, <( or >( is used")
      if (output && text.getOrNull(at) in setOf('>', '|')) at++
      val toStream = text.getOrNull(at) == '&'
      if (toStream) at++
      while (text.getOrNull(at)?.let { it == ' ' || it == '\t' } == true) at++
      val before = words.size
      while (at < text.length && !text[at].isWhitespace() && text[at] !in ";|&<>()") step(text[at])
      endWord()
      val target = words.getOrNull(before) ?: throw ToolInputException("the script has a > or < with no file after it")
      words.removeAt(before)
      if (output && !(toStream && target.text.all { it.isDigit() || it == '-' })) writes += target
    }

    private fun openParen() {
      if (inWord && word.endsWith("=")) {
        val close = closing(at, '(', ')')
        val items = text.substring(at, close)
        if ("$(" in items || '`' in items) tangled("a command is inside a list")
        at = close + 1
        return
      }
      val isFunction = inWord && words.isEmpty() && name.matches(word) && Regex("\\(\\s*\\)").matchesAt(text, at)
      if (isFunction) {
        functions += word.toString()
        word.clear()
        inWord = false
        at = text.indexOf(')', at) + 1
        return
      }
      if (inPattern) {
        at++
        return
      }
      endCommand()
      parens++
      at++
    }

    private fun closeParen() {
      at++
      if (inPattern) {
        word.clear()
        inWord = false
        expands = false
        words.clear()
        inPattern = false
        return
      }
      endCommand()
      if (--parens < 0) tangled("there's a ) too many")
    }

    private fun endWord() {
      if (!inWord) return
      words += Word(word.toString(), expands)
      word.clear()
      inWord = false
      expands = false
      if (words.size == 3 && words[0].text == "case" && words[2].text == "in") {
        words.clear()
        cases++
        inPattern = true
      }
    }

    private fun endCommand() {
      endWord()
      if (inPattern) {
        if (words.firstOrNull()?.text == "esac") {
          cases--
          inPattern = false
        }
        words.clear()
        return
      }
      while (words.firstOrNull()?.text in leadIns) words.removeAt(0)
      when (val first = words.firstOrNull()?.text) {
        "for", "select" -> words.clear()
        "function" -> words.getOrNull(1)?.let { functions += it.text }.also { repeat(2) { words.removeFirstOrNull() } }
        in ends -> {
          if (first == "esac") cases--
          words.removeAt(0)
        }
      }
      while (words.firstOrNull()?.let { assignment.matches(it.text) } == true) {
        val set = assignment.matchEntire(words.removeAt(0).text)!!.groupValues[1]
        if (set in steeringVariables) tangled("it sets $set")
      }
      if (words.isNotEmpty() || writes.isNotEmpty()) commands += Command(words.toList(), writes.toList())
      words.clear()
      writes.clear()
    }

    private fun tangled(why: String): Nothing = throw ToolInputException("this script can't be checked because $why. Write it more simply")
  }
}
