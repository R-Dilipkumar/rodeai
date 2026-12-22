package io.github.rdilipkumar.companion.agent

import android.app.Application
import android.app.KeyguardManager
import android.util.Log
import io.github.rdilipkumar.companion.BuildConfig
import io.github.rdilipkumar.companion.agent.tools.Connectors
import io.github.rdilipkumar.companion.agent.tools.GemmaToolFormat
import io.github.rdilipkumar.companion.agent.tools.Risk
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.agent.tools.ToolCallFormatException
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.agent.tools.ToolResults
import io.github.rdilipkumar.companion.connectors.vault.MemoryLearner
import io.github.rdilipkumar.companion.connectors.vault.MemoryParser
import io.github.rdilipkumar.companion.connectors.vault.MemoryRecall
import io.github.rdilipkumar.companion.connectors.vault.RecallResult
import io.github.rdilipkumar.companion.connectors.vault.VaultFiles
import io.github.rdilipkumar.companion.llm.CONTEXT_TOKENS
import io.github.rdilipkumar.companion.llm.LlamaEngine
import io.github.rdilipkumar.companion.llm.TurnStats
import io.github.rdilipkumar.companion.models.LoadStops
import io.github.rdilipkumar.companion.models.LocalModel
import io.github.rdilipkumar.companion.models.ModelStore
import io.github.rdilipkumar.companion.settings.AppSettings
import io.github.rdilipkumar.companion.voice.options.RealSoundsFeeling
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "Companion"

// A short reply is the point of a spoken chat; this only stops a runaway one.
private const val MAX_REPLY_TOKENS = 512
private const val ONCE_TOKENS = 300
/** Room for the model's thoughts too, when thinking is on: a thought cut short ends the reply with nothing in it. */
private const val THINKING_TOKENS = 1024
/** A step of an earlier reply is kept as one short line, so old results don't fill the model's memory. */
private const val OLD_STEP_CHARS = 120
private const val REFRESH_WAIT_MS = 2_000L
private const val MAX_STATE_FILES = 4
private const val EMPTY_REPLY_RESULT_CHARS = 800
private const val UNREADABLE_CALL = "Error: that call could not be read. Write it again. Inside a text value use no quotes and no [ ], like extras=length={seconds}."
/** A tool result in the reply being written, cut to this when the reply outgrows the model's memory. */
private const val SHORT_RESULT_CHARS = 300
/** The newest tool results in a reply stay whole even then: the model is working with them. */
private const val WHOLE_RESULTS_KEPT = 2
private const val TEMPLATE_FIT_TRIES = 6
/** With a model's own template the chat isn't trimmed to fit, so only the newest turns go in. */
private const val TEMPLATE_TURNS_KEPT = 12

data class ChatLine(
  val id: Long,
  val fromUser: Boolean,
  val text: String,
  val note: String? = null,
  val toolUses: List<GemmaPrompt.ToolUse> = emptyList(),
  /** What the model thought before its final answer, when thinking is on. */
  val thought: String = "",
  val startedMs: Long = 0,
  /** When the reply ended; 0 while it's still being written. */
  val endedMs: Long = 0,
  /** Said while the phone was locked: all that a locked phone's chat may go on from. */
  val whileLocked: Boolean = false,
)

sealed interface BrainState {
  data object NoModel : BrainState
  data class Loading(val name: String) : BrainState
  data class Ready(val name: String) : BrainState
  /** Freed to give its memory back; [Conversation.wake] loads it again. */
  data class Resting(val name: String) : BrainState
  data class Failed(val message: String) : BrainState
}

/** The model and the chat. Lives as long as the app does, so typing and talking share one conversation. */
class Conversation(
  app: Application,
  private val settings: AppSettings,
  private val connectors: Connectors,
  private val approvals: Approvals,
  private val scope: CoroutineScope,
  private val actionLog: ActionLog,
  private val memoryRecall: MemoryRecall? = null,
  private val memoryLearner: MemoryLearner? = null,
  private val vaultForFallback: () -> VaultFiles? = { null },
  /** Whether the user has the memory switched on. */
  private val remembers: () -> Boolean = { true },
) {
  val store = ModelStore(app)
  private val engine = LlamaEngine(app.applicationInfo.nativeLibraryDir)
  private val cacheDir = app.cacheDir
  private val keyguard = app.getSystemService(KeyguardManager::class.java)
  private val toolRunner = ToolRunner(settings, approvals, actionLog, phoneLocked = { keyguard.isKeyguardLocked })
  /** This chat, in the log: one per app start. */
  val chatId: String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
  @Volatile private var replyJob: Job? = null
  private val nextLineId = AtomicLong()
  private val oneReplyAtATime = Mutex()

  private val _lines = MutableStateFlow<List<ChatLine>>(emptyList())
  val lines: StateFlow<List<ChatLine>> = _lines.asStateFlow()

  private val _brain = MutableStateFlow<BrainState>(BrainState.NoModel)
  val brain: StateFlow<BrainState> = _brain.asStateFlow()

  private val _writing = MutableStateFlow(false)
  val writing: StateFlow<Boolean> = _writing.asStateFlow()

  private val _readingInstructions = MutableStateFlow<Float?>(null)
  /** How much of its instructions and tools the model has read, from 0 to 1, while it reads them; otherwise null. */
  val readingInstructions: StateFlow<Float?> = _readingInstructions.asStateFlow()

  private val _localModels = MutableStateFlow<List<LocalModel>>(emptyList())
  val localModels: StateFlow<List<LocalModel>> = _localModels.asStateFlow()

  private val _selectedPath = MutableStateFlow(store.selectedPath)
  val selectedPath: StateFlow<String?> = _selectedPath.asStateFlow()

  private var loadJob: Job? = null
  private var typedReplyJob: Job? = null
  private var preparedPrefix: String? = null
  private var promptAdditions = ""
  private var memoryNotes = ""
  /** The chat before this line was dropped to fit the model's memory. It stays dropped: cutting anew each time would re-read the rest each time. */
  private var firstKeptLine = 0
  /**
   * What the model had read of the chat before the phone was locked: a locked phone's replies go without it, and reading
   * it all again after unlocking takes a minute or two.
   */
  private val chatSetAside = File(cacheDir, "chat-before-lock.state")
  /** The model [chatSetAside] belongs to, or null when nothing is set aside. */
  private var setAsideFor: String? = null
  /** The loaded model isn't Gemma 4, so it's spoken to through its own chat template ([TemplateChat]). */
  @Volatile private var templateMode = false
  private var refreshJob: Job? = null
  private var crashedThisRun = false

  init {
    chatSetAside.delete()
    _localModels.value = store.listModels()
    val interrupted = store.takeInterruptedLoad()
    if (interrupted != null && interrupted.stop.blocksAutoLoad) {
      Log.e(TAG, "Loading ${interrupted.path} didn't finish last time (${interrupted.stop}), so it won't load by itself")
      crashedThisRun = true
      _selectedPath.value = null
      _brain.value = BrainState.Failed(
        LoadStops.message(interrupted.stop, File(interrupted.path).name) ?: "${File(interrupted.path).name} didn't load last time.",
      )
    } else {
      refreshModels()
      if (loadJob == null) loadSelected()
    }
  }

  private fun systemPrompt(tools: List<Tool>): String = AgentPrompts.system(
    withTools = tools.isNotEmpty(),
    extraHint = if (settings.realSoundsActive) RealSoundsFeeling.PROMPT_HINT else "",
    additions = promptAdditions,
    customToolInstructions = settings.customInstructions.value,
  )

  private class PromptParts(
    val system: String,
    val tools: List<ToolSpec>,
    val tailTools: List<ToolSpec>,
    val tailText: String,
    val think: Boolean,
  ) {
    val prefix: String get() = GemmaPrompt.prefix(system, tools, tailTools, tailText, think)
    val stableStart: String get() = GemmaPrompt.stableStart(system, tools, think)

    fun build(turns: List<GemmaPrompt.Turn>, unfinished: List<GemmaPrompt.ToolUse>): String =
      GemmaPrompt.build(system, turns, tools, unfinished, tailTools, tailText, think)
  }

  private fun promptParts(tools: List<Tool>, notes: String = memoryNotes): PromptParts {
    val often = connectors.oftenChangedToolNames()
    val (tail, stable) = tools.map { it.spec }.partition { it.name in often }
    val tailText = listOf(voiceHints(tools), notes).filter { it.isNotBlank() }.joinToString("\n\n")
    return PromptParts(systemPrompt(tools), stable, tail, tailText, thinking())
  }

  private fun voiceHints(tools: List<Tool>): String =
    if (tools.isEmpty()) "" else AgentPrompts.voiceHints(settings.realSoundsActive)

  private fun thinking(): Boolean = settings.thinking.value && !templateMode

  private fun replyTokens(): Int = MAX_REPLY_TOKENS + if (thinking()) THINKING_TOKENS else 0

  private fun currentPrefix(): String = promptParts(connectors.enabledTools()).prefix

  /** Looks for model files again. With nothing chosen yet, the first one found gets used: no need to pick from a list of one. */
  fun refreshModels() {
    _localModels.value = store.listModels()
    if (store.selectedPath == null && !crashedThisRun) {
      val usable = _localModels.value.filter { store.mayLoadByItself(it.path) }
      val first = usable.firstOrNull { "abliterated" in it.name } ?: usable.firstOrNull()
      first?.let { chooseModel(it.path) }
    }
  }

  /**
   * A setting changed what the model is told: get the new instructions ready. Waits a moment first, so flipping
   * several switches in a row reads the instructions once, not once per switch.
   */
  fun refreshSystemPrompt() {
    val model = _localModels.value.firstOrNull { it.path == store.selectedPath } ?: return
    // Instructions too long to load may be what was just changed.
    if (_brain.value is BrainState.Failed) return loadSelected()
    if (_brain.value !is BrainState.Ready) return
    refreshJob?.cancel()
    refreshJob = scope.launch {
      delay(REFRESH_WAIT_MS)
      try {
        oneReplyAtATime.withLock { if (_brain.value is BrainState.Ready) prepareInstructions(model) }
      } catch (e: CancellationException) {
        throw e  // a kind of IllegalStateException, and not a failure
      } catch (e: IllegalStateException) {
        // Uncaught, it would close the app. The next reply reads them again and shows what's wrong.
        Log.e(TAG, "The new instructions couldn't be read", e)
      }
    }
  }

  private suspend fun prepareInstructions(model: LocalModel) {
    promptAdditions = connectors.promptAdditions()
    memoryNotes = connectors.memoryNotes()
    if (templateMode) return
    val parts = promptParts(connectors.enabledTools())
    val prefix = parts.prefix
    if (prefix == preparedPrefix) return
    val stateFile = stateFileFor(model, prefix)
    val stableFile = stateFileFor(model, parts.stableStart)
    keepRecentStateFiles(setOf(stateFile, stableFile))
    preparedPrefix = null
    try {
      engine.preparePrefix(prefix, stateFile, parts.stableStart, stableFile) { _readingInstructions.value = it }
    } finally {
      _readingInstructions.value = null
    }
    preparedPrefix = prefix
  }

  fun chooseModel(path: String) {
    store.unblock(path)
    store.selectedPath = path
    _selectedPath.value = path
    loadSelected()
  }

  private fun loadSelected() {
    val path = store.selectedPath
    val model = _localModels.value.firstOrNull { it.path == path }
    if (model == null) {
      if (path != null) Log.w(TAG, "The chosen model is no longer there: $path")
      val stopped = _localModels.value.firstOrNull { !store.mayLoadByItself(it.path) }
      _brain.value = if (stopped == null) BrainState.NoModel else BrainState.Failed("${stopped.name} stopped the app while loading, so it isn't loaded by itself. Choose it in Models to try again.")
      return
    }
    val previousLoad = loadJob
    val previousReply = typedReplyJob
    loadJob = scope.launch {
      // Any reply (typed or spoken), a draft or a refresh may be using the model that's about to be freed.
      previousReply?.cancelAndJoin()
      replyJob?.cancel()
      refreshJob?.cancelAndJoin()
      previousLoad?.cancelAndJoin()
      oneReplyAtATime.withLock { load(model) }
    }
  }

  /** Frees the model's memory, unless a reply is being written or it's no longer [wanted] once it's free. The chat stays. */
  suspend fun rest(wanted: () -> Boolean = { true }) {
    if (_writing.value) return
    refreshJob?.cancelAndJoin()
    oneReplyAtATime.withLock {
      val ready = _brain.value as? BrainState.Ready ?: return
      if (!wanted()) return
      _brain.value = BrainState.Resting(ready.name)
      preparedPrefix = null
      engine.unload()
    }
  }

  /** Loads the model again after [rest]; does nothing when it isn't resting. */
  fun wake() {
    val resting = _brain.value as? BrainState.Resting ?: return
    _brain.value = BrainState.Loading(resting.name)
    loadSelected()
  }

  private suspend fun load(model: LocalModel) {
    _brain.value = BrainState.Loading(model.name)
    store.beginNativeLoad(model.path)
    try {
      engine.load(model.path)
      val info = engine.modelInfo(model.path)
      val arch = Regex("\"architecture\":\"([^\"]*)\"").find(info)?.groupValues?.get(1).orEmpty()
      // Gemma 4 keeps the hand-made format, whose instructions can be saved between starts; any other model
      // talks through its own chat template.
      templateMode = !arch.startsWith("gemma4") && "gemma-4" !in model.name.lowercase()
      Log.i(TAG, "Model $info: ${if (templateMode) "its own chat template" else "the Gemma 4 format"}")
      preparedPrefix = null
      prepareInstructions(model)
      _brain.value = BrainState.Ready(model.name)
    } catch (e: CancellationException) {
      throw e  // a kind of IllegalStateException, and not a failure
    } catch (e: IllegalStateException) {
      Log.e(TAG, "Could not load ${model.path}", e)
      _brain.value = BrainState.Failed(e.message ?: "Could not load ${model.name}")
    } finally {
      store.endNativeLoad()
    }
  }

  // The saved memory is only good for the same model file, prefix and memory size.
  private fun stateFileFor(model: LocalModel, prefix: String): File {
    val key = "${model.path}|${model.sizeBytes}|$CONTEXT_TOKENS|$prefix"
    val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    return File(cacheDir, "prefix-$hash.state")
  }

  private fun keepRecentStateFiles(needed: Set<File>) {
    val others = cacheDir.listFiles { file -> file.name.startsWith("prefix-") && file !in needed }.orEmpty()
      .sortedByDescending { it.lastModified() }
    others.drop((MAX_STATE_FILES - needed.size).coerceAtLeast(0)).forEach { it.delete() }
  }

  /** A typed message: the reply shows up in [lines]. */
  /** Returns false when it can't be sent now: nothing typed, no model, or a reply still being written. */
  fun send(text: String): Boolean {
    val message = text.trim()
    if (message.isEmpty() || _writing.value || typedReplyJob?.isActive == true || _brain.value !is BrainState.Ready) return false
    typedReplyJob = scope.launch { ask(message) }
    return true
  }

  fun stopTypedReply() {
    typedReplyJob?.cancel()
  }

  fun stopReply() {
    replyJob?.cancel()
  }

  /**
   * Adds [message] to the chat and writes the reply. [onAnswer] gets only what the reply ends on, once its step is
   * done: never words written before a tool call or a promise asked again, which the voice would otherwise say.
   * Returns when the reply has ended. Cancel the caller to stop it.
   */
  suspend fun ask(
    message: String,
    source: String = "chat",
    onAnswer: (text: String, steps: List<GemmaPrompt.ToolUse>, specs: List<ToolSpec>) -> Unit = { _, _, _ -> },
  ) {
    awake()
    oneReplyAtATime.withLock { reply(message, source, onAnswer) }
  }

  private suspend fun reply(
    message: String,
    source: String,
    onAnswer: (text: String, steps: List<GemmaPrompt.ToolUse>, specs: List<ToolSpec>) -> Unit,
  ) {
    // Anyone in earshot can ask a locked phone, so what the user said before and what it remembers stay out of it.
    val locked = keyguard.isKeyguardLocked
    val recall = memoryRecall.takeIf { !locked && remembers() }
    val learner = memoryLearner.takeIf { !locked && remembers() }
    val notes = if (locked) "" else memoryNotes
    val history = earlierTurns(onlyLocked = locked)
    val replyId = nextLineId.incrementAndGet()
    _lines.update {
      it + ChatLine(nextLineId.incrementAndGet(), fromUser = true, text = message, whileLocked = locked) +
        ChatLine(replyId, fromUser = false, text = "", startedMs = System.currentTimeMillis(), whileLocked = locked)
    }
    _writing.value = true
    var firstStats: TurnStats? = null
    val toolUses = mutableListOf<GemmaPrompt.ToolUse>()
    replyJob = currentCoroutineContext()[Job]
    val requestId = actionLog.newId()
    val startMs = System.currentTimeMillis()
    var outcome = LogOutcome.FAILED
    val answer = StringBuilder()
    try {
      swapChat(locked)
      var tools = connectors.enabledTools()
      val maxSteps = settings.maxToolSteps.value
      var outsideTextSeen = OutsideTexts.inHistory(history, tools.map { it.spec })
      val maybeAnswer = learner?.answerFor(message, outsideTextSeen)
      val preRecall = recall?.recallBeforeReply(message) ?: RecallResult.EMPTY
      if (!preRecall.isEmpty) {
        recall?.markUsed(preRecall)
        if (preRecall.hasUntrustedOutsideText) outsideTextSeen = true
      }
      var userTurnText = buildString {
        if (preRecall.contextBlock.isNotEmpty()) {
          append(preRecall.contextBlock).append("\n\n")
        }
        append(message)
      }
      var turns = history + GemmaPrompt.Turn(GemmaPrompt.Role.USER, userTurnText)
      if (preRecall.directAnswer != null && maybeAnswer == null) {
        val direct = preRecall.directAnswer
        updateLine(replyId) { it.copy(text = direct) }
        answer.append(direct)
        onAnswer(direct, emptyList(), tools.map { it.spec })
        outcome = LogOutcome.DONE
        return
      }
      connectors.replyStarted()
      val contextUses = if (locked) emptyList() else connectors.requestContext()
      contextUses.forEach { use ->
        toolUses += use
        outsideTextSeen = true
        updateLine(replyId) { it.copy(toolUses = it.toolUses + use) }
      }
      suspend fun runAndKeep(call: ToolCall, thought: String = "") {
        val stepStartMs = System.currentTimeMillis()
        val ran = runTool(call, tools, ToolRunner.Origin(source, chatId, requestId, outsideTextSeen, userWords = message))
        val hint = SaveHint.after(GemmaPrompt.ToolUse(call, ran), toolUses, connectors.oftenChangedToolNames())
        val result = if (hint == null) ran else "$ran\n\n$hint"
        val use = GemmaPrompt.ToolUse(call, result, thought, System.currentTimeMillis() - stepStartMs)
        if (OutsideTexts.brings(use, tools.map { it.spec })) outsideTextSeen = true
        toolUses += use
        updateLine(replyId) { it.copy(toolUses = it.toolUses + use) }
      }
      var callOpening = ""
      var promiseRetried = false
      var unreadableRetried = false
      var memoryFallbackTried = false
      for (step in 0..maxSteps) {
        // A step may have saved a tool (save_tool), so the next one can use it.
        if (step > 0) tools = connectors.enabledTools()
        val toolNames = tools.map { it.spec.name }
        answer.clear()
        if (templateMode) {
          val call = templateStep(turns, tools, toolUses, replyId, notes)
          if (call == null) {
            answer.append(_lines.value.firstOrNull { it.id == replyId }?.text.orEmpty())
            break
          }
          if (step == maxSteps) {
            updateLine(replyId) { it.copy(note = "Stopped after $maxSteps steps on the phone") }
            answer.append("Stopped after $maxSteps steps on the phone.")
            break
          }
          runAndKeep(call)
          continue
        }
        val textBefore = _lines.value.firstOrNull { it.id == replyId }?.text.orEmpty()
        val reader = ReplyReader(toolNames)
        reader.add(callOpening)
        val prompt = fitToMemory(turns, tools, toolUses, notes) + callOpening
        val show: (String) -> Unit = { fresh ->
          if (fresh.isNotEmpty()) {
            updateLine(replyId) { it.copy(text = it.text + fresh) }
            answer.append(fresh)
          }
        }
        engine.generate(prompt, replyTokens(), settings.temperature.value) { if (firstStats == null) firstStats = it }
          .transformWhile { piece ->
            emit(reader.add(piece))
            !reader.callFinished
          }
          .collect { show(it) }
        callOpening = ""
        if (!reader.callStarted) {
          val plainCall = reader.plainCallName()
          if (plainCall != null && step < maxSteps) {
            Log.i(TAG, "The model wrote $plainCall as plain text: asking again with the call opened for it")
            callOpening = "${GemmaToolFormat.CALL_START}call:$plainCall{"
            continue
          }
          val said = MoodTags.strip(reader.visibleText())
          if (!memoryFallbackTried && step < maxSteps && MemoryParser.looksUncertain(said) && recall != null) {
            val fallback = recall.recallOnMiss(vaultForFallback(), message)
            val novelHits = fallback.hits.filter { hit -> preRecall.hits.none { it.id == hit.id } }
            if (novelHits.isNotEmpty() && fallback.contextBlock.isNotEmpty()) {
              memoryFallbackTried = true
              Log.i(TAG, "Reply sounded uncertain; found ${novelHits.size} local memory hit(s), retrying once")
              if (fallback.hasUntrustedOutsideText) outsideTextSeen = true
              recall.markUsed(fallback)
              userTurnText = "${fallback.contextBlock}\n\n$userTurnText"
              turns = history + GemmaPrompt.Turn(GemmaPrompt.Role.USER, userTurnText)
              updateLine(replyId) { it.copy(text = textBefore) }
              continue
            }
          }
          when (val check = AnswerCheck.of(said, toolUses, tools.map { it.spec }, mayAskAgain = !promiseRetried && step < maxSteps, asked = message)) {
            AnswerCheck.Keep -> Unit
            AnswerCheck.SayUnknown -> {
              updateLine(replyId) { it.copy(text = textBefore + AnswerCheck.UNKNOWN) }
              answer.clear().append(AnswerCheck.UNKNOWN)
              break
            }
            is AnswerCheck.SayRefused -> {
              Log.i(TAG, "The reply after the user said no to ${check.toolName} didn't say so: showing what happened instead")
              updateLine(replyId) { it.copy(text = textBefore + check.text) }
              answer.clear().append(check.text)
              break
            }
            AnswerCheck.AskAgain -> {
              Log.i(TAG, "The model said it would act, or that it can't, but made no tool call: asking again with a call opened")
              promiseRetried = true
              updateLine(replyId) { it.copy(text = textBefore) }
              callOpening = "${GemmaToolFormat.CALL_START}call:"
              continue
            }
          }
          show(reader.flush())
          reader.thoughts().takeIf { it.isNotEmpty() }?.let { thought -> updateLine(replyId) { it.copy(thought = thought) } }
          if (MoodTags.strip(reader.visibleText()).isBlank()) {
            toolUses.lastOrNull()?.let { last ->
              val found = ToolResults.forHistory(last.result).take(EMPTY_REPLY_RESULT_CHARS)
              if (MoodTags.strip(textBefore).isBlank()) {
                Log.w(TAG, "The model wrote nothing after ${last.call.name}: showing what the tool found")
                show(found)
              } else {
                answer.append(found)
              }
            }
          }
          break
        }
        val callText = reader.callText() ?: throw ToolCallFormatException("The tool call was cut off because the reply got too long")
        if (step == maxSteps) {
          Log.w(TAG, "Stopped after $maxSteps tool steps")
          updateLine(replyId) { it.copy(note = "Stopped after $maxSteps steps on the phone") }
          answer.clear().append("Stopped after $maxSteps steps on the phone.")
          break
        }
        val call = try {
          GemmaToolFormat.parseCall(callText)
        } catch (e: ToolCallFormatException) {
          if (unreadableRetried) throw e
          unreadableRetried = true
          val name = Regex("""call:(\w+)""").find(callText)?.groupValues?.get(1) ?: "unknown"
          Log.w(TAG, "The model's $name call could not be read: handing the error back once", e)
          val use = GemmaPrompt.ToolUse(ToolCall(name, emptyMap()), UNREADABLE_CALL, reader.thoughts())
          toolUses += use
          updateLine(replyId) { it.copy(toolUses = it.toolUses + use) }
          continue
        }
        runAndKeep(call, reader.thoughts())
      }
      answer.toString().trim().takeIf { it.isNotEmpty() }?.let { onAnswer(it, toolUses, tools.map { tool -> tool.spec }) }
      val reply = MoodTags.strip(_lines.value.firstOrNull { it.id == replyId }?.text.orEmpty()).trim()
      val actions = toolUses
        .filter { use -> AnswerCheck.changes(use, tools.map { it.spec }) }
        .map { ToolResults.forHistory(it.result) }
      val problems = connectors.replyFinished(message, reply, actions)
      if (problems.isNotEmpty()) updateLine(replyId) { it.copy(note = "Error: ${problems.joinToString("; ")}") }
      learner?.learnAfterTurn(message, reply, toolUses, outsideTextSeen)
      maybeAnswer?.let { learner?.keepAnswer(it, toolUses.drop(contextUses.size), outsideTextSeen) }?.let { saved ->
        updateLine(replyId) { it.copy(note = "Saved to memory: ${saved.displayText()}. Say \"forget ${saved.subject}\" to remove it.") }
      }
      outcome = LogOutcome.DONE
    } catch (e: CancellationException) {
      throw e  // a kind of IllegalStateException, and not a failure
    } catch (e: ToolCallFormatException) {
      Log.e(TAG, "The model's tool call could not be read", e)
      updateLine(replyId) { it.copy(note = "Error: ${e.message}") }
    } catch (e: Exception) {
      Log.e(TAG, "The reply failed", e)
      updateLine(replyId) { it.copy(note = "Error: ${e.message ?: e.javaClass.simpleName}") }
    } finally {
      updateLine(replyId) { it.copy(endedMs = System.currentTimeMillis()) }
      firstStats?.let { s -> updateLine(replyId) { it.copy(note = it.note ?: describe(s)) } }
      Log.i(TAG, "Reply done after ${toolUses.size} tool steps")
      logRequest(message, source, requestId, startMs, replyId, if (currentCoroutineContext()[Job]?.isCancelled == true) LogOutcome.STOPPED else outcome)
      replyJob = null
      _writing.value = false
    }
  }

  private suspend fun swapChat(locked: Boolean) {
    val model = store.selectedPath
    if (locked && setAsideFor == null) {
      engine.setAside(chatSetAside)
      setAsideFor = model
    } else if (!locked && setAsideFor != null) {
      // Another model can't use it, though it may have the same shape.
      if (setAsideFor == model) engine.bringBack(chatSetAside) else chatSetAside.delete()
      setAsideFor = null
    }
  }

  /** The chat so far, as the model should read it again. */
  private fun earlierTurns(onlyLocked: Boolean): List<GemmaPrompt.Turn> {
    val shown = _lines.value.withIndex().filter { (index, line) ->
      index >= firstKeptLine && (line.text.isNotBlank() || line.toolUses.isNotEmpty()) && (line.whileLocked || !onlyLocked)
    }
    val newestReply = shown.lastOrNull { !it.value.fromUser }?.value?.id
    return shown.map { (index, line) ->
      // Only the newest reply keeps its steps whole ("call the second one" needs them); older ones keep one line each.
      val uses = line.toolUses.map { use ->
        val result = SaveHint.without(ToolResults.forHistory(use.result))
        use.copy(result = if (line.id == newestReply) result else ToolResults.oneLine(result, OLD_STEP_CHARS))
      }
      GemmaPrompt.Turn(if (line.fromUser) GemmaPrompt.Role.USER else GemmaPrompt.Role.MODEL, line.text, uses, index)
    }
  }

  private fun logRequest(message: String, source: String, requestId: Long, startMs: Long, replyId: Long, outcome: LogOutcome) {
    val line = _lines.value.firstOrNull { it.id == replyId }
    val reply = line?.text?.let { MoodTags.strip(it).trim() }?.takeIf { it.isNotBlank() }
    val problem = line?.note?.takeIf { it.startsWith("Error") || it.startsWith("Stopped") }
    actionLog.add(
      LogEntry(
        startMs, LogKind.REQUEST, source, "request", message,
        listOfNotNull(reply, problem).joinToString("\n").take(ActionLog.MAX_RESULT_CHARS),
        changes = false, id = requestId, chatId = chatId, durationMs = System.currentTimeMillis() - startMs, outcome = outcome,
      ),
    )
  }

  /**
   * One step of a reply through the model's own chat template. Shows its text as it comes and returns its first tool
   * call, or null when it answered in words.
   */
  private suspend fun templateStep(
    turns: List<GemmaPrompt.Turn>,
    tools: List<Tool>,
    toolUses: List<GemmaPrompt.ToolUse>,
    replyId: Long,
    notes: String,
  ): ToolCall? {
    val system = listOf(systemPrompt(tools), voiceHints(tools), notes).filter { it.isNotBlank() }.joinToString("\n\n")
    var recent = startingWithUser(turns.takeLast(TEMPLATE_TURNS_KEPT))
    var uses = toolUses
    var result = ""
    for (attempt in 1..TEMPLATE_FIT_TRIES) {
      try {
        engine.chatTurn(
          TemplateChat.messagesJson(system, recent, uses),
          TemplateChat.toolsJson(tools.map { it.spec }),
          MAX_REPLY_TOKENS,
          settings.temperature.value,
        ) { result = it }.collect { piece -> updateLine(replyId) { it.copy(text = it.text + piece) } }
        break
      } catch (e: IllegalStateException) {
        // The template's prompt is built natively, so it's only known to be too long when it's refused.
        if (e is CancellationException || "Prompt has" !in e.message.orEmpty() || attempt == TEMPLATE_FIT_TRIES) throw e
        Log.i(TAG, "The chat outgrew the model's memory: trying again with less of it")
        if (recent.size > 1) recent = startingWithUser(recent.drop(2.coerceAtMost(recent.size - 1))) else uses = shortened(uses, keepWhole = 0)
        uses = shortened(uses, keepWhole = WHOLE_RESULTS_KEPT)
      }
    }
    val reply = TemplateChat.parseReply(result)
    if (reply.calls.isEmpty()) {
      updateLine(replyId) { it.copy(text = reply.content) }
      return null
    }
    return reply.calls.first()
  }

  fun instructionsForDisplay(): String = currentPrefix()

  /** Loads the model when it's resting, and waits for it; false when there is none to wait for. */
  suspend fun awake(): Boolean {
    wake()
    return brain.first { it !is BrainState.Loading && it !is BrainState.Resting } is BrainState.Ready
  }

  /** The model's answer to one [prompt] of the app's own, outside the chat. Steady, so the same recording gives the same script. */
  suspend fun answerOnce(prompt: String): String = oneReplyAtATime.withLock {
    val answer = StringBuilder()
    try {
      engine.generate(prompt, ONCE_TOKENS, temperature = 0f) {}.collect { answer.append(it) }
    } finally {
      // Its memory now holds this prompt, not the chat's instructions.
      preparedPrefix = null
      refreshSystemPrompt()
    }
    answer.toString().substringBefore("<turn|>")
  }

  /** The calls that worked in this chat, newest last: save_tool only saves steps that ran. */
  fun triedCalls(): List<ToolCall> = _lines.value.flatMap { it.toolUses }.filterNot { ToolRunner.failed(it.result) }.map { it.call }

  /** Runs one tool as the user asked from the Tools section, with the same checks a reply uses. */
  suspend fun runToolNow(call: ToolCall, tool: Tool): String = runTool(call, listOf(tool), ToolRunner.Origin("Try it", chatId))

  /** Debug builds only, from adb. */
  suspend fun trimModelMemoryForTest() = engine.trimForTest()

  /** Debug builds only, from adb: runs one tool with the same checks a reply uses. */
  suspend fun runToolForTest(call: ToolCall): String = runTool(call, connectors.enabledTools(), ToolRunner.Origin("test", chatId))

  suspend fun runStep(call: ToolCall): String {
    val place = currentCoroutineContext()[LogPlace]
    val tools = connectors.stepTools()
    val result = runTool(
      call,
      tools,
      ToolRunner.Origin(
        place?.source ?: "workflow",
        place?.chatId ?: chatId,
        place?.requestId,
        outsideTextSeen = place?.outsideTextSeen == true,
        parentId = place?.callId,
      ),
    )
    OutsideTexts.noteStep(place, GemmaPrompt.ToolUse(call, result), tools.map { it.spec })
    return result
  }

  private suspend fun runTool(call: ToolCall, tools: List<Tool>, origin: ToolRunner.Origin): String =
    toolRunner.run(call, tools, origin)

  private fun updateLine(id: Long, change: (ChatLine) -> ChatLine) {
    _lines.update { lines -> lines.map { if (it.id == id) change(it) else it } }
  }

  /** A chat template may refuse a chat that starts with the model's turn. */
  private fun startingWithUser(turns: List<GemmaPrompt.Turn>): List<GemmaPrompt.Turn> =
    turns.dropWhile { it.role != GemmaPrompt.Role.USER }.ifEmpty { turns.takeLast(1) }

  /** All but the newest [keepWhole] tool results cut short, the screen left out. */
  private fun shortened(uses: List<GemmaPrompt.ToolUse>, keepWhole: Int): List<GemmaPrompt.ToolUse> =
    uses.mapIndexed { index, use ->
      if (index >= uses.size - keepWhole) use else use.copy(result = ToolResults.forHistory(use.result).take(SHORT_RESULT_CHARS))
    }

  // When the chat outgrows the model's memory, drop it down to half the room the instructions leave in one go: dropping
  // turns makes the model re-read the rest, so doing that only rarely keeps most replies fast.
  private suspend fun fitToMemory(
    turns: List<GemmaPrompt.Turn>,
    tools: List<Tool>,
    unfinishedToolUses: List<GemmaPrompt.ToolUse>,
    notes: String,
  ): String {
    var kept = turns
    val parts = promptParts(tools, notes)
    var prompt = parts.build(kept, unfinishedToolUses)
    if (engine.countTokens(prompt) + replyTokens() < CONTEXT_TOKENS) return prompt
    val instructionTokens = engine.countTokens(parts.prefix)
    val halfFull = instructionTokens + (CONTEXT_TOKENS - replyTokens() - instructionTokens) / 2
    while (kept.size > 1 && engine.countTokens(prompt) > halfFull) {
      kept = kept.drop(2.coerceAtMost(kept.size - 1))
      prompt = parts.build(kept, unfinishedToolUses)
    }
    // The request being answered has no position yet: it and its reply are the last two lines.
    if (kept.size < turns.size) firstKeptLine = kept.first().position.takeIf { it >= 0 } ?: (_lines.value.size - 2)
    // A long task's own tool results can fill the memory by themselves: cut the older ones, then all of them.
    for (keepWhole in listOf(WHOLE_RESULTS_KEPT, 0)) {
      if (engine.countTokens(prompt) + replyTokens() < CONTEXT_TOKENS) break
      prompt = parts.build(kept, shortened(unfinishedToolUses, keepWhole))
    }
    Log.i(TAG, "Chat outgrew the model's memory: kept the last ${kept.size} of ${turns.size} turns")
    return prompt
  }

  private fun describe(s: TurnStats): String {
    return s.firstWordMs?.let { "Started replying in %.1f s".format(it / 1000.0) } ?: "Stopped before the first word"
  }
}
