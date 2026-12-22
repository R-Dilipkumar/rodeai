package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.GemmaToolFormat
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

/**
 * Builds prompts in Gemma 4's own chat format, the same text the template inside the GGUF produces
 * with thinking off (GemmaPromptTest checks this against a real render of that template).
 * Gemma 4 thinks only if the system turn asks for it with <|think|>, so leaving that out is all it takes.
 */
object GemmaPrompt {
  enum class Role(val tag: String) { USER("user"), MODEL("model") }

  /** [thought]: what the model thought before the call, kept only while the reply it belongs to goes on. */
  data class ToolUse(val call: ToolCall, val result: String, val thought: String = "", val durationMs: Long = 0)

  /** [position]: where it stands in the chat, to know which turns were dropped. */
  data class Turn(val role: Role, val text: String, val toolUses: List<ToolUse> = emptyList(), val position: Int = -1)

  /**
   * The part that doesn't change between turns, so its work can be saved and reused. [tailTools] and [tailText] go
   * last because they change most often: changing them leaves [stableStart] as it was, so only they are read again.
   */
  fun prefix(
    system: String,
    tools: List<ToolSpec> = emptyList(),
    tailTools: List<ToolSpec> = emptyList(),
    tailText: String = "",
    think: Boolean = false,
  ): String =
    stableStart(system, tools, think) + tailTools.joinToString("") { GemmaToolFormat.declaration(it) } +
      (if (tailText.isBlank()) "" else "\n\n${clean(tailText)}") + "<turn|>\n"

  fun stableStart(system: String, tools: List<ToolSpec>, think: Boolean = false): String =
    "<bos><|turn>system\n${if (think) "$THINK\n" else ""}${clean(system)}${tools.joinToString("") { GemmaToolFormat.declaration(it) }}"

  /** In the system turn, asks Gemma 4 to think before answering, in a `<|channel>thought … <channel|>` block. */
  const val THINK = "<|think|>"

  fun build(
    system: String,
    turns: List<Turn>,
    tools: List<ToolSpec> = emptyList(),
    unfinishedToolUses: List<ToolUse> = emptyList(),
    tailTools: List<ToolSpec> = emptyList(),
    tailText: String = "",
    think: Boolean = false,
  ): String = buildString {
    append(prefix(system, tools, tailTools, tailText, think))
    for (turn in turns) {
      append("<|turn>${turn.role.tag}\n")
      turn.toolUses.forEach { append(toolUseText(it, withThought = false)) }
      append("${clean(turn.text)}<turn|>\n")
    }
    append("<|turn>model\n")
    // Google: thoughts stay between the tool calls of one reply, and go once the reply is over.
    unfinishedToolUses.forEach { append(toolUseText(it, withThought = think)) }
  }

  private fun toolUseText(use: ToolUse, withThought: Boolean): String =
    (if (withThought && use.thought.isNotBlank()) "<|channel>thought\n${clean(use.thought)}<channel|>" else "") +
      GemmaToolFormat.call(use.call) + GemmaToolFormat.response(use.call.name, clean(use.result))

  /**
   * Text between these two marks is read by the model as plain text, so nothing in it can act as one of the model's
   * control tokens, whatever the tokens are. The native tokenizer (companion_jni.cpp, tokenize) takes the marks out.
   * Private-use characters, so they never come from a keyboard.
   */
  const val TEXT_START = '\uE000'
  const val TEXT_END = '\uE001'

  fun asText(text: String): String = "$TEXT_START${text.filterNot { it == TEXT_START || it == TEXT_END }}$TEXT_END"

  /** The prompt as the model reads it, without the marks: for a model that isn't run through this app's tokenizer. */
  fun plain(prompt: String): String = prompt.filterNot { it == TEXT_START || it == TEXT_END }

  // Kept as a second guard, and so the model doesn't see marker-like text it might copy into its own replies.
  private val controlMarker = Regex("""<\|?(bos|eos|turn|channel|think|tool|tool_call|tool_response|image|audio|video)\|?>""")

  fun clean(text: String): String {
    var cleaned = text
    while (true) {
      val next = cleaned.replace(controlMarker, "").replace(GemmaToolFormat.QUOTE, "")
      if (next == cleaned) return asText(cleaned.trim())
      cleaned = next
    }
  }
}
