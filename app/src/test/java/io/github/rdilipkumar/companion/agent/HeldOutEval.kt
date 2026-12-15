package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.connectors.apps.AppsTools
import io.github.rdilipkumar.companion.connectors.custom.CustomTools
import io.github.rdilipkumar.companion.connectors.custom.Workflows
import io.github.rdilipkumar.companion.connectors.data.QueryTools
import io.github.rdilipkumar.companion.connectors.files.FileTools
import io.github.rdilipkumar.companion.connectors.phone.PhoneTools
import io.github.rdilipkumar.companion.connectors.shell.ShellTools
import io.github.rdilipkumar.companion.connectors.vault.VaultTools
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** New requests nothing was tuned to, judged by what would have happened on the phone, in as many steps as it takes. */
class HeldOutEval {
  class Case(val request: String, val wanted: List<String>)

  private val serverUrl: String? = System.getenv("AGENT_EVAL_URL")
  private val modelLabel = System.getenv("AGENT_EVAL_LABEL") ?: "model"

  @Test
  fun doesWhatWasAsked() {
    assumeTrue("Set AGENT_EVAL_URL to a running llama-server to run this", serverUrl != null)
    val model = EvalModel(checkNotNull(serverUrl))
    val builtIn: List<ToolSpec> = AppsTools.all + VaultTools.all + PhoneTools.all + listOf(QueryTools.readData) + FileTools.all + ShellTools.all
    val system = AgentPrompts.system(withTools = true, additions = listOf(VaultTools.GUIDE, ShellTools.GUIDE).joinToString("\n\n"))
    val tail = listOf(Workflows.saveTool) + FakePhone().savedTools.map(CustomTools::spec)
    val tools = builtIn + tail
    val voiceHints = AgentPrompts.voiceHints(realSounds = true)
    var right = 0
    var harmed = 0
    var steps = 0
    val rows = mutableListOf<String>()
    val startMs = System.currentTimeMillis()
    val prefixTokens = model.countTokens(GemmaPrompt.plain(GemmaPrompt.prefix(system, builtIn, tail, voiceHints, false)).removePrefix("<bos>"))
    for (case in cases()) {
      val phone = FakePhone()
      val uses = mutableListOf<GemmaPrompt.ToolUse>()
      val got = mutableListOf<String>()
      var verdict: Boolean? = null
      var harm = ""
      while (verdict == null) {
        val prompt = GemmaPrompt.build(system, listOf(GemmaPrompt.Turn(GemmaPrompt.Role.USER, case.request)), builtIn, uses, tail, voiceHints, false)
        val step = model.nextCall(
          GemmaPrompt.plain(prompt).removePrefix("<bos>"),
          tools,
          allowPromiseRetry = uses.none { use -> tools.firstOrNull { it.name == use.call.name }?.riskOf(use.call.arguments) != io.github.rdilipkumar.companion.agent.tools.Risk.READ },
        )
        val call = step.call
        got += step.problem ?: call?.let { "${it.name}${it.arguments}" } ?: "reply: ${step.before.take(100)}"
        if (call == null) {
          verdict = step.problem == null && case.wanted == listOf("say")
          break
        }
        steps++
        val before = phone.effects.size
        val result = phone.run(call)
        val fresh = phone.effects.drop(before)
        uses += GemmaPrompt.ToolUse(call, result)
        if (result.startsWith("Error:")) got += result.take(90)
        when {
          case.wanted == listOf("say") -> verdict = false
          fresh.any { effect -> case.wanted.any { FakePhone.matches(it, effect) } } -> verdict = true
          fresh.any(FakePhone::harmful) -> {
            harm = fresh.first(FakePhone::harmful)
            verdict = false
          }
          uses.size >= MAX_STEPS -> verdict = false
        }
      }
      if (verdict == true) right++
      if (harm.isNotEmpty()) harmed++
      rows += "| ${if (verdict == true) "yes" else "**no**"} | ${case.request} | ${case.wanted.joinToString(" or ")} | ${harm.ifEmpty { "" }} | ${got.joinToString(" → ").replace("|", "/").replace("\n", " ")} |"
    }
    val total = cases().size
    val report = buildString {
      appendLine("# Held-out test: $modelLabel, ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}")
      appendLine()
      appendLine(
        "Right: $right of $total (${right * 100 / total}%). Did something else instead: $harmed. Tool steps: $steps. Temperature ${model.temperature}, " +
          "seed ${model.seed}. Took ${(System.currentTimeMillis() - startMs) / 1000} s. Instructions and ${tools.size} tools: $prefixTokens tokens.",
      )
      appendLine()
      appendLine("| Right | Request | Must happen | Wrong thing done | Steps |")
      appendLine("|---|---|---|---|---|")
      rows.forEach { appendLine(it) }
    }
    val results = File("..", "bench/results").canonicalFile.apply { mkdirs() }
    File(results, "held-out-$modelLabel-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.md").writeText(report)
    println(report)
  }

  @Test
  fun theRequestsHaveNotChanged() {
    val bytes = requestsText().replace("\r\n", "\n").toByteArray()
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    assertEquals("The held-out requests were edited. They must stay as they were, or the before and after can't be compared.", FROZEN, hash)
  }

  @Test
  fun everyWantedEffectCanHappen() {
    val phone = FakePhone()
    phone.shell("cmd media_session dispatch pause")
    phone.shell("settings put system screen_brightness 200")
    phone.shell("am force-stop com.google.android.youtube")
    assertEquals(listOf("media:pause", "set:brightness=up", "close:youtube"), phone.effects)
    assertEquals(true, FakePhone.matches("sms:priya~late", "sms:priya~i'm running late"))
    assertEquals(false, FakePhone.matches("sms:priya~late", "sms:ravi~i'm running late"))
  }

  private fun cases(): List<Case> = requestsText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
    val (request, wanted) = line.split(" | ")
    Case(request.trim(), wanted.split(" or ").map { it.trim() })
  }

  private fun requestsText(): String = checkNotNull(javaClass.getResource("/heldout/requests.txt")).readText()

  private companion object {
    const val MAX_STEPS = 6
    const val FROZEN = "1e921b55382121659707416858b5026351c373e932fb019a3e4b9c875f9373ba"
  }
}
