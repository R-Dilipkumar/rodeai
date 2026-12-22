package io.github.rdilipkumar.companion.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log
import io.github.rdilipkumar.companion.agent.BrainState
import io.github.rdilipkumar.companion.agent.Conversation
import io.github.rdilipkumar.companion.agent.Mood
import io.github.rdilipkumar.companion.models.LoadStops
import io.github.rdilipkumar.companion.settings.AppSettings
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TAG = "Companion"
private const val LISTEN_AFTER_WAKE_WORD_MS = 6_000L
private const val FOLLOW_UP_MS = 8_000L  // after a reply you can just keep talking
private const val BARGE_IN_MS = 300L     // on top of the VAD's own 250 ms, so a cough doesn't stop the reply
private const val WAKE_WORD_LOOKBACK_MS = 2_500L
private const val REST_AFTER_MS = 60_000L
private const val LONGEST_REQUEST_MS = 10_000L
private const val POLL_MS = 50L

sealed interface VoiceStatus {
  data object Off : VoiceStatus
  data object Preparing : VoiceStatus
  data object WaitingForWakeWord : VoiceStatus
  /** Waiting for the wake word with the model freed. */
  data object Resting : VoiceStatus
  data object Waking : VoiceStatus
  data object Listening : VoiceStatus
  data object Thinking : VoiceStatus
  data object Speaking : VoiceStatus
  data class Failed(val message: String) : VoiceStatus
}

/**
 * The hands-free loop: wake word, then speech to text, then the model, then the voice, then a short
 * window to keep talking. One thread owns the mic, wake word and VAD; the slower steps run in coroutines.
 *
 * With "Rest until called" on, everything but the wake word is freed after a quiet minute and loaded again
 * when the wake word is heard.
 */
class VoiceLoop(
  context: Context,
  private val conversation: Conversation,
  private val settings: AppSettings,
  private val scope: CoroutineScope,
  private val appInFront: () -> Boolean,
) {
  private enum class Phase { WAKE_WORD, WAKING, LISTENING, TRANSCRIBING, REPLYING }

  val models = VoiceModels(context, settings, conversation.store)
  val mic = MicInput(context)
  private val wakeTuner = WakeTuner(models, settings, context.cacheDir)

  private val _status = MutableStateFlow<VoiceStatus>(VoiceStatus.Off)
  val status: StateFlow<VoiceStatus> = _status.asStateFlow()

  private var startJob: Job? = null
  private var stopJob: Job? = null
  private var micThread: Thread? = null
  private var ears: Ears? = null
  /** Null while resting. */
  @Volatile private var speech: Speech? = null
  @Volatile private var running = false
  @Volatile private var phase = Phase.WAKE_WORD
  @Volatile private var listenUntilMs = 0L
  @Volatile private var waitingSinceMs = 0L
  @Volatile private var resetDetectorRequested = false
  @Volatile private var replyJob: Job? = null
  @Volatile private var restJob: Job? = null
  /** Its own announcements must not be heard as a request. */
  @Volatile private var announcing = false
  @Volatile private var userTalking = false
  private val saidWhileWaking = ConcurrentLinkedQueue<FloatArray>()
  private var speechDuringReplyMs = 0L
  private val recentFrames = ArrayDeque<FloatArray>()
  private var speechIncludesWakeWord = false

  var testRestAfterMs = REST_AFTER_MS
  var testMute = false
    set(value) {
      field = value
      speech?.speaker?.muted = value
    }

  private val tone by lazy { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }

  fun start() {
    if (running || startJob?.isActive == true) return
    _status.value = VoiceStatus.Preparing
    startJob = scope.launch(Dispatchers.Default) {
      try {
        stopJob?.join()
        _status.value = VoiceStatus.Preparing
        val problem = whyItCannotStart()
        if (problem != null) fail(problem) else loadAndListen()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // The speech library reports bad files by throwing from its constructors.
        Log.e(TAG, "Could not start voice", e)
        fail("Could not start voice: ${e.message}")
      }
    }
  }

  private suspend fun whyItCannotStart(): String? {
    val stop = conversation.store.takeSpeechLoadStop()
    if (stop != null && stop.blocksAutoLoad) {
      return (LoadStops.message(stop, "a speech model") ?: "Voice didn't start last time.") + " Voice stayed off; tap Listen to try again."
    }
    val missing = models.missing()
    if (missing.isNotEmpty()) return "Needs these first: ${missing.joinToString()}. Get them in Models."
    if (models.wakeKeywords() == null) {
      return "\"${settings.wakePhrase.value}\" can't be spelt with this wake model's sounds. Pick another phrase in Models, under Wake word."
    }
    return if (wakeBrain()) null else "Choose a model in Models first."
  }

  /** True once the model is loaded, false when there's none to load. */
  private suspend fun wakeBrain(): Boolean {
    conversation.wake()
    return conversation.brain.first { it !is BrainState.Loading && it !is BrainState.Resting } is BrainState.Ready
  }

  private suspend fun loadAndListen() {
    val startMs = System.currentTimeMillis()
    val loadedEars = models.loadEars(requireNotNull(models.wakeKeywords()))
    ears = loadedEars
    speech = loadSpeech(models.loadSpeaker())
    Log.i(TAG, "Speech models loaded in ${System.currentTimeMillis() - startMs} ms")
    // Loading can't be interrupted: stopped meanwhile, the mic must stay off. The stop job frees what was loaded.
    currentCoroutineContext().ensureActive()
    running = true
    enterWakeWord()
    micThread = thread(name = "mic") {
      try {
        mic.stream(keepGoing = { running }) { handleFrame(loadedEars, it) }
      } catch (e: Exception) {
        // A thread's uncaught error would close the whole app.
        Log.e(TAG, "The mic loop broke", e)
        stop(failure = "The mic stopped working: ${e.message ?: e.javaClass.simpleName}. Tap Listen to try again.")
      }
    }
  }

  private fun loadSpeech(speaker: Speaker): Speech {
    speaker.muted = testMute
    return try {
      Speech(models.loadListener(), speaker)
    } catch (e: Exception) {
      speaker.release()
      throw e
    }
  }

  private fun fail(message: String) {
    Log.e(TAG, message)
    _status.value = VoiceStatus.Failed(message)
  }

  /** Stops listening; with [failure], says why instead of just Off. */
  fun stop(failure: String? = null) {
    // Kept here: a restart puts its own start job in the field at once, and waiting for that one would wait for ever.
    val starting = startJob
    val earlierStop = stopJob
    starting?.cancel()
    running = false
    stopJob = scope.launch(Dispatchers.Default) {
      earlierStop?.join()
      starting?.join()
      running = false
      replyJob?.cancelAndJoin()  // it may be using the models about to be freed
      restJob?.join()
      micThread?.join(2000)
      micThread = null
      speech?.release()
      speech = null
      ears?.release()
      ears = null
      _status.value = failure?.let(VoiceStatus::Failed) ?: VoiceStatus.Off
    }
  }

  /** A choice changed in Settings: load the new one, if it's listening right now. */
  fun restartIfOn() {
    if (running || startJob?.isActive == true) {
      stop()
      start()
    }
  }

  /** Records [ms] of the mic for wake-phrase tuning. Voice has to be off. */
  suspend fun recordClip(ms: Int): FloatArray {
    check(!running) { "Stop Listen before recording" }
    return mic.clip(ms)
  }

  suspend fun calibrateWake(clips: List<FloatArray>): WakeCalibration.Result = wakeTuner.tune(clips)

  private fun handleFrame(ears: Ears, frame: FloatArray) {
    val detector = ears.voiceDetector
    if (resetDetectorRequested) {
      resetDetectorRequested = false
      // If you've already started talking, keep it: a reset here cut off "Tell" from "Tell me a joke".
      if (!detector.isHearingSpeech) detector.reset()
      speechDuringReplyMs = 0
    }
    when (phase) {
      Phase.WAKE_WORD -> {
        recentFrames.addLast(frame.copyOf())
        if (recentFrames.size > WAKE_WORD_LOOKBACK_MS / FRAME_MS) recentFrames.removeFirst()
        if (ears.wakeWord.accept(frame)) wakeWordHeard(detector) else if (shouldRest()) rest()
      }
      Phase.WAKING -> if (!announcing) {
        detector.accept(frame)
        detector.takeSpeech()?.let(saidWhileWaking::add)
        userTalking = detector.isHearingSpeech
      }
      Phase.LISTENING -> {
        detector.accept(frame)
        val said = detector.takeSpeech()
        when {
          said != null -> startReply(said)
          !detector.isHearingSpeech && System.currentTimeMillis() > listenUntilMs -> enterWakeWord()
        }
      }
      Phase.TRANSCRIBING -> Unit
      Phase.REPLYING -> {
        detector.accept(frame)
        while (detector.takeSpeech() != null) {
          // Short sounds that didn't count as talking over the reply.
        }
        speechDuringReplyMs = if (detector.isHearingSpeech) speechDuringReplyMs + FRAME_MS else 0
        if (speechDuringReplyMs >= BARGE_IN_MS) interrupt()
      }
    }
  }

  private fun wakeWordHeard(detector: VoiceDetector) {
    Log.i(TAG, "Wake word heard")
    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
    // It's only recognized after it's been said, and you may have gone straight on to your
    // request. Listen again from before it so no words are lost, and remove it from the text.
    detector.reset()
    recentFrames.forEach(detector::accept)
    recentFrames.clear()
    resetDetectorRequested = false
    if (speech == null) {
      wakeUp()
      return
    }
    speechIncludesWakeWord = true
    listenUntilMs = System.currentTimeMillis() + LISTEN_AFTER_WAKE_WORD_MS
    phase = Phase.LISTENING
    _status.value = VoiceStatus.Listening
  }

  private fun shouldRest(): Boolean = speech != null && settings.restUntilCalled.value && !settings.keepModelReady.value &&
    !appInFront() && !conversation.writing.value && System.currentTimeMillis() - waitingSinceMs > testRestAfterMs

  private fun rest() {
    val freed = speech ?: return
    speech = null
    _status.value = VoiceStatus.Resting
    restJob = scope.launch(Dispatchers.Default) {
      freed.release()
      conversation.rest()
      Log.i(TAG, "Resting until the wake word")
    }
  }

  private fun wakeUp() {
    saidWhileWaking.clear()
    userTalking = true
    phase = Phase.WAKING
    _status.value = VoiceStatus.Waking
    launchReply {
      val startMs = System.currentTimeMillis()
      restJob?.join()
      conversation.wake()
      val speaker = models.loadSpeaker()
      try {
        speaker.muted = testMute
        announce(speaker, "Initializing.")
      } catch (e: Exception) {
        speaker.release()  // stopped before anything else knows it
        throw e
      }
      val loaded = loadSpeech(speaker)
      speech = loaded
      val ready = wakeBrain()
      Log.i(TAG, "Awake in ${System.currentTimeMillis() - startMs} ms")
      if (!ready) {
        announce(speaker, "I couldn't load the model.")
        enterWakeWord()
        return@launchReply
      }
      waitForQuiet()
      val request = withoutWakePhrase(saidWhileWaking.joinToString(" ") { loaded.listener.transcribe(it) })
      if (request.isEmpty()) {
        announce(speaker, "Ready. What do you need?")
        enterListening(FOLLOW_UP_MS)
      } else {
        answer(loaded, request, System.currentTimeMillis())
      }
    }
  }

  private suspend fun announce(speaker: Speaker, text: String) {
    waitForQuiet()
    announcing = true
    try {
      speaker.say(SpokenSentence(text, Mood.CALM))
      speaker.awaitFinished()
    } finally {
      announcing = false
    }
  }

  private suspend fun waitForQuiet() {
    val giveUpAtMs = System.currentTimeMillis() + LONGEST_REQUEST_MS
    while (userTalking && System.currentTimeMillis() < giveUpAtMs) delay(POLL_MS)
  }

  private fun enterWakeWord() {
    speechIncludesWakeWord = false
    waitingSinceMs = System.currentTimeMillis()
    phase = Phase.WAKE_WORD
    _status.value = VoiceStatus.WaitingForWakeWord
  }

  private fun enterListening(forMs: Long) {
    resetDetectorRequested = true
    listenUntilMs = System.currentTimeMillis() + forMs
    phase = Phase.LISTENING
    _status.value = VoiceStatus.Listening
  }

  // You talked over the reply: stop it, and keep what you're saying (the VAD is still collecting it).
  private fun interrupt() {
    Log.i(TAG, "Interrupted by talking")
    speechDuringReplyMs = 0
    listenUntilMs = System.currentTimeMillis() + FOLLOW_UP_MS
    // Before the cancel: a reply that ends while the phase still says so goes back to the wake word.
    phase = Phase.LISTENING
    _status.value = VoiceStatus.Listening
    replyJob?.cancel()
    speech?.speaker?.stopNow()
  }

  private fun startReply(said: FloatArray) {
    val loaded = speech ?: return
    phase = Phase.TRANSCRIBING
    _status.value = VoiceStatus.Thinking
    val removeWakeWord = speechIncludesWakeWord
    speechIncludesWakeWord = false
    val endOfSpeechMs = System.currentTimeMillis() - (VoiceDetector.END_OF_SPEECH_SILENCE_SEC * 1000).toLong()
    conversation.stopTypedReply()
    launchReply {
      val heard = loaded.listener.transcribe(said)
      Log.i(TAG, "Heard (%.1f s of speech, text after %d ms): %s".format(said.size / MIC_SAMPLE_RATE.toFloat(), System.currentTimeMillis() - endOfSpeechMs, heard))
      val request = if (removeWakeWord) withoutWakePhrase(heard) else heard
      // Just the wake word so far, or only noise: keep listening for the request.
      if (request.isEmpty()) enterListening(FOLLOW_UP_MS) else answer(loaded, request, endOfSpeechMs)
    }
  }

  private fun withoutWakePhrase(heard: String): String = WakePhrase.remove(heard, settings.wakePhrase.value)

  private fun launchReply(work: suspend () -> Unit) {
    replyJob = scope.launch(Dispatchers.Default) {
      try {
        work()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "The voice reply broke", e)
        stop(failure = "Voice stopped: ${e.message ?: e.javaClass.simpleName}. Tap Listen to try again.")
      } finally {
        // Stopped from outside (a model change, Stop): wait for the wake word again instead of staying in the reply.
        if (running && phase in setOf(Phase.WAKING, Phase.REPLYING, Phase.TRANSCRIBING)) {
          speech?.speaker?.stopNow()
          enterWakeWord()
        }
      }
    }
  }

  private suspend fun answer(loaded: Speech, request: String, endOfSpeechMs: Long) {
    val speaker = loaded.speaker
    resetDetectorRequested = true
    phase = Phase.REPLYING
    speaker.onFirstAudio = {
      Log.i(TAG, "Latency: first audio ${System.currentTimeMillis() - endOfSpeechMs} ms after you stopped talking")
      speaker.onFirstAudio = null
      _status.value = VoiceStatus.Speaking
    }
    val splitter = SentenceSplitter()
    conversation.ask(request, source = "voice") { text, steps, specs ->
      splitter.add(SpokenReply.of(text, steps, specs)).forEach(speaker::say)
    }
    splitter.finish().forEach(speaker::say)
    speaker.awaitFinished()
    enterListening(FOLLOW_UP_MS)
  }

  private companion object {
    const val FRAME_MS = MIC_FRAME_SAMPLES * 1000L / MIC_SAMPLE_RATE
  }
}
