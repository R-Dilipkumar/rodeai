package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolParam
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class TemplateChatTest {
  private val clock = ToolSpec(
    "clock", "Timer or alarm.",
    listOf(ToolParam("action", ParamType.TEXT, "timer or alarm.", choices = listOf("timer", "alarm")), ToolParam("seconds", ParamType.WHOLE_NUMBER, "Length.", required = false)),
    Risk.CHANGE,
  )

  @Test
  fun toolsAreOpenAiFunctions() {
    val function = Json.parseToJsonElement(TemplateChat.toolsJson(listOf(clock))).jsonArray.single().jsonObject["function"]!!.jsonObject
    assertEquals("clock", function["name"]!!.jsonPrimitive.content)
    val parameters = function["parameters"]!!.jsonObject
    assertEquals("integer", parameters["properties"]!!.jsonObject["seconds"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    assertEquals(listOf("action"), parameters["required"]!!.jsonArray.map { it.jsonPrimitive.content })
  }

  @Test
  fun toolUsesBecomeCallsAndResults() {
    val messages = Json.parseToJsonElement(
      TemplateChat.messagesJson(
        "Be brief.",
        listOf(GemmaPrompt.Turn(GemmaPrompt.Role.USER, "5 minute timer")),
        listOf(GemmaPrompt.ToolUse(ToolCall("clock", mapOf("action" to "timer", "seconds" to 300L)), "Started.")),
      ),
    ).jsonArray
    assertEquals(listOf("system", "user", "assistant", "tool"), messages.map { it.jsonObject["role"]!!.jsonPrimitive.content })
    assertEquals("Started.", messages[3].jsonObject["content"]!!.jsonPrimitive.content)
  }

  @Test
  fun aRequestWithoutAReplyIsJoinedToTheNextOne() {
    val turns = listOf(GemmaPrompt.Turn(GemmaPrompt.Role.USER, "hi 😊"), GemmaPrompt.Turn(GemmaPrompt.Role.USER, "are you there?"))
    val messages = Json.parseToJsonElement(TemplateChat.messagesJson("Be brief.", turns, emptyList())).jsonArray
    assertEquals(listOf("system", "user"), messages.map { it.jsonObject["role"]!!.jsonPrimitive.content })
    assertEquals("hi 😊\n\nare you there?", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
  }

  @Test
  fun readsTheParsedReply() {
    val reply = TemplateChat.parseReply("""{"content":"","reasoning":"","tool_calls":[{"name":"clock","arguments":"{\"action\":\"timer\",\"seconds\":300}"}]}""")
    assertEquals(ToolCall("clock", mapOf("action" to "timer", "seconds" to 300L)), reply.calls.single())
  }
}
