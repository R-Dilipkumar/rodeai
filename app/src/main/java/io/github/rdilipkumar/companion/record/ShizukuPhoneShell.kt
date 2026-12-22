package io.github.rdilipkumar.companion.record

import android.content.Context
import io.github.rdilipkumar.companion.agent.Approvals
import io.github.rdilipkumar.companion.agent.CountdownEnd
import io.github.rdilipkumar.companion.agent.Countdowns
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import io.github.rdilipkumar.companion.connectors.screen.RiskyActions
import io.github.rdilipkumar.companion.connectors.shell.ShellRunner

/** The phone's shell through Shizuku, with the app's safety rules around every line a recorded tool runs. */
class ShizukuPhoneShell(
  private val context: Context,
  private val shell: ShellRunner,
  private val approvals: Approvals,
  private val countdowns: Countdowns,
  private val callNumber: suspend (number: String) -> String,
) : PhoneShell {
  override suspend fun sh(script: String): String = ShizukuShell.quietly(context, script).output

  override suspend fun checked(line: String): String = try {
    shell.run(line, find = null)
  } catch (e: ToolFailure) {
    // A refusal must abort the run instead of letting ScriptWriter retry or fall back to presses.
    if (e.message?.startsWith("The user said no") == true) throw e
    "Error: ${e.message}"
  } catch (e: ToolInputException) {
    "Error: ${e.message}"
  }

  /** Its answer is in what it printed: a warning from Android beside it mustn't hide that a step wasn't done. */
  override suspend fun hands(vararg arguments: String): String {
    val result = ShizukuShell.quietly(context, ShellHandsCommand.of(context, *arguments))
    if (result.exitCode != 0 && result.printed.isBlank()) return "Error: the app's helper in the shell stopped: ${result.output.trim().take(MAX_ERROR_CHARS)}"
    return result.printed
  }

  override suspend fun call(number: String): String = callNumber(number)

  override suspend fun beforePress(label: String) {
    if (!RiskyActions.asksFirst(label)) return
    val goesAhead = if (RiskyActions.isPermanent(label) || !RiskyActions.reachesSomeone(label)) {
      approvals.ask("Press \"$label\"?", always = true)
    } else {
      countdowns.run("Pressing $label") == CountdownEnd.RAN_OUT
    }
    if (!goesAhead) throw ToolFailure("\"$label\" wasn't pressed: it needs your yes or the 3 seconds to run out.")
  }

  private companion object {
    const val MAX_ERROR_CHARS = 200
  }
}
