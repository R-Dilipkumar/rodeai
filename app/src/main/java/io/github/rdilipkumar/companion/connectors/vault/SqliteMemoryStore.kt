package io.github.rdilipkumar.companion.connectors.vault

import android.util.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "Companion"

/**
 * Schema v2 of `memory-index.db`: one SQLite FTS5/BM25 database holding structured `facts`, procedural `recipes`,
 * and episodic Markdown `chunks` (daily chat logs and notes). Zero embeddings, zero background daemon.
 */
class SqliteMemoryStore(
  private val databaseFile: File,
  private val dedupThreshold: Double = 0.82,
) : MemoryStore, VaultSearch {
  private val oneAtATime = Mutex()
  private var connection: SQLiteConnection? = null

  override suspend fun search(vault: VaultFiles, query: String, limit: Int): List<SearchHit> = withContext(Dispatchers.IO) {
    try {
      oneAtATime.withLock {
        val db = open()
        refreshChunks(db, vault)
        queryChunks(db, query, limit).map { SearchHit(it.title, it.id, it.text) }
      }
    } catch (e: SQLiteException) {
      throw IOException("The search index failed: ${e.message}", e)
    }
  }

  override suspend fun searchChunks(vault: VaultFiles, query: String, limit: Int): List<RecallHit> = withContext(Dispatchers.IO) {
    try {
      oneAtATime.withLock {
        val db = open()
        refreshChunks(db, vault)
        queryChunksRecall(db, query, limit)
      }
    } catch (e: SQLiteException) {
      throw IOException("The search index failed: ${e.message}", e)
    }
  }

  override suspend fun upsertFact(fact: MemoryFact): Pair<MemoryFact, String?> = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val now = fact.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
      val normalized = fact.copy(
        subject = MemorySearchQuery.normalizeKey(fact.subject),
        value = fact.value.replace(Regex("""\s+"""), " ").trim().trimEnd('.'),
        createdMs = fact.createdMs.takeIf { it > 0L } ?: now,
        updatedMs = now,
        lastUsedMs = fact.lastUsedMs.takeIf { it > 0L } ?: now,
      )
      // 1) Exact (kind, subject) update in place.
      if (normalized.subject.isNotEmpty()) {
        val existing = findFactByKindAndSubject(db, normalized.kind, normalized.subject)
        if (existing != null) {
          val oldDisplay = existing.displayText()
          val mergedAliases = mergePipes(existing.aliases, normalized.aliases)
          val updated = existing.copy(
            value = normalized.value,
            aliases = mergedAliases,
            tags = normalized.tags.ifBlank { existing.tags },
            source = normalized.source,
            verified = normalized.verified,
            pinned = existing.pinned || normalized.pinned,
            salience = maxOf(existing.salience, normalized.salience),
            updatedMs = now,
            lastUsedMs = now,
            expiresMs = normalized.expiresMs ?: existing.expiresMs,
          )
          updateFactRow(db, updated)
          return@withLock updated to oldDisplay.takeIf { !existing.value.equals(normalized.value, ignoreCase = true) }
        }
      }
      // 2) Jaccard near-duplicate check inside the same kind.
      val sameKind = listFactsLocked(db, normalized.kind, pinnedOnly = false, limit = 200)
      val dup = sameKind.firstOrNull {
        it.subject.isBlank() == normalized.subject.isBlank() &&
          MemorySearchQuery.jaccard(it.displayText(), normalized.displayText()) >= dedupThreshold
      }
      if (dup != null) {
        val bumped = dup.copy(accessCount = dup.accessCount + 1, lastUsedMs = now, salience = maxOf(dup.salience, normalized.salience))
        updateFactRow(db, bumped)
        return@withLock bumped to dup.displayText()
      }
      // 3) Insert new structured row.
      val id = insertFactRow(db, normalized)
      normalized.copy(id = id) to null
    }
  }

  override suspend fun forgetFact(subjectOrText: String): List<String> = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val wanted = MemorySearchQuery.normalizeKey(subjectOrText)
      val raw = subjectOrText.lowercase().trim()
      val all = listFactsLocked(db, kind = null, pinnedOnly = false, limit = 1000)
      val hits = all.filter { fact ->
        (wanted.isNotEmpty() && fact.subject == wanted) ||
          fact.value.lowercase() == raw ||
          fact.displayText().lowercase() == raw ||
          (wanted.isNotEmpty() && fact.aliases.split('|').any { MemorySearchQuery.normalizeKey(it) == wanted })
      }
      hits.forEach { fact ->
        db.prepare("DELETE FROM facts WHERE id = ?").use { it.bindLong(1, fact.id); it.step() }
      }
      hits.map { it.displayText() }
    }
  }

  override suspend fun listFacts(kind: String?, pinnedOnly: Boolean, limit: Int): List<MemoryFact> = withContext(Dispatchers.IO) {
    oneAtATime.withLock { listFactsLocked(open(), kind, pinnedOnly, limit) }
  }

  override suspend fun searchFacts(query: String, limit: Int, nowMs: Long): List<RecallHit> = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val found = linkedMapOf<Long, RecallHit>()
      val exactCandidates = listOf(
        MemorySearchQuery.extractQuestionSubject(query),
        MemorySearchQuery.normalizeKey(query),
      ).filter { it.length >= 2 }.distinct()
      for (key in exactCandidates) {
        db.prepare(
          "SELECT $FACT_COLS FROM facts WHERE (expires_ms IS NULL OR expires_ms > ?) AND (subject = ? OR ('|' || lower(aliases) || '|') LIKE ?) LIMIT ?",
        ).use { st ->
          st.bindLong(1, nowMs)
          st.bindText(2, key)
          st.bindText(3, "%|$key|%")
          st.bindLong(4, limit.toLong())
          while (st.step()) {
            val fact = readFact(st)
            found.putIfAbsent(fact.id, factHit(fact, score = 10.0, exact = true))
          }
        }
      }
      if (found.size < limit) {
        val queries = listOfNotNull(MemorySearchQuery.ftsAndQuery(query), MemorySearchQuery.ftsOrQuery(query)).distinct()
        for (fts in queries) {
          if (found.size >= limit) break
          runFactFts(db, fts, limit, nowMs).forEach { (fact, bm25Pos) ->
            if (found.size < limit) {
              val score = MemorySearchQuery.factScore(bm25Pos, fact.salience, fact.accessCount, fact.lastUsedMs, nowMs)
              found.putIfAbsent(fact.id, factHit(fact, score, exact = false))
            }
          }
        }
      }
      found.values.sortedByDescending { (if (it.exact) 10.0 else 0.0) + it.score }.take(limit)
    }
  }

  override suspend fun markFactUsed(id: Long, nowMs: Long): Unit = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      db.prepare("UPDATE facts SET access_count = access_count + 1, last_used_ms = ? WHERE id = ?").use {
        it.bindLong(1, nowMs)
        it.bindLong(2, id)
        it.step()
      }
    }
  }

  override suspend fun upsertRecipe(recipe: MemoryRecipe): MemoryRecipe = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val now = recipe.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
      val existing = getRecipeLocked(db, recipe.name)
      if (existing != null) {
        val changed = existing.stepsJson != recipe.stepsJson || existing.intent != recipe.intent
        val updated = existing.copy(
          intent = recipe.intent.ifBlank { existing.intent },
          keywords = recipe.keywords.ifBlank { existing.keywords },
          stepsJson = recipe.stepsJson,
          kind = recipe.kind,
          source = recipe.source,
          active = if (changed) true else existing.active,
          consecutiveFails = if (changed) 0 else existing.consecutiveFails,
          updatedMs = now,
          lastUsedMs = maxOf(existing.lastUsedMs, recipe.lastUsedMs),
        )
        db.prepare(
          "UPDATE recipes SET intent=?, keywords=?, steps_json=?, kind=?, source=?, active=?, consecutive_fails=?, last_used_ms=?, updated_ms=? WHERE name=?",
        ).use {
          it.bindText(1, updated.intent)
          it.bindText(2, updated.keywords)
          it.bindText(3, updated.stepsJson)
          it.bindText(4, updated.kind)
          it.bindText(5, updated.source)
          it.bindLong(6, if (updated.active) 1L else 0L)
          it.bindLong(7, updated.consecutiveFails.toLong())
          it.bindLong(8, updated.lastUsedMs)
          it.bindLong(9, updated.updatedMs)
          it.bindText(10, updated.name)
          it.step()
        }
        return@withLock updated
      }
      db.prepare(
        "INSERT INTO recipes(name, intent, keywords, steps_json, kind, source, success_count, fail_count, consecutive_fails, active, last_used_ms, updated_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
      ).use {
        it.bindText(1, recipe.name)
        it.bindText(2, recipe.intent)
        it.bindText(3, recipe.keywords)
        it.bindText(4, recipe.stepsJson)
        it.bindText(5, recipe.kind)
        it.bindText(6, recipe.source)
        it.bindLong(7, recipe.successCount.toLong())
        it.bindLong(8, recipe.failCount.toLong())
        it.bindLong(9, recipe.consecutiveFails.toLong())
        it.bindLong(10, if (recipe.active) 1L else 0L)
        it.bindLong(11, recipe.lastUsedMs.takeIf { v -> v > 0L } ?: now)
        it.bindLong(12, now)
        it.step()
      }
      getRecipeLocked(db, recipe.name) ?: recipe
    }
  }

  override suspend fun recordRecipeOutcome(name: String, succeeded: Boolean, autoDemoteFails: Int, nowMs: Long): Unit = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val existing = getRecipeLocked(db, name) ?: return@withLock
      val consecutive = if (succeeded) 0 else existing.consecutiveFails + 1
      val active = if (!succeeded && consecutive >= autoDemoteFails) 0L else if (succeeded) 1L else if (existing.active) 1L else 0L
      db.prepare(
        "UPDATE recipes SET success_count=success_count+?, fail_count=fail_count+?, consecutive_fails=?, active=?, last_used_ms=?, updated_ms=? WHERE name=?",
      ).use {
        it.bindLong(1, if (succeeded) 1L else 0L)
        it.bindLong(2, if (succeeded) 0L else 1L)
        it.bindLong(3, consecutive.toLong())
        it.bindLong(4, active)
        it.bindLong(5, nowMs)
        it.bindLong(6, nowMs)
        it.bindText(7, name)
        it.step()
      }
    }
  }

  override suspend fun searchRecipes(query: String, limit: Int, nowMs: Long): List<RecallHit> = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val found = linkedMapOf<Long, RecallHit>()
      val queries = listOfNotNull(MemorySearchQuery.ftsAndQuery(query), MemorySearchQuery.ftsOrQuery(query)).distinct()
      for (fts in queries) {
        if (found.size >= limit) break
        db.prepare(
          "SELECT r.id, r.name, r.intent, r.steps_json, r.success_count, r.fail_count, r.active, -bm25(recipes_fts) FROM recipes_fts JOIN recipes r ON r.id = recipes_fts.rowid WHERE recipes_fts MATCH ? AND r.active = 1 ORDER BY bm25(recipes_fts) LIMIT ?",
        ).use { st ->
          st.bindText(1, fts)
          st.bindLong(2, limit.toLong())
          while (st.step()) {
            val id = st.getLong(0)
            val name = st.getText(1)
            val intent = st.getText(2)
            val steps = st.getText(3)
            val ok = st.getLong(4).toInt()
            val fail = st.getLong(5).toInt()
            val active = st.getLong(6) == 1L
            val bm25Pos = st.getDouble(7)
            val rel = (ok + 1.0) / (ok + fail + 2.0)
            val score = MemorySearchQuery.recipeScore(bm25Pos, rel, active)
            found.putIfAbsent(id, RecallHit(RecallSource.RECIPE, "recipe:$id", name, "$name ($intent): $steps", score, verified = true))
          }
        }
      }
      found.values.sortedByDescending { it.score }.take(limit)
    }
  }

  override suspend fun keepRecipes(kind: String, names: Set<String>): Unit = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val saved = db.prepare("SELECT name FROM recipes WHERE kind = ?").use { it.bindText(1, kind); buildList { while (it.step()) add(it.getText(0)) } }
      (saved - names).forEach { gone -> db.prepare("DELETE FROM recipes WHERE name = ?").use { it.bindText(1, gone); it.step() } }
    }
  }

  override suspend fun getRecipe(name: String): MemoryRecipe? = withContext(Dispatchers.IO) {
    oneAtATime.withLock { getRecipeLocked(open(), name) }
  }

  override suspend fun syncFromMarkdown(markdown: String, nowMs: Long): Unit = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val hash = markdown.hashCode().toString()
      val prevHash = db.prepare("SELECT value FROM meta WHERE name = '$NOTE_HASH'").use { if (it.step()) it.getText(0) else null }
      if (prevHash == hash) return@withLock
      val plan = MemorySync.plan(MemoryNote.lines(markdown), listFactsLocked(db, kind = null, pinnedOnly = false, limit = ALL_FACTS), nowMs)
      db.execSQL("BEGIN")
      try {
        plan.gone.forEach { fact -> db.prepare("DELETE FROM facts WHERE id = ?").use { it.bindLong(1, fact.id); it.step() } }
        plan.changed.forEach { updateFactRow(db, it) }
        plan.new.forEach { insertFactRow(db, it) }
        db.execSQL("COMMIT")
      } catch (e: Exception) {
        db.execSQL("ROLLBACK")
        throw e
      }
      db.prepare("INSERT OR REPLACE INTO meta(name, value) VALUES('$NOTE_HASH', ?)").use { it.bindText(1, hash); it.step() }
    }
  }

  override suspend fun pruneIfDue(config: MemoryConfig, nowMs: Long): Unit = withContext(Dispatchers.IO) {
    oneAtATime.withLock {
      val db = open()
      val lastPrune = db.prepare("SELECT value FROM meta WHERE name = 'last_prune_ms'").use {
        if (it.step()) it.getText(0).toLongOrNull() ?: 0L else 0L
      }
      val intervalMs = config.pruneIntervalDays * 86_400_000L
      if (nowMs - lastPrune < intervalMs) return@withLock
      val staleCutoff = nowMs - 90L * 86_400_000L
      db.prepare("DELETE FROM facts WHERE expires_ms IS NOT NULL AND expires_ms <= ?").use { it.bindLong(1, nowMs); it.step() }
      db.prepare("DELETE FROM facts WHERE pinned = 0 AND (verified = 0 OR salience < 0.3) AND last_used_ms < ?").use {
        it.bindLong(1, staleCutoff); it.step()
      }
      db.prepare(
        "DELETE FROM facts WHERE pinned = 0 AND id NOT IN (SELECT id FROM facts ORDER BY pinned DESC, salience DESC, last_used_ms DESC LIMIT ?)",
      ).use { it.bindLong(1, config.maxFacts.toLong()); it.step() }
      db.prepare(
        "DELETE FROM recipes WHERE id NOT IN (SELECT id FROM recipes ORDER BY active DESC, last_used_ms DESC LIMIT ?)",
      ).use { it.bindLong(1, config.maxRecipes.toLong()); it.step() }
      db.prepare("INSERT OR REPLACE INTO meta(name, value) VALUES('last_prune_ms', ?)").use {
        it.bindText(1, nowMs.toString()); it.step()
      }
    }
  }

  /** The index only repeats the note, the saved chats and the saved tools, so a damaged one is made again. */
  private fun open(): SQLiteConnection = connection ?: try {
    openNow()
  } catch (e: SQLiteException) {
    Log.e(TAG, "The memory index can't be opened, so it's made again", e)
    listOf("", "-wal", "-shm", "-journal").forEach { File(databaseFile.path + it).delete() }
    openNow()
  }

  private fun openNow(): SQLiteConnection {
    val db = BundledSQLiteDriver().open(databaseFile.path)
    try {
      prepare(db)
    } catch (e: SQLiteException) {
      db.close()
      throw e
    }
    connection = db
    return db
  }

  private fun prepare(db: SQLiteConnection) {
    val version = db.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0) else 0L }
    if (version != SCHEMA_VERSION) {
      Log.i(TAG, "Memory DB format $version -> $SCHEMA_VERSION: initializing tables")
      db.execSQL("DROP TABLE IF EXISTS files")
      db.execSQL("DROP TABLE IF EXISTS chunks")
      db.execSQL("DROP TABLE IF EXISTS meta")
      db.execSQL("DROP TRIGGER IF EXISTS facts_ai")
      db.execSQL("DROP TRIGGER IF EXISTS facts_ad")
      db.execSQL("DROP TRIGGER IF EXISTS facts_au")
      db.execSQL("DROP TABLE IF EXISTS facts_fts")
      db.execSQL("DROP TABLE IF EXISTS facts")
      db.execSQL("DROP TRIGGER IF EXISTS recipes_ai")
      db.execSQL("DROP TRIGGER IF EXISTS recipes_ad")
      db.execSQL("DROP TRIGGER IF EXISTS recipes_au")
      db.execSQL("DROP TABLE IF EXISTS recipes_fts")
      db.execSQL("DROP TABLE IF EXISTS recipes")
    }
    db.execSQL("CREATE TABLE IF NOT EXISTS meta(name TEXT PRIMARY KEY, value TEXT NOT NULL)")
    db.execSQL("CREATE TABLE IF NOT EXISTS files(path TEXT PRIMARY KEY, modified INTEGER NOT NULL, size INTEGER NOT NULL)")
    db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS chunks USING fts5(path UNINDEXED, heading, body, tokenize='porter unicode61 remove_diacritics 2')")
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS facts (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        kind TEXT NOT NULL,
        subject TEXT NOT NULL,
        value TEXT NOT NULL,
        aliases TEXT NOT NULL DEFAULT '',
        tags TEXT NOT NULL DEFAULT '',
        source TEXT NOT NULL,
        verified INTEGER NOT NULL DEFAULT 1,
        pinned INTEGER NOT NULL DEFAULT 0,
        salience REAL NOT NULL DEFAULT 0.6,
        access_count INTEGER NOT NULL DEFAULT 0,
        created_ms INTEGER NOT NULL,
        updated_ms INTEGER NOT NULL,
        last_used_ms INTEGER NOT NULL,
        expires_ms INTEGER
      )
      """.trimIndent(),
    )
    db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS facts_fts USING fts5(subject, value, aliases, tags, content='facts', content_rowid='id', tokenize='porter unicode61 remove_diacritics 2')")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS facts_ai AFTER INSERT ON facts BEGIN INSERT INTO facts_fts(rowid, subject, value, aliases, tags) VALUES (new.id, new.subject, new.value, new.aliases, new.tags); END")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS facts_ad AFTER DELETE ON facts BEGIN INSERT INTO facts_fts(facts_fts, rowid, subject, value, aliases, tags) VALUES ('delete', old.id, old.subject, old.value, old.aliases, old.tags); END")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS facts_au AFTER UPDATE ON facts BEGIN INSERT INTO facts_fts(facts_fts, rowid, subject, value, aliases, tags) VALUES ('delete', old.id, old.subject, old.value, old.aliases, old.tags); INSERT INTO facts_fts(rowid, subject, value, aliases, tags) VALUES (new.id, new.subject, new.value, new.aliases, new.tags); END")

    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS recipes (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        name TEXT NOT NULL UNIQUE,
        intent TEXT NOT NULL,
        keywords TEXT NOT NULL DEFAULT '',
        steps_json TEXT NOT NULL,
        kind TEXT NOT NULL,
        source TEXT NOT NULL,
        success_count INTEGER NOT NULL DEFAULT 0,
        fail_count INTEGER NOT NULL DEFAULT 0,
        consecutive_fails INTEGER NOT NULL DEFAULT 0,
        active INTEGER NOT NULL DEFAULT 1,
        last_used_ms INTEGER NOT NULL,
        updated_ms INTEGER NOT NULL
      )
      """.trimIndent(),
    )
    db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS recipes_fts USING fts5(name, intent, keywords, content='recipes', content_rowid='id', tokenize='porter unicode61 remove_diacritics 2')")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS recipes_ai AFTER INSERT ON recipes BEGIN INSERT INTO recipes_fts(rowid, name, intent, keywords) VALUES (new.id, new.name, new.intent, new.keywords); END")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS recipes_ad AFTER DELETE ON recipes BEGIN INSERT INTO recipes_fts(recipes_fts, rowid, name, intent, keywords) VALUES ('delete', old.id, old.name, old.intent, old.keywords); END")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS recipes_au AFTER UPDATE ON recipes BEGIN INSERT INTO recipes_fts(recipes_fts, rowid, name, intent, keywords) VALUES ('delete', old.id, old.name, old.intent, old.keywords); INSERT INTO recipes_fts(rowid, name, intent, keywords) VALUES (new.id, new.name, new.intent, new.keywords); END")
    db.execSQL("PRAGMA user_version = $SCHEMA_VERSION")
  }

  private fun refreshChunks(db: SQLiteConnection, vault: VaultFiles) {
    val startMs = System.currentTimeMillis()
    val indexedVault = db.prepare("SELECT value FROM meta WHERE name = 'vault'").use { if (it.step()) it.getText(0) else null }
    if (indexedVault != vault.key) {
      db.execSQL("DELETE FROM files")
      db.execSQL("DELETE FROM chunks")
      db.prepare("INSERT OR REPLACE INTO meta(name, value) VALUES('vault', ?)").use { it.bindText(1, vault.key); it.step() }
    }
    val known = db.prepare("SELECT path, modified, size FROM files").use { st ->
      buildMap { while (st.step()) put(st.getText(0), st.getLong(1) to st.getLong(2)) }
    }
    val entries = vault.listMarkdown()
    val changed = entries.filter { known[it.path] != (it.modifiedMs to it.sizeBytes) }
    val gone = known.keys - entries.map { it.path }.toSet()
    if (changed.isEmpty() && gone.isEmpty()) return
    db.execSQL("BEGIN")
    try {
      for (path in gone) removeChunkFile(db, path)
      for (entry in changed) {
        removeChunkFile(db, entry.path)
        val text = vault.readText(entry.path) ?: continue
        db.prepare("INSERT INTO chunks(path, heading, body) VALUES(?, ?, ?)").use { st ->
          for (chunk in MarkdownChunker.chunks(text)) {
            st.bindText(1, entry.path)
            st.bindText(2, chunk.heading)
            st.bindText(3, chunk.text)
            st.step()
            st.reset()
          }
        }
        db.prepare("INSERT OR REPLACE INTO files(path, modified, size) VALUES(?, ?, ?)").use {
          it.bindText(1, entry.path)
          it.bindLong(2, entry.modifiedMs)
          it.bindLong(3, entry.sizeBytes)
          it.step()
        }
      }
      db.execSQL("COMMIT")
    } catch (e: Exception) {
      db.execSQL("ROLLBACK")
      throw e
    }
    Log.i(TAG, "Search index: ${changed.size} notes read, ${gone.size} removed, in ${System.currentTimeMillis() - startMs} ms")
  }

  private fun queryChunks(db: SQLiteConnection, query: String, limit: Int): List<RecallHit> {
    val found = linkedMapOf<String, RecallHit>()
    val queries = listOfNotNull(MemorySearchQuery.ftsAndQuery(query), SearchWords.ftsQuery(query)).distinct()
    for (match in queries) {
      if (found.size >= limit) break
      db.prepare("SELECT path, heading, snippet(chunks, 2, '', '', '…', 24), -bm25(chunks) FROM chunks WHERE chunks MATCH ? ORDER BY bm25(chunks) LIMIT ?").use { st ->
        st.bindText(1, match)
        st.bindLong(2, limit.toLong())
        while (st.step()) {
          val path = st.getText(0)
          val heading = st.getText(1)
          val snippet = st.getText(2)
          val score = st.getDouble(3).coerceAtLeast(0.01)
          val key = "$path|$heading|${snippet.take(40)}"
          found.putIfAbsent(key, RecallHit(RecallSource.CHUNK, heading, path, snippet, score, verified = false))
        }
      }
    }
    return found.values.sortedByDescending { it.score }.take(limit)
  }

  private fun queryChunksRecall(db: SQLiteConnection, query: String, limit: Int): List<RecallHit> =
    queryChunks(db, query, limit).map { RecallHit(RecallSource.CHUNK, "chunk:${it.title}:${it.id}", "${it.title} ${it.id}".trim(), it.text, it.score, verified = false) }

  private fun removeChunkFile(db: SQLiteConnection, path: String) {
    db.prepare("DELETE FROM chunks WHERE path = ?").use { it.bindText(1, path); it.step() }
    db.prepare("DELETE FROM files WHERE path = ?").use { it.bindText(1, path); it.step() }
  }

  private fun findFactByKindAndSubject(db: SQLiteConnection, kind: String, subject: String): MemoryFact? =
    db.prepare("SELECT $FACT_COLS FROM facts WHERE kind = ? AND subject = ? LIMIT 1").use {
      it.bindText(1, kind); it.bindText(2, subject)
      if (it.step()) readFact(it) else null
    }

  private fun listFactsLocked(db: SQLiteConnection, kind: String?, pinnedOnly: Boolean, limit: Int): List<MemoryFact> {
    val where = buildList {
      if (kind != null) add("kind = ?")
      if (pinnedOnly) add("pinned = 1")
    }.joinToString(" AND ")
    val sql = "SELECT $FACT_COLS FROM facts" + (if (where.isNotEmpty()) " WHERE $where" else "") + " ORDER BY pinned DESC, updated_ms DESC LIMIT ?"
    return db.prepare(sql).use { st ->
      var i = 1
      if (kind != null) st.bindText(i++, kind)
      st.bindLong(i, limit.toLong())
      buildList { while (st.step()) add(readFact(st)) }
    }
  }

  private fun runFactFts(db: SQLiteConnection, match: String, limit: Int, nowMs: Long): List<Pair<MemoryFact, Double>> =
    db.prepare(
      "SELECT f.id, f.kind, f.subject, f.value, f.aliases, f.tags, f.source, f.verified, f.pinned, f.salience, f.access_count, f.created_ms, f.updated_ms, f.last_used_ms, f.expires_ms, -bm25(facts_fts) " +
        "FROM facts_fts JOIN facts f ON f.id = facts_fts.rowid WHERE facts_fts MATCH ? AND (f.expires_ms IS NULL OR f.expires_ms > ?) ORDER BY bm25(facts_fts) LIMIT ?",
    ).use { st ->
      st.bindText(1, match)
      st.bindLong(2, nowMs)
      st.bindLong(3, limit.toLong())
      buildList { while (st.step()) add(readFact(st) to st.getDouble(15)) }
    }

  private fun insertFactRow(db: SQLiteConnection, f: MemoryFact): Long {
    db.prepare(
      "INSERT INTO facts(kind, subject, value, aliases, tags, source, verified, pinned, salience, access_count, created_ms, updated_ms, last_used_ms, expires_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
    ).use {
      it.bindText(1, f.kind)
      it.bindText(2, f.subject)
      it.bindText(3, f.value)
      it.bindText(4, f.aliases)
      it.bindText(5, f.tags)
      it.bindText(6, f.source)
      it.bindLong(7, if (f.verified) 1L else 0L)
      it.bindLong(8, if (f.pinned) 1L else 0L)
      it.bindDouble(9, f.salience)
      it.bindLong(10, f.accessCount.toLong())
      it.bindLong(11, f.createdMs)
      it.bindLong(12, f.updatedMs)
      it.bindLong(13, f.lastUsedMs)
      if (f.expiresMs != null) it.bindLong(14, f.expiresMs) else it.bindNull(14)
      it.step()
    }
    return db.prepare("SELECT last_insert_rowid()").use { if (it.step()) it.getLong(0) else 0L }
  }

  private fun updateFactRow(db: SQLiteConnection, f: MemoryFact) {
    db.prepare(
      "UPDATE facts SET kind=?, subject=?, value=?, aliases=?, tags=?, source=?, verified=?, pinned=?, salience=?, access_count=?, updated_ms=?, last_used_ms=?, expires_ms=? WHERE id=?",
    ).use {
      it.bindText(1, f.kind)
      it.bindText(2, f.subject)
      it.bindText(3, f.value)
      it.bindText(4, f.aliases)
      it.bindText(5, f.tags)
      it.bindText(6, f.source)
      it.bindLong(7, if (f.verified) 1L else 0L)
      it.bindLong(8, if (f.pinned) 1L else 0L)
      it.bindDouble(9, f.salience)
      it.bindLong(10, f.accessCount.toLong())
      it.bindLong(11, f.updatedMs)
      it.bindLong(12, f.lastUsedMs)
      if (f.expiresMs != null) it.bindLong(13, f.expiresMs) else it.bindNull(13)
      it.bindLong(14, f.id)
      it.step()
    }
  }

  private fun getRecipeLocked(db: SQLiteConnection, name: String): MemoryRecipe? =
    db.prepare("SELECT id, name, intent, keywords, steps_json, kind, source, success_count, fail_count, consecutive_fails, active, last_used_ms, updated_ms FROM recipes WHERE name = ? LIMIT 1").use { st ->
      st.bindText(1, name)
      if (st.step()) {
        MemoryRecipe(
          st.getLong(0), st.getText(1), st.getText(2), st.getText(3), st.getText(4), st.getText(5), st.getText(6),
          st.getLong(7).toInt(), st.getLong(8).toInt(), st.getLong(9).toInt(), st.getLong(10) == 1L, st.getLong(11), st.getLong(12),
        )
      } else null
    }

  private fun readFact(st: androidx.sqlite.SQLiteStatement) = MemoryFact(
    id = st.getLong(0),
    kind = st.getText(1),
    subject = st.getText(2),
    value = st.getText(3),
    aliases = st.getText(4),
    tags = st.getText(5),
    source = st.getText(6),
    verified = st.getLong(7) == 1L,
    pinned = st.getLong(8) == 1L,
    salience = st.getDouble(9),
    accessCount = st.getLong(10).toInt(),
    createdMs = st.getLong(11),
    updatedMs = st.getLong(12),
    lastUsedMs = st.getLong(13),
    expiresMs = if (st.isNull(14)) null else st.getLong(14),
  )

  private fun factHit(f: MemoryFact, score: Double, exact: Boolean) =
    RecallHit(RecallSource.FACT, "fact:${f.id}", f.subject.ifBlank { f.kind }, f.displayText(), score, f.verified, exact)

  private fun mergePipes(a: String, b: String): String =
    (a.split('|') + b.split('|')).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" | ")

  private companion object {
    const val SCHEMA_VERSION = 2L
    /** Its own name since 0.4.1: earlier versions never took deleted or edited lines over, so the note is read once more. */
    const val NOTE_HASH = "memory_note_hash"
    const val ALL_FACTS = 100_000
    const val FACT_COLS = "id, kind, subject, value, aliases, tags, source, verified, pinned, salience, access_count, created_ms, updated_ms, last_used_ms, expires_ms"
  }
}
