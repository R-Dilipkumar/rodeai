package io.github.rdilipkumar.companion.llm

import android.util.Log
import io.github.rdilipkumar.companion.agent.TemplateChat
import java.io.File
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

private const val TAG = "Companion"

// Measured on the POCO X7 Pro (bench/results): writing is fastest on 4 threads, and a 32-token batch reads 2x
// faster than 64. Reading is faster on all 8 cores when the phone is cool (42 vs 36 tok/s) but half as fast when
// it's warm (9.5 vs 18.6 at 39 C, llm-threads-hot-20261211.md), and in the background HyperOS allows only 4 cores,
// so reading times both now and then and keeps the faster ([ReadThreads]).
private const val THREADS = 4
private const val FEW_READ_THREADS = 4
private const val MANY_READ_THREADS = 8
/** Batches read between two timing trials, at first. A trial 8 threads lose costs a slow batch, so each loss waits 4x longer. */
private const val FIRST_TRIAL_GAP_BATCHES = 24
private const val TRIAL_GAP_GROWTH = 4
private const val MAX_TRIAL_GAP_BATCHES = 1536
/** HyperOS stops the app at 6 GB; above this, the model file's cached pages are dropped. */
private const val TRIM_ABOVE_KB = 5_000_000L
/** 8 threads must be this much faster to be worth it. */
private const val MANY_MUST_WIN_BY = 0.9
private const val BATCH_TOKENS = 32
const val DEFAULT_TEMPERATURE = 0.8f
private const val TOP_K = 64
private const val TOP_P = 0.95f

const val CONTEXT_TOKENS = 8192

/** Speed of one reply. A stopped reply still gets one, with what it managed. */
data class TurnStats(
  val promptTokens: Int,
  val reusedTokens: Int,
  val firstWordMs: Long?,
  val replyTokens: Int,
  val writingTokensPerSec: Double?,
)

/** Runs the model. llama.cpp isn't thread-safe, so every native call happens on this class's one thread. */
class LlamaEngine(nativeLibDir: String) {
  private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "llama") }
  private val dispatcher = executor.asCoroutineDispatcher()
  private var handle = 0L

  init {
    executor.execute {
      LlamaNative.initBackend(nativeLibDir)
      Log.i(TAG, "llama.cpp: ${LlamaNative.systemInfo()}")
    }
  }

  /** Throws IllegalStateException if the file can't be loaded. */
  suspend fun load(modelPath: String) = withContext(dispatcher) {
    freeCurrent()
    loadedPath = null
    val startMs = System.currentTimeMillis()
    handle = LlamaNative.loadModel(modelPath, CONTEXT_TOKENS, THREADS, readThreads, BATCH_TOKENS)
    loadedPath = modelPath
    Log.i(TAG, "Loaded $modelPath in ${System.currentTimeMillis() - startMs} ms")
    keepUnderMemoryLimit()
  }

  /**
   * Gets [prefix] (the part of the prompt that doesn't change) into the model's memory: from [stateFile] if it's there.
   * Otherwise from [stableFile] plus reading only the rest, or by reading it all; each read part is saved for next time.
   * [onProgress] gets the share read so far, from 0 to 1, while reading.
   */
  /** The instructions the model's memory starts with now, as far as is known; null when unknown. */
  @Volatile private var holding: String? = null

  suspend fun preparePrefix(prefix: String, stateFile: File, stableStart: String, stableFile: File, onProgress: (Float) -> Unit) =
    withContext(dispatcher) {
      checkLoaded()
      val startMs = System.currentTimeMillis()
      if (restore(stateFile)) {
        holding = prefix
        Log.i(TAG, "Prefix restored from ${stateFile.name} (${stateFile.length()} bytes) in ${System.currentTimeMillis() - startMs} ms")
        keepUnderMemoryLimit()
        return@withContext
      }
      val total = LlamaNative.countTokens(handle, prefix)
      val stableTokens = if (prefix.startsWith(stableStart) && stableStart.length < prefix.length) LlamaNative.countTokens(handle, stableStart) else 0
      // Instructions held from before, like ones that only had an older memory note, already share more than the
      // saved stable start: going back to it would read the tools again too.
      val alreadyHeld = holding?.startsWith(stableStart) == true
      if (stableTokens > 0 && !alreadyHeld && !restore(stableFile)) {
        read(stableStart) { done -> onProgress(done.toFloat() / total) }
        save(stableFile)
      }
      val before = if (stableTokens > 0) stableTokens else 0
      val reused = read(prefix) { done -> onProgress((before + done).toFloat() / total) }
      holding = prefix
      save(stateFile)
      Log.i(TAG, "Prefix ready in ${System.currentTimeMillis() - startMs} ms: $total tokens, $reused reused, saved ${stateFile.length()} bytes")
      keepUnderMemoryLimit()
    }

  /** Keeps what the model has read so far in [file], to go back to with [bringBack]. */
  suspend fun setAside(file: File) = withContext(dispatcher) {
    checkLoaded()
    save(file)
  }

  /** Puts back what [setAside] kept in [file], if it can still be used. The file goes either way: it holds the chat. */
  suspend fun bringBack(file: File) = withContext(dispatcher) {
    checkLoaded()
    val startMs = System.currentTimeMillis()
    if (restore(file)) Log.i(TAG, "The chat from before is back in ${System.currentTimeMillis() - startMs} ms")
    file.delete()
  }

  /** The saved copy only spares reading again next time, so a full disk mustn't fail the load. */
  private fun save(file: File) {
    try {
      LlamaNative.saveState(handle, file.path)
    } catch (e: IllegalStateException) {
      Log.w(TAG, "Couldn't save ${file.name}, so these instructions are read again next start", e)
      file.delete()
    }
  }

  private fun restore(file: File): Boolean {
    if (!file.exists()) return false
    if (LlamaNative.loadState(handle, file.path)) {
      file.setLastModified(System.currentTimeMillis())
      return true
    }
    Log.w(TAG, "Could not use ${file.name}, reading again")
    file.delete()
    return false
  }

  /** Reads [text] into the model's memory, keeping the start it already has. Returns how many tokens were kept. */
  private suspend fun read(text: String, onRead: (done: Int) -> Unit): Int {
    val reused = LlamaNative.beginTurn(handle, text, DEFAULT_TEMPERATURE, TOP_K, TOP_P, 0)
    val toRead = LlamaNative.countTokens(handle, text) - reused
    readAll(toRead) { left -> onRead(toRead - left) }
    return reused
  }

  private var loadedPath: String? = null

  /** Keeps the app under HyperOS's memory limit by dropping the model file's cached pages when it gets close. */
  /** Debug builds only, from adb: drops the cached pages now, whatever the memory use. */
  suspend fun trimForTest() = withContext(dispatcher) { keepUnderMemoryLimit(aboveKb = 0) }

  private fun keepUnderMemoryLimit(aboveKb: Long = TRIM_ABOVE_KB) {
    val path = loadedPath ?: return
    val before = residentKb() ?: return
    if (before < aboveKb) return
    val advised = LlamaNative.trimMappedFile(path)
    Log.i(TAG, "Memory ${before / 1024} MB: dropped the model file's cached pages (${advised / 1_048_576} MB mapped), now ${(residentKb() ?: 0) / 1024} MB")
  }

  private fun residentKb(): Long? =
    File("/proc/self/status").useLines { lines -> lines.firstOrNull { it.startsWith("VmRSS:") } }
      ?.filter { it.isDigit() }?.toLongOrNull()

  private var readThreads = FEW_READ_THREADS
  private var trialGap = FIRST_TRIAL_GAP_BATCHES
  private var batchesSinceTrial = FIRST_TRIAL_GAP_BATCHES

  /** Reads the rest of the prompt a batch at a time, timing 8 against 4 threads now and then and keeping the faster. */
  private suspend fun readAll(toRead: Int, onBatch: (left: Int) -> Unit = {}) {
    var left = toRead
    do {
      left = if (batchesSinceTrial >= trialGap && left >= 3 * BATCH_TOKENS) trial(left) else {
        batchesSinceTrial++
        LlamaNative.readPrompt(handle)
      }
      onBatch(left)
      currentCoroutineContext().ensureActive()
    } while (left > 0)
  }

  private fun trial(left: Int): Int {
    val (afterMany, manyMsPerToken) = timedBatch(MANY_READ_THREADS, left)
    val (afterFew, fewMsPerToken) = timedBatch(FEW_READ_THREADS, afterMany)
    readThreads = if (manyMsPerToken < fewMsPerToken * MANY_MUST_WIN_BY) MANY_READ_THREADS else FEW_READ_THREADS
    trialGap = if (readThreads == MANY_READ_THREADS) FIRST_TRIAL_GAP_BATCHES else (trialGap * TRIAL_GAP_GROWTH).coerceAtMost(MAX_TRIAL_GAP_BATCHES)
    LlamaNative.setThreads(handle, THREADS, readThreads)
    batchesSinceTrial = 0
    Log.i(TAG, "Reading: 8 threads %.1f, 4 threads %.1f tok/s, using %d".format(1000 / manyMsPerToken, 1000 / fewMsPerToken, readThreads))
    return afterFew
  }

  private fun timedBatch(threads: Int, left: Int): Pair<Int, Double> {
    LlamaNative.setThreads(handle, THREADS, threads)
    val startNs = System.nanoTime()
    val after = LlamaNative.readPrompt(handle)
    val tokens = (left - after).coerceAtLeast(1)
    return after to (System.nanoTime() - startNs) / 1e6 / tokens
  }

  /** Native code would crash the app on a model that isn't there: freed, or never loaded. */
  private fun checkLoaded() = check(handle != 0L) { "No model is loaded. Choose one in Models." }

  suspend fun countTokens(text: String): Int = withContext(dispatcher) {
    checkLoaded()
    LlamaNative.countTokens(handle, text)
  }

  /** Writes a reply as a stream of text. Cancel the collector to stop it. */
  fun generate(prompt: String, maxReplyTokens: Int, temperature: Float, onStats: (TurnStats) -> Unit): Flow<String> = flow {
    checkLoaded()
    val startMs = System.currentTimeMillis()
    val promptTokens = LlamaNative.countTokens(handle, prompt)
    val reused = LlamaNative.beginTurn(handle, prompt, temperature, TOP_K, TOP_P, Random.nextInt())
    var firstWordMs: Long? = null
    var firstWordAtMs = 0L
    var replyTokens = 0
    try {
      readAll(promptTokens - reused)
      while (replyTokens < maxReplyTokens) {
        currentCoroutineContext().ensureActive()
        val bytes = LlamaNative.nextPiece(handle) ?: break
        if (replyTokens == 0) {
          firstWordAtMs = System.currentTimeMillis()
          firstWordMs = firstWordAtMs - startMs
        }
        replyTokens++
        if (bytes.isNotEmpty()) emit(String(bytes, Charsets.UTF_8))
      }
    } finally {
      val writingMs = System.currentTimeMillis() - firstWordAtMs
      val speed = if (replyTokens > 1 && writingMs > 0) (replyTokens - 1) * 1000.0 / writingMs else null
      val stats = TurnStats(promptTokens, reused, firstWordMs, replyTokens, speed)
      Log.i(TAG, "Turn: $stats")
      keepUnderMemoryLimit()
      onStats(stats)
    }
  }.flowOn(dispatcher)

  /** Facts from a GGUF file's header (architecture, name, whether it has its own chat template), as JSON. */
  suspend fun modelInfo(path: String): String = withContext(dispatcher) { LlamaNative.ggufInfo(path) }

  /**
   * One reply through the model's own chat template: emits the reply's text as it's written (tool-call syntax is kept
   * out by the parser), and hands the final parsed reply (JSON with content and tool_calls) to [onDone].
   */
  fun chatTurn(messagesJson: String, toolsJson: String, maxReplyTokens: Int, temperature: Float, onDone: (String) -> Unit): Flow<String> = flow {
    checkLoaded()
    val info = LlamaNative.chatBegin(handle, messagesJson, toolsJson, temperature, TOP_K, TOP_P, Random.nextInt())
    val promptTokens = Regex("\"prompt_tokens\":(\\d+)").find(info)?.groupValues?.get(1)?.toInt() ?: 0
    val reused = Regex("\"reused\":(\\d+)").find(info)?.groupValues?.get(1)?.toInt() ?: 0
    Log.i(TAG, "Chat template turn: $info")
    readAll(promptTokens - reused)
    var shown = ""
    try {
      var written = 0
      while (written < maxReplyTokens) {
        currentCoroutineContext().ensureActive()
        LlamaNative.nextPiece(handle) ?: break
        written++
        val content = TemplateChat.contentOf(LlamaNative.chatMessage(handle, false))
        if (content.length > shown.length && content.startsWith(shown)) {
          emit(content.substring(shown.length))
          shown = content
        }
      }
      // Not when it was stopped or broke: half a reply often can't be read, and that would hide the stop or the real error.
      onDone(LlamaNative.chatMessage(handle, true))
    } finally {
      keepUnderMemoryLimit()
    }
  }.flowOn(dispatcher)

  /** Frees the model. The engine can't be used after this. */
  fun close() {
    executor.execute(::freeCurrent)
    executor.shutdown()
  }

  /** Gives the model's memory back. [load] brings it back. */
  suspend fun unload() = withContext(dispatcher) {
    freeCurrent()
    loadedPath = null
  }

  private fun freeCurrent() {
    if (handle != 0L) {
      LlamaNative.freeModel(handle)
      handle = 0L
      holding = null
    }
  }
}
