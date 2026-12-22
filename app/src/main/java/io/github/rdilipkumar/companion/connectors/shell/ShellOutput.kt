package io.github.rdilipkumar.companion.connectors.shell

object ShellOutput {
  const val MAX_CHARS = 1500
  const val DONE = "Done."
  /** In every failed command's message, right before its exit code and what it printed. */
  const val FAILED = "failed (exit code"
  private const val MAX_FAILURE_CHARS = 300

  private val needsSecurityToggle = Regex("INJECT_EVENTS|WRITE_SECURE_SETTINGS|GRANT_RUNTIME_PERMISSIONS")

  fun shown(output: String, find: String?): String {
    val text = output.trim()
    val kept = if (find == null) text else text.lineSequence().filter { it.contains(find, ignoreCase = true) }.joinToString("\n").trim()
    return when {
      kept.isEmpty() && find != null && text.isNotEmpty() -> "No output line contains \"$find\"."
      kept.isEmpty() -> DONE
      kept.length <= MAX_CHARS -> kept
      else -> kept.take(MAX_CHARS).trimEnd() + "\n… ${kept.length - MAX_CHARS} more characters cut. Use find to keep only the lines you need."
    }
  }

  fun failure(output: String): String {
    val message = output.trim().take(MAX_FAILURE_CHARS).ifEmpty { "no message" }
    if (!needsSecurityToggle.containsMatchIn(output)) return message
    return "$message. On Xiaomi phones (HyperOS), the user has to turn on Developer options > USB debugging (Security settings) once and restart the phone."
  }
}
