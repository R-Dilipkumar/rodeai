package io.github.rdilipkumar.companion.connectors.screen

import io.github.rdilipkumar.companion.agent.tools.Need
import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

object ScreenTools {
  val directions = listOf("down", "up", "left", "right")
  val buttons = listOf("back", "home", "recent_apps", "notifications", "quick_settings", "lock_screen", "screenshot")
  val actions = listOf("read", "tap", "type", "scroll")

  val screen = ToolSpec(
    name = "screen",
    description = "Works the screen of the app in front like a person: read shows what's on it as a numbered list; tap, " +
      "type and scroll use a number from the newest list. Each gives back the new screen.",
    params = listOf(
      ToolParam("action", ParamType.TEXT, "What to do.", choices = actions),
      ToolParam("number", ParamType.WHOLE_NUMBER, "tap, type, scroll: the item's number in the newest list.", required = false),
      ToolParam("text", ParamType.TEXT, "type: the text to type, replacing what's in the field.", required = false),
      ToolParam("enter", ParamType.YES_NO, "type: true to press Enter after, for example to search.", required = false),
      ToolParam("hold", ParamType.YES_NO, "tap: true to press and hold.", required = false),
      ToolParam("direction", ParamType.TEXT, "scroll: which way.", required = false, choices = directions),
    ),
    risk = Risk.CHANGE,
    actionRisks = mapOf("read" to Risk.READ),
    bringsOutsideText = OutsideText.THIS_REPLY,
    needs = setOf(Need.SCREEN_CONTROL),
  )

  val phoneButton = ToolSpec(
    name = "phone_button",
    description = "Presses one of the phone's own buttons: back, home, recent apps, pull down the notifications or quick " +
      "settings, lock the screen, or take a screenshot.",
    params = listOf(ToolParam("button", ParamType.TEXT, "Which one.", choices = buttons)),
    risk = Risk.CHANGE,
    // It gives back the new screen, notifications included.
    bringsOutsideText = OutsideText.THIS_REPLY,
    needs = setOf(Need.SCREEN_CONTROL),
  )

  val all = listOf(screen, phoneButton)

  const val GUIDE =
    "To do something inside an app that your other tools can't, like tapping a button or typing in a box, use screen: " +
      "read first to see it, then tap, type or scroll with a number from the newest list. If what you need isn't in the " +
      "list, scroll down to look for it. Never tap something else instead: if you can't find it, say so."
}
