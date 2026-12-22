package io.github.rdilipkumar.companion.agent

import io.github.rdilipkumar.companion.agent.tools.ParamType
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolCallFormatException
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Talks to any model through its own chat template (llama.cpp's common chat code), in OpenAI's JSON shape:
 * the messages and tools go in, and the parsed reply (text and tool calls) comes out. Gemma 4 keeps its own,
 * faster path (GemmaPrompt), which can save the instructions between starts.
 */
object TemplateChat {
  private val json = Json { ignoreUnknownKeys = true }

  data class Reply(val content: String, val calls: List<ToolCall>)

  fun toolsJson(specs: List<ToolSpec>): String = buildJsonArray {
    specs.forEach { spec ->
      addJsonObject {
        put("type", "function")
        putJsonObject("function") {
          put("name", spec.name)
          put("description", spec.description)
          putJsonObject("parameters") {
            put("type", "object")
            putJsonObject("properties") {
              spec.params.forEach { param ->
                putJsonObject(param.name) {
                  when (param.type) {
                    ParamType.TEXT -> put("type", "string")
                    ParamType.WHOLE_NUMBER -> put("type", "integer")
                    ParamType.YES_NO -> put("type", "boolean")
                    ParamType.TEXT_LIST -> {
                      put("type", "array")
                      putJsonObject("items") { put("type", "string") }
                    }
                  }
                  put("description", param.description)
                  if (param.choices.isNotEmpty()) putJsonArray("enum") { param.choices.forEach { add(JsonPrimitive(it)) } }
                }
              }
            }
            putJsonArray("required") { spec.params.filter { it.required }.forEach { add(JsonPrimitive(it.name)) } }
          }
        }
      }
    }
  }.toString()

  /** The chat so far: [system], earlier [turns], and the tool calls made so far in the reply being written. */
  fun messagesJson(system: String, turns: List<GemmaPrompt.Turn>, unfinished: List<GemmaPrompt.ToolUse>): String {
    var nextId = 0
    return buildJsonArray {
      addJsonObject {
        put("role", "system")
        put("content", system)
      }
      fun addUses(uses: List<GemmaPrompt.ToolUse>) = uses.forEach { use ->
        val id = "call_${nextId++}"
        addJsonObject {
          put("role", "assistant")
          put("content", "")
          putJsonArray("tool_calls") {
            addJsonObject {
              put("id", id)
              put("type", "function")
              putJsonObject("function") {
                put("name", use.call.name)
                put("arguments", JsonObject(use.call.arguments.mapValues { (_, value) -> toJson(value) }).toString())
              }
            }
          }
        }
        addJsonObject {
          put("role", "tool")
          put("tool_call_id", id)
          put("name", use.call.name)
          put("content", use.result)
        }
      }
      joined(turns).forEach { turn ->
        if (turn.role == GemmaPrompt.Role.USER) {
          addJsonObject {
            put("role", "user")
            put("content", turn.text)
          }
        } else {
          addUses(turn.toolUses)
          if (turn.text.isNotBlank()) {
            addJsonObject {
              put("role", "assistant")
              put("content", turn.text)
            }
          }
        }
      }
      addUses(unfinished)
    }.toString()
  }

  /** A request whose reply never came leaves two user turns in a row, which many templates refuse: they become one. */
  private fun joined(turns: List<GemmaPrompt.Turn>): List<GemmaPrompt.Turn> = turns.fold(emptyList()) { kept, turn ->
    val last = kept.lastOrNull()
    if (last?.role == GemmaPrompt.Role.USER && turn.role == GemmaPrompt.Role.USER) kept.dropLast(1) + last.copy(text = last.text + "\n\n" + turn.text) else kept + turn
  }

  /** The native parser's result: {"content", "reasoning", "tool_calls": [{"name", "arguments"}]}. */
  fun parseReply(text: String): Reply {
    val root = try {
      json.parseToJsonElement(text).jsonObject
    } catch (e: SerializationException) {
      throw ToolCallFormatException("The model's reply couldn't be read: ${e.message}")
    } catch (e: IllegalArgumentException) {
      throw ToolCallFormatException("The model's reply couldn't be read: ${e.message}")
    }
    val calls = root["tool_calls"]?.jsonArray.orEmpty().map { element ->
      val call = element.jsonObject
      val name = call["name"]?.jsonPrimitive?.contentOrNull ?: throw ToolCallFormatException("A tool call has no name")
      val arguments = call["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "{}" }
      val values = try {
        json.parseToJsonElement(arguments).jsonObject.mapValues { (_, value) -> fromJson(value) }
      } catch (e: SerializationException) {
        throw ToolCallFormatException("The values for $name couldn't be read: $arguments")
      } catch (e: IllegalArgumentException) {
        throw ToolCallFormatException("The values for $name couldn't be read: $arguments")
      }
      ToolCall(name, values)
    }
    return Reply(withoutThinking(root["content"]?.jsonPrimitive?.contentOrNull.orEmpty()), calls)
  }

  fun contentOf(text: String): String = try {
    withoutThinking(json.parseToJsonElement(text).jsonObject["content"]?.jsonPrimitive?.contentOrNull.orEmpty())
  } catch (e: SerializationException) {
    ""
  } catch (e: IllegalArgumentException) {
    ""
  }

  // Some templates (Qwen3 with thinking off) still put an empty <think></think> block in the reply's text.
  private val thinking = Regex("<think>.*?(</think>|$)", RegexOption.DOT_MATCHES_ALL)

  fun withoutThinking(text: String): String = text.replace(thinking, "").trim()

  private fun toJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is List<*> -> JsonArray(value.map(::toJson))
    else -> JsonPrimitive(value.toString())
  }

  private fun fromJson(value: JsonElement): Any? = when (value) {
    is JsonNull -> null
    is JsonPrimitive -> if (value.isString) value.content else value.content.toLongOrNull() ?: value.content.toDoubleOrNull()
      ?: value.content.toBooleanStrictOrNull() ?: value.content
    is JsonArray -> value.map(::fromJson)
    is JsonObject -> value.toString()
  }
}
