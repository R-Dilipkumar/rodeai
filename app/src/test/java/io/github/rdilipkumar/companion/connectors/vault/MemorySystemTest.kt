package io.github.rdilipkumar.companion.connectors.vault

import io.github.rdilipkumar.companion.agent.GemmaPrompt
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemorySystemTest {
  @get:Rule
  val folder = TemporaryFolder()

  private class InMemoryMemoryStore(
    private val chunkHits: List<RecallHit> = emptyList(),
  ) : MemoryStore {
    val facts = mutableListOf<MemoryFact>()
    val recipes = mutableMapOf<String, MemoryRecipe>()
    private var nextId = 1L

    override suspend fun upsertFact(fact: MemoryFact): Pair<MemoryFact, String?> {
      val key = MemorySearchQuery.normalizeKey(fact.subject)
      val existing = facts.indexOfFirst { key.isNotEmpty() && it.kind == fact.kind && it.subject == key }
      if (existing >= 0) {
        val old = facts[existing]
        val updated = old.copy(value = fact.value, updatedMs = fact.updatedMs, lastUsedMs = fact.lastUsedMs)
        facts[existing] = updated
        return updated to old.displayText().takeIf { old.value != fact.value }
      }
      val stored = fact.copy(id = nextId++, subject = key)
      facts += stored
      return stored to null
    }

    override suspend fun forgetFact(subjectOrText: String): List<String> {
      val key = MemorySearchQuery.normalizeKey(subjectOrText)
      val hits = facts.filter { it.subject == key || it.displayText().equals(subjectOrText, ignoreCase = true) }
      facts.removeAll(hits)
      return hits.map { it.displayText() }
    }

    override suspend fun listFacts(kind: String?, pinnedOnly: Boolean, limit: Int): List<MemoryFact> =
      facts.filter { (kind == null || it.kind == kind) && (!pinnedOnly || it.pinned) }.take(limit)

    override suspend fun searchFacts(query: String, limit: Int, nowMs: Long): List<RecallHit> {
      val qKey = MemorySearchQuery.extractQuestionSubject(query)
      val toks = MemorySearchQuery.tokens(query).toSet()
      return facts.mapNotNull { fact ->
        val exact = qKey.isNotEmpty() && (fact.subject == qKey || fact.aliases.split('|').any { MemorySearchQuery.normalizeKey(it) == qKey })
        val hay = MemorySearchQuery.tokens("${fact.subject} ${fact.value} ${fact.aliases}").toSet()
        val overlap = toks.intersect(hay).size.toDouble()
        if (!exact && overlap == 0.0) return@mapNotNull null
        RecallHit(RecallSource.FACT, "fact:${fact.id}", fact.subject, fact.displayText(), if (exact) 10.0 else overlap, fact.verified, exact)
      }.sortedByDescending { (if (it.exact) 10.0 else 0.0) + it.score }.take(limit)
    }

    override suspend fun upsertRecipe(recipe: MemoryRecipe): MemoryRecipe {
      val stored = if (recipe.id == 0L) recipe.copy(id = nextId++) else recipe
      recipes[stored.name] = stored
      return stored
    }

    override suspend fun recordRecipeOutcome(name: String, succeeded: Boolean, autoDemoteFails: Int, nowMs: Long) {
      val cur = recipes[name] ?: return
      val consecutive = if (succeeded) 0 else cur.consecutiveFails + 1
      recipes[name] = cur.copy(
        successCount = cur.successCount + if (succeeded) 1 else 0,
        failCount = cur.failCount + if (succeeded) 0 else 1,
        consecutiveFails = consecutive,
        active = if (!succeeded && consecutive >= autoDemoteFails) false else cur.active,
      )
    }

    override suspend fun searchRecipes(query: String, limit: Int, nowMs: Long): List<RecallHit> {
      val toks = MemorySearchQuery.tokens(query).toSet()
      return recipes.values.filter { it.active }.mapNotNull { r ->
        val hay = MemorySearchQuery.tokens("${r.name} ${r.intent} ${r.keywords}").toSet()
        val overlap = toks.intersect(hay).size.toDouble()
        if (overlap == 0.0) return@mapNotNull null
        RecallHit(RecallSource.RECIPE, "recipe:${r.id}", r.name, "${r.name}: ${r.stepsJson}", overlap * r.reliability(), verified = true)
      }.sortedByDescending { it.score }.take(limit)
    }

    override suspend fun getRecipe(name: String): MemoryRecipe? = recipes[name]

    override suspend fun searchChunks(vault: VaultFiles, query: String, limit: Int): List<RecallHit> = chunkHits.take(limit)
  }

  @Test
  fun queryNormalizationAndBuildersWork() {
    assertEquals("favourite colour", MemorySearchQuery.extractQuestionSubject("What is my favorite color?"))
    assertEquals("\"favourite\"* AND \"colour\"*", MemorySearchQuery.ftsAndQuery("favorite color"))
    assertEquals("\"favourite\"* OR \"colour\"*", MemorySearchQuery.ftsOrQuery("favorite color"))
    assertTrue(MemorySearchQuery.jaccard("my favorite color is teal", "favourite colour is teal") > 0.8)
    assertTrue(MemorySearchQuery.factScore(2.0, 0.9, 5, 1000L, 1000L) > MemorySearchQuery.factScore(2.0, 0.3, 0, 0L, 90L * 86_400_000L))
  }

  @Test
  fun parserExtractsStructuredFactsAndUncertainty() {
    val fact = MemoryParser.parseFact("Remember that my favorite color is teal.", null, MemoryFact.SOURCE_USER, 100L)!!
    assertEquals("favourite colour", fact.subject)
    assertEquals("teal", fact.value)
    assertTrue("favorite color" in fact.aliases)
    assertEquals(MemoryFact.KIND_PREFERENCE, fact.kind)

    val device = MemoryParser.parseFact("For clock use com.google.android.deskclock")!!
    assertEquals(MemoryFact.KIND_DEVICE, device.kind)
    assertEquals("clock", device.subject)
    assertEquals("com.google.android.deskclock", device.value)

    assertTrue(MemoryParser.looksUncertain("I couldn't find that in my memory."))
    assertFalse(MemoryParser.looksUncertain("Dark mode is now turned on."))
    assertTrue(MemoryParser.asksAboutMemory("What do you remember about me?"))
  }

  @Test
  fun verifiedRecallDoesNotPoisonOutsideTextAndDirectQaIsOptIn() = runBlocking {
    val store = InMemoryMemoryStore(
      chunkHits = listOf(RecallHit(RecallSource.CHUNK, "chunk:Chats/2026-12-19.md", "Chats/2026-12-19.md", "Bike plate is TN01AB1234", 1.5, verified = false)),
    )
    store.upsertFact(MemoryFact(kind = MemoryFact.KIND_PREFERENCE, subject = "favourite colour", value = "teal", aliases = "favorite color"))

    val normalRecall = MemoryRecall(store) { MemoryConfig(directQaFastPath = false) }
    val hit = normalRecall.recallBeforeReply("What is my favorite color?")
    assertFalse(hit.isEmpty)
    assertFalse(hit.hasUntrustedOutsideText)
    assertNull(hit.directAnswer)
    assertTrue(hit.contextBlock.contains("teal"))

    val directRecall = MemoryRecall(store) { MemoryConfig(directQaFastPath = true) }
    val direct = directRecall.recallBeforeReply("What is my favorite color?")
    assertEquals("Favourite colour is teal.", direct.directAnswer)

    val fallback = normalRecall.recallOnMiss(vault = null, userMessage = "anything")
    assertFalse(fallback.hasUntrustedOutsideText)
    val chunkFallback = normalRecall.recallOnMiss(vault = DirectoryVaultFiles(folder.root), userMessage = "bike plate")
    assertTrue(chunkFallback.hasUntrustedOutsideText)
  }

  @Test
  fun learnerHandlesPendingAnswersWriteGateDeviceFactsAndDemotion() = runBlocking {
    val store = InMemoryMemoryStore()
    val mirrored = mutableListOf<MemoryFact>()
    val learner = MemoryLearner(
      store,
      config = { MemoryConfig(recipeAutoDemoteFails = 2) },
      knownRecipeNames = { setOf("close_clock") },
      onFactSaved = { mirrored += it },
    )

    // Unknown answer sets pendingQuestion; the next message is kept once its turn shows it was an answer.
    learner.learnAfterTurn("what is my bike plate?", "I don't know your bike plate.", emptyList(), outsideTextSeen = false)
    val answer = learner.answerFor("TN 01 AB 1234", outsideTextSeen = false)
    assertNotNull(answer)
    val saved = learner.keepAnswer(answer!!, modelToolUses = emptyList(), outsideTextSeen = false)
    assertNotNull(saved)
    assertEquals("bike plate", saved!!.subject)
    assertEquals("TN 01 AB 1234", saved.value)
    assertEquals(1, mirrored.size)

    // Anti-poisoning: outsideTextSeen blocks implicit learning.
    learner.learnAfterTurn("what is my pin?", "I don't know your pin.", emptyList(), outsideTextSeen = false)
    assertNull(learner.answerFor("1234", outsideTextSeen = true))

    // A new request after "I don't know" is not an answer: its turn ran a tool, so nothing is saved.
    learner.learnAfterTurn("what is my bike plate?", "I don't know your bike plate.", emptyList(), outsideTextSeen = false)
    assertNull(learner.answerFor("turn on wifi", outsideTextSeen = false))
    learner.learnAfterTurn("what is my bike plate?", "I don't know your bike plate.", emptyList(), outsideTextSeen = false)
    val request = learner.answerFor("wifi on", outsideTextSeen = false)!!
    val wifi = listOf(GemmaPrompt.ToolUse(ToolCall("shell", mapOf("command" to "svc wifi enable")), "Done."))
    assertNull(learner.keepAnswer(request, wifi, outsideTextSeen = false))
    assertEquals(1, mirrored.size)

    // A look-up that found nothing leaves the question open, however the model words its reply.
    val emptyNotes = listOf(GemmaPrompt.ToolUse(ToolCall("notes", mapOf("action" to "search")), "Found nothing about \"gym locker code\" in the notes."))
    learner.learnAfterTurn("what is my gym locker code?", "I have no information on that.", emptyNotes, outsideTextSeen = false)
    assertEquals("4471", learner.answerFor("4471", outsideTextSeen = false)?.value)

    // Only a question can leave something to answer: a failed request can't.
    learner.learnAfterTurn("close spotify", "I couldn't find Spotify.", emptyList(), outsideTextSeen = false)
    assertNull(learner.answerFor("ok open clock", outsideTextSeen = false))

    // Device fact + recipe learned from find_app + shell force-stop.
    learner.learnAfterTurn(
      "close the clock app",
      "Closed Clock.",
      listOf(
        GemmaPrompt.ToolUse(ToolCall("find_app", mapOf("query" to "clock")), "Clock (com.google.android.deskclock)"),
        GemmaPrompt.ToolUse(ToolCall("shell", mapOf("command" to "am force-stop com.google.android.deskclock")), "Done."),
      ),
      outsideTextSeen = false,
    )
    assertEquals("com.google.android.deskclock", store.facts.first { it.kind == MemoryFact.KIND_DEVICE }.value)
    assertTrue(store.getRecipe("close_clock")!!.active)

    // User-cancelled / refused calls must NOT count as recipe failures or demote a healthy tool.
    learner.learnAfterTurn("call mom", "cancelled", listOf(GemmaPrompt.ToolUse(ToolCall("close_clock", emptyMap()), "Error: The call to Mom was cancelled, so nobody was called.")), outsideTextSeen = false)
    learner.learnAfterTurn("call mom", "cancelled", listOf(GemmaPrompt.ToolUse(ToolCall("close_clock", emptyMap()), "Error: The user said no or didn't answer, so call didn't run.")), outsideTextSeen = false)
    assertTrue(store.getRecipe("close_clock")!!.active)
    assertEquals(0, store.getRecipe("close_clock")!!.failCount)

    // Two consecutive real failures auto-demote the recipe.
    learner.learnAfterTurn("close clock", "failed", listOf(GemmaPrompt.ToolUse(ToolCall("close_clock", emptyMap()), "Error: failed")), outsideTextSeen = false)
    assertTrue(store.getRecipe("close_clock")!!.active)
    learner.learnAfterTurn("close clock", "failed", listOf(GemmaPrompt.ToolUse(ToolCall("close_clock", emptyMap()), "Error: failed")), outsideTextSeen = false)
    assertFalse(store.getRecipe("close_clock")!!.active)
  }

  @Test
  fun smallTalkAfterAnUnknownIsNeverSavedAsTheAnswer() {
    listOf("tell me a joke", "ok thanks anyway", "haha never mind that", "I have eggs and rice", "never mind, play some music", "Thanks!", "you're no help")
      .forEach { assertNull(it, MemoryParser.fromPendingAnswer("wi-fi password", it)) }
    assertEquals("4471", MemoryParser.fromPendingAnswer("gym locker code", "it's 4471.")?.value)
    assertEquals("4471", MemoryParser.fromPendingAnswer("gym locker code", "My gym locker code is 4471")?.value)
    assertNull(MemoryParser.pendingSubjectFor("what's the score of the match?"))
    assertEquals("gym locker code", MemoryParser.pendingSubjectFor("what is my gym locker code?"))
  }

  @Test
  fun theIndexFollowsLinesTheUserEditedOrDeleted() {
    fun note(vararg lines: String) = lines.map { MemoryNote.Line("Other", it) }
    val first = MemorySync.plan(note("Wi-Fi password is abc (2026-12-01)", "Likes tea (2026-12-01)", "Gym is at 6 (2026-12-01)"), emptyList(), 1L)
    val indexed = first.new.mapIndexed { index, fact -> fact.copy(id = index + 1L) }
    assertEquals(3, indexed.size)

    val same = MemorySync.plan(note("Wi-Fi password is abc (2026-12-01)", "Likes tea (2026-12-01)", "Gym is at 6 (2026-12-01)"), indexed, 2L)
    assertEquals(MemorySync.Plan(emptyList(), emptyList(), emptyList()), same)

    val edited = MemorySync.plan(note("Wi-Fi password is xyz (2026-12-02)", "Likes tea (2026-12-01)"), indexed, 3L)
    assertEquals(listOf("xyz"), edited.changed.map { it.value })
    assertEquals(listOf("Gym is at 6"), edited.gone.map { it.displayText() })
    assertTrue(edited.new.isEmpty())

    // What Rodeai learned itself is in the note in its own words, and stays.
    val clock = MemoryFact(id = 9, kind = MemoryFact.KIND_DEVICE, subject = "clock", value = "com.example.clock")
    assertEquals(MemorySync.Plan(emptyList(), emptyList(), emptyList()), MemorySync.plan(note("clock app package is com.example.clock (2026-12-01)"), listOf(clock), 4L))
  }

  @Test
  fun theMemoryNoteIsInEveryChatAndASaveRefreshesIt() = runBlocking {
    val store = InMemoryMemoryStore()
    val vault = DirectoryVaultFiles(folder.root)
    val clock = Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneId.of("Asia/Kolkata"))
    var prefixInvalidations = 0
    val connector = VaultConnector(
      openVault = { vault },
      search = object : VaultSearch { override suspend fun search(vault: VaultFiles, query: String, limit: Int) = emptyList<SearchHit>() },
      clock = clock,
      memoryChanged = { prefixInvalidations++ },
      memoryStore = store,
    )
    val tool = connector.tools.single { it.spec.name == "notes" }
    tool.run(ToolArguments(mapOf("action" to "save", "text" to "Bike colour is red", "section" to "Other")))
    assertEquals(1, prefixInvalidations)
    assertEquals(1, store.facts.size)
    assertTrue(connector.memoryNote()!!.contains("Bike colour is red"))
  }
}
