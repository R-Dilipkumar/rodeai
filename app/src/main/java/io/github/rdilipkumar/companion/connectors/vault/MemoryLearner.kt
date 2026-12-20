package io.github.rdilipkumar.companion.connectors.vault

import io.github.rdilipkumar.companion.agent.ChangeRecorder
import io.github.rdilipkumar.companion.agent.GemmaPrompt
import io.github.rdilipkumar.companion.agent.ToolRunner
import io.github.rdilipkumar.companion.connectors.shell.ShellPolicy

/**
 * Passively learns verified device facts and action reliability after each turn, and captures answers to pending questions.
 * Strict write-gate: never auto-writes when [outsideTextSeen] is true (prevents persistent memory poisoning).
 */
class MemoryLearner(
  private val store: MemoryStore,
  private val config: () -> MemoryConfig = { MemoryConfig() },
  private val changes: ChangeRecorder = ChangeRecorder.NONE,
  private val knownRecipeNames: () -> Set<String> = { emptySet() },
  private val onFactSaved: suspend (MemoryFact) -> Unit = {},
) {
  @Volatile private var pendingSubject: String? = null

  private companion object {
    const val NOTES_FOUND_NOTHING = "Found nothing"
  }

  /**
   * What [userMessage] would teach, when it may answer the question Rodeai couldn't answer the turn before. Nothing is
   * saved yet: only the turn shows whether it was an answer or a new request (see [keepAnswer]).
   */
  fun answerFor(userMessage: String, outsideTextSeen: Boolean, nowMs: Long = System.currentTimeMillis()): MemoryFact? {
    val subject = pendingSubject ?: return null
    pendingSubject = null
    if (outsideTextSeen && config().askBeforeOutsideTextWrite) return null
    return MemoryParser.fromPendingAnswer(subject, userMessage, nowMs)
  }

  /**
   * Saves [answer] once its turn is over, unless the turn shows the message wasn't an answer: the model called a tool
   * for it (a request like "turn on wifi", or the model saved it itself), or outside text came in. Returns what was saved.
   */
  suspend fun keepAnswer(answer: MemoryFact, modelToolUses: List<GemmaPrompt.ToolUse>, outsideTextSeen: Boolean): MemoryFact? {
    if (modelToolUses.isNotEmpty() || outsideTextSeen && config().askBeforeOutsideTextWrite) return null
    val (saved, replaced) = store.upsertFact(answer)
    onFactSaved(saved)
    changes.change("memory_learn", "fact:${saved.subject}", replaced ?: "(none)", saved.displayText())
    return saved
  }

  /** Tracks tool reliability and extracts verified device facts from successful lookups. */
  suspend fun learnAfterTurn(
    userMessage: String,
    reply: String,
    toolUses: List<GemmaPrompt.ToolUse>,
    outsideTextSeen: Boolean,
    nowMs: Long = System.currentTimeMillis(),
  ) {
    val cfg = config()
    // Track explicit custom-tool / recipe outcomes even if outside text appeared later in the turn.
    val recipes = knownRecipeNames()
    toolUses.forEach { use ->
      if (use.call.name in recipes) {
        val userCancelled = ToolRunner.isRefused(use.result) ||
          "was cancelled" in use.result.lowercase() ||
          "didn't pick one" in use.result.lowercase()
        if (!userCancelled) {
          val ok = !ToolRunner.failed(use.result)
          store.recordRecipeOutcome(use.call.name, succeeded = ok, autoDemoteFails = cfg.recipeAutoDemoteFails, nowMs = nowMs)
        }
      }
    }

    // Rodeai couldn't answer: it said so, or every look-up it made failed or found nothing, whatever words it chose.
    val foundNothing = toolUses.isNotEmpty() && toolUses.all { ToolRunner.failed(it.result) || it.call.name == "notes" && it.result.startsWith(NOTES_FOUND_NOTHING) }
    val saidUnknown = MemoryParser.looksUncertain(reply) && toolUses.none { !ToolRunner.failed(it.result) && it.call.name != "notes" }
    pendingSubject = if (foundNothing || saidUnknown) {
      MemoryParser.pendingSubjectFor(userMessage)
    } else {
      null
    }

    // Never auto-learn facts/recipes when outside text could be steering the model.
    if (outsideTextSeen && cfg.askBeforeOutsideTextWrite) return

    learnDeviceFactsFromTurn(toolUses, nowMs)
  }

  private suspend fun learnDeviceFactsFromTurn(toolUses: List<GemmaPrompt.ToolUse>, nowMs: Long) {
    var lastFoundLabel: String? = null
    for (use in toolUses) {
      if (ToolRunner.failed(use.result)) continue
      when (use.call.name) {
        "find_app" -> {
          val query = use.call.arguments["query"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
          val pkg = Regex("""\b([a-z][a-z0-9_]*(?:\.[a-z0-9_]+){2,})\b""").find(use.result)?.groupValues?.get(1)
          if (query != null && pkg != null) {
            upsertDeviceFact(query, pkg, nowMs)
            lastFoundLabel = query
          }
        }
        "shell" -> {
          val cmd = use.call.arguments["command"]?.toString().orEmpty()
          val words = try { ShellPolicy.split(cmd) } catch (_: Exception) { emptyList() }
          val pkg = stoppedPackage(words)
          if (pkg != null) {
            val subject = lastFoundLabel ?: pkg.substringAfterLast('.').lowercase().removePrefix("desk")
            upsertDeviceFact(subject, pkg, nowMs)
            val recipe = MemoryRecipe(
              name = "close_${subject.replace(Regex("[^a-z0-9]+"), "_")}",
              intent = "close the $subject app",
              keywords = "close stop force-stop $subject $pkg",
              stepsJson = """[{"tool":"shell","command":"am force-stop $pkg"}]""",
              kind = MemoryRecipe.KIND_LEARNED,
              source = MemoryFact.SOURCE_LEARNED,
              successCount = 1,
              lastUsedMs = nowMs,
              updatedMs = nowMs,
            )
            store.upsertRecipe(recipe)
          }
        }
      }
    }
  }

  private suspend fun upsertDeviceFact(label: String, packageName: String, nowMs: Long) {
    val subject = MemorySearchQuery.normalizeKey(label)
    if (subject.isBlank()) return
    val (saved, replaced) = store.upsertFact(
      MemoryFact(
        kind = MemoryFact.KIND_DEVICE,
        subject = subject,
        value = packageName,
        aliases = "$subject app | $subject package | close $subject",
        tags = "device package",
        source = MemoryFact.SOURCE_LEARNED,
        verified = true,
        pinned = false,
        salience = 0.7,
        createdMs = nowMs,
        updatedMs = nowMs,
        lastUsedMs = nowMs,
      ),
    )
    if (replaced != saved.value) {
      onFactSaved(saved)
      changes.change("memory_learn", "device:${saved.subject}", replaced ?: "(none)", saved.value)
    }
  }

  private fun stoppedPackage(words: List<String>): String? {
    val program = words.firstOrNull()?.substringAfterLast('/')?.lowercase() ?: return null
    val subAt = when {
      program == "am" -> 1
      program == "cmd" && words.getOrNull(1)?.equals("activity", ignoreCase = true) == true -> 2
      else -> return null
    }
    if (words.getOrNull(subAt)?.lowercase() != "force-stop") return null
    return words.drop(subAt + 1).firstOrNull { !it.startsWith("-") && '.' in it }
  }
}
