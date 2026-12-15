package io.github.rdilipkumar.companion.probe

import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import io.github.rdilipkumar.companion.record.RecordedStep
import io.github.rdilipkumar.companion.record.RecordedSteps
import io.github.rdilipkumar.companion.record.Recorder
import io.github.rdilipkumar.companion.record.Seen
import java.io.File
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import org.json.JSONObject
import rikka.shizuku.ShizukuRemoteProcess

private const val TAG = "Probe"

/** Runs the real recorder without its screens and writes what it saw, the app starts, and the steps it made of it. */
class Probe(private val service: ScreenService, private val withShizuku: Boolean) {
  private val out = File(service.filesDir, "probe").apply { mkdirs() }.let { File(it, "probe.jsonl") }.bufferedWriter()
  private val seen = mutableListOf<Seen>()
  private val recorder = Recorder(service, withShizuku, ::add, onTouchesLost = { write(JSONObject().put("lost", it)) })
  private var log: ShizukuRemoteProcess? = null
  @Volatile private var stopped = false

  fun start() {
    recorder.start()
    if (withShizuku) appStarts()
    Log.i(TAG, "started")
  }

  fun stop() {
    recorder.stop()
    stopped = true
    log?.destroy()
    val home = service.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL)
    val steps = synchronized(seen) { RecordedSteps(service.packageName, home.map { it.activityInfo.packageName }.toSet()).of(seen) }
    steps.forEach { write(JSONObject().put("step", JSONObject(json.encodeToString(RecordedStep.serializer(), it)))) }
    synchronized(out) { out.close() }
    Log.i(TAG, "stopped with ${steps.size} steps")
  }

  private fun add(one: Seen) {
    synchronized(seen) { seen += one }
    write(JSONObject().put("lateMs", SystemClock.uptimeMillis() - one.atMs).put("seen", JSONObject(json.encodeToString(Seen.serializer(), one))))
  }

  private fun write(line: JSONObject) = synchronized(out) {
    out.appendLine(line.toString())
    out.flush()
  }

  private fun appStarts() = thread(name = "probe-log") {
    try {
      val process = ShizukuShell.open(service, "logcat", "-v", "epoch", "-T", "1", "-s", "ActivityTaskManager:I").also { log = it }
      process.inputStream.bufferedReader().forEachLine { line -> if (!stopped && "START " in line) write(JSONObject().put("appstart", line.take(600))) }
    } catch (e: Exception) {
      if (!stopped) write(JSONObject().put("lost", "app starts: $e"))
    }
  }

  private companion object {
    val json = Json { encodeDefaults = false }
  }
}
