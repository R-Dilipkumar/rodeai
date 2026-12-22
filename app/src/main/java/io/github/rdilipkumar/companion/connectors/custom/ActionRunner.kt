package io.github.rdilipkumar.companion.connectors.custom

import android.content.Intent
import android.net.Uri
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.connectors.apps.Doors
import io.github.rdilipkumar.companion.connectors.apps.ScreenOpener
import io.github.rdilipkumar.companion.connectors.shell.ShellRunner

/** Runs one saved tool, whoever made it, through the steps or the one command it holds. */
class ActionRunner(
  private val shell: ShellRunner,
  private val opener: ScreenOpener,
  private val termux: TermuxRunner,
  private val ownPackage: String,
  /** Runs one workflow step with every check a call from the model gets. */
  private val runStep: suspend (ToolCall) -> String,
  /** Runs the lines of a recorded script, each with the same safety checks. */
  private val runScript: suspend (List<String>) -> String,
) {
  suspend fun run(tool: CustomTool, arguments: ToolArguments): String {
    val values = tool.params.associate { it.name to arguments.text(it.name) }
    return when (tool.action) {
      CustomAction.SHELL -> shell.run(CustomTools.shellCommand(tool, values), find = null)
      CustomAction.LINK -> {
        val link = CustomTools.link(tool, values)
        opener.start(Intent(Intent.ACTION_VIEW, Uri.parse(link)), "No app on this phone can open $link.", expectScreen = true)
        "Opened $link."
      }
      CustomAction.INTENT -> {
        val intent = try {
          Intent.parseUri(CustomTools.intentUri(tool, values), Intent.URI_INTENT_SCHEME)
        } catch (e: java.net.URISyntaxException) {
          throw ToolFailure("The action's intent can't be read: ${e.message}")
        } catch (e: IllegalArgumentException) {
          // A value that isn't a number where the intent wants one, like i.count=abc.
          throw ToolFailure("The action's intent can't be read with these values: ${e.message}")
        }
        if (intent.selector != null || intent.component?.packageName == ownPackage || intent.`package` == ownPackage) {
          throw ToolFailure("An action can't point back into this app or carry a hidden intent.")
        }
        if (Doors.placesCall(intent.action)) throw ToolFailure("An intent can't place a call. Make the tool again with a step that uses call, which gives time to cancel.")
        val target = intent.`package` ?: intent.component?.packageName ?: "an app"
        opener.start(intent, "No app on this phone takes this intent ($target).", expectScreen = true)
        "Sent it to $target."
      }
      CustomAction.TERMUX -> termux.run(CustomTools.termuxCommand(tool, values))
      CustomAction.STEPS -> Workflows.run(tool, values, runStep)
      CustomAction.SCRIPT -> runScript(CustomTools.script(tool, values))
    }
  }
}
