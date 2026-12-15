package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

/** What to do with a reply that ended in words instead of a tool call. */
sealed interface AnswerCheck {
  data object Keep : AnswerCheck

  /** It promised, refused or claimed an action it never took: ask again with a tool call opened for it. */
  data object AskAgain : AnswerCheck

  /** The user said no and the reply hid that: say [text] instead. */
  data class SayRefused(val toolName: String, val text: String) : AnswerCheck

  companion object {
    fun of(said: String, steps: List<GemmaPrompt.ToolUse>, specs: List<ToolSpec>, mayAskAgain: Boolean): AnswerCheck {
      val acted = steps.any { !ToolRunner.failed(it.result) && changes(it, specs) }
      val refused = steps.lastOrNull()?.takeIf { it.result.startsWith(ToolRunner.REFUSED) }
      if (refused != null) {
        if (acted || Promises.mentionsRefusal(said)) return Keep
        return SayRefused(refused.call.name, "I didn't do it: ${refused.call.name} needs your OK, and it wasn't given.")
      }
      if (!mayAskAgain || acted) return Keep
      val lastFailed = steps.lastOrNull()?.let { ToolRunner.failed(it.result) } ?: false
      val claimedWithoutCall = (steps.isEmpty() || lastFailed) && Promises.claimsDone(said) || steps.isEmpty() && Promises.statesPhoneFact(said)
      // A promise counts on questions too ("I'll search your notes"); a reply that asks something back isn't a promise.
      return if (Promises.isPromise(said) || Promises.isRefusalToAct(said) || claimedWithoutCall) AskAgain else Keep
    }

    fun changes(step: GemmaPrompt.ToolUse, specs: List<ToolSpec>): Boolean =
      specs.firstOrNull { it.name == step.call.name }?.riskOf(step.call.arguments) != Risk.READ
  }
}
