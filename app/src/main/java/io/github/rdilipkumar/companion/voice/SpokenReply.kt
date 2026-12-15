package io.github.rdilipkumar.companion.voice

import io.github.rdilipkumar.companion.agent.GemmaPrompt
import io.github.rdilipkumar.companion.agent.ToolRunner
import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.connectors.shell.ShellOutput

/** Says just "Done." when the request was something to do and it worked. The chat still shows the full reply. */
object SpokenReply {
  const val DONE = "Done."
  private val lookups = setOf("find_app", "look_inside")

  fun of(answer: String, steps: List<GemmaPrompt.ToolUse>, specs: List<ToolSpec>): String {
    if (answer.trimEnd().endsWith("?")) return answer
    val jobs = steps.filterNot { it.call.name in lookups }
    return if (jobs.isNotEmpty() && jobs.all { onlyActed(it, specs) }) DONE else answer
  }

  private fun onlyActed(step: GemmaPrompt.ToolUse, specs: List<ToolSpec>): Boolean {
    val spec = specs.firstOrNull { it.name == step.call.name } ?: return false
    if (ToolRunner.failed(step.result) || spec.riskOf(step.call.arguments) == Risk.READ) return false
    return spec.outsideTextOf(step.call.arguments) == OutsideText.NONE || step.result == ShellOutput.DONE
  }
}
