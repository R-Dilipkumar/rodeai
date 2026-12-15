package io.github.rdilipkumar.companion.settings

import android.content.Context
import android.util.Log
import io.github.rdilipkumar.companion.llm.DEFAULT_TEMPERATURE
import io.github.rdilipkumar.companion.voice.WakeTokens
import io.github.rdilipkumar.companion.voice.options.ListenOptions
import io.github.rdilipkumar.companion.voice.options.VoiceOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import io.github.rdilipkumar.companion.agent.tools.ToolSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** How one tool is set up. The defaults are what a tool is when nobody changed it; null means the tool's own default. */
@Serializable
data class ToolConfig(val on: Boolean? = null, val askFirst: Boolean? = null, val description: String? = null) {
  fun isOn(spec: ToolSpec): Boolean = on ?: spec.onByDefault

  fun asksFirst(spec: ToolSpec): Boolean = askFirst ?: spec.askFirstByDefault
}

/** The choices made in the Settings tab. They're kept across app restarts. */
class AppSettings(context: Context) {
  private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

  private val _voiceId = MutableStateFlow(VoiceOptions.byId(prefs.getString(KEY_VOICE, null)).id)
  val voiceId: StateFlow<String> = _voiceId.asStateFlow()

  private val _listenId = MutableStateFlow(ListenOptions.byId(prefs.getString(KEY_LISTEN, null)).id)
  val listenId: StateFlow<String> = _listenId.asStateFlow()

  private val _pacingOn = MutableStateFlow(prefs.getBoolean(KEY_PACING, true))
  val pacingOn: StateFlow<Boolean> = _pacingOn.asStateFlow()

  private val _realSoundsOn = MutableStateFlow(prefs.getBoolean(KEY_REAL_SOUNDS, true))
  val realSoundsOn: StateFlow<Boolean> = _realSoundsOn.asStateFlow()

  private val _saveChats = MutableStateFlow(prefs.getBoolean(KEY_SAVE_CHATS, true))
  val saveChats: StateFlow<Boolean> = _saveChats.asStateFlow()

  fun setSaveChats(on: Boolean) {
    prefs.edit().putBoolean(KEY_SAVE_CHATS, on).apply()
    _saveChats.value = on
  }

  /** The Obsidian vault chosen in versions before 0.2.0, whose memory note still has to move into the app's folder. */
  val vaultToMove: String? get() = prefs.getString(KEY_VAULT_URI, null)

  fun forgetVault() {
    prefs.edit().remove(KEY_VAULT_URI).apply()
  }

  private val _panelOn = MutableStateFlow(prefs.getBoolean(KEY_PANEL, true))
  val panelOn: StateFlow<Boolean> = _panelOn.asStateFlow()

  fun setPanelOn(on: Boolean) {
    prefs.edit().putBoolean(KEY_PANEL, on).apply()
    _panelOn.value = on
  }

  private val _askFirst = MutableStateFlow(prefs.getBoolean(KEY_ASK_FIRST, true))
  val askFirst: StateFlow<Boolean> = _askFirst.asStateFlow()

  fun setAskFirst(on: Boolean) {
    prefs.edit().putBoolean(KEY_ASK_FIRST, on).apply()
    _askFirst.value = on
  }

  private val _developerUnlocked = MutableStateFlow(prefs.getBoolean(KEY_DEVELOPER, false))
  val developerUnlocked: StateFlow<Boolean> = _developerUnlocked.asStateFlow()

  fun setDeveloperUnlocked(on: Boolean) {
    prefs.edit().putBoolean(KEY_DEVELOPER, on).apply()
    _developerUnlocked.value = on
  }

  private val _customInstructions = MutableStateFlow(prefs.getString(KEY_INSTRUCTIONS, null))
  val customInstructions: StateFlow<String?> = _customInstructions.asStateFlow()

  fun setCustomInstructions(text: String?) {
    prefs.edit().apply { if (text == null) remove(KEY_INSTRUCTIONS) else putString(KEY_INSTRUCTIONS, text) }.apply()
    _customInstructions.value = text
  }

  private val _temperature = MutableStateFlow(prefs.getFloat(KEY_TEMPERATURE, DEFAULT_TEMPERATURE))
  val temperature: StateFlow<Float> = _temperature.asStateFlow()

  fun setTemperature(value: Float) {
    prefs.edit().putFloat(KEY_TEMPERATURE, value).apply()
    _temperature.value = value
  }

  private val _maxToolSteps = MutableStateFlow(prefs.getInt(KEY_MAX_STEPS, DEFAULT_MAX_TOOL_STEPS))
  val maxToolSteps: StateFlow<Int> = _maxToolSteps.asStateFlow()

  fun setMaxToolSteps(value: Int) {
    prefs.edit().putInt(KEY_MAX_STEPS, value).apply()
    _maxToolSteps.value = value
  }

  private val _thinking = MutableStateFlow(prefs.getBoolean(KEY_THINKING, false))
  /** The model thinks before it acts (Gemma 4 only). Off by default: every thought is written out, which is slow on a phone. */
  val thinking: StateFlow<Boolean> = _thinking.asStateFlow()

  fun setThinking(on: Boolean) {
    prefs.edit().putBoolean(KEY_THINKING, on).apply()
    _thinking.value = on
  }

  private val _showTouches = MutableStateFlow(prefs.getBoolean(KEY_SHOW_TOUCHES, true))
  val showTouches: StateFlow<Boolean> = _showTouches.asStateFlow()

  fun setShowTouches(on: Boolean) {
    prefs.edit().putBoolean(KEY_SHOW_TOUCHES, on).apply()
    _showTouches.value = on
  }

  private val _themeId = MutableStateFlow(prefs.getString(KEY_THEME, null))
  /** A ThemeChoice id, like "terminal" or "dracula"; null means the default, Terminal. */
  val themeId: StateFlow<String?> = _themeId.asStateFlow()

  fun setThemeId(id: String) {
    prefs.edit().putString(KEY_THEME, id).apply()
    _themeId.value = id
  }

  private val _textSizeId = MutableStateFlow(prefs.getString(KEY_TEXT_SIZE, null))
  /** A TextSizeChoice id: "small", "medium" or "large"; null means medium. */
  val textSizeId: StateFlow<String?> = _textSizeId.asStateFlow()

  fun setTextSizeId(id: String) {
    prefs.edit().putString(KEY_TEXT_SIZE, id).apply()
    _textSizeId.value = id
  }

  private val _keepModelReady = MutableStateFlow(prefs.getBoolean(KEY_KEEP_READY, false))
  val keepModelReady: StateFlow<Boolean> = _keepModelReady.asStateFlow()

  private val _restUntilCalled = MutableStateFlow(prefs.getBoolean(KEY_REST_UNTIL_CALLED, false))
  /** While listening, frees the model after a quiet minute; the wake phrase loads it again. */
  val restUntilCalled: StateFlow<Boolean> = _restUntilCalled.asStateFlow()

  fun setRestUntilCalled(on: Boolean) {
    prefs.edit().putBoolean(KEY_REST_UNTIL_CALLED, on).apply()
    _restUntilCalled.value = on
  }

  private val _workWhileLocked = MutableStateFlow(prefs.getBoolean(KEY_WORK_WHILE_LOCKED, false))
  /** Lets the few calls marked [io.github.rdilipkumar.companion.agent.tools.ToolSpec.worksLocked] run on a locked phone. */
  val workWhileLocked: StateFlow<Boolean> = _workWhileLocked.asStateFlow()

  fun setWorkWhileLocked(on: Boolean) {
    prefs.edit().putBoolean(KEY_WORK_WHILE_LOCKED, on).apply()
    _workWhileLocked.value = on
  }

  fun setKeepModelReady(on: Boolean) {
    prefs.edit().putBoolean(KEY_KEEP_READY, on).apply()
    _keepModelReady.value = on
  }

  private val _toolConfigs = MutableStateFlow(readToolConfigs())
  val toolConfigs: StateFlow<Map<String, ToolConfig>> = _toolConfigs.asStateFlow()

  fun toolConfig(name: String): ToolConfig = _toolConfigs.value[name] ?: ToolConfig()

  fun setToolConfig(name: String, config: ToolConfig) {
    val all = if (config == ToolConfig()) _toolConfigs.value - name else _toolConfigs.value + (name to config)
    prefs.edit().putString(KEY_TOOL_CONFIGS, Json.encodeToString(all)).apply()
    _toolConfigs.value = all
  }

  /**
   * Once per install: actions saved before they started switched off and asking first keep what they had then
   * (on, and not asking, unless the user changed that). Kept through a reset, so a reset can't switch them on again.
   */
  fun keepEarlierActionSwitches(actionNames: Collection<String>) {
    if (prefs.getBoolean(KEY_ACTION_SWITCHES_KEPT, false)) return
    actionNames.forEach { name ->
      val config = toolConfig(name)
      setToolConfig(name, config.copy(on = config.on ?: true, askFirst = config.askFirst ?: false))
    }
    prefs.edit().putBoolean(KEY_ACTION_SWITCHES_KEPT, true).apply()
  }

  private fun readToolConfigs(): Map<String, ToolConfig> {
    val text = prefs.getString(KEY_TOOL_CONFIGS, null) ?: return emptyMap()
    return try {
      Json.decodeFromString<Map<String, ToolConfig>>(text)
    } catch (e: SerializationException) {
      Log.e("Companion", "The tool settings couldn't be read, so every tool starts as it was at install", e)
      emptyMap()
    }
  }

  private val _connectorChoices = MutableStateFlow(readConnectorChoices())
  val connectorChoices: StateFlow<Map<String, Boolean>> = _connectorChoices.asStateFlow()

  fun isConnectorOn(id: String, onByDefault: Boolean): Boolean = _connectorChoices.value[id] ?: onByDefault

  fun setConnectorOn(id: String, on: Boolean) {
    prefs.edit().putBoolean(KEY_CONNECTOR_PREFIX + id, on).apply()
    _connectorChoices.value = _connectorChoices.value + (id to on)
  }

  private fun readConnectorChoices(): Map<String, Boolean> =
    prefs.all.entries
      .filter { it.key.startsWith(KEY_CONNECTOR_PREFIX) && it.value is Boolean }
      .associate { it.key.removePrefix(KEY_CONNECTOR_PREFIX) to (it.value as Boolean) }

  private val _wakePhrase = MutableStateFlow(prefs.getString(KEY_WAKE_PHRASE, null) ?: WakeTokens.DEFAULT_PHRASE)
  val wakePhrase: StateFlow<String> = _wakePhrase.asStateFlow()

  fun setWakePhrase(phrase: String) {
    prefs.edit().putString(KEY_WAKE_PHRASE, phrase).apply()
    _wakePhrase.value = phrase
  }

  /**
   * Wake keywords tuned on the user's recordings, for one phrase and wake model only (the first line of the saved text
   * names them); null when there's none for the current pair.
   */
  fun calibratedWakeKeywords(): String? {
    val saved = prefs.getString(KEY_WAKE_KEYWORDS, null) ?: return null
    val key = saved.substringBefore('\n')
    return saved.substringAfter('\n').takeIf { key == wakeKey() && it.isNotBlank() }
  }

  fun setCalibratedWakeKeywords(keywords: String?) {
    prefs.edit().putString(KEY_WAKE_KEYWORDS, keywords?.let { wakeKey() + "\n" + it }).apply()
  }

  private fun wakeKey() = "${_wakePhrase.value.lowercase()}|${_wakeModelId.value ?: "built-in"}"

  /** The user's own wake-word model ("custom:<folder>"), or null for the built-in one. */
  private val _wakeModelId = MutableStateFlow(prefs.getString(KEY_WAKE_MODEL, null))
  val wakeModelId: StateFlow<String?> = _wakeModelId.asStateFlow()

  fun setWakeModel(id: String?) {
    prefs.edit().putString(KEY_WAKE_MODEL, id).apply()
    _wakeModelId.value = id
  }

  /** The user's own speech detector ("custom:<folder>"), or null for the built-in one. */
  private val _detectorModelId = MutableStateFlow(prefs.getString(KEY_DETECTOR_MODEL, null))
  val detectorModelId: StateFlow<String?> = _detectorModelId.asStateFlow()

  fun setDetectorModel(id: String?) {
    prefs.edit().putString(KEY_DETECTOR_MODEL, id).apply()
    _detectorModelId.value = id
  }

  fun setVoice(id: String) {
    prefs.edit().putString(KEY_VOICE, id).apply()
    _voiceId.value = id
  }

  fun setListen(id: String) {
    prefs.edit().putString(KEY_LISTEN, id).apply()
    _listenId.value = id
  }

  fun setPacing(on: Boolean) {
    prefs.edit().putBoolean(KEY_PACING, on).apply()
    _pacingOn.value = on
  }

  fun setRealSounds(on: Boolean) {
    prefs.edit().putBoolean(KEY_REAL_SOUNDS, on).apply()
    _realSoundsOn.value = on
  }

  fun resetToDefaults() {
    val vault = vaultToMove
    val switchesKept = prefs.getBoolean(KEY_ACTION_SWITCHES_KEPT, false)
    prefs.edit().clear().apply {
      if (vault != null) putString(KEY_VAULT_URI, vault)
      putBoolean(KEY_ACTION_SWITCHES_KEPT, switchesKept)
    }.apply()
    _voiceId.value = VoiceOptions.byId(null).id
    _listenId.value = ListenOptions.byId(null).id
    _pacingOn.value = prefs.getBoolean(KEY_PACING, true)
    _saveChats.value = prefs.getBoolean(KEY_SAVE_CHATS, true)
    _realSoundsOn.value = prefs.getBoolean(KEY_REAL_SOUNDS, true)
    _panelOn.value = prefs.getBoolean(KEY_PANEL, true)
    _askFirst.value = prefs.getBoolean(KEY_ASK_FIRST, true)
    _showTouches.value = prefs.getBoolean(KEY_SHOW_TOUCHES, true)
    _thinking.value = prefs.getBoolean(KEY_THINKING, false)
    _developerUnlocked.value = prefs.getBoolean(KEY_DEVELOPER, false)
    _customInstructions.value = null
    _temperature.value = prefs.getFloat(KEY_TEMPERATURE, DEFAULT_TEMPERATURE)
    _maxToolSteps.value = prefs.getInt(KEY_MAX_STEPS, DEFAULT_MAX_TOOL_STEPS)
    _connectorChoices.value = emptyMap()
    _toolConfigs.value = emptyMap()
    _keepModelReady.value = prefs.getBoolean(KEY_KEEP_READY, false)
    _restUntilCalled.value = prefs.getBoolean(KEY_REST_UNTIL_CALLED, false)
    _workWhileLocked.value = prefs.getBoolean(KEY_WORK_WHILE_LOCKED, false)
    _themeId.value = null
    _wakePhrase.value = WakeTokens.DEFAULT_PHRASE
    _wakeModelId.value = null
    _detectorModelId.value = null
    _textSizeId.value = null
  }

  /** Real sounds only happen if they're switched on and the chosen voice can make them. */
  val realSoundsActive: Boolean get() = _realSoundsOn.value && VoiceOptions.byId(_voiceId.value).canMakeRealSounds

  private companion object {
    const val KEY_VOICE = "voice"
    const val KEY_LISTEN = "listen"
    const val KEY_PACING = "pacing"
    const val KEY_REAL_SOUNDS = "real_sounds"
    const val KEY_CONNECTOR_PREFIX = "connector_"
    const val KEY_VAULT_URI = "vault_uri"
    const val KEY_SAVE_CHATS = "save_chats"
    const val KEY_PANEL = "floating_panel"
    const val KEY_ASK_FIRST = "ask_first"
    const val KEY_SHOW_TOUCHES = "show_touches"
    const val KEY_THINKING = "thinking"
    const val KEY_DEVELOPER = "developer_settings"
    const val KEY_INSTRUCTIONS = "custom_instructions"
    const val KEY_TEMPERATURE = "temperature"
    const val KEY_MAX_STEPS = "max_tool_steps"
    const val KEY_TOOL_CONFIGS = "tool_configs"
    const val KEY_ACTION_SWITCHES_KEPT = "action_switches_kept"
    const val KEY_KEEP_READY = "keep_model_ready"
    const val KEY_REST_UNTIL_CALLED = "rest_until_called"
    const val KEY_WORK_WHILE_LOCKED = "work_while_locked"
    const val KEY_THEME = "theme"
    const val KEY_WAKE_PHRASE = "wake_phrase"
    const val KEY_WAKE_MODEL = "wake_model"
    const val KEY_WAKE_KEYWORDS = "wake_keywords"
    const val KEY_DETECTOR_MODEL = "detector_model"
    const val KEY_TEXT_SIZE = "text_size"
    const val DEFAULT_MAX_TOOL_STEPS = 10
  }
}
