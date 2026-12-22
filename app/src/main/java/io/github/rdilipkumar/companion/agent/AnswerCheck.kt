package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.connectors.vault.MemoryParser
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

/** What to do with a reply that ended in words instead of a tool call. */
sealed interface AnswerCheck {
  data object Keep : AnswerCheck

  /** It promised, refused or claimed an action it never took: ask again with a tool call opened for it. */
  data object AskAgain : AnswerCheck

  /** The user said no and the reply hid that: say [text] instead. */
  data class SayRefused(val toolName: String, val text: String) : AnswerCheck

  /** The user asked about themselves and the notes had nothing: the reply is [UNKNOWN], however the model put it. */
  data object SayUnknown : AnswerCheck

  companion object {
    /** The user's words for it. */
    const val UNKNOWN = "Sorry, I don't know about that."

    private val aboutThemselves = Regex("\\b(my|me|mine|i|i'm|i've|i'd)\\b", RegexOption.IGNORE_CASE)

    fun of(said: String, steps: List<GemmaPrompt.ToolUse>, specs: List<ToolSpec>, mayAskAgain: Boolean, asked: String = ""): AnswerCheck {
      val notesHadNothing = steps.isNotEmpty() && steps.all { it.call.name == "notes" && it.result.startsWith("Found nothing") }
      val aboutUser = aboutThemselves.containsMatchIn(asked) && MemoryParser.isQuestion(asked)
      // Every look-up failed or there was none, and the reply says it doesn't have it, in whatever words.
      val saidUnknown = steps.all { ToolRunner.failed(it.result) || it.result.startsWith("Found nothing") } && MemoryParser.looksUncertain(said)
      // "I can't check your battery": one of its tools can, so that comes before giving up.
      if (mayAskAgain && steps.isEmpty() && Promises.isRefusalToAct(said)) return AskAgain
      if (aboutUser && (notesHadNothing || saidUnknown) && said.trim() != UNKNOWN) return SayUnknown
      val acted = steps.any { !ToolRunner.failed(it.result) && changes(it, specs) }
      val refused = steps.lastOrNull()?.takeIf { ToolRunner.isRefused(it.result) }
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
