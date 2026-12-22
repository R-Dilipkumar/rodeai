package io.github.rdilipkumar.companion.connectors.vault

/** A structured, deduplicatable fact stored locally in SQLite FTS5 (and mirrored to Memory.md). */
data class MemoryFact(
  val id: Long = 0,
  val kind: String,
  val subject: String,
  val value: String,
  val aliases: String = "",
  val tags: String = "",
  val source: String = SOURCE_USER,
  val verified: Boolean = true,
  val pinned: Boolean = false,
  val salience: Double = 0.6,
  val accessCount: Int = 0,
  val createdMs: Long = 0,
  val updatedMs: Long = 0,
  val lastUsedMs: Long = 0,
  val expiresMs: Long? = null,
) {
  /** Human-readable line kept compatible with Memory.md. */
  fun displayText(): String = when {
    subject.isBlank() -> value
    kind == KIND_DEVICE -> "$subject app package is $value"
    else -> "${subject.replaceFirstChar(Char::uppercase)} is $value"
  }

  companion object {
    const val KIND_PROFILE = "profile"
    const val KIND_PERSON = "person"
    const val KIND_PREFERENCE = "preference"
    const val KIND_PLACE = "place"
    const val KIND_DATE = "date"
    const val KIND_PROJECT = "project"
    const val KIND_DEVICE = "device"
    const val KIND_GENERAL = "general"

    const val SOURCE_USER = "user"
    const val SOURCE_RECORDED = "recorded"
    const val SOURCE_LEARNED = "learned"
    const val SOURCE_IMPORTED = "imported"
    const val SOURCE_OUTSIDE = "outside"

    fun kindForSection(section: String): String = when (MemoryNote.section(section)) {
      "About you" -> KIND_PROFILE
      "People" -> KIND_PERSON
      "Preferences" -> KIND_PREFERENCE
      "Places" -> KIND_PLACE
      "Dates" -> KIND_DATE
      "Projects" -> KIND_PROJECT
      else -> KIND_GENERAL
    }

    fun sectionForKind(kind: String): String = when (kind) {
      KIND_PROFILE -> "About you"
      KIND_PERSON -> "People"
      KIND_PREFERENCE -> "Preferences"
      KIND_PLACE -> "Places"
      KIND_DATE -> "Dates"
      KIND_PROJECT -> "Projects"
      KIND_DEVICE -> "Other"
      else -> "Other"
    }
  }
}

/** A reusable tool or action recipe tracked with success/fail reliability. */
data class MemoryRecipe(
  val id: Long = 0,
  val name: String,
  val intent: String,
  val keywords: String = "",
  val stepsJson: String,
  val kind: String = KIND_LEARNED,
  val source: String = MemoryFact.SOURCE_LEARNED,
  val successCount: Int = 0,
  val failCount: Int = 0,
  val consecutiveFails: Int = 0,
  val active: Boolean = true,
  val lastUsedMs: Long = 0,
  val updatedMs: Long = 0,
) {
  fun reliability(): Double = (successCount + 1.0) / (successCount + failCount + 2.0)

  companion object {
    const val KIND_CUSTOM_TOOL = "custom_tool"
    const val KIND_PICK = "pick"
    const val KIND_LEARNED = "learned"
  }
}

enum class RecallSource { FACT, RECIPE, CHUNK }

data class RecallHit(
  val source: RecallSource,
  val id: String,
  val title: String,
  val text: String,
  val score: Double,
  val verified: Boolean,
  val exact: Boolean = false,
)

/** Persistent local memory backend; implemented by SqliteMemoryStore on device and in-memory fakes in JVM tests. */
interface MemoryStore {
  suspend fun upsertFact(fact: MemoryFact): Pair<MemoryFact, String?>
  suspend fun forgetFact(subjectOrText: String): List<String>
  suspend fun listFacts(kind: String? = null, pinnedOnly: Boolean = false, limit: Int = 200): List<MemoryFact>
  suspend fun searchFacts(query: String, limit: Int, nowMs: Long = System.currentTimeMillis()): List<RecallHit>
  suspend fun markFactUsed(id: Long, nowMs: Long = System.currentTimeMillis()) {}

  suspend fun upsertRecipe(recipe: MemoryRecipe): MemoryRecipe
  suspend fun recordRecipeOutcome(name: String, succeeded: Boolean, autoDemoteFails: Int = 2, nowMs: Long = System.currentTimeMillis())
  suspend fun searchRecipes(query: String, limit: Int, nowMs: Long = System.currentTimeMillis()): List<RecallHit>
  suspend fun getRecipe(name: String): MemoryRecipe? = null

  /** Drops the recipes of [kind] that aren't in [names] any more, like a tool the user deleted. */
  suspend fun keepRecipes(kind: String, names: Set<String>) {}

  suspend fun searchChunks(vault: VaultFiles, query: String, limit: Int): List<RecallHit>
  suspend fun pruneIfDue(config: MemoryConfig, nowMs: Long = System.currentTimeMillis()) {}
  suspend fun syncFromMarkdown(markdown: String, nowMs: Long = System.currentTimeMillis()) {}
}
