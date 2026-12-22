package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.connectors.custom.Workflows
import io.github.rdilipkumar.companion.connectors.shell.ShellOutput
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

/** Whether the model has read text that neither the user nor the app wrote, so it may be following someone else. */
object OutsideTexts {
  // Fixed Android status strings from shell switches and force-stop carry no outside text that could steer the model.
  private val fixedShellResults = setOf("Done.", "Night mode: yes", "Night mode: no", "Night mode: auto")

  /** [use] ran a tool that brought in outside text. A failed run brought in only the app's own error, unless that repeats what was read. */
  fun brings(use: GemmaPrompt.ToolUse, specs: List<ToolSpec>): Boolean = isOutside(use, specs, keptOnly = false)

  /** A step of a saved tool ran inside [place]: when it brought outside text, the steps after it count it too. */
  fun noteStep(place: LogPlace?, use: GemmaPrompt.ToolUse, specs: List<ToolSpec>) {
    if (place != null && brings(use, specs)) place.outsideTextSeen = true
  }

  /** Outside text still in the chat: what earlier replies kept, not the screens cut from it. */
  fun inHistory(turns: List<GemmaPrompt.Turn>, specs: List<ToolSpec>): Boolean = turns.any { turn ->
    turn.toolUses.any { use -> isOutside(use, specs, keptOnly = true) }
  }

  private fun isOutside(use: GemmaPrompt.ToolUse, specs: List<ToolSpec>, keptOnly: Boolean): Boolean {
    if (use.result.startsWith("Error:") && ShellOutput.FAILED !in use.result && !Workflows.repeatsSteps(use.result)) return false
    if (use.call.name == "shell" && use.result in fixedShellResults) return false
    val kind = specs.firstOrNull { it.name == use.call.name }?.outsideTextOf(use.call.arguments)
      // Switched off or deleted since: what it read is still in the chat.
      ?: OutsideText.KEPT
    return if (keptOnly) kind == OutsideText.KEPT else kind != OutsideText.NONE
  }
}
