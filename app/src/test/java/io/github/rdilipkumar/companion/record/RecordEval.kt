package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.agent.EvalModel
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Plays recorded jobs to the model and runs its scripts on the emulator, with the app's own code. RECORD_EVAL is the
 * folder of recordings, RECORD_HAND the program that resets the phone and checks the result on its own.
 */
class RecordEval {
  private val folder = System.getenv("RECORD_EVAL")?.let(::File)
  private val hand = System.getenv("RECORD_HAND")
  private val only = System.getenv("RECORD_ONLY")?.split(',')?.toSet()
  private val device = "emulator-5554"

  private fun run(vararg command: String, timeoutS: Long = 60): String {
    val process = ProcessBuilder(*command).redirectErrorStream(true).start()
    val said = process.inputStream.bufferedReader().readText()
    process.waitFor(timeoutS, TimeUnit.SECONDS)
    return said.replace("\r", "")
  }

  private val adb = object : PhoneShell {
    private val program = System.getenv("ADB").orEmpty()
    private val apk by lazy { run(program, "-s", device, "shell", "pm path io.github.rdilipkumar.companion.dev").lineSequence().first().removePrefix("package:").trim() }

    // Written to a file first: adb and Windows each have their own idea of quotes.
    override suspend fun sh(script: String): String {
      val file = File.createTempFile("job", ".sh").apply { writeText(script + "\n") }
      run(program, "-s", device, "push", file.path, "/data/local/tmp/job.sh")
      file.delete()
      return run(program, "-s", device, "shell", "sh /data/local/tmp/job.sh 2>&1")
    }

    override suspend fun hands(vararg arguments: String): String =
      sh("CLASSPATH=$apk app_process / io.github.rdilipkumar.companion.record.shell.ShellHands ${arguments.joinToString(" ", transform = ShellHandsCommand::quoted)}")
  }

  private fun cases(): List<String> =
    folder!!.listFiles { file -> file.name.endsWith(".seen") }.orEmpty().map { it.name.removeSuffix(".seen") }.sorted().filter { only == null || it in only }

  private fun story(case: String): Story {
    val seen = File(folder, "$case.seen").readLines().filter { it.startsWith("{") }.map { Json.decodeFromString(Seen.serializer(), it) }
    val told = Json.parseToJsonElement(File(folder, "$case.json").readText()).jsonObject
    val steps = RecordedSteps("io.github.rdilipkumar.companion.dev", setOf("com.google.android.apps.nexuslauncher")).of(seen)
    val apps = Story.apps(steps)
    val after = PhoneState.read(File(folder, "$case.after").readText())
    val changes = after.since(PhoneState.read(File(folder, "$case.before").readText()), apps, doneAgoS = HAND_S)
    val title = told.getValue("title").jsonPrimitive.content
    val about = title + " " + steps.joinToString(" ", transform = ToolMaker::plain)
    val words = File(folder, "$case.words").readText().lineSequence().firstOrNull { it.startsWith("{") }?.let { Json.decodeFromString(FrontScreen.serializer(), it).words }.orEmpty()
    val end = listOfNotNull(steps.lastOrNull()?.let(ToolMaker::plain), words.firstOrNull()).joinToString(" ")
    return Story(title, steps, changes, after.front, words, apps.associateWith { Story.fitting(runBlocking { AppActions.of(adb, it) }, about, end) })
  }

  private companion object {
    /** How long after the last press the test's hand reads the phone's state. */
    const val HAND_S = 4
  }

  @Test
  fun writesTheStateScript() {
    File(folder ?: return assumeTrue("RECORD_EVAL isn't set", false), "state.sh").writeText(PhoneState.SCRIPT + "\n")
  }

  @Test
  fun tellsTheStories() {
    assumeTrue("RECORD_EVAL isn't set", folder != null)
    File(folder, "stories.txt").writeText(cases().joinToString("\n\n") { "=== $it\n" + story(it).tell() })
  }

  @Test
  fun doesTheJobsAgain() = runBlocking<Unit> {
    assumeTrue("RECORD_EVAL and RECORD_HAND aren't set", folder != null && hand != null && System.getenv("AGENT_EVAL_URL") != null)
    val model = EvalModel(System.getenv("AGENT_EVAL_URL"))
    val phone = PhoneScript(adb)
    val tries = mutableListOf<String>()
    val runner = object : ScriptRunner by phone {
      override suspend fun run(line: String): String = phone.run(line).also { tries += "$line  ->  ${it.take(90).replace('\n', ' ')}" }
    }
    val report = StringBuilder()
    fun say(line: String) = report.appendLine(line).also { println(line); File(folder, "report-${System.getenv("AGENT_EVAL_LABEL") ?: "run"}.txt").writeText(report.toString()) }
    val done = mutableMapOf<String, String>()
    for (case in cases()) {
      val story = story(case)
      if (story.steps.isEmpty() && story.changes.isEmpty()) {
        say("  --   $case: nothing was recorded, so no script")
        continue
      }
      var tried = ""
      tries.clear()
      val ready: suspend () -> Unit = { tries += "(start again)"; run("python", "-I", hand!!, "reset", folder!!.path, case) }
      val written = ScriptWriter({ model.write(it) }, runner, ready).write(story)
      tried += "script"
      var how = "script, try ${written.tries}"
      var lines = written.lines
      if (!written.works) {
        val presses = PhoneScript.ofPresses(story.steps)
        if (presses != null) {
          ready()
          val (said, wrong) = ScriptWriter({ "" }, runner).check(story, presses)
          how = "presses" + if (wrong.isEmpty()) "" else ", own check says no: ${wrong.joinToString().take(160)} said: ${said.joinToString(" | ").take(200)}"
          lines = presses
        } else {
          how = "no presses with names"
        }
      }
      val worked = run("python", "-I", hand!!, "check", folder!!.path, case).trim().endsWith("yes")
      done[case] = if (!worked) "no" else if (how.startsWith("script")) how else "presses"
      say("${if (worked) "WORKS" else " no  "} $case [$how] ${lines.joinToString(" ; ").take(230)}")
      if (!worked || written.tries > 1) {
        say("        last still wrong: ${written.stillWrong.joinToString("; ").take(220)}")
        tries.filter { "press {" !in it }.forEach { say("          $it") }
      }
    }
    say("\n${done.count { it.value != "no" }} of ${done.size} jobs done again: first script ${done.count { it.value == "script, try 1" }}, corrected script ${done.count { it.value.startsWith("script") && it.value != "script, try 1" }}, presses ${done.count { it.value == "presses" }}")
  }
}
