package io.github.rdilipkumar.companion.connectors.shell

import io.github.rdilipkumar.companion.agent.tools.Need
import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.OutsideText
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec

object ShellTools {
  val run = ToolSpec(
    name = "shell",
    description = "Runs a shell command or a small script on this phone with adb-level access and returns its output. Use it to " +
      "switch Wi-Fi, Bluetooth, Do Not Disturb or dark mode on or off, to close an app, and to read or change anything " +
      "else on the phone that your other tools can't: any setting, even developer options (settings get or put), how a " +
      "part of the phone is doing (dumpsys), phone properties (getprop), and apps (pm, am).",
    params = listOf(
      ToolParam(
        "command", ParamType.TEXT,
        "One command, or a script in Android's sh: pipes, ;, &&, variables, loops, if and \$(...) work, with grep, awk, sed and " +
          "sort; there is no curl or python. Wi-Fi: svc wifi enable, svc wifi disable. Bluetooth: svc " +
          "bluetooth enable, svc bluetooth disable. Do Not Disturb on: cmd notification set_dnd priority. Do Not Disturb " +
          "off: cmd notification set_dnd off. Dark mode: cmd uimode night yes, cmd uimode night no. Silent mode: cmd audio " +
          "set-ringer-mode SILENT or NORMAL. Close an app: am " +
          "force-stop and its package from find_app.",
      ),
      ToolParam("find", ParamType.TEXT, "Only return output lines that contain this text, for example level.", required = false),
    ),
    risk = Risk.CHANGE,
    needs = setOf(Need.SHIZUKU),
    bringsOutsideText = OutsideText.KEPT,
    sendsOut = { arguments -> ShellPolicy.sendsOut(arguments["command"]?.toString().orEmpty()) },
    worksLocked = { arguments -> ShellPolicy.isQuickSwitch(arguments["command"]?.toString().orEmpty()) },
  )

  val all = listOf(run)

  const val GUIDE =
    "When the user asks to turn on, turn off or switch something on the phone, or to close an app, call shell. If it says " +
      "Shizuku isn't ready, tell the user what it says they need to do."
}
