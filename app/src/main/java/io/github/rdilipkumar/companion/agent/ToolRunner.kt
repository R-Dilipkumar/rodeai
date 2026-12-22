package io.github.rdilipkumar.companion.agent

import android.util.Log
import io.github.rdilipkumar.companion.BuildConfig
import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolResults
import io.github.rdilipkumar.companion.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

private const val TAG = "Companion"

/**
 * Runs one tool call with every check (the phone locked, asking first, outside text steering the model), and logs it:
 * what it was given, what it gave back, whether the user was asked, how it ended, and under which chat and request.
 */
class ToolRunner(
  private val settings: AppSettings,
  private val approvals: Approvals,
  private val log: ActionLog,
  private val phoneLocked: () -> Boolean,
) {
  /** Where a call comes from: which chat and request, and who started it. */
  data class Origin(
    val source: String,
    val chatId: String? = null,
    val requestId: Long? = null,
    val outsideTextSeen: Boolean = false,
    /** The call this one runs inside, like the workflow a step belongs to. */
    val parentId: Long? = null,
    /** What the user wrote for this request, when a person asked for it. */
    val userWords: String? = null,
  )

  private class Checked(val result: String, val outcome: LogOutcome, val approval: String?)

  suspend fun run(call: ToolCall, tools: List<Tool>, origin: Origin): String {
    val tool = tools.firstOrNull { it.spec.name == call.name }
    val callId = log.newId()
    val startMs = System.currentTimeMillis()
    val checked = withContext(LogPlace(origin.chatId, origin.requestId, callId, origin.source, origin.outsideTextSeen, origin.userWords)) { checkAndRun(call, tool, tools, origin) }
    log.add(
      LogEntry(
        timeMs = startMs,
        kind = LogKind.TOOL,
        source = origin.source,
        name = call.name,
        detail = describe(call),
        result = ToolResults.forHistory(checked.result).take(ActionLog.MAX_RESULT_CHARS),
        changes = tool != null && tool.spec.riskOf(call.arguments) != Risk.READ && checked.outcome == LogOutcome.DONE,
        id = callId,
        chatId = origin.chatId,
        requestId = origin.requestId,
        parentId = origin.parentId,
        outcome = checked.outcome,
        durationMs = System.currentTimeMillis() - startMs,
        approval = checked.approval,
      ),
    )
    return checked.result
  }

  private suspend fun checkAndRun(call: ToolCall, tool: Tool?, tools: List<Tool>, origin: Origin): Checked {
    if (tool == null) {
      Log.w(TAG, "The model asked for a tool that isn't on: ${call.name}")
      return refused("Error: there is no tool called ${call.name}. The tools you have are: ${tools.joinToString { it.spec.name }}.")
    }
    val spec = tool.spec
    val risk = spec.riskOf(call.arguments)
    val allowedLocked = settings.workWhileLocked.value && spec.worksLocked(call.arguments)
    if (phoneLocked() && !allowedLocked && (risk != Risk.READ || spec.outsideTextOf(call.arguments) != OutsideText.NONE)) {
      // Locked, anyone in earshot could ask, so neither changes nor reading files, notes or the screen.
      Log.i(TAG, "Refused ${call.name}: the phone is locked")
      return refused("Error: the phone is locked, so ${call.name} didn't run. Ask the user to unlock the phone first.")
    }
    val askFirst = settings.toolConfig(call.name).asksFirst(spec)
    // Text from the screen, a file or a command may be steering the model, so carrying data out asks even with asking off.
    val steered = origin.outsideTextSeen && spec.sendsOut(call.arguments) && !fromUsersWords(call, spec, origin.userWords)
    val permanent = spec.permanent(call.arguments)
    var approval: String? = null
    if (risk == Risk.DANGER || askFirst || steered || permanent) {
      val why = when {
        steered -> "It read text from the screen, a file, a note or a command first, which could be steering it. "
        permanent -> "This can't be undone. "
        else -> ""
      }
      val what = spec.explain?.invoke(call.arguments)?.let { " It will $it" } ?: ""
      val question = "${why}Allow ${call.name}${describe(call).let { if (it.isEmpty()) "" else " ($it)" }}?$what"
      val asked = askFirst || steered || permanent || approvals.wouldAsk()
      // Only the tool's own ask-first setting can be turned off from the question; the other reasons ask every time.
      val alwaysAllow = if (askFirst && !steered && !permanent && risk != Risk.DANGER) {
        { settings.setToolConfig(call.name, settings.toolConfig(call.name).copy(askFirst = false)) }
      } else {
        null
      }
      val allowed = approvals.ask(question, always = askFirst || steered || permanent, onAlwaysAllow = alwaysAllow)
      if (asked) approval = "$question ${if (allowed) "Allowed." else "Not allowed (or no answer)."}"
      if (allowed && phoneLocked() && !allowedLocked) {
        return Checked("Error: the phone got locked before ${call.name} ran, so it didn't. Ask the user to unlock the phone first.", LogOutcome.REFUSED, approval)
      }
      if (!allowed) {
        Log.i(TAG, "The user said no to ${call.name} ${call.arguments}")
        return Checked("$REFUSED${call.name} didn't run.", LogOutcome.REFUSED, approval)
      }
    }
    val result = try {
      tool.run(ToolArguments(call.arguments)).also {
        Log.i(TAG, "Tool ${call.name} ${call.arguments}: ${if (BuildConfig.DEBUG) it else it.lineSequence().first()}")
      }
    } catch (e: ToolInputException) {
      Log.w(TAG, "Tool ${call.name} got unusable input ${call.arguments}", e)
      return Checked("Error: ${e.message}", LogOutcome.FAILED, approval)
    } catch (e: ToolFailure) {
      Log.w(TAG, "Tool ${call.name} failed with ${call.arguments}", e)
      return Checked("Error: ${e.message}", LogOutcome.FAILED, approval)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // A bug in one tool shows as that tool's error instead of closing the app.
      Log.e(TAG, "Tool ${call.name} broke with ${call.arguments}", e)
      return Checked("Error: ${call.name} broke unexpectedly (${e.javaClass.simpleName}: ${e.message}).", LogOutcome.FAILED, approval)
    }
    // "Error:" at the start means a failure to the rest of the app, so a file that starts that way mustn't look like one.
    return Checked(if (result.startsWith(ERROR)) "Result: $result" else result, LogOutcome.DONE, approval)
  }

  private fun refused(message: String) = Checked(message, LogOutcome.REFUSED, null)

  private fun describe(call: ToolCall): String = call.arguments.entries.joinToString(", ") { "${it.key}: ${it.value}" }

  companion object {
    const val ERROR = "Error:"
    const val REFUSED = "Error: the user said no, so "
    /** Words the model adds or changes itself, like "I am" for "I'm". A short name like Bob, or a "not", isn't one. */
    private val linkingWords = setOf(
      "a", "an", "the", "i", "am", "m", "is", "s", "are", "re", "was", "to", "at", "on", "in", "of", "for", "and", "or", "my", "me", "you", "it", "be", "ll", "ve", "d",
    )

    /**
     * Every value of [call] came from what the user wrote: each number and each word but the [linkingWords] is in it.
     * Outside text can't be steering such a call. A value from a param's own choices, like action=save, is the tool's
     * word, not anyone's text. A call with no values says nothing about where it came from.
     */
    fun fromUsersWords(call: ToolCall, spec: ToolSpec, userWords: String?): Boolean {
      val said = words(userWords ?: return false).toSet()
      if (call.arguments.isEmpty()) return false
      return call.arguments.all { (name, value) ->
        val text = value?.toString().orEmpty()
        spec.params.firstOrNull { it.name == name }?.choices?.any { it.equals(text, ignoreCase = true) } == true ||
          inWords(text, said)
      }
    }

    /** Whether every word and number of [text] is in what the user wrote. */
    fun inUsersWords(text: String, userWords: String?): Boolean = userWords != null && inWords(text, words(userWords).toSet())

    private fun inWords(text: String, said: Set<String>): Boolean = words(text).all { it in said || it in linkingWords }

    // With the marks (\p{M}) that hold a Hindi or Tamil word together.
    private fun words(text: String) = Regex("[\\p{L}\\p{M}]+|\\d+").findAll(text.lowercase()).map { it.value }.toList()

    fun failed(result: String): Boolean = result.startsWith(ERROR)

    /** Matches both ToolRunner.REFUSED and connector refusals ("Error: The user said no or didn't answer..."). */
    fun isRefused(result: String): Boolean = result.startsWith("Error: the user said no", ignoreCase = true)
  }
}
