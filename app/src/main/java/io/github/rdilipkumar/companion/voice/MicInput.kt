package io.github.rdilipkumar.companion.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Log
import com.k2fsa.sherpa.onnx.WaveReader
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "Companion"
private const val BUFFERED_FRAMES = 8

/** The microphone at 16 kHz mono, as a stream of frames or one clip. */
class MicInput(private val context: Context) {
  // Test audio from adb, heard in place of the mic.
  private val testFrames = ConcurrentLinkedQueue<FloatArray>()
  var testSilenceMic = false

  /** Hands [onFrame] one frame of [MIC_FRAME_SAMPLES] at a time until [keepGoing] says stop. Blocks its thread. */
  fun stream(keepGoing: () -> Boolean, onFrame: (FloatArray) -> Unit) {
    val record = open(MIC_FRAME_SAMPLES * BUFFERED_FRAMES)
    val echoCanceler = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null
    echoCanceler?.enabled = true
    Log.i(TAG, "Mic: echo canceler ${if (echoCanceler?.enabled == true) "on" else "not available"}")
    val shorts = ShortArray(MIC_FRAME_SAMPLES)
    val frame = FloatArray(MIC_FRAME_SAMPLES)
    val silence = FloatArray(MIC_FRAME_SAMPLES)
    try {
      record.startRecording()
      while (keepGoing()) {
        val read = record.read(shorts, 0, MIC_FRAME_SAMPLES)  // blocks, which also paces test audio
        check(read >= 0) { "The mic stopped (code $read)" }
        if (read != MIC_FRAME_SAMPLES) continue
        for (i in shorts.indices) frame[i] = shorts[i] / PCM_16_RANGE
        // In a test only the test audio counts, so real talk in the room can't change the result.
        onFrame(testFrames.poll() ?: if (testSilenceMic) silence else frame)
      }
    } finally {
      record.stop()
      echoCanceler?.release()
      record.release()
    }
  }

  suspend fun clip(ms: Int): FloatArray = withContext(Dispatchers.IO) {
    val shorts = ShortArray(MIC_SAMPLE_RATE * ms / 1000)
    val record = open(shorts.size)
    try {
      record.startRecording()
      var read = 0
      while (read < shorts.size) {
        val got = record.read(shorts, read, shorts.size - read)
        check(got >= 0) { "The mic stopped (code $got)" }
        read += got
      }
    } finally {
      record.stop()
      record.release()
    }
    FloatArray(shorts.size) { shorts[it] / PCM_16_RANGE }
  }

  /** Plays a 16 kHz mono wav file into [stream] as if it came from the mic. */
  fun feedTestAudio(path: String) {
    val samples = WaveReader.readWave(path).samples
    for (start in 0..samples.size - MIC_FRAME_SAMPLES step MIC_FRAME_SAMPLES) {
      testFrames.add(samples.copyOfRange(start, start + MIC_FRAME_SAMPLES))
    }
    Log.i(TAG, "Test audio queued: $path, ${samples.size / MIC_SAMPLE_RATE} s")
  }

  @SuppressLint("MissingPermission")
  private fun open(bufferSamples: Int): AudioRecord {
    check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "The app isn't allowed to use the mic" }
    val minBytes = AudioRecord.getMinBufferSize(MIC_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    return AudioRecord(
      MediaRecorder.AudioSource.VOICE_COMMUNICATION,
      MIC_SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
      maxOf(minBytes, bufferSamples * Short.SIZE_BYTES),
    )
  }

  private companion object {
    const val PCM_16_RANGE = 32768f
  }
}
