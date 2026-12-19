package io.github.rdilipkumar.companion.connectors.custom

import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.settings.ToolConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomToolsTest {
  private val readSetting = CustomTool(
    name = "global_setting",
    description = "Tells what a global setting is set to.",
    action = CustomAction.SHELL,
    template = "settings get global {key}",
    params = listOf(CustomParam("key", "The setting's name.")),
  )

  private val search = CustomTool(
    name = "youtube_search",
    description = "Searches YouTube.",
    action = CustomAction.LINK,
    template = "https://www.youtube.com/results?search_query={query}",
    params = listOf(CustomParam("query", "What to search for.")),
  )

  @Test
  fun aNewToolIsOnAndAsksTheFirstTime() {
    val blank = ToolConfig()
    listOf(readSetting, search, readSetting.copy(action = CustomAction.TERMUX), callContact).forEach { tool ->
      val spec = CustomTools.spec(tool)
      assertTrue(tool.name, blank.isOn(spec))
      assertTrue(tool.name, blank.asksFirst(spec))
    }
    assertFalse(ToolConfig(on = true, askFirst = false).asksFirst(CustomTools.spec(callContact)))
  }

  @Test
  fun stepsReadAsPlainWords() {
    assertEquals(
      listOf("Read contacts matching {name} (one match)", "Do dial tel:{step1}"),
      CustomTools.plainSteps(callContact),
    )
    assertEquals("read contacts matching {name} (one match), then do dial tel:{step1}.", CustomTools.spec(callContact).explain!!(emptyMap()))
    assertEquals("read contacts matching Mom (one match), then do dial tel:{step1}.", CustomTools.spec(callContact).explain!!(mapOf("name" to "Mom")))
    assertEquals(listOf("Open https://www.youtube.com/results?search_query={query}"), CustomTools.plainSteps(search))
  }

  private val callContact = CustomTool(
    name = "call_contact",
    description = "Calls a contact by name.",
    params = listOf(CustomParam("name", "Who to call.")),
    app = "com.android.contacts",
    steps = listOf(
      Workflows.parseStep("read_data what=contacts find={name} one=true"),
      Workflows.parseStep("do action=dial target=tel:{step1}"),
    ),
  )

  @Test
  fun aGoodToolHasNoProblems() {
    assertEquals(emptyList<String>(), CustomTools.problems(readSetting, setOf("open_app")))
    assertEquals(emptyList<String>(), CustomTools.problems(search, setOf("open_app")))
  }

  @Test
  fun findsWhatsWrongInPlainWords() {
    fun problems(tool: CustomTool) = CustomTools.problems(tool, setOf("open_app"))
    assertTrue(problems(readSetting.copy(name = "Bad Name")).any { "name" in it })
    assertTrue(problems(readSetting.copy(name = "open_app")).any { "already called" in it })
    assertTrue(problems(readSetting.copy(description = " ")).any { "Say what the tool does" in it })
    assertTrue(problems(readSetting.copy(template = "settings get global x")).any { "isn't used" in it })
    assertTrue(problems(readSetting.copy(template = "settings get global {key} {other}")).any { "no blank called other" in it })
    assertTrue(problems(readSetting.copy(template = "settings get global {key} | grep x")).any { "can't be used" in it })
    assertTrue(problems(readSetting.copy(template = "{key} get global")).any { "first word" in it })
    assertTrue(problems(readSetting.copy(params = readSetting.params + readSetting.params)).any { "Two blanks" in it })
    assertTrue(problems(search.copy(template = "file:///sdcard/{query}")).any { "private files" in it })
    assertTrue(problems(search.copy(template = "javascript:{query}")).any { "private files" in it })
    assertTrue(problems(search.copy(template = "www.youtube.com/{query}")).any { "its kind" in it })
  }

  @Test
  fun aValueStaysOneWordOfTheCommand() {
    val command = CustomTools.shellCommand(readSetting, mapOf("key" to "a b; reboot"))
    assertEquals(listOf("settings", "get", "global", "a b; reboot"), command)
  }

  @Test
  fun aValueIsEncodedInsideTheLink() {
    assertEquals(
      "https://www.youtube.com/results?search_query=lofi%20%26%20rain",
      CustomTools.link(search, mapOf("query" to "lofi & rain")),
    )
  }

  @Test
  fun aMissingValueIsReported() {
    assertThrows(ToolInputException::class.java) { CustomTools.shellCommand(readSetting, emptyMap()) }
  }

  @Test
  fun savedToolsReadBackTheSame() {
    val tools = listOf(readSetting, search, callContact)
    assertEquals(tools, CustomTools.decodeAll(CustomTools.encodeAll(tools)))
    assertTrue("\"workflow\"" in CustomTools.encodeAll(listOf(callContact)))
  }
}
