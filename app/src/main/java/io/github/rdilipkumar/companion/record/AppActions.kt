package io.github.rdilipkumar.companion.record

/** The actions an app says it takes from others, read from the phone itself. */
object AppActions {
  private val packageName = Regex("[\\w.]+")
  private val left = Regex("\\.MAIN$|MANAGE_DEFAULT|\\.category\\.")

  suspend fun of(shell: PhoneShell, app: String): List<String> {
    require(packageName.matches(app)) { "not a package: $app" }
    return shell.sh(
      "dumpsys package $app | sed -n '/Activity Resolver Table/,/Receiver Resolver Table/p' | grep -oE '[a-z][A-Za-z0-9_]*([.][A-Za-z0-9_]+)+[.][A-Z][A-Z_0-9]+' | sort -u",
    ).lines().map { it.trim() }.filter { it.isNotEmpty() && !left.containsMatchIn(it) }
  }
}
