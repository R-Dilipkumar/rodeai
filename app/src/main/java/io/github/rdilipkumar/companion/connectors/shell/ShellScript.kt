package io.github.rdilipkumar.companion.connectors.shell

import io.github.rdilipkumar.companion.agent.tools.ToolInputException

/**
 * A script for Android's own sh (pipes, loops, variables, functions), taken apart into the plain commands it runs, so
 * [ShellPolicy] can judge every one before any of it starts. What can't be taken apart is refused, never guessed.
 */
object ShellScript {
  /** [expands]: part of it is only known once the script runs, like a variable. [quoted]: part of it was in quotes, so sh never reads it as a keyword. */
  data class Word(val text: String, val expands: Boolean = false, val quoted: Boolean = false)

  /** [writes]: files its output goes into. */
  data class Command(val words: List<Word>, val writes: List<Word> = emptyList())

  /** The last three are filled in with file names by sh, which a single command run without it doesn't do. */
  private const val SPECIAL = "|;&<>`\n$*?["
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

  /** Built into sh. These work out sums in what they're given, and a sum can run a command hidden in the text, like `unset 'x[$(reboot)]'`. */
  private val sumBuiltins = setOf(
    "let", "unset", "read", "typeset", "local", "export", "test", "[", "[[", "set", "shift", "return", "break", "continue", "exit", "wait", "cd", "printf",
  )
  private val setsVariables = setOf("export", "typeset", "local", "read", "unset")

  /** sh's own commands that aren't in [textPrograms], so a function with their name hides something real. */
  private val otherBuiltins = setOf(
    "print", "kill", "ulimit", "umask", "whence", "type", "global", "readonly", "rename", "mknod", "realpath", "getopts", "times", "unalias", "bind", "fg", "bg",
    "jobs", "suspend", "integer", "nameref", "hash", "history",
  )
  private val textEditors = setOf("awk", "sed", "find")

  private fun isKnownProgram(name: String) = name in textPrograms || name in otherBuiltins || name in textEditors || ShellPolicy.knows(name)

  fun isScript(text: String): Boolean {
    var quote: Char? = null
    val body = text.trim()
    for ((index, c) in body.withIndex()) {
      when {
        quote == '\'' -> if (c == '\'') quote = null
        // As in My\ File.txt: only sh knows what it means.
        c == '\\' -> return true
        c == quote -> quote = null
        quote == null && (c == '\'' || c == '"') -> quote = c
        // A lone [ is the test command, not a file name pattern.
        c == '[' && quote == null -> if (index > 0 && !body[index - 1].isWhitespace()) return true
        c in (if (quote == null) SPECIAL else "`$") -> return true
      }
    }
    return false
  }

  /** [isProgram]: whether a name is a real program on the phone: a function called like one doesn't hide it. */
  fun commands(script: String, isProgram: (String) -> Boolean = { false }): List<Command> =
    Reader(script).also { it.read() }.commandsToJudge { isKnownProgram(it) || isProgram(it) }

  fun judge(script: String, packages: PackageFacts): ShellVerdict {
    val commands = commands(script, packages::isProgram)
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
    val program = ShellPolicy.programName(first.text)
    val arguments = command.words.drop(1)
    val verdict = when (program) {
      in textPrograms -> textProgram(program, arguments)
      in textEditors -> textEditor(program, arguments)
      else -> {
        if (command.words.any(Word::expands)) return unknownUntilRun()
        // The shell fills in * itself, so rm /sdcard/* is the whole folder.
        ShellPolicy.judge(command.words.map { if (program == "rm") it.text.removeSuffix("*") else it.text }, packages)
      }
    }
    return listOfNotNull(verdict, writing).maxWith(compareBy({ it.risk }, { it.alwaysAsk }))
  }

  /** The verdict on a single command of one of the text programs, by the same rules as inside a script; null for any other. */
  fun judgeText(words: List<String>): ShellVerdict? {
    val arguments = words.drop(1).map { Word(it, quoted = true) }
    return when (val program = ShellPolicy.programName(words.first())) {
      in textPrograms -> textProgram(program, arguments)
      in textEditors -> textEditor(program, arguments)
      else -> null
    }
  }

  private fun textProgram(program: String, arguments: List<Word>): ShellVerdict {
    if (program in setsVariables) {
      arguments.firstOrNull { it.text.substringBefore('=').substringBefore('[') in steeringVariables }?.let { throw ToolInputException("this script can't be checked because it sets ${it.text.substringBefore('=')}. Write it more simply") }
    }
    if (program in sumBuiltins && arguments.any { hidesCommand(it.text) }) return unknownUntilRun()
    val writes = when (program) {
      "sort" -> arguments.any { it.expands || it.text.startsWith("--o") || it.text.startsWith("-") && !it.text.startsWith("--") && 'o' in it.text }
      // Its second file is the one it writes.
      "uniq" -> arguments.any(Word::expands) || arguments.count { !it.text.startsWith("-") && !it.text.all(Char::isDigit) } > 1
      else -> false
    }
    return if (writes) toldToChange(program) else ShellVerdict(ShellRisk.READ, "it only reads")
  }

  private fun hidesCommand(text: String) = "$(" in text || '`' in text

  /** These three read, unless told to run something, delete or write; what they're told has to be there to check. */
  private fun textEditor(program: String, arguments: List<Word>): ShellVerdict {
    val texts = arguments.map { it.text }
    return when (program) {
      "awk" -> awk(arguments)
      "find" -> if (arguments.any(Word::expands)) unknownUntilRun() else if (texts.any { it in findActions }) toldToChange(program) else ShellVerdict(ShellRisk.READ, "it only reads")
      else -> if (arguments.any(Word::expands)) unknownUntilRun() else if (SedScript.onlyReads(texts)) ShellVerdict(ShellRisk.READ, "it only reads") else toldToChange(program)
    }
  }

  private val findActions = setOf("-delete", "-exec", "-execdir", "-ok", "-okdir", "-fprint", "-fprint0", "-fprintf", "-fls")

  /** Its program is the first word that isn't an option; the words after it are only files to read. */
  private fun awk(arguments: List<Word>): ShellVerdict {
    var at = 0
    while (at < arguments.size && arguments[at].text.startsWith("-")) {
      val option = arguments[at]
      if (option.expands && !option.text.startsWith("-F") && !option.text.startsWith("-v")) return unknownUntilRun()
      at += when {
        option.text == "-F" || option.text == "-v" -> 2
        option.text.startsWith("-F") || option.text.startsWith("-v") -> 1
        else -> return toldToChange("awk")
      }
    }
    val program = arguments.getOrNull(at) ?: return ShellVerdict(ShellRisk.READ, "it only reads")
    if (program.expands) return unknownUntilRun()
    return if (listOf("system", "getline", "|", ">").any { it in program.text }) toldToChange("awk") else ShellVerdict(ShellRisk.READ, "it only reads")
  }

  private fun toldToChange(program: String) = ShellVerdict(ShellRisk.DANGER, "$program is told to run, write or delete something", alwaysAsk = true)

  private fun unknownUntilRun() = ShellVerdict(ShellRisk.DANGER, "part of a command is only known once it runs, so it can't be checked first", alwaysAsk = true)

  private class Reader(private val text: String) {
    private val commands = mutableListOf<Command>()
    private val functions = mutableSetOf<String>()
    private val words = mutableListOf<Word>()
    private val writes = mutableListOf<Word>()
    private val word = StringBuilder()
    private var inWord = false
    private var expands = false
    private var quoted = false
    private var at = 0
    private var parens = 0
    private var cases = 0
    private var inPattern = false

    /** A call to one of the script's own functions is left out: what the function does is judged where it's written. */
    fun commandsToJudge(isProgram: (String) -> Boolean): List<Command> = commands
      .map { command -> if (command.words.firstOrNull()?.text.let { it in functions && it != null && !isProgram(it) }) command.copy(words = emptyList()) else command }
      .filter { it.words.isNotEmpty() || it.writes.isNotEmpty() }

    fun read() {
      if ("\\\n" in text) tangled("a line is split with \\")
      if (text.any { it.isISOControl() && it != '\n' && it != '\t' }) tangled("it holds a character that can't be seen")
      // Anything else after ${ runs a command, like ${ reboot;}.
      if (Regex("\\$\\{(?![A-Za-z0-9_@*#?!-])").containsMatchIn(text)) tangled("\${ is followed by something other than a name")
      while (at < text.length) step(text[at])
      endCommand()
      if (parens != 0 || cases != 0) tangled("a ( or case is never closed")
    }

    private fun step(c: Char) {
      when {
        c == '\\' -> {
          add(text.getOrNull(at + 1) ?: '\\')
          quoted = true
          at += 2
        }
        c == '\'' -> {
          val close = text.indexOf('\'', at + 1)
          if (close < 0) throw ToolInputException("a quote in the script is never closed")
          inWord = true
          quoted = true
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
        // Only these two end a word in sh: any other blank, like a no-break space, is part of it.
        c == ' ' || c == '\t' -> {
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
      quoted = true
      at++
      while (true) {
        when (val c = text.getOrNull(at) ?: throw ToolInputException("a quote in the script is never closed")) {
          '"' -> {
            at++
            return
          }
          '\\' -> {
            val next = text.getOrNull(at + 1)
            if (next == null || next !in "$`\"\\") word.append('\\')
            word.append(next ?: "")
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
          if (isSum(inside)) {
            if (hidesCommand(inside)) tangled("a command is inside a sum")
            expands = true
            word.append("$")
          } else {
            inner(inside)
          }
          at = close + 1
        }
        '{' -> {
          val close = closing(at + 1, '{', '}')
          if (hidesCommand(text.substring(at, close))) tangled("a command is inside \${}")
          expands = true
          word.append("$")
          at = close + 1
        }
        '\'' -> tangled("$'…' is used")
        '[' -> tangled("$[ is used")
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

    /** `$((1 + 2))`, and not `$((one command); (another))`, which sh runs as commands. */
    private fun isSum(inside: String): Boolean {
      if (!inside.startsWith("(") || !inside.endsWith(")")) return false
      if (inside.any { it in "'\"\\" }) tangled("a quote is inside a sum")
      var depth = 0
      for ((index, c) in inside.withIndex()) {
        if (c == '(') depth++
        if (c == ')' && --depth == 0) return index == inside.lastIndex
      }
      return false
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
      while (at < text.length && text[at] !in " \t\n;|&<>()") step(text[at])
      endWord()
      val target = words.getOrNull(before) ?: throw ToolInputException("the script has a > or < with no file after it")
      words.removeAt(before)
      if (output && !(toStream && target.text.all { it.isDigit() || it == '-' })) writes += target
    }

    private fun openParen() {
      if (inWord && word.endsWith("=")) {
        val close = closing(at, '(', ')')
        val items = text.substring(at, close)
        if (hidesCommand(items)) tangled("a command is inside a list")
        at = close + 1
        return
      }
      val isFunction = inWord && words.isEmpty() && name.matches(word) && Regex("\\(\\s*\\)").matchesAt(text, at)
      if (isFunction) {
        functions += word.toString()
        word.clear()
        inWord = false
        quoted = false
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
        quoted = false
        words.clear()
        inPattern = false
        return
      }
      endCommand()
      if (--parens < 0) tangled("there's a ) too many")
    }

    private fun endWord() {
      if (!inWord) return
      words += Word(word.toString(), expands, quoted)
      word.clear()
      inWord = false
      expands = false
      quoted = false
      if (words.size == 3 && keyword(0) == "case" && keyword(2) == "in") {
        words.clear()
        cases++
        inPattern = true
      }
    }

    /** The word at [index] when sh may read it as a keyword: not in quotes, and not put together as it runs. */
    private fun keyword(index: Int): String? = words.getOrNull(index)?.takeIf { !it.quoted && !it.expands }?.text

    /** Takes the keywords off the front, so what's left is the command they lead to. */
    private fun dropKeywords() {
      while (true) {
        when (val first = keyword(0)) {
          in leadIns -> words.removeAt(0)
          "for", "select" -> {
            if (keyword(1) in steeringVariables) tangled("it sets ${keyword(1)}")
            // `for x do …` has no list: its first command comes straight after.
            if (keyword(2) == "do" || keyword(2) == "{") repeat(3) { words.removeAt(0) } else return words.clear()
          }
          "function" -> {
            words.getOrNull(1)?.let { functions += it.text }
            repeat(2) { words.removeFirstOrNull() }
          }
          in ends -> {
            if (first == "esac") cases--
            words.removeAt(0)
          }
          else -> return
        }
      }
    }

    private fun endCommand() {
      endWord()
      if (inPattern) {
        if (keyword(0) == "esac") {
          cases--
          inPattern = false
        }
        words.clear()
        return
      }
      dropKeywords()
      while (words.firstOrNull()?.let { assignment.matches(it.text) } == true) {
        val given = words.removeAt(0).text
        val set = assignment.matchEntire(given)!!.groupValues[1]
        if (set in steeringVariables) tangled("it sets $set")
        // A sum would run it later: x='y[$(reboot)]'; echo $((x)).
        if (hidesCommand(given)) tangled("a command is hidden in the text of $set")
      }
      if (words.isNotEmpty() || writes.isNotEmpty()) commands += Command(words.toList(), writes.toList())
      words.clear()
      writes.clear()
    }

    private fun tangled(why: String): Nothing = throw ToolInputException("this script can't be checked because $why. Write it more simply")
  }
}
