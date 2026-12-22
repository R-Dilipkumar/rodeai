package io.github.rdilipkumar.companion

import io.github.rdilipkumar.companion.agent.ActionLog
import io.github.rdilipkumar.companion.agent.LogEntry
import io.github.rdilipkumar.companion.agent.LogKind
import io.github.rdilipkumar.companion.agent.LogOutcome
import io.github.rdilipkumar.companion.agent.LogPlace
import io.github.rdilipkumar.companion.connectors.phone.SettingWrite
import io.github.rdilipkumar.companion.connectors.phone.ShellRecorder
import io.github.rdilipkumar.companion.connectors.phone.ShellResult
import android.Manifest
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.util.Log
import android.os.Environment
import android.view.Gravity
import androidx.core.content.ContextCompat
import androidx.sqlite.SQLiteException
import io.github.rdilipkumar.companion.agent.BrainState
import io.github.rdilipkumar.companion.agent.Approvals
import io.github.rdilipkumar.companion.agent.Conversation
import io.github.rdilipkumar.companion.agent.Countdowns
import io.github.rdilipkumar.companion.connectors.people.CallConnector
import io.github.rdilipkumar.companion.connectors.people.People
import io.github.rdilipkumar.companion.connectors.people.Picks
import io.github.rdilipkumar.companion.agent.ToolRunner
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.record.PhoneScript
import io.github.rdilipkumar.companion.record.Recording
import io.github.rdilipkumar.companion.record.RecordingHelp
import io.github.rdilipkumar.companion.record.RecordingState
import io.github.rdilipkumar.companion.record.ScriptWriter
import io.github.rdilipkumar.companion.record.ShizukuPhoneShell
import io.github.rdilipkumar.companion.ui.panel.CardActivity
import io.github.rdilipkumar.companion.ui.panel.Overlay
import io.github.rdilipkumar.companion.ui.panel.StopRecordingButton
import io.github.rdilipkumar.companion.agent.tools.Connectors
import io.github.rdilipkumar.companion.agent.tools.ToolCall
import io.github.rdilipkumar.companion.connectors.apps.AppsConnector
import io.github.rdilipkumar.companion.connectors.apps.ScreenOpener
import io.github.rdilipkumar.companion.connectors.custom.CustomToolStore
import io.github.rdilipkumar.companion.connectors.custom.CustomTools
import io.github.rdilipkumar.companion.connectors.custom.CustomToolsConnector
import io.github.rdilipkumar.companion.connectors.custom.TermuxRunner
import io.github.rdilipkumar.companion.connectors.custom.ActionRunner
import io.github.rdilipkumar.companion.connectors.data.QueryConnector
import io.github.rdilipkumar.companion.connectors.files.FilesConnector
import io.github.rdilipkumar.companion.connectors.phone.PhoneConnector
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import io.github.rdilipkumar.companion.connectors.phone.ShizukuState
import io.github.rdilipkumar.companion.connectors.screen.ScreenConnector
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import io.github.rdilipkumar.companion.connectors.shell.ShellConnector
import io.github.rdilipkumar.companion.connectors.shell.ShellRunner
import io.github.rdilipkumar.companion.connectors.vault.DirectoryVaultFiles
import io.github.rdilipkumar.companion.connectors.vault.MemoryFact
import io.github.rdilipkumar.companion.connectors.vault.MemoryLearner
import io.github.rdilipkumar.companion.connectors.vault.MemoryMove
import io.github.rdilipkumar.companion.connectors.vault.MemoryRecall
import io.github.rdilipkumar.companion.connectors.vault.MemoryRecipe
import io.github.rdilipkumar.companion.connectors.vault.SqliteMemoryStore
import io.github.rdilipkumar.companion.connectors.vault.SafVaultFiles
import io.github.rdilipkumar.companion.voice.WakeCalibration
import io.github.rdilipkumar.companion.voice.WakeTokens
import io.github.rdilipkumar.companion.voice.options.CustomSpeechModels
import io.github.rdilipkumar.companion.connectors.vault.VaultConnector
import io.github.rdilipkumar.companion.service.ApprovalNotice
import io.github.rdilipkumar.companion.service.ModelReadyService
import io.github.rdilipkumar.companion.service.RecordingService
import io.github.rdilipkumar.companion.service.ReplyWorkService
import io.github.rdilipkumar.companion.settings.AppSettings
import io.github.rdilipkumar.companion.ui.panel.FloatingPanel
import io.github.rdilipkumar.companion.voice.VoiceLoop
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Holds what must outlive any one screen: the screens and the voice service share these. */
class CompanionApp : Application() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

  val settings by lazy { AppSettings(this) }
  val approvals = Approvals(shouldAsk = { settings.askFirst.value })
  /** The app's one folder for the memory note, saved chats and anything the notes tool searches. */
  val memoryFolder: File by lazy { File(getExternalFilesDir(null) ?: filesDir, "Memory") }
  private val people by lazy { People(this) }
  private val picks by lazy { Picks(File(filesDir, "picked-people.json")) }
  val countdowns = Countdowns(isSeen = ::cardInSight)
  private val calls by lazy { CallConnector(this, people, picks, approvals, countdowns) }
  private var stopPill: Overlay? = null
  private val phoneShell by lazy { ShizukuPhoneShell(this, shellRunner, approvals, countdowns) { number -> calls.callNumber(number) } }
  val recording: Recording by lazy { Recording(this, scope, File(filesDir, "recording"), people, picks, phoneShell, recordingHelp) }

  private val recordingHelp = object : RecordingHelp {
    override suspend fun freeMemory() {
      // Going home takes a moment. When the user came straight back instead, the model stays.
      repeat(HOME_CHECKS) { if (appInFront) delay(HOME_CHECK_MS) }
      conversation.rest(wanted = { !appInFront })
    }

    override suspend fun ask(prompt: String): String? = if (conversation.awake()) conversation.answerOnce(prompt) else null

    override suspend fun showStop(title: String): Boolean {
      val notice = RecordingService.start(this@CompanionApp, title)
      // Shizuku can give Android's "display over other apps" itself, so there's no settings page to visit.
      if (!Overlay.canDraw(this@CompanionApp)) ShizukuShell.run(this@CompanionApp, "appops", "set", packageName, "SYSTEM_ALERT_WINDOW", "allow")
      panel.setWanted(false)
      val pill = Overlay(this@CompanionApp, Gravity.TOP or Gravity.END)
      val shown = pill.show(resources.displayMetrics.heightPixels / 3) { StopRecordingButton(onStop = { recording.stop() }, onMove = { pill.moveBy(it.toInt()) }) }
      if (shown) stopPill = pill else panel.setWanted(settings.panelOn.value)
      return shown || notice
    }

    override fun hideStop() {
      RecordingService.stop(this@CompanionApp)
      stopPill?.hide()
      stopPill = null
      panel.setWanted(settings.panelOn.value)
    }

    override fun goHome() = startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    override fun openApp() {
      startActivity(Intent(this@CompanionApp, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      scope.launch {
        delay(CARD_MS)
        if (!appInFront) openByShell(ComponentName(this@CompanionApp, MainActivity::class.java))
      }
    }

    override fun takenNames(): Set<String> = connectors.allToolNames()
  }

  /** Brings the countdown or the choice in front of whatever app is open; false when the phone doesn't let it. */
  private suspend fun cardInSight(): Boolean {
    if (CardActivity.onScreen.value) return true
    CardActivity.open(this)
    return cardComes() || openByShell(CardActivity.name(this)) && cardComes()
  }

  private suspend fun cardComes(): Boolean = withTimeoutOrNull(CARD_MS) { CardActivity.onScreen.first { it } } ?: false

  /** HyperOS stops apps from opening their own screens from the background; the shell may. */
  private suspend fun openByShell(screen: ComponentName): Boolean {
    if (ShizukuShell.state(this) != ShizukuState.READY) return false
    return ShizukuShell.run(this, "am", "start", "-n", screen.flattenToString()).exitCode == 0
  }

  val customTools by lazy { CustomToolStore(File(filesDir, "tools.json")) }
  private val opener by lazy {
    ScreenOpener(
      this,
      canOpenFromBackground = { Overlay.possible(this) },
      waitForApp = { appPackage -> ScreenService.current.value?.waitForApp(appPackage) ?: true },
    )
  }
  val shellRunner by lazy { ShellRunner(this, approvals) }
  val termux by lazy { TermuxRunner(this) }
  val connectors: Connectors by lazy {
    Connectors(
      listOf(
        AppsConnector(
          this,
          opener,
          savedFor = { label, pkg -> savedToolsFor(label, pkg) },
          hasAllFiles = { Environment.isExternalStorageManager() },
          notesFolder = { memoryFolder.name },
        ),
        VaultConnector(
          openVault = { DirectoryVaultFiles(memoryFolder) },
          search = memoryStore,
          memoryChanged = { conversation.refreshSystemPrompt() },
          changes = actionLog,
          saveChats = { settings.saveChats.value },
          memoryStore = memoryStore,
        ),
        PhoneConnector(this, actionLog),
        calls,
        QueryConnector(this),
        FilesConnector(approvals, Environment.getExternalStorageDirectory(), hasAccess = { Environment.isExternalStorageManager() }, changes = actionLog),
        ShellConnector(shellRunner),
        ScreenConnector(approvals),
        CustomToolsConnector(
          customTools,
          actionRunner,
          takenNames = { connectors.allToolNames() },
          tried = { conversation.triedCalls() },
        ),
      ),
      settings,
    )
  }
  val actionRunner by lazy { ActionRunner(shellRunner, opener, termux, packageName, { call -> conversation.runStep(call) }, ::runScript) }

  private suspend fun runScript(lines: List<String>): String {
    val script = PhoneScript(phoneShell)
    return lines.map { line ->
      val said = script.run(line)
      if (said.startsWith(ToolRunner.ERROR) || ScriptWriter.stopped(said)) throw ToolFailure("It stopped at \"${line.take(60)}\": ${said.removePrefix(ToolRunner.ERROR).trim()}")
      said.ifEmpty { "Done." }
    }.joinToString("\n")
  }

  private fun savedToolsFor(label: String, pkg: String): List<String> = customTools.tools.value
    .filter { tool ->
      val app = CustomTools.appOf(tool).lowercase()
      app == pkg.lowercase() || app == label.lowercase() || pkg in tool.template || tool.steps.any { step -> step.values.values.any { pkg in it } }
    }
    .map { it.name }
  val memoryStore by lazy { SqliteMemoryStore(File(filesDir, "memory-index.db")) }
  private val memoryRecall by lazy { MemoryRecall(memoryStore) }
  private val memoryLearner by lazy {
    MemoryLearner(
      memoryStore,
      changes = actionLog,
      knownRecipeNames = { customTools.tools.value.map { it.name }.toSet() },
      onFactSaved = { fact ->
        connectors.all.filterIsInstance<VaultConnector>().firstOrNull()?.mirrorFact(fact)
      },
    )
  }
  val actionLog by lazy { ActionLog(File(filesDir, "action-log.jsonl")) }
  val conversation: Conversation by lazy {
    Conversation(
      this, settings, connectors, approvals, scope, actionLog,
      memoryRecall = memoryRecall,
      memoryLearner = memoryLearner,
      vaultForFallback = { DirectoryVaultFiles(memoryFolder) },
      remembers = { connectors.all.filterIsInstance<VaultConnector>().any(connectors::isOn) },
    ).also { created ->
      scope.launch {
        combine(created.writing, recording.state) { writing, rec ->
          writing || rec is RecordingState.Reading || (rec is RecordingState.Review && rec.trying)
        }.collect { working ->
          if (working) ReplyWorkService.start(this@CompanionApp) else ReplyWorkService.stop(this@CompanionApp)
        }
      }
    }
  }
  val voice by lazy { VoiceLoop(this, conversation, settings, scope, appInFront = { appInFront }) }
  val panel by lazy { FloatingPanel(this) }
  @Volatile private var appInFront = false

  fun setAppInFront(inFront: Boolean) {
    appInFront = inFront
    panel.setAppInFront(inFront)
    if (inFront) conversation.wake()
  }

  private val approvalNotice by lazy { ApprovalNotice(this, approvals) }

  override fun onCreate() {
    super.onCreate()
    // Before settings load, so a saved choice of the user's own voice model is still found.
    CustomSpeechModels.refresh(File(getExternalFilesDir(null) ?: filesDir, "speech"))
    settings.keepEarlierActionSwitches(customTools.tools.value.map { it.name })
    scope.launch(Dispatchers.IO) {
      customTools.tools.collect { list ->
        try {
          list.forEach { tool ->
            memoryStore.upsertRecipe(
              MemoryRecipe(
                name = tool.name,
                intent = tool.description,
                keywords = "${tool.name.replace('_', ' ')} ${CustomTools.appOf(tool)} ${tool.description}",
                stepsJson = CustomTools.plainSteps(tool).joinToString("; "),
                kind = MemoryRecipe.KIND_CUSTOM_TOOL,
                source = MemoryFact.SOURCE_RECORDED,
              ),
            )
          }
          memoryStore.keepRecipes(MemoryRecipe.KIND_CUSTOM_TOOL, list.map { it.name }.toSet())
        } catch (e: SQLiteException) {
          // Uncaught, it would close the app at every start.
          Log.e("Companion", "The saved tools couldn't be put in the memory index", e)
        }
      }
    }
    settings.vaultToMove?.let { uri -> scope.launch(Dispatchers.IO) { moveMemoryFrom(Uri.parse(uri)) } }
    ShizukuShell.recorder = object : ShellRecorder {
      override fun command(words: String, result: ShellResult, place: LogPlace?) {
        actionLog.add(
          LogEntry(
            System.currentTimeMillis(), LogKind.COMMAND, place?.source ?: "Shizuku", words.substringBefore(' '), words, describe(result),
            changes = true, chatId = place?.chatId, requestId = place?.requestId, parentId = place?.callId,
            outcome = if (result.exitCode == 0) LogOutcome.DONE else LogOutcome.FAILED,
          ),
        )
      }

      override fun setting(words: String, write: SettingWrite, before: String, after: String, result: ShellResult, place: LogPlace?) {
        actionLog.add(
          LogEntry(
            System.currentTimeMillis(), LogKind.SETTING, place?.source ?: "Shizuku", write.key, words, describe(result), changes = before != after,
            namespace = write.namespace, key = write.key, before = before, after = after,
            chatId = place?.chatId, requestId = place?.requestId, parentId = place?.callId,
            outcome = if (result.exitCode == 0) LogOutcome.DONE else LogOutcome.FAILED,
          ),
        )
      }

      private fun describe(result: ShellResult) =
        if (result.exitCode == 0) result.output.trim().ifEmpty { "Done." }.take(300) else "Failed (${result.exitCode}): ${result.output.trim().take(300)}"
    }
    scope.launch {
      ScreenService.current.collect { service ->
        service?.showTouches = { settings.showTouches.value }
        panel.attach(service)
      }
    }
    scope.launch { settings.panelOn.collect { panel.setWanted(it) } }
    scope.launch {
      approvals.pending.collect { request ->
        if (request == null) {
          approvalNotice.hide()
        } else if (request.options.isNotEmpty()) {
          if (!cardInSight()) approvals.pick(request.id, null)
        } else {
          if (!panel.showQuestion()) approvalNotice.show(request)
        }
      }
    }
    if (BuildConfig.DEBUG) listenForTestCommands()
  }

  private fun moveMemoryFrom(vault: Uri) {
    try {
      MemoryMove.copy(SafVaultFiles(contentResolver, vault), DirectoryVaultFiles(memoryFolder))
    } catch (e: IOException) {
      Log.e("Companion", "The memory note couldn't be moved from the chosen folder; trying again next start", e)
      return
    } catch (e: SecurityException) {
      Log.e("Companion", "The chosen folder can't be read any more, so its memory note stays there", e)
    }
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    if (contentResolver.persistedUriPermissions.any { it.uri == vault }) contentResolver.releasePersistableUriPermission(vault, flags)
    settings.forgetVault()
    scope.launch { conversation.refreshSystemPrompt() }
    Log.i("Companion", "Moved the memory note into ${memoryFolder.path}")
  }

  /**
   * Debug builds only: tunes the wake phrase on the first 3 clips in files/wake-test whose names start with [prefix],
   * then counts the rest it catches and its false wake-ups on negatives-16k.wav (people talking).
   */
  private suspend fun calibrateWakeForTest(prefix: String) {
    val folder = File(getExternalFilesDir(null), "wake-test")
    val clips = folder.listFiles { file -> file.name.startsWith(prefix) }.orEmpty().sortedBy { it.name }.map { WakeCalibration.readWav(it) }
    val (tune, check) = clips.take(3) to clips.drop(3)
    val result = voice.calibrateWake(tune)
    val keywords = result.keywords(prefix)
    val calibration = WakeCalibration(voice.models.wakeFiles(), cacheDir)
    val default = WakeTokens.keywordsLine(settings.wakePhrase.value, WakeTokens.read(voice.models.wakeFiles().tokens)).orEmpty()
    Log.i("Companion", "Wake calibration ($prefix): caught ${result.caught} of ${result.clips}; keywords:\n$keywords")
    Log.i("Companion", "Held-out clips caught: tuned ${calibration.count(keywords, check)}, untuned ${calibration.count(default, check)} of ${check.size}")
    File(folder, "negatives-16k.wav").takeIf { it.isFile }?.let { negatives ->
      val talk = WakeCalibration.readWav(negatives)
      val chunks = talk.toList().chunked(WakeCalibration.SAMPLE_RATE * 10).map { it.toFloatArray() }
      Log.i("Companion", "False wake-ups in ${talk.size / WakeCalibration.SAMPLE_RATE / 60} min of talk: tuned ${calibration.count(keywords, chunks)}, untuned ${calibration.count(default, chunks)} (10 s chunks)")
    }
  }

  private fun listenForTestCommands() {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra("prompt")?.let { prompt ->
          scope.launch {
            conversation.brain.first { it is BrainState.Ready }
            conversation.writing.first { !it }
            conversation.send(prompt)
          }
        }
        if (intent.hasExtra("approve")) approvals.pending.value?.let { approvals.answer(it.id, intent.getBooleanExtra("approve", false)) }
        when (intent.getStringExtra("panel")) {
          "open" -> panel.expand()
          "close" -> panel.collapse()
        }
        if (intent.getBooleanExtra("stop", false)) conversation.stopReply()
        if (intent.getBooleanExtra("trim", false)) scope.launch { conversation.trimModelMemoryForTest() }
        intent.getStringExtra("wake_phrase")?.let(settings::setWakePhrase)
        intent.getStringExtra("wav")?.let(voice.mic::feedTestAudio)
        intent.getStringExtra("wake_calibrate")?.let { prefix -> scope.launch { calibrateWakeForTest(prefix) } }
        if (intent.hasExtra("ask_first")) settings.setAskFirst(intent.getBooleanExtra("ask_first", true))
        intent.getStringExtra("ask")?.let { question ->
          scope.launch { Log.i("Companion", "Test question answered: ${approvals.ask(question)}") }
        }
        if (intent.getBooleanExtra("shizuku_allow", false)) {
          ShizukuShell.requestAllow { granted -> Log.i("Companion", "Shizuku allowed: $granted") }
        }
        intent.getStringExtra("tool")?.let { name ->
          val arguments = intent.extras?.keySet().orEmpty()
            .filter { it.startsWith(TOOL_ARGUMENT_PREFIX) }
            .associate { it.removePrefix(TOOL_ARGUMENT_PREFIX) to intent.getStringExtra(it) }
          scope.launch { Log.i("Companion", "Test tool $name $arguments: ${conversation.runToolForTest(ToolCall(name, arguments))}") }
        }
        intent.getStringExtra("custom_tool")?.let { json ->
          val tool = CustomTools.decodeAll("[$json]").first()
          val problems = CustomTools.problems(tool, connectors.allToolNames() - tool.name)
          if (problems.isEmpty()) customTools.save(tool, tool.name)
          Log.i("Companion", "Test custom tool ${tool.name}: ${problems.ifEmpty { listOf("saved") }}")
          conversation.refreshSystemPrompt()
        }
        intent.getStringExtra("tool_on")?.let { name ->
          settings.setToolConfig(name, settings.toolConfig(name).copy(on = true, askFirst = false))
          conversation.refreshSystemPrompt()
        }
        intent.getStringExtra("theme")?.let(settings::setThemeId)
        intent.getStringExtra("text_size")?.let(settings::setTextSizeId)
        if (intent.hasExtra("keep_ready")) {
          val on = intent.getBooleanExtra("keep_ready", false)
          settings.setKeepModelReady(on)
          if (on) Log.i("Companion", "Keep ready started: ${ModelReadyService.start(this@CompanionApp)}") else ModelReadyService.stop(this@CompanionApp)
        }
        intent.getStringExtra("connector")?.split(":")?.takeIf { it.size == 2 }?.let { (id, on) ->
          on.toBooleanStrictOrNull()?.let { settings.setConnectorOn(id, it) }
          conversation.refreshSystemPrompt()
        }
      }
    }
    ContextCompat.registerReceiver(
      this,
      receiver,
      IntentFilter(TEST_ACTION),
      Manifest.permission.DUMP,
      null,
      ContextCompat.RECEIVER_EXPORTED,
    )
  }

  private companion object {
    const val TEST_ACTION = "io.github.rdilipkumar.companion.TEST"
    const val TOOL_ARGUMENT_PREFIX = "arg_"
    const val CARD_MS = 1500L
    const val HOME_CHECKS = 50
    const val HOME_CHECK_MS = 100L
  }
}
