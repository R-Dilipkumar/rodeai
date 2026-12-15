package io.github.rdilipkumar.companion.voice

import io.github.rdilipkumar.companion.agent.GemmaPrompt
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.connectors.apps.AppsTools
import io.github.rdilipkumar.companion.connectors.phone.PhoneTools
import io.github.rdilipkumar.companion.connectors.shell.ShellTools
import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenReplyTest {
  private val specs = AppsTools.all + PhoneTools.all + ShellTools.all
  private val pause = step("phone", "Paused.", "action" to "media", "value" to "pause")
  private val dndOn = step("shell", "Done.", "command" to "cmd notification set_dnd priority")

  private fun step(tool: String, result: String, vararg arguments: Pair<String, String>) =
    GemmaPrompt.ToolUse(ToolCall(tool, mapOf(*arguments)), result)

  private fun spoken(answer: String, vararg steps: GemmaPrompt.ToolUse) = SpokenReply.of(answer, steps.toList(), specs)

  @Test
  fun aJobThatWorkedIsJustDone() {
    assertEquals("Done.", spoken("I paused the music for you.", pause))
    assertEquals("Done.", spoken("Do Not Disturb is on.", dndOn, pause))
    assertEquals("Done.", spoken("Clock is closed.", step("find_app", "Apps that match", "words" to "clock"), dndOn))
  }

  @Test
  fun anAnswerIsSaidInFull() {
    val status = step("phone", "Battery 52%", "action" to "status")
    assertEquals("Paris.", spoken("Paris."))
    assertEquals("It's at 52%.", spoken("It's at 52%.", status))
    assertEquals("It's at 52% and paused.", spoken("It's at 52% and paused.", status, pause))
    assertEquals("USB debugging is on.", spoken("USB debugging is on.", step("shell", "1", "command" to "settings get global adb_enabled")))
    assertEquals("I found no such app.", spoken("I found no such app.", step("find_app", "No installed app", "words" to "x")))
  }

  @Test
  fun aFailureOrQuestionIsSaidInFull() {
    assertEquals("Start Shizuku first.", spoken("Start Shizuku first.", step("shell", "Error: Not done", "command" to "svc wifi enable")))
    assertEquals("Paused. Anything else?", spoken("Paused. Anything else?", pause))
  }
}
