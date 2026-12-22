package io.github.rdilipkumar.companion.connectors.custom

import io.github.rdilipkumar.companion.agent.ToolRunner
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowsTest {
  @Test
  fun aStepLineKeepsSpacesInsideValues() {
    val step = Workflows.parseStep("files action=write path=Notes/{day}.md text=buy milk and eggs")
    assertEquals("files", step.tool)
    assertEquals(mapOf("action" to "write", "path" to "Notes/{day}.md", "text" to "buy milk and eggs"), step.values)
    assertEquals(step, Workflows.parseStep(Workflows.formatStep(step)))
    assertEquals(WorkflowStep("phone"), Workflows.parseStep("phone"))
    assertThrows(ToolInputException::class.java) { Workflows.parseStep("files read the note") }
  }

  @Test
  fun valuesAreEverythingButStepResultsAndTheDate() {
    val steps = listOf(
      Workflows.parseStep("files action=read path=Notes/{day}.md"),
      Workflows.parseStep("do target=https://example.com/?q={step1} text={today} by {who}"),
    )
    assertEquals(listOf("day", "who"), Workflows.valuesUsed(steps))
    assertEquals(emptyList<String>(), Workflows.problems(steps))
    assertTrue(Workflows.problems(listOf(Workflows.parseStep("files action=read path={step2}"))).single().contains("hasn't run yet"))
    assertTrue(Workflows.problems(emptyList()).isNotEmpty())
  }

  @Test
  fun stepsRunInOrderAndPassResultsOn() = runBlocking {
    val calls = mutableListOf<ToolCall>()
    val workflow = CustomTool(
      "read_and_open", "Reads then opens.", CustomAction.STEPS,
      params = listOf(CustomParam("day", "The day.")),
      steps = listOf(
        Workflows.parseStep("files action=read path=Notes/{day}.md"),
        Workflows.parseStep("notes action=save text={step1} {today}"),
      ),
    )
    val result = Workflows.run(workflow, mapOf("day" to "2026-12-09")) { call ->
      calls += call
      if (call.name == "files") "example.com" else "Opened."
    }
    assertEquals("Notes/2026-12-09.md", calls[0].arguments["path"])
    assertEquals("example.com ${LocalDate.now()}", calls[1].arguments["text"])
    assertEquals("Step 1 files: example.com\nStep 2 notes: Opened.", result)
  }

  @Test
  fun aStepTheUserSaidNoToReadsAsANoToTheWholeTool() {
    val workflow = CustomTool(
      "copy_note", "Copies a note.", CustomAction.STEPS,
      steps = listOf(Workflows.parseStep("files action=read path=a.txt"), Workflows.parseStep("files action=write path=b.txt text={step1}")),
    )
    val failure = assertThrows(ToolFailure::class.java) {
      runBlocking {
        Workflows.run(workflow, emptyMap()) { call ->
          if (call.arguments["action"] == "read") "hello" else "${ToolRunner.REFUSED}files didn't run."
        }
      }
    }
    assertEquals("${ToolRunner.REFUSED}copy_note stopped at step 2 (files).", "Error: ${failure.message}")
  }

  @Test
  fun aFailedStepStopsTheRest() {
    val workflow = CustomTool(
      "two", "Two steps.", CustomAction.STEPS,
      steps = listOf(Workflows.parseStep("files action=list"), Workflows.parseStep("phone action=time")),
    )
    var calls = 0
    val failure = assertThrows(ToolFailure::class.java) {
      runBlocking {
        Workflows.run(workflow, emptyMap()) {
          calls++
          "Error: no access"
        }
      }
    }
    assertEquals(1, calls)
    assertTrue(failure.message!!, "stopped at step 1 (files): no access" in failure.message!!)
  }

  @Test
  fun aWorkflowCallingItselfStops() {
    val workflow = CustomTool("loop", "Calls itself.", CustomAction.STEPS, steps = listOf(WorkflowStep("loop")))
    lateinit var runStep: suspend (ToolCall) -> String
    runStep = { _ ->
      try {
        Workflows.run(workflow, emptyMap(), runStep)
      } catch (e: ToolFailure) {
        "Error: ${e.message}"
      }
    }
    val failure = assertThrows(ToolFailure::class.java) { runBlocking { Workflows.run(workflow, emptyMap(), runStep) } }
    assertTrue(failure.message!!, "too deep" in failure.message!!)
  }

  @Test
  fun actionsAreGroupedByTheAppTheyReach() {
    fun app(kind: CustomAction, template: String, app: String = "") = CustomTools.appOf(CustomTool("a_b", "x", kind, template, app = app))
    assertEquals("com.google.android.keep", app(CustomAction.INTENT, "intent:#Intent;action=x;package=com.google.android.keep;end"))
    assertEquals("youtube.com", app(CustomAction.LINK, "https://www.youtube.com/results?search_query={q}"))
    assertEquals("smsto", app(CustomAction.LINK, "smsto:{number}"))
    assertEquals("Phone (shell)", app(CustomAction.SHELL, "settings get global {k}"))
    assertEquals("Obsidian", app(CustomAction.STEPS, "", app = "Obsidian"))
  }

  @Test
  fun aWorkflowNeedsValidStepsToBeSaved() {
    val good = CustomTool(
      "read_note", "Reads a note.", CustomAction.STEPS,
      params = listOf(CustomParam("day", "The day.")),
      steps = listOf(Workflows.parseStep("files action=read path=Notes/{day}.md")),
    )
    assertEquals(emptyList<String>(), CustomTools.problems(good, setOf("files")))
    assertTrue(CustomTools.problems(good.copy(steps = emptyList()), emptySet()).any { "at least one step" in it })
    assertTrue(CustomTools.problems(good.copy(params = emptyList()), emptySet()).any { "no blank called day" in it })
  }

  @Test
  fun aQuotedValueCanHoldKeyLikeText() {
    val step = Workflows.parseStep("files action=write path=a.txt text=\"width=100 height=50\"")
    assertEquals(mapOf("action" to "write", "path" to "a.txt", "text" to "width=100 height=50"), step.values)
    assertEquals(step, Workflows.parseStep(Workflows.formatStep(step)))
    assertThrows(ToolInputException::class.java) { Workflows.parseStep("files text=\"open") }
  }

  @Test
  fun aShellScriptStepSurvivesTheEditor() {
    val commands = listOf(
      "dumpsys battery | awk '/temperature/ {print \$2/10}'", "echo \"a\" b=1", "n=0; for i in 1 2; do n=\$((n+i)); done; echo \"\${n}\"", "echo a\necho b=2", "\"/system/bin/ls\" x", "[ -f /sdcard/a ]",
      "grep 'a\\b' /sdcard/x=1",
    )
    val steps = commands.map { WorkflowStep("shell", mapOf("command" to it, "find" to "x y")) }
    assertEquals(steps, Workflows.parseSteps(steps.joinToString("\n", transform = Workflows::formatStep)))
    assertEquals(emptyList<String>(), Workflows.valuesUsed(steps))
    assertEquals(listOf("minutes"), Workflows.valuesUsed(listOf(WorkflowStep("shell", mapOf("command" to "echo {minutes} | awk '{print \$1}'")))))
    assertTrue(Workflows.untried(steps, steps.map { ToolCall(it.tool, it.values) }).isEmpty())
    assertEquals("echo \"hi\" there", Workflows.parseStep("shell command=\"echo \"hi\" there\"").values["command"])
  }

  @Test
  fun aValueIsEncodedInALinkAndQuotedInACommand() {
    val link = Workflows.encoderFor("do", "target", "tel:{step1}")
    assertEquals("%2B91%2098765%2043210", link("+91 98765 43210"))
    assertEquals("+91 98765", Workflows.encoderFor("do", "target", "{app}")("+91 98765"))
    assertEquals("hi there", Workflows.encoderFor("do", "text", "{message}")("hi there"))
    val word = Workflows.encoderFor("shell", "command", "settings get global {key}")
    assertEquals("airplane_mode_on", word("airplane_mode_on"))
    assertEquals("'a b; reboot'", word("a b; reboot"))
    assertEquals("\"it's\"", word("it's"))
    assertThrows(ToolInputException::class.java) { word("it's \"x\"") }
  }

  @Test
  fun aStepCountsAsTriedWhenTheSameCallRanWithAnyValue() {
    val steps = listOf(
      Workflows.parseStep("read_data what=contacts find={name} one=true"),
      Workflows.parseStep("do action=dial target=tel:{step1}"),
    )
    val tried = listOf(
      ToolCall("read_data", mapOf("what" to "Contacts", "find" to "Mom", "one" to true)),
      ToolCall("do", mapOf("action" to "dial", "target" to "tel:+919876543210")),
    )
    assertEquals(emptyList<Int>(), Workflows.untried(steps, tried))
    assertEquals(listOf(1), Workflows.untried(steps, tried.take(1)))
    assertEquals(listOf(0, 1), Workflows.untried(steps, listOf(ToolCall("do", mapOf("action" to "view", "target" to "tel:1")))))
    val list = Workflows.parseStep("do action=send extras=a=1,b={x}")
    assertTrue(Workflows.matches(list, ToolCall("do", mapOf("action" to "send", "extras" to listOf("a=1", " b=2")))))
  }

  @Test
  fun aStepWithTheWrongAppPointsToTheCallThatWorked() {
    val worked = listOf(
      ToolCall("find_app", mapOf("words" to "Clock")),
      ToolCall("do", mapOf("action" to "set_timer", "app" to "com.android.deskclock", "extras" to listOf("length=10"))),
    )
    val step = Workflows.parseStep("do action=set_timer app=Clock extras=length={seconds}")
    assertEquals(listOf(0), Workflows.untried(listOf(step), worked))
    assertEquals("do action=set_timer app=com.android.deskclock extras=\"length=10\"", Workflows.workedCallLike(step, worked))
    assertEquals(null, Workflows.workedCallLike(Workflows.parseStep("phone action=time"), worked))
  }

  @Test
  fun aListWrittenInBracketsMatchesTheCallThatWorked() {
    val step = Workflows.parseStep("do action=set_timer app=com.android.deskclock extras=[android.intent.extra.alarm.LENGTH={seconds}]")
    assertEquals("android.intent.extra.alarm.LENGTH={seconds}", step.values["extras"])
    val worked = ToolCall("do", mapOf("action" to "set_timer", "app" to "com.android.deskclock", "extras" to listOf("android.intent.extra.alarm.LENGTH=300")))
    assertTrue(Workflows.matches(step, worked))
    assertEquals("a=1,b=2", Workflows.parseStep("do extras=[\"a=1\", \"b=2\"]").values["extras"])
    assertEquals(listOf("seconds"), Workflows.valuesUsed(listOf(step)))
    assertEquals(listOf("a=1", "b=2"), io.github.rdilipkumar.companion.agent.tools.ToolArguments(mapOf("x" to "[a=1, \"b=2\"]")).textListOrEmpty("x"))
  }
}
