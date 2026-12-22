package io.github.rdilipkumar.companion.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import android.util.Log
import io.github.rdilipkumar.companion.voice.options.PacingFeeling
import io.github.rdilipkumar.companion.voice.options.RealSoundsFeeling
import io.github.rdilipkumar.companion.voice.options.SpeechStyle
import io.github.rdilipkumar.companion.voice.options.VoiceEngine
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.delay

private const val TAG = "Companion"
private const val BUFFER_MS = 400
private const val START_MS = 50  // so a short last bit plays too, not only a full buffer
private const val STUCK_MS = 1000L
private const val WRITE_SLICE_MS = 100  // a stop takes effect within one slice
private const val MAX_LEAD_SEC = 4  // no more than this ahead: the brain needs the CPU, and a stop would waste the work

/**
 * Speaks sentences one after another with whichever voice is chosen in Settings. Voices work out a
 * sentence before giving its audio (about 1 s), so one thread makes the next sentence while another
 * plays this one. That's what keeps sentences from having gaps between them.
 */
class Speaker(
  context: Context,
  private val engine: VoiceEngine,
  private val pacingOn: Boolean,
  private val realSoundsOn: Boolean,
) {
  private class Chunk(val samples: FloatArray, val turn: Long, val style: SpeechStyle)

  private val audioManager = context.getSystemService(AudioManager::class.java)
  private val sampleRate = engine.sampleRate

  private val attributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ASSISTANT)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()
  private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
    .setAudioAttributes(attributes)
    .build()
  private val track = AudioTrack.Builder()
    .setAudioAttributes(attributes)
    .setAudioFormat(
      AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
        .setSampleRate(sampleRate)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build(),
    )
    .setTransferMode(AudioTrack.MODE_STREAM)
    .setBufferSizeInBytes(sampleRate * Float.SIZE_BYTES * BUFFER_MS / 1000)
    .build()
    .apply { setStartThresholdInFrames(sampleRate * START_MS / 1000) }

  private val sentences = LinkedBlockingQueue<SpokenSentence>()
  private val chunks = LinkedBlockingQueue<Chunk>()
  private val framesWaiting = AtomicLong()
  private var playedStyle = SpeechStyle.PLAIN
  @Volatile private var turn = 0L
  @Volatile private var making = false
  @Volatile private var playing = false
  @Volatile private var writtenFrames = 0L
  @Volatile private var running = true
  @Volatile var onFirstAudio: (() -> Unit)? = null

  /** For tests over adb: the voice is made and timed as usual, but nobody hears it. */
  var muted = false
    set(value) {
      field = value
      track.setVolume(if (value) 0f else playedStyle.volume)
    }

  private val maker = thread(name = "voice-maker") {
    try {
      while (running) {
        val sentence = sentences.take()
        making = true
        val myTurn = turn
        while (framesWaiting.get() > MAX_LEAD_SEC * sampleRate && myTurn == turn) Thread.sleep(50)
        if (myTurn == turn) make(sentence, myTurn)
        making = false
      }
    } catch (_: InterruptedException) {
      // release() ends the thread this way.
    }
  }

  private val player = thread(name = "voice-player") {
    try {
      while (running) {
        val chunk = chunks.take()
        playing = true
        if (chunk.turn == turn) play(chunk)
        playing = false
      }
    } catch (_: InterruptedException) {
      // release() ends the thread this way.
    }
  }

  fun warmUp() = engine.warmUp()

  fun say(sentence: SpokenSentence) {
    if (isIdle()) audioManager.requestAudioFocus(focusRequest)
    sentences.put(sentence)
  }

  private fun isIdle() = sentences.isEmpty() && chunks.isEmpty() && !making && !playing

  private fun make(sentence: SpokenSentence, myTurn: Long) {
    val text = RealSoundsFeeling.prepare(sentence.text, realSoundsOn)
    if (text.none { it.isLetterOrDigit() }) return  // a dropped tag can leave just "."
    val style = if (pacingOn) PacingFeeling.activate(sentence.mood, text) else SpeechStyle.PLAIN
    val startMs = System.currentTimeMillis()
    var firstChunk = true
    engine.make(text) { samples ->
      if (myTurn != turn) return@make false
      if (firstChunk) {
        firstChunk = false
        Log.i(TAG, "Voice: \"${text.take(30)}\" ready after ${System.currentTimeMillis() - startMs} ms (${sentence.mood})")
      }
      framesWaiting.addAndGet(samples.size.toLong())
      chunks.put(Chunk(samples, myTurn, style))
      true
    }
    if (style.pauseAfterMs > 0 && myTurn == turn) {
      val silence = FloatArray(sampleRate * style.pauseAfterMs / 1000)
      framesWaiting.addAndGet(silence.size.toLong())
      chunks.put(Chunk(silence, myTurn, style))
    }
  }

  private fun applyStyle(style: SpeechStyle) {
    if (style == playedStyle) return
    playedStyle = style
    try {
      track.playbackParams = PlaybackParams().setSpeed(style.speed).setPitch(style.pitch)
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "Voice: this phone refused speed ${style.speed}, pitch ${style.pitch}", e)
    }
    track.setVolume(if (muted) 0f else style.volume)
  }

  private fun play(chunk: Chunk) {
    onFirstAudio?.invoke()
    applyStyle(chunk.style)
    track.play()
    val slice = sampleRate * WRITE_SLICE_MS / 1000
    var offset = 0
    while (offset < chunk.samples.size && chunk.turn == turn) {
      val count = minOf(chunk.samples.size - offset, slice)
      val written = track.write(chunk.samples, offset, count, AudioTrack.WRITE_BLOCKING)
      if (written < 0) {
        Log.e(TAG, "Voice: could not play audio (code $written)")
        break
      }
      offset += written
      writtenFrames += written
    }
    framesWaiting.addAndGet(-chunk.samples.size.toLong())
    if (chunk.turn != turn) {
      // Stopped during this chunk: a last slice may have landed after the stop.
      track.pause()
      track.flush()
    }
  }

  /** Stops talking right away and forgets what was still to be said. */
  fun stopNow() {
    turn++
    sentences.clear()
    chunks.clear()
    framesWaiting.set(0)
    track.pause()
    track.flush()
    writtenFrames = 0
    audioManager.abandonAudioFocusRequest(focusRequest)
  }

  /** Waits until everything said so far has actually left the speaker. */
  suspend fun awaitFinished() {
    var lastHead = -1
    var lastMoveMs = System.currentTimeMillis()
    while (true) {
      if (isIdle()) {
        val head = track.playbackHeadPosition
        if (head >= writtenFrames) break
        if (head != lastHead) {
          lastHead = head
          lastMoveMs = System.currentTimeMillis()
        } else if (System.currentTimeMillis() - lastMoveMs > STUCK_MS) {
          Log.w(TAG, "Voice: playback stuck at $head of $writtenFrames frames, carrying on")
          break
        }
      }
      delay(50)
    }
    Log.i(TAG, "Voice: finished, ${track.underrunCount} underruns in total")
    track.pause()
    track.flush()
    writtenFrames = 0
    audioManager.abandonAudioFocusRequest(focusRequest)
  }

  fun release() {
    running = false
    stopNow()
    maker.interrupt()
    player.interrupt()
    maker.join(5000)
    player.join(2000)
    track.release()
    engine.release()
  }
}
