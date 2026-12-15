package io.github.rdilipkumar.companion.voice

import android.content.Context
import io.github.rdilipkumar.companion.models.ModelStore
import io.github.rdilipkumar.companion.models.SpeechCatalog
import io.github.rdilipkumar.companion.settings.AppSettings
import io.github.rdilipkumar.companion.voice.options.CustomSpeechModel
import io.github.rdilipkumar.companion.voice.options.CustomSpeechModels
import io.github.rdilipkumar.companion.voice.options.ListenOptions
import io.github.rdilipkumar.companion.voice.options.Listener
import io.github.rdilipkumar.companion.voice.options.VoiceOptions
import java.io.File

/** Always on while Listen is on: small enough to run all day. */
class Ears(val wakeWord: WakeWordDetector, val voiceDetector: VoiceDetector) {
  fun release() {
    voiceDetector.release()
    wakeWord.release()
  }
}

/** Understands and answers: bigger, so it can be freed while nobody is talking. */
class Speech(val listener: Listener, val speaker: Speaker) {
  fun release() {
    speaker.release()
    listener.release()
  }
}

/** Loads the speech models chosen in Settings. */
class VoiceModels(private val context: Context, private val settings: AppSettings, private val store: ModelStore) {
  val root = File(requireNotNull(context.getExternalFilesDir(null)), "speech").apply { mkdirs() }

  private val voiceOption get() = VoiceOptions.byId(settings.voiceId.value)
  private val listenOption get() = ListenOptions.byId(settings.listenId.value)

  /** Names of the chosen parts that still have to be downloaded. */
  fun missing(): List<String> = listOfNotNull(
    SpeechCatalog.WAKE_WORD.takeIf { own(SpeechSlot.WAKE_WORD, settings.wakeModelId.value) == null },
    SpeechCatalog.VOICE_DETECTOR.takeIf { own(SpeechSlot.DETECTOR, settings.detectorModelId.value) == null },
    SpeechCatalog.byIdOrNull(voiceOption.partId),
    SpeechCatalog.byIdOrNull(listenOption.partId),
  ).filter { !it.isInstalled(root) }.map { it.displayName }

  /** The wake phrase spelt in the wake model's sounds, or null when it can't be. */
  fun wakeKeywords(): String? =
    settings.calibratedWakeKeywords() ?: WakeTokens.keywordsLine(settings.wakePhrase.value, WakeTokens.read(wakeFiles().tokens))

  /** The chosen wake-word model's files: the user's own, or the built-in one. */
  fun wakeFiles(): WakeModelFiles = own(SpeechSlot.WAKE_WORD, settings.wakeModelId.value)?.let {
    WakeModelFiles(
      CustomSpeechModels.onnx(it.folder, "encoder"),
      CustomSpeechModels.onnx(it.folder, "decoder"),
      CustomSpeechModels.onnx(it.folder, "joiner"),
      File(it.folder, "tokens.txt"),
      modelType = "",
    )
  } ?: WakeModelFiles.builtIn(File(root, SpeechCatalog.WAKE_WORD.installedAs))

  fun loadEars(keywords: String): Ears = loading {
    val ownDetector = own(SpeechSlot.DETECTOR, settings.detectorModelId.value)
    Ears(
      WakeWordDetector(wakeFiles(), keywords, File(context.filesDir, "keywords.txt")),
      VoiceDetector(ownDetector?.let { CustomSpeechModels.onnx(it.folder) } ?: File(root, SpeechCatalog.VOICE_DETECTOR.installedAs)),
    )
  }

  fun loadSpeaker(): Speaker = loading {
    Speaker(context, voiceOption.activate(root), settings.pacingOn.value, settings.realSoundsActive).also { it.warmUp() }
  }

  fun loadListener(): Listener = loading { listenOption.activate(root) }

  /** The listening model for a job outside the voice loop, or null when it isn't downloaded. */
  fun listenerIfInstalled(): Listener? =
    if (SpeechCatalog.byIdOrNull(listenOption.partId)?.isInstalled(root) == false) null else listenOption.activate(root)

  /** Marks the load, so a native crash in it is noticed at the next start. */
  private fun <T> loading(load: () -> T): T {
    store.beginSpeechLoad()
    try {
      return load()
    } finally {
      store.endSpeechLoad()
    }
  }

  private fun own(slot: SpeechSlot, id: String?): CustomSpeechModel? = CustomSpeechModels.inSlot(slot).firstOrNull { it.id == id }
}
