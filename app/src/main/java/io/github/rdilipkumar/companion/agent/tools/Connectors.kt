package io.github.rdilipkumar.companion.agent.tools

import android.util.Log
import io.github.rdilipkumar.companion.agent.GemmaPrompt
import io.github.rdilipkumar.companion.settings.AppSettings
import kotlinx.coroutines.CancellationException

private const val TAG = "Companion"

/** The built-in connectors in [fixed], plus the ones installed from files ([installed]), which come and go. */
class Connectors(
  private val fixed: List<Connector>,
  private val settings: AppSettings,
  private val installed: () -> List<Connector> = { emptyList() },
) {
  init {
    // Not the user's own tools: one saved long ago can have the name of a newer built-in, which then simply wins.
    val names = fixed.filterNot { it.toolsChangeOften }.flatMap { connector -> connector.tools.map { it.spec.name } }
    val repeated = names.groupBy { it }.filterValues { it.size > 1 }.keys
    require(repeated.isEmpty()) { "Two connectors offer tools with the same name: $repeated" }
    require(fixed.map { it.id }.toSet().size == fixed.size) { "Two connectors share an id" }
  }

  val all: List<Connector> get() = fixed + installed()

  fun isOn(connector: Connector): Boolean = settings.isConnectorOn(connector.id, connector.onByDefault)

  /** The tools of the connectors that are on, as the model would see them, whether each tool is switched on or not. */
  fun availableTools(): List<Tool> = all.filter(::isOn).flatMap { it.tools }.distinctBy { it.spec.name }.map(::asConfigured)

  /** For workflow steps: built-in tools even when switched off for the model, but the user's actions only when on. */
  fun stepTools(): List<Tool> = all.filter(::isOn).flatMap { connector ->
    connector.tools.filter { !connector.toolsChangeOften || settings.toolConfig(it.spec.name).isOn(it.spec) }
  }.distinctBy { it.spec.name }.map(::asConfigured)

  fun enabledTools(): List<Tool> = availableTools().filter { settings.toolConfig(it.spec.name).isOn(it.spec) }

  fun allToolNames(): Set<String> = all.flatMap { connector -> connector.tools.map { it.spec.name } }.toSet()

  private fun asConfigured(tool: Tool): Tool =
    settings.toolConfig(tool.spec.name).description?.let { Tool(tool.spec.copy(description = it), tool.run) } ?: tool

  suspend fun promptAdditions(): String = all.filter(::isOn).mapNotNull { connector ->
    try {
      connector.promptAddition()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "${connector.title} could not add to the instructions", e)
      null
    }
  }.joinToString("\n\n")

  suspend fun memoryNotes(): String = all.filter(::isOn).mapNotNull { connector ->
    try {
      connector.memoryNote()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "${connector.title} could not add its notes to the instructions", e)
      null
    }
  }.joinToString("\n\n")

  fun oftenChangedToolNames(): Set<String> = all.filter { it.toolsChangeOften }.flatMap { c -> c.tools.map { it.spec.name } }.toSet()

  suspend fun replyStarted() = all.filter(::isOn).forEach { it.onReplyStarted() }

  suspend fun requestContext(): List<GemmaPrompt.ToolUse> = all.filter(::isOn).mapNotNull { it.requestContext() }

  suspend fun replyFinished(request: String, reply: String, actions: List<String>): List<String> =
    all.filter(::isOn).mapNotNull { connector ->
      try {
        connector.onReplyFinished(request, reply, actions)
        null
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "${connector.title} failed after the reply", e)
        "${connector.title}: ${e.message}"
      }
    }
}
