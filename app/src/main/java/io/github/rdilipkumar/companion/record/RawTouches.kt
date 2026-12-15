package io.github.rdilipkumar.companion.record

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import rikka.shizuku.ShizukuRemoteProcess

private const val TAG = "Companion"

/** Reads the touch screen itself through Shizuku, so every tap is seen, also in apps that report none. */
class RawTouches(
  private val context: Context,
  private val onDown: (screen: TouchScreen, atMs: Long, x: Int?, y: Int?) -> Unit,
  private val onPress: (screen: TouchScreen, press: Press) -> Unit,
  /** Shizuku stopped or never answered: from here on, taps come only from what apps report. */
  private val onLost: (reason: String) -> Unit,
) {
  @Volatile private var process: ShizukuRemoteProcess? = null
  @Volatile private var stopped = false

  fun start() {
    thread(name = "raw-touches") {
      try {
        val listing = ShizukuShell.open(context, "getevent", "-pl").also { process = it }.inputStream.bufferedReader().readText()
        val screen = TouchScreen.find(listing) ?: return@thread onLost("the touch screen wasn't found")
        if (stopped) return@thread
        // cat and not getevent: getevent holds its output back in blocks when nobody is at a terminal.
        val reading = ShizukuShell.open(context, "cat", screen.path).also { process = it }
        read(reading.inputStream, TouchReader({ atMs, x, y -> onDown(screen, atMs, x, y) }, { onPress(screen, it) }))
        if (!stopped) onLost("Shizuku stopped")
      } catch (e: IOException) {
        if (!stopped) lost(e)
      } catch (e: ToolFailure) {
        lost(e)
      } catch (e: RuntimeException) {
        // Shizuku's own calls throw these when its service goes away.
        if (!stopped) lost(e)
      }
    }
  }

  fun stop() {
    stopped = true
    try {
      process?.destroy()
    } catch (e: RuntimeException) {
      Log.w(TAG, "The touch reader was already gone", e)
    }
  }

  private fun lost(e: Exception) {
    Log.w(TAG, "Touches can't be read", e)
    onLost(e.message ?: "Shizuku didn't answer")
  }

  private fun read(stream: InputStream, reader: TouchReader) {
    val buffer = ByteArray(EVENT_BYTES * 64)
    var kept = 0
    while (!stopped) {
      val count = stream.read(buffer, kept, buffer.size - kept)
      if (count < 0) return
      kept += count
      val wallMinusUptimeMs = System.currentTimeMillis() - SystemClock.uptimeMillis()
      val events = ByteBuffer.wrap(buffer, 0, kept).order(ByteOrder.nativeOrder())
      while (events.remaining() >= EVENT_BYTES) {
        val atMs = events.long * 1000 + events.long / 1000 - wallMinusUptimeMs
        reader.add(atMs, events.short.toInt(), events.short.toInt(), events.int)
      }
      kept = events.remaining()
      events.get(buffer, 0, kept)
    }
  }

  private companion object {
    /** struct input_event on a 64-bit phone: two longs of time, two shorts, one int. */
    const val EVENT_BYTES = 24
  }
}
