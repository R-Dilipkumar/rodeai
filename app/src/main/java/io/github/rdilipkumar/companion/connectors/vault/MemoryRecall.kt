package io.github.rdilipkumar.companion.connectors.vault

data class RecallResult(
  val hits: List<RecallHit>,
  /** Formatted note to attach to the user turn (empty when no hits cleared [MemoryConfig.minScore]). */
  val contextBlock: String,
  /** True only when untrusted text (Markdown chunks or unverified rows) was included. */
  val hasUntrustedOutsideText: Boolean,
  /** Optional zero-LLM answer when [MemoryConfig.directQaFastPath] is true and a single exact verified fact matched. */
  val directAnswer: String? = null,
) {
  val isEmpty: Boolean get() = hits.isEmpty()

  companion object {
    val EMPTY = RecallResult(emptyList(), "", hasUntrustedOutsideText = false, directAnswer = null)
  }
}

/** Deterministic script-first lookup before and after a reply, keeping dynamic recall out of the cached system prefix. */
class MemoryRecall(
  private val store: MemoryStore,
  private val config: () -> MemoryConfig = { MemoryConfig() },
) {
  /** Tier 0: searches verified local facts & recipes in milliseconds before invoking the LLM. */
  suspend fun recallBeforeReply(userMessage: String, nowMs: Long = System.currentTimeMillis()): RecallResult {
    val cfg = config()
    if (!cfg.preSearchEnabled) return RecallResult.EMPTY
    val trimmed = userMessage.trim()
    if (trimmed.isEmpty()) return RecallResult.EMPTY

    val hits = if (MemoryParser.asksAboutMemory(trimmed)) {
      store.listFacts(limit = cfg.perTurnRecallMaxHits).map { fact ->
        RecallHit(
          RecallSource.FACT,
          "fact:${fact.id}",
          fact.subject.ifBlank { fact.kind },
          fact.displayText(),
          score = 1.0,
          verified = fact.verified,
          exact = false,
        )
      }
    } else {
      val factHits = store.searchFacts(trimmed, cfg.perTurnRecallMaxHits, nowMs)
      val recipeHits = store.searchRecipes(trimmed, 2, nowMs)
      (factHits + recipeHits)
        .filter { it.score >= cfg.minScore }
        .sortedByDescending { (if (it.exact) 10.0 else 0.0) + it.score }
        .take(cfg.perTurnRecallMaxHits)
    }
    if (hits.isEmpty()) return RecallResult.EMPTY

    val direct = if (cfg.directQaFastPath && hits.size == 1 && hits.single().exact && hits.single().verified && hits.single().source == RecallSource.FACT) {
      hits.single().text + "."
    } else {
      null
    }
    return buildResult(hits, cfg.perTurnRecallMaxChars, direct)
  }

  /** Tier 2: broader fallback search including episodic chat/note chunks when the model didn't know or a lookup missed. */
  suspend fun recallOnMiss(
    vault: VaultFiles?,
    userMessage: String,
    nowMs: Long = System.currentTimeMillis(),
  ): RecallResult {
    val cfg = config()
    if (!cfg.fallbackOnUnknownEnabled) return RecallResult.EMPTY
    val combined = buildList {
      addAll(store.searchFacts(userMessage, cfg.perTurnRecallMaxHits, nowMs))
      addAll(store.searchRecipes(userMessage, 2, nowMs))
      if (vault != null) addAll(store.searchChunks(vault, userMessage, cfg.perTurnRecallMaxHits))
    }
      .filter { it.score >= cfg.minScore }
      .distinctBy { it.id }
      .sortedByDescending { (if (it.exact) 10.0 else 0.0) + it.score }
      .take(cfg.perTurnRecallMaxHits)
    if (combined.isEmpty()) return RecallResult.EMPTY
    return buildResult(combined, cfg.perTurnRecallMaxChars, directAnswer = null)
  }

  suspend fun markUsed(result: RecallResult, nowMs: Long = System.currentTimeMillis()) {
    result.hits.forEach { hit ->
      if (hit.source == RecallSource.FACT) {
        hit.id.removePrefix("fact:").toLongOrNull()?.let { store.markFactUsed(it, nowMs) }
      }
    }
  }

  private fun buildResult(hits: List<RecallHit>, maxChars: Int, directAnswer: String?): RecallResult {
    val untrusted = hits.any { it.source == RecallSource.CHUNK || !it.verified }
    val header = "[Recalled from local memory]"
    val sb = StringBuilder(header)
    val kept = mutableListOf<RecallHit>()
    for (hit in hits) {
      val label = when (hit.source) {
        RecallSource.FACT -> "Fact"
        RecallSource.RECIPE -> "Saved action"
        RecallSource.CHUNK -> "Note (${hit.title})"
      }
      val line = "\n- $label: ${hit.text.replace(Regex("""\s+"""), " ").trim()}"
      if (sb.length + line.length > maxChars && kept.isNotEmpty()) break
      sb.append(line.take((maxChars - sb.length).coerceAtLeast(0)))
      kept += hit
    }
    return RecallResult(kept, sb.toString(), untrusted, directAnswer)
  }
}
