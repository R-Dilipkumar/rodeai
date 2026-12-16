package io.github.rdilipkumar.companion.record

import android.content.Context
import android.util.Log
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import java.io.IOException
import kotlin.concurrent.thread
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import rikka.shizuku.ShizukuRemoteProcess

private const val TAG = "Companion"

/** Starts the recorder in the shell through Shizuku and hands on each thing it sees. */
class ShellWatch(private val context: Context, private val onSeen: (Seen) -> Unit, private val onLost: (reason: String) -> Unit) {
  @Volatile private var process: ShizukuRemoteProcess? = null
  @Volatile private var stopped = false

  fun start() {
    thread(name = "shell-watch") {
      try {
        val started = ShizukuShell.open(context, "sh", "-c", ShellHandsCommand.of(context, "watch")).also { process = it }
        started.inputStream.bufferedReader().forEachLine(::read)
        if (!stopped) onLost("the recorder in the shell ended")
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
      Log.w(TAG, "The recorder in the shell was already gone", e)
    }
  }

  private fun read(line: String) {
    if (!line.startsWith("{")) return Log.i(TAG, "Recorder in the shell: $line").let {}
    try {
      onSeen(Json.decodeFromString(Seen.serializer(), line))
    } catch (e: SerializationException) {
      Log.w(TAG, "The recorder in the shell wrote something unreadable", e)
    }
  }

  private fun lost(e: Exception) {
    Log.w(TAG, "The recorder in the shell can't run", e)
    onLost(e.message ?: "Shizuku didn't answer")
  }
}

/** How this app's own code is started in the shell. */
object ShellHandsCommand {
  private const val MAIN = "io.github.rdilipkumar.companion.record.shell.ShellHands"

  /** `exec`, so stopping the process stops the recorder and not just the sh around it. */
  fun of(context: Context, vararg arguments: String): String =
    "CLASSPATH=${quoted(context.applicationInfo.sourceDir)} exec app_process / $MAIN ${arguments.joinToString(" ", transform = ::quoted)}"

  fun quoted(word: String): String = "'" + word.replace("'", "'\\''") + "'"
}
