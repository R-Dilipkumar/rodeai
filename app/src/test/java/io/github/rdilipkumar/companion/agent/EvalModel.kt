package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.GemmaToolFormat
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolCallFormatException
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One step of the model on a running llama-server, read and asked again the way the app does it. */
class EvalModel(private val serverUrl: String, private val think: Boolean = false) {
  class Step(val call: ToolCall?, val before: String, val problem: String?, val reopened: Boolean, val unreadable: Boolean)

  /** 0 repeats itself; the app runs at 0.8, so AGENT_EVAL_TEMP=0.8 with other seeds shows how much a score moves by itself. */
  val temperature: Double = System.getenv("AGENT_EVAL_TEMP")?.toDouble() ?: 0.0
  val seed: Int = System.getenv("AGENT_EVAL_SEED")?.toInt() ?: 1

  fun nextCall(prompt: String, tools: List<ToolSpec>, allowPromiseRetry: Boolean): Step {
    val toolNames = tools.map { it.name }
    val (content, stoppedAtCallEnd) = complete(prompt)
    var reader = ReplyReader(toolNames)
    reader.add(content + if (stoppedAtCallEnd) GemmaToolFormat.CALL_END else "")
    val plainCall = if (reader.callStarted) null else reader.plainCallName()
    val said = MoodTags.strip(reader.visibleText())
    val promised = !reader.callStarted && plainCall == null &&
      ((allowPromiseRetry && Promises.isPromise(said)) || Promises.isRefusalToAct(said))
    if (plainCall != null || promised) {
      val opening = "${GemmaToolFormat.CALL_START}call:${plainCall?.let { "$it{" } ?: ""}"
      val (rest, stopped) = complete(prompt + opening)
      reader = ReplyReader(toolNames)
      reader.add(opening + rest + if (stopped) GemmaToolFormat.CALL_END else "")
    }
    val before = MoodTags.strip(reader.visibleText()).trim()
    val callText = reader.callText()
    var problem: String? = if (reader.callStarted && callText == null) "call not finished" else null
    var call: ToolCall? = null
    var unreadable = false
    if (callText != null) {
      try {
        call = GemmaToolFormat.parseCall(callText)
      } catch (e: ToolCallFormatException) {
        problem = e.message
        unreadable = true
      }
    }
    return Step(call, before, problem, plainCall != null || promised, unreadable)
  }

  /** The model's whole answer to [prompt], in words. */
  fun write(prompt: String): String = complete(GemmaPrompt.plain(prompt)).first

  fun countTokens(text: String): Int = post("tokenize", buildJsonObject { put("content", text) }).getValue("tokens").jsonArray.size

  private fun complete(prompt: String): Pair<String, Boolean> {
    val answer = post(
      "completion",
      buildJsonObject {
        put("prompt", prompt)
        put("n_predict", if (think) 1200 else 200)
        put("temperature", temperature)
        put("seed", seed)
        put("top_k", 64)
        put("top_p", 0.95)
        put("cache_prompt", true)
        put("stop", buildJsonArray { add(JsonPrimitive(GemmaToolFormat.CALL_END)); add(JsonPrimitive("<turn|>")) })
      },
    )
    return answer.getValue("content").jsonPrimitive.content to (answer["stopping_word"]?.jsonPrimitive?.content == GemmaToolFormat.CALL_END)
  }

  private fun post(path: String, body: JsonObject): JsonObject {
    val connection = URI("$serverUrl/$path").toURL().openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.connectTimeout = 10_000
    connection.readTimeout = 600_000
    connection.setRequestProperty("Content-Type", "application/json")
    connection.outputStream.use { it.write(body.toString().toByteArray()) }
    check(connection.responseCode == 200) { "llama-server answered ${connection.responseCode} to $path" }
    return Json.parseToJsonElement(connection.inputStream.bufferedReader().readText()).jsonObject
  }
}
