package io.github.rdilipkumar.companion.voice

import android.util.Log
import io.github.rdilipkumar.companion.settings.AppSettings
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "Companion"

/** Fits the wake phrase to how the user says it. */
class WakeTuner(private val models: VoiceModels, private val settings: AppSettings, private val cacheDir: File) {
  /**
   * Tunes the wake phrase on [clips] of the user saying it: the typed spelling plus how the listening model heard
   * each clip, each at the strictest sensitivity that still catches the user.
   */
  suspend fun tune(clips: List<FloatArray>): WakeCalibration.Result = withContext(Dispatchers.Default) {
    val files = models.wakeFiles()
    val tokens = WakeTokens.read(files.tokens)
    val words = settings.wakePhrase.value.split(Regex("\\s+")).size
    // A recording may run on past the phrase ("Hey Jarvis, are you there?"), so only its first words count.
    val candidates = listOfNotNull(WakeTokens.split(settings.wakePhrase.value, tokens)) +
      heardAs(clips).mapNotNull { heard ->
        WakeTokens.split(heard.split(Regex("[^A-Za-z0-9']+")).filter { it.isNotEmpty() }.take(words).joinToString(" "), tokens)
      }
    Log.i(TAG, "Wake calibration spellings: ${candidates.map { it.joinToString(" ") }.distinct()}")
    WakeCalibration(files, cacheDir).run(clips, candidates)
  }

  /** What the listening model writes for each clip, or nothing when it isn't downloaded or fails. */
  private fun heardAs(clips: List<FloatArray>): List<String> = try {
    val listener = models.listenerIfInstalled()
    try {
      listener?.let { model -> clips.map { model.transcribe(it) } }.orEmpty().also { Log.i(TAG, "Wake calibration heard: $it") }
    } finally {
      listener?.release()
    }
  } catch (e: Exception) {
    // The speech library reports bad files by throwing from its constructors.
    Log.w(TAG, "Couldn't transcribe the wake recordings", e)
    emptyList()
  }
}
