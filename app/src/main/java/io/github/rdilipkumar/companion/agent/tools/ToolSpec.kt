package io.github.rdilipkumar.companion.agent.tools

enum class ParamType(val gemmaName: String) {
  TEXT("STRING"),
  WHOLE_NUMBER("INTEGER"),
  YES_NO("BOOLEAN"),
  TEXT_LIST("ARRAY"),
}

data class ToolParam(
  val name: String,
  val type: ParamType,
  val description: String,
  val required: Boolean = true,
  val choices: List<String> = emptyList(),
)

enum class Risk { READ, CHANGE, DANGER }

/** Whether a tool's result holds text that neither the user nor the app wrote, which could carry instructions. */
enum class OutsideText {
  NONE,

  /** Only until the reply ends: its result is cut from the chat afterwards, like the screen. */
  THIS_REPLY,

  /** Stays in the chat, like a file's text or a command's output. */
  KEPT,
}

data class ToolSpec(
  val name: String,
  val description: String,
  val params: List<ToolParam>,
  /** The highest risk of any of its actions. */
  val risk: Risk,
  /** For tools with an action choice: actions that are safer than [risk], like reading a list. */
  val actionRisks: Map<String, Risk> = emptyMap(),
  /** Part of the small core that's on from the start; the rest is switched on by the user when they need it. */
  val onByDefault: Boolean = true,
  /** Asks the user before each run until they say otherwise, like an action nobody has checked yet. */
  val askFirstByDefault: Boolean = false,
  /** What it needs on the phone, like Shizuku, so the Tools tab can show what to set up. */
  val needs: Set<Need> = emptySet(),
  val bringsOutsideText: OutsideText = OutsideText.NONE,
  /** For tools with an action choice: actions whose results differ from [bringsOutsideText], like saving a fact. */
  val actionOutsideText: Map<String, OutsideText> = emptyMap(),
  /**
   * True for a call that could carry what the model knows off the phone or into later chats (a link, a message to an
   * app, a saved fact). After the model has read outside text, such a call asks the user first.
   */
  val sendsOut: (arguments: Map<String, Any?>) -> Boolean = { false },
  /** True for a call that can't be undone, like deleting a file: it always asks, even with asking switched off. */
  val permanent: (arguments: Map<String, Any?>) -> Boolean = { false },
  /** True for a call so harmless that it may run on a locked phone, once the user has switched that on. */
  val worksLocked: (arguments: Map<String, Any?>) -> Boolean = { false },
  /** What a call will do, in plain words, for the question asking the user to allow it. */
  val explain: ((arguments: Map<String, Any?>) -> String)? = null,
) {
  fun riskOf(arguments: Map<String, Any?>): Risk = actionOf(arguments)?.let(actionRisks::get) ?: risk

  fun outsideTextOf(arguments: Map<String, Any?>): OutsideText = actionOf(arguments)?.let(actionOutsideText::get) ?: bringsOutsideText

  private fun actionOf(arguments: Map<String, Any?>): String? = arguments[ACTION]?.toString()?.trim()?.lowercase()?.replace(' ', '_')

  companion object {
    const val ACTION = "action"

    /** [sendsOut] for a tool whose [ACTION] is one of [actions]. */
    fun whenActionIs(vararg actions: String): (Map<String, Any?>) -> Boolean =
      { arguments -> arguments[ACTION]?.toString()?.trim()?.lowercase()?.replace(' ', '_') in actions }
  }
}
