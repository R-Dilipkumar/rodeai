package io.github.rdilipkumar.companion.ui

import kotlinx.coroutines.delay
import io.github.rdilipkumar.companion.voice.WakeCalibration
import io.github.rdilipkumar.companion.voice.WakeTokens
import io.github.rdilipkumar.companion.voice.SpeechSlot
import io.github.rdilipkumar.companion.agent.LogKind
import io.github.rdilipkumar.companion.connectors.vault.MemoryNote
import io.github.rdilipkumar.companion.connectors.vault.VaultConnector
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.LogEntry
import io.github.rdilipkumar.companion.agent.ActionLog
import io.github.rdilipkumar.companion.agent.LogPlace
import io.github.rdilipkumar.companion.connectors.custom.CustomParam
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.rdilipkumar.companion.CompanionApp
import io.github.rdilipkumar.companion.agent.AgentPrompts
import io.github.rdilipkumar.companion.agent.BrainState
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.connectors.custom.CustomAction
import io.github.rdilipkumar.companion.connectors.custom.CustomTool
import io.github.rdilipkumar.companion.connectors.custom.CustomTools
import io.github.rdilipkumar.companion.connectors.shell.ShellRisk
import io.github.rdilipkumar.companion.record.Draft
import io.github.rdilipkumar.companion.service.ModelReadyService
import io.github.rdilipkumar.companion.settings.ToolConfig
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import io.github.rdilipkumar.companion.connectors.phone.ShizukuState
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import io.github.rdilipkumar.companion.models.CatalogModel
import io.github.rdilipkumar.companion.models.DownloadProgress
import io.github.rdilipkumar.companion.models.ModelDownloader
import io.github.rdilipkumar.companion.models.SpeechCatalog
import io.github.rdilipkumar.companion.models.SpeechInstaller
import io.github.rdilipkumar.companion.models.SpeechPart
import io.github.rdilipkumar.companion.models.FolderImporter
import io.github.rdilipkumar.companion.voice.options.CustomSpeechModel
import io.github.rdilipkumar.companion.voice.options.CustomSpeechModels
import io.github.rdilipkumar.companion.voice.options.ListenOptions
import io.github.rdilipkumar.companion.voice.options.VoiceOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "Companion"


sealed interface DownloadState {
  data object Idle : DownloadState
  data class Running(val doneBytes: Long, val totalBytes: Long) : DownloadState
  data object Checking : DownloadState
  data class Failed(val message: String) : DownloadState
}

/** What the screens need. The chat and the model live in [io.github.rdilipkumar.companion.agent.Conversation]. */


private const val WAKE_CLIPS = 3
private const val WAKE_CLIP_MS = 3500
private const val BEEP_MS = 150
private const val BEEP_VOLUME = 80
private const val WAKE_PAUSE_MS = 1200L

class CompanionViewModel(app: Application) : AndroidViewModel(app) {
  private val companionApp = app as CompanionApp
  private val conversation = (app as CompanionApp).conversation
  private val store = conversation.store
  val voice = (app as CompanionApp).voice
  val settings = (app as CompanionApp).settings
  val connectors = (app as CompanionApp).connectors
  val approvals = (app as CompanionApp).approvals
  val screenControl = ScreenService.current
  val recording = (app as CompanionApp).recording
  val countdowns = (app as CompanionApp).countdowns
  private val customToolStore = (app as CompanionApp).customTools
  private val shellRunner = (app as CompanionApp).shellRunner
  val customTools = customToolStore.tools
  val customToolsError = customToolStore.loadError
  val toolConfigs = settings.toolConfigs
  val memoryFolderPath: String = (app as CompanionApp).memoryFolder.path

  val lines = conversation.lines
  val brain = conversation.brain
  val writing = conversation.writing
  val readingInstructions = conversation.readingInstructions
  val localModels = conversation.localModels
  val selectedPath = conversation.selectedPath

  private val _shizuku = MutableStateFlow(ShizukuShell.state(app))
  val shizuku: StateFlow<ShizukuState> = _shizuku.asStateFlow()

  private val _shizukuRefused = MutableStateFlow(false)
  val shizukuRefused: StateFlow<Boolean> = _shizukuRefused.asStateFlow()

  private val _hasFileAccess = MutableStateFlow(false)
  val hasFileAccess: StateFlow<Boolean> = _hasFileAccess.asStateFlow()



  private val _downloads = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
  val downloads: StateFlow<Map<String, DownloadState>> = _downloads.asStateFlow()

  private val _speechInstalled = MutableStateFlow<Set<String>>(emptySet())
  val speechInstalled: StateFlow<Set<String>> = _speechInstalled.asStateFlow()

  val pasteDirPath: String = store.pasteDir.path

  private val downloadJobs = mutableMapOf<String, Job>()

  /** For screenshots over adb, which never tap the screen. */
  val requestedTab = MutableStateFlow<Int?>(null)

  private val _chatRequests = MutableStateFlow(0)
  /** Counts up each time something asks to show the chat, like New tool. */
  val chatRequests: StateFlow<Int> = _chatRequests.asStateFlow()

  fun openChat() = _chatRequests.update { it + 1 }

  init {
    refreshModels()
  }

  fun refreshModels() {
    _hasFileAccess.value = store.hasAllFilesAccess()
    conversation.refreshModels()
    _speechInstalled.value = SpeechCatalog.all.filter { it.isInstalled(voice.models.root) }.map { it.id }.toSet()
  }

  fun chooseModel(path: String) = conversation.chooseModel(path)

  fun send(text: String) = conversation.send(text)

  fun stop() = conversation.stopReply()

  fun chooseVoice(id: String) {
    settings.setVoice(id)
    conversation.refreshSystemPrompt()
    voice.restartIfOn()
  }

  fun chooseListen(id: String) {
    settings.setListen(id)
    voice.restartIfOn()
  }

  fun setPacing(on: Boolean) {
    settings.setPacing(on)
    voice.restartIfOn()
  }

  fun answerApproval(id: Long, allowed: Boolean, always: Boolean = false) = approvals.answer(id, allowed, always)

  val thinking = settings.thinking

  fun setThinking(on: Boolean) {
    settings.setThinking(on)
    conversation.refreshSystemPrompt()
  }

  fun instructions(): String = conversation.instructionsForDisplay()

  fun saveInstructions(text: String) {
    val trimmed = text.trim()
    settings.setCustomInstructions(trimmed.takeIf { it.isNotEmpty() && it != AgentPrompts.TOOL_INSTRUCTIONS })
    conversation.refreshSystemPrompt()
  }

  fun resetInstructions() = saveInstructions(AgentPrompts.TOOL_INSTRUCTIONS)

  fun resetSettings() {
    settings.resetToDefaults()
    ModelReadyService.stop(getApplication())
    conversation.refreshSystemPrompt()
    voice.restartIfOn()
  }

  fun refreshShizuku() {
    _shizuku.value = ShizukuShell.state(getApplication())
  }

  fun setKeepModelReady(on: Boolean) {
    settings.setKeepModelReady(on)
    if (on) ModelReadyService.start(getApplication()) else ModelReadyService.stop(getApplication())
  }

  private val termux = (app as CompanionApp).termux
  private val _termuxReady = MutableStateFlow(false)
  /** Termux is installed and lets this app run commands in it. */
  val termuxReady: StateFlow<Boolean> = _termuxReady.asStateFlow()

  fun termuxInstalled(): Boolean = termux.isInstalled()

  private val _canCall = MutableStateFlow(false)
  val canCall: StateFlow<Boolean> = _canCall.asStateFlow()

  private val _hasContacts = MutableStateFlow(false)
  val hasContacts: StateFlow<Boolean> = _hasContacts.asStateFlow()

  fun refreshPermissions() {
    _hasContacts.value = getApplication<Application>().checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
      android.content.pm.PackageManager.PERMISSION_GRANTED
    _canCall.value = getApplication<Application>().checkSelfPermission(android.Manifest.permission.CALL_PHONE) ==
      android.content.pm.PackageManager.PERMISSION_GRANTED
    _termuxReady.value = termux.isInstalled() && termux.isAllowed()
    _hasFileAccess.value = store.hasAllFilesAccess()
    refreshShizuku()
  }

  fun setToolOn(name: String, on: Boolean) = changeTool(name) { it.copy(on = on) }

  fun setToolAskFirst(name: String, ask: Boolean) = changeTool(name) { it.copy(askFirst = ask) }

  fun setToolDescription(name: String, description: String?) = changeTool(name) { it.copy(description = description) }

  private fun changeTool(name: String, change: (ToolConfig) -> ToolConfig) {
    settings.setToolConfig(name, change(settings.toolConfig(name)))
    conversation.refreshSystemPrompt()
  }

  /** Every way [tool] can't be saved yet, in plain words. [editing] is its name before this edit, if it was saved before. */
  fun customToolProblems(tool: CustomTool, editing: String?): List<String> {
    val names = connectors.allToolNames()
    val unknown = tool.steps.map { it.tool }.filter { it !in names || it == tool.name }.distinct()
    if (unknown.isNotEmpty()) return listOf("No tool is called ${unknown.joinToString()}, or the tool uses itself.")
    val problems = CustomTools.problems(tool, names - setOfNotNull(editing))
    if (problems.isNotEmpty() || tool.action != CustomAction.SHELL) return problems
    val verdict = shellRunner.verdict(CustomTools.shellCommand(tool, tool.params.associate { it.name to "x" }))
    return if (verdict.risk == ShellRisk.BLOCKED) listOf("This command never runs from the app: ${verdict.reason}.") else emptyList()
  }

  /** Saves a recorded tool; returns why it couldn't, or null. It was checked on the review screen, so it doesn't ask first. */
  fun saveRecorded(tool: CustomTool): String? {
    saveCustomTool(tool, editing = null)?.let { return it }
    recording.finish(saved = true)
    return null
  }

  /** A call is simply made, with its countdown; any other script is run, checked against the recording, and corrected. */
  fun tryRecorded() = recording.tryOut { draft ->
    val tool = requireNotNull(draft.tool)
    // Only for this try: thrown away, a later tool with this name must still ask the first time.
    val before = settings.toolConfig(tool.name)
    settings.setToolConfig(tool.name, before.copy(askFirst = false))
    // "Error: call_name stopped at step 1 (call): " and "Step 1 call: " are for the model.
    try {
      tryTool(toolFor(tool), draft.example).let { said -> if (said.startsWith("Error: ")) said.substringAfter("): ") else said.substringAfter(" call: ") }
    } finally {
      settings.setToolConfig(tool.name, before)
    }
  }

  /** Saves [tool]; returns why it couldn't be saved, or null. */
  fun saveCustomTool(tool: CustomTool, editing: String?): String? {
    customToolProblems(tool, editing).firstOrNull()?.let { return it }
    try {
      customToolStore.save(tool, editing)
    } catch (e: IOException) {
      Log.e(TAG, "Couldn't save the tool ${tool.name}", e)
      return e.message ?: "The tool couldn't be saved."
    }
    if (editing == null) {
      val changes = when (tool.action) {
        CustomAction.SHELL -> shellRunner.verdict(CustomTools.shellCommand(tool, tool.params.associate { it.name to "x" })).risk != ShellRisk.READ
        CustomAction.LINK -> false
        CustomAction.INTENT, CustomAction.TERMUX -> true
        // Each step asks on its own when its tool needs it.
        CustomAction.STEPS, CustomAction.SCRIPT -> false
      }
      // Made by hand, so it's checked: on, and asking only when it can change something.
      settings.setToolConfig(tool.name, settings.toolConfig(tool.name).copy(on = true, askFirst = changes))
    }
    if (editing != null && editing != tool.name) {
      settings.setToolConfig(tool.name, settings.toolConfig(editing))
      settings.setToolConfig(editing, ToolConfig())
    }
    conversation.refreshSystemPrompt()
    return null
  }

  fun deleteCustomTool(name: String): String? {
    try {
      customToolStore.delete(name)
    } catch (e: IOException) {
      Log.e(TAG, "Couldn't delete the tool $name", e)
      return e.message ?: "The tool couldn't be deleted."
    }
    settings.setToolConfig(name, ToolConfig())
    conversation.refreshSystemPrompt()
    return null
  }

  /** Asks the chat to make a tool that does [what] and shows the chat; returns why it couldn't, or null. */
  fun askChatToMake(what: String): String? {
    val wanted = what.trim().removeSuffix(".")
    if (wanted.isEmpty()) return "Say what the tool should do."
    if (!conversation.send("Make me a tool that $wanted. Find out how, try it, and save it.")) {
      return "The chat is still busy with a reply. Try again when it's done."
    }
    openChat()
    return null
  }

  /** Runs [tool] now with [values], with the same checks as when the model uses it. Returns what it said. */
  suspend fun tryTool(tool: Tool, values: Map<String, String>): String =
    // Not the screen's own scope: a tool that switches dark mode restarts the screen, which would stop it halfway.
    viewModelScope.async { conversation.runToolNow(ToolCall(tool.spec.name, values.filterValues { it.isNotBlank() }), tool) }.await()

  fun appLabel(app: String): String {
    if (!Regex("[a-z][\\w]*(\\.[a-z][\\w]*)+").matches(app)) return app
    val packageManager = getApplication<Application>().packageManager
    return try {
      packageManager.getApplicationLabel(packageManager.getApplicationInfo(app, 0)).toString()
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
      app
    }
  }

  fun toolFor(custom: CustomTool): Tool = Tool(CustomTools.spec(custom)) { companionApp.actionRunner.run(custom, it) }

  fun allowShizuku() {
    _shizukuRefused.value = false
    ShizukuShell.requestAllow { granted ->
      refreshShizuku()
      _shizukuRefused.value = !granted
    }
  }

  fun setPanelOn(on: Boolean) = settings.setPanelOn(on)

  fun setConnectorOn(id: String, on: Boolean) {
    settings.setConnectorOn(id, on)
    conversation.refreshSystemPrompt()
  }

  fun setRealSounds(on: Boolean) {
    settings.setRealSounds(on)
    conversation.refreshSystemPrompt()
    voice.restartIfOn()
  }

  /** For tests over adb, which never tap the screen: waits for the model, then sends. */
  fun sendWhenReady(text: String) {
    viewModelScope.launch {
      brain.first { it is BrainState.Ready }
      writing.first { !it }
      send(text)
    }
  }

  fun startDownload(model: CatalogModel) = startJob(model.id, model.sizeBytes) { onProgress ->
    ModelDownloader.download(model.url, model.sizeBytes, model.sha256, File(store.downloadDir, model.fileName), onProgress = onProgress)
  }

  fun stopDownload(model: CatalogModel) {
    downloadJobs[model.id]?.cancel()
  }

  fun startSpeechDownload(part: SpeechPart) = startJob(part.id, part.sizeBytes) { onProgress ->
    SpeechInstaller.install(part, voice.models.root, onProgress)
  }

  private val _customSpeech = MutableStateFlow(CustomSpeechModels.found)
  val customSpeech: StateFlow<List<CustomSpeechModel>> = _customSpeech.asStateFlow()

  /** What happened to the last voice model the user added, or null. */
  private val _customSpeechMessage = MutableStateFlow<String?>(null)
  val customSpeechMessage: StateFlow<String?> = _customSpeechMessage.asStateFlow()

  fun addCustomSpeech(tree: Uri, slot: SpeechSlot) {
    viewModelScope.launch {
      val resolver = getApplication<Application>().contentResolver
      val message = withContext(Dispatchers.IO) {
        val name = FolderImporter.folderName(resolver, tree).replace(Regex("[^\\w.\\- ]"), "_").trim().ifEmpty { "model" }
        val target = File(CustomSpeechModels.folder(voice.models.root), name)
        if (target.exists()) return@withContext "There's already a model called $name. Remove it first."
        _customSpeechMessage.value = "Copying $name…"
        try {
          FolderImporter.copy(resolver, tree, target) { bytes -> _customSpeechMessage.value = "Copying $name… ${bytes / 1_048_576} MB" }
        } catch (e: IOException) {
          target.deleteRecursively()
          return@withContext "Could not copy $name: ${e.message}"
        }
        CustomSpeechModels.markSlot(target, slot)
        val kind = CustomSpeechModels.detect(target)?.takeIf { it.slot == slot }
        if (kind == null) {
          target.deleteRecursively()
          return@withContext "$name isn't a model folder the app knows. ${CustomSpeechModels.SUPPORTED}"
        }
        CustomSpeechModels.refresh(voice.models.root)
        "Added $name as a ${kind.label}. Tap Use next to it to switch to it."
      }
      _customSpeech.value = CustomSpeechModels.found
      _customSpeechMessage.value = message
    }
  }

  fun chooseWakeModel(id: String?) {
    settings.setWakeModel(id)
    voice.restartIfOn()
  }

  fun chooseDetector(id: String?) {
    settings.setDetectorModel(id)
    voice.restartIfOn()
  }

  private val _brainFileMessage = MutableStateFlow<String?>(null)
  val brainFileMessage: StateFlow<String?> = _brainFileMessage.asStateFlow()

  /** Copies a .gguf the user picked into the app's models folder, checking it really is a GGUF file. */
  fun addBrainFile(uri: Uri) {
    viewModelScope.launch {
      val resolver = getApplication<Application>().contentResolver
      _brainFileMessage.value = withContext(Dispatchers.IO) {
        val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
          if (it.moveToFirst()) it.getString(0) else null
        } ?: "model.gguf"
        if (!name.lowercase().endsWith(".gguf")) return@withContext "$name isn't a .gguf file. Brains have to be GGUF."
        val target = File(store.downloadDir, name.replace(Regex("[^\\w.\\-]"), "_"))
        if (target.exists()) return@withContext "There's already a model called ${target.name}."
        val part = File(target.path + ".part")
        try {
          val input = resolver.openInputStream(uri) ?: return@withContext "The file couldn't be opened."
          input.use { source ->
            val head = ByteArray(4)
            if (source.read(head) != 4 || String(head) != "GGUF") return@withContext "$name doesn't start like a GGUF file, so it wasn't copied."
            part.outputStream().use { sink ->
              sink.write(head)
              val buffer = ByteArray(1 shl 20)
              var copied = 4L
              while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                sink.write(buffer, 0, read)
                copied += read
                _brainFileMessage.value = "Copying $name… ${copied / 1_048_576} MB"
              }
            }
          }
          if (!part.renameTo(target)) return@withContext "The copy couldn't be finished."
          "Added ${target.name}. Tap Use next to it."
        } catch (e: IOException) {
          part.delete()
          "Couldn't copy $name: ${e.message}"
        }
      }
      refreshModels()
    }
  }

  /** Where Record my voice is: which recording, testing, or the result to save. */
  private val _wakeTuning = MutableStateFlow<String?>(null)
  val wakeTuning: StateFlow<String?> = _wakeTuning.asStateFlow()
  private var wakeResult: WakeCalibration.Result? = null
  val canSaveWakeTuning get() = wakeResult?.spellings?.isNotEmpty() == true

  /** Records the user saying the wake phrase 3 times, then tunes the wake model on those recordings. */
  fun tuneWake() {
    viewModelScope.launch {
      wakeResult = null
      if (!voice.models.wakeFiles().tokens.isFile) {
        _wakeTuning.value = "Download the wake-word model first."
        return@launch
      }
      voice.stop()
      try {
        val phrase = settings.wakePhrase.value
        val clips = (1..WAKE_CLIPS).map { take ->
          _wakeTuning.value = "Get ready…"
          delay(WAKE_PAUSE_MS)
          _wakeTuning.value = "Say \"$phrase\" after the beep ($take of $WAKE_CLIPS)"
          beep()
          voice.recordClip(WAKE_CLIP_MS)
        }
        _wakeTuning.value = "Testing your recordings…"
        val result = voice.calibrateWake(clips)
        wakeResult = result
        _wakeTuning.value = if (result.spellings.isEmpty()) {
          "It didn't catch you in any recording. Try again a little louder, or pick a phrase with clearer sounds."
        } else {
          "Caught you in ${result.caught} of ${result.clips} recordings, with " +
            result.spellings.joinToString(" and ") { "\"${it.pieces.joinToString("").replace("▁", " ").trim().lowercase()}\"" } +
            ". Save to use this."
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // The speech library reports a bad model by throwing all kinds of errors.
        Log.e(TAG, "The wake phrase couldn't be tuned", e)
        _wakeTuning.value = "That didn't work: ${e.message}"
      }
    }
  }

  private suspend fun beep() {
    val tone = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, BEEP_VOLUME)
    tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, BEEP_MS)
    delay(BEEP_MS + 50L)
    tone.release()
  }

  fun saveWakeTuning() {
    val result = wakeResult ?: return
    settings.setCalibratedWakeKeywords(result.keywords(settings.wakePhrase.value.uppercase().replace(Regex("[^A-Z0-9]+"), "_").trim('_')))
    _wakeTuning.value = "Saved. It now listens for you this way."
    wakeResult = null
    voice.restartIfOn()
  }

  /** Sets the wake phrase if the chosen wake model can spell it. Returns a problem, or null when set. */
  fun setWakePhrase(phrase: String): String? {
    val clean = phrase.trim().replace(Regex("\\s+"), " ")
    if (clean.split(' ').size < 2) return "Use two words or more, like Hey Rodeai: one word wakes it by mistake too often."
    val own = CustomSpeechModels.inSlot(SpeechSlot.WAKE_WORD).firstOrNull { it.id == settings.wakeModelId.value }
    val tokens = own?.let { File(it.folder, "tokens.txt") } ?: File(voice.models.root, "${SpeechCatalog.WAKE_WORD.installedAs}/tokens.txt")
    if (!tokens.isFile) return "Download the wake-word model first."
    if (WakeTokens.split(clean, WakeTokens.read(tokens)) == null) return "\"$clean\" can't be spelt with this wake model's sounds."
    settings.setWakePhrase(clean)
    voice.restartIfOn()
    return null
  }

  fun removeCustomSpeech(model: CustomSpeechModel) {
    viewModelScope.launch {
      if (settings.voiceId.value == model.id) chooseVoice(VoiceOptions.byId(null).id)
      if (settings.listenId.value == model.id) chooseListen(ListenOptions.byId(null).id)
      if (settings.wakeModelId.value == model.id) chooseWakeModel(null)
      if (settings.detectorModelId.value == model.id) chooseDetector(null)
      withContext(Dispatchers.IO) {
        model.folder.deleteRecursively()
        CustomSpeechModels.refresh(voice.models.root)
      }
      _customSpeech.value = CustomSpeechModels.found
      _customSpeechMessage.value = "Removed ${model.name}."
    }
  }

  val actionLog = (app as CompanionApp).actionLog.entries

  fun clearLog() = companionApp.actionLog.clear()

  /** Saves the whole log as plain text to [uri]. Returns what happened. */
  fun exportLog(uri: Uri): String = try {
    val entries = companionApp.actionLog.entries.value
    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(ActionLog.asText(entries)) }
      ?.let { "Saved ${entries.size} entries." } ?: "The file couldn't be written."
  } catch (e: IOException) {
    "The file couldn't be written: ${e.message}"
  }

  /** Sets a logged setting back to what it was before that change. Returns what happened, in words. */
  suspend fun putBack(entry: LogEntry): String =
    withContext(LogPlace(conversation.chatId, entry.requestId, entry.parentId, "put back")) { putBackHere(entry) }

  private suspend fun putBackHere(entry: LogEntry): String {
    val namespace = entry.namespace ?: return "This entry isn't a setting change."
    val key = entry.key ?: return "This entry isn't a setting change."
    val before = entry.before ?: return "The old value wasn't recorded."
    val command = if (before == "null") listOf("settings", "delete", namespace, key) else listOf("settings", "put", namespace, key, before)
    val verdict = shellRunner.verdict(command)
    if (verdict.risk == ShellRisk.BLOCKED) return "Not put back: ${verdict.reason}"
    return try {
      val result = ShizukuShell.run(getApplication(), *command.toTypedArray())
      if (result.exitCode != 0) return "Not put back: ${result.output.trim().take(200)}"
      val now = ShizukuShell.run(getApplication(), "settings", "get", namespace, key).output.trim()
      if (now == before) "$key is back to $before." else "Android kept $key at $now."
    } catch (e: ToolFailure) {
      e.message ?: "Shizuku couldn't run it."
    }
  }

  private val vaultConnector get() = connectors.all.filterIsInstance<VaultConnector>().first()

  /** The memory note as it is now, or null when it hasn't been read yet. */
  private val _memoryText = MutableStateFlow<String?>(null)
  val memoryText: StateFlow<String?> = _memoryText.asStateFlow()

  /** Reads the memory note. Returns why it can't be read, or null. */
  suspend fun loadMemory(): String? = try {
    _memoryText.value = vaultConnector.memoryText()
    null
  } catch (e: IOException) {
    "Couldn't read the memory note: ${e.message}"
  }

  /** Saves the memory note, [opened] being what it said when the user started. Returns an error, or null when saved. */
  suspend fun saveMemory(text: String, opened: String, what: String): String? = try {
    val before = opened
    vaultConnector.writeMemory(text, opened)
    val after = vaultConnector.memoryText()
    _memoryText.value = after
    val (removed, added) = VaultConnector.lineChanges(before, after.orEmpty())
    companionApp.actionLog.add(
      LogEntry(
        System.currentTimeMillis(), LogKind.CHANGE, "Memory screen", "memory_edit", what, "Saved the memory note.",
        changes = before != after, before = removed, after = added, chatId = conversation.chatId,
      ),
    )
    null
  } catch (e: ToolFailure) {
    e.message
  } catch (e: IOException) {
    e.message ?: "The memory note couldn't be saved."
  }

  suspend fun deleteMemoryLine(line: MemoryNote.Line): String? {
    loadMemory()?.let { return it }
    val text = _memoryText.value ?: return "The memory note isn't loaded."
    val kept = text.lines().filterNot { it.startsWith("- ") && it.removePrefix("- ").trim() == line.text }.joinToString("\n")
    return saveMemory(kept, text, "Deleted: ${line.text}")
  }

  fun stopSpeechDownload(part: SpeechPart) {
    downloadJobs[part.id]?.cancel()
  }

  private fun startJob(id: String, sizeBytes: Long, work: suspend ((DownloadProgress) -> Unit) -> Unit) {
    if (downloadJobs[id]?.isActive == true) return
    downloadJobs[id] = viewModelScope.launch {
      setDownload(id, DownloadState.Running(0, sizeBytes))
      try {
        work { progress ->
          setDownload(
            id,
            when (progress) {
              is DownloadProgress.Bytes -> DownloadState.Running(progress.doneBytes, progress.totalBytes)
              DownloadProgress.Checking -> DownloadState.Checking
            },
          )
        }
        setDownload(id, DownloadState.Idle)
        refreshModels()
      } catch (e: CancellationException) {
        setDownload(id, DownloadState.Idle)
        throw e
      } catch (e: IOException) {
        Log.e(TAG, "Download of $id failed", e)
        setDownload(id, DownloadState.Failed(e.message ?: "Download failed"))
      }
    }
  }

  fun isDownloaded(model: CatalogModel): Boolean = localModels.value.any { it.name == model.fileName && it.sizeBytes == model.sizeBytes }

  private fun setDownload(id: String, state: DownloadState) {
    _downloads.update { it + (id to state) }
  }
}
