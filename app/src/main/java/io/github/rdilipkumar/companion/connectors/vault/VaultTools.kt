package io.github.rdilipkumar.companion.connectors.vault

import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

object VaultTools {
  const val GUIDE =
    "You forget everything said in a chat once it ends, except the memory note at the end of these instructions. " +
      "Use notes to save or forget a fact about the user, and to search what they told you, wrote or asked in earlier chats. " +
      "A question about the user (their codes, numbers, people, plans) is answered from the notes, never from the web."

  val actions = listOf("save", "forget", "search")

  val notes = ToolSpec(
    name = "notes",
    description = "The user's notes and memory: search looks through what they wrote or told you before; save keeps a " +
      "fact about them for every later chat (a newer fact about the same thing replaces the old one); forget drops one. " +
      "Use it whenever the user asks what they wrote or said, or says remember or forget.",
    params = listOf(
      ToolParam("action", ParamType.TEXT, "What to do.", choices = actions),
      ToolParam(
        "text",
        ParamType.TEXT,
        "save: one short sentence, like Favourite colour is teal. forget: what it's about. search: the words to look for.",
      ),
      ToolParam("section", ParamType.TEXT, "save: where it belongs.", required = false, choices = MemoryNote.SECTIONS),
    ),
    risk = Risk.CHANGE,
    actionRisks = mapOf("search" to Risk.READ),
    actionOutsideText = mapOf("search" to OutsideText.KEPT),
    sendsOut = ToolSpec.whenActionIs("save"),
  )

  val all = listOf(notes)
}
