package io.github.rdilipkumar.companion.connectors.vault

/**
 * Low-compute configuration for local memory (SQLite FTS5/BM25 + KV-prefix friendly recall).
 * Defaults target 4-8 GB phones running Gemma 4 E2B/E4B with CONTEXT_TOKENS = 8192.
 */
data class MemoryConfig(
  val pinnedPromptMaxChars: Int = 400,
  val perTurnRecallMaxHits: Int = 3,
  val perTurnRecallMaxChars: Int = 600,
  val preSearchEnabled: Boolean = true,
  val fallbackOnUnknownEnabled: Boolean = true,
  val directQaFastPath: Boolean = false,
  val preserveKvPrefix: Boolean = true,
  val askBeforeOutsideTextWrite: Boolean = true,
  val dedupJaccardThreshold: Double = 0.82,
  val recipeAutoDemoteFails: Int = 2,
  val maxFacts: Int = 1000,
  val maxRecipes: Int = 300,
  val maxChatArchiveDays: Int = 180,
  val pruneIntervalDays: Int = 7,
  val minScore: Double = 0.05,
)
