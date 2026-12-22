package io.github.rdilipkumar.companion.models

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.Process
import android.util.Log
import java.io.File

data class LocalModel(val name: String, val path: String, val sizeBytes: Long)

data class InterruptedLoad(val path: String, val stop: LoadStop)

/** Where model files live, which one is chosen, and the crash marker around loading one. */
class ModelStore(context: Context) {
  private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)
  private val activityManager = context.getSystemService(ActivityManager::class.java)
  private val packageName = context.packageName

  /** Downloads go here. Needs no permission. */
  val downloadDir: File = File(requireNotNull(context.getExternalFilesDir(null)) { "Shared storage isn't available" }, "models")

  /** The folder you paste your own .gguf files into. Reading it needs "All files access". */
  val pasteDir: File = File(Environment.getExternalStorageDirectory(), "Harness/models")

  fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

  fun listModels(): List<LocalModel> {
    downloadDir.mkdirs()
    if (hasAllFilesAccess()) pasteDir.mkdirs()
    return listOf(downloadDir, pasteDir)
      .flatMap { it.listFiles()?.toList().orEmpty() }
      .filter { it.isFile && isChatModel(it.name) }
      .map { LocalModel(it.name, it.path, it.length()) }
      .sortedBy { it.name }
  }

  // Helper models in the same folders can't chat.
  private fun isChatModel(fileName: String): Boolean {
    val name = fileName.lowercase()
    return name.endsWith(".gguf") && !name.startsWith("mmproj") && !name.startsWith("mtp-") && !name.contains("embedding")
  }

  var selectedPath: String?
    get() = prefs.getString(KEY_SELECTED, null)
    set(value) {
      prefs.edit().putString(KEY_SELECTED, value).apply()
    }

  /** Files whose load stopped the app. They only load again when the user picks them. */
  private var blocked: Set<String>
    get() = prefs.getStringSet(KEY_BLOCKED, null).orEmpty().toSet()
    set(value) {
      prefs.edit().putStringSet(KEY_BLOCKED, value).commit()
    }

  fun mayLoadByItself(path: String): Boolean = path !in blocked

  fun unblock(path: String) {
    if (path in blocked) blocked -= path
  }

  // A bad model file can crash native code, which kills the app with nothing to catch. So: mark before
  // loading, clear after. A mark still there at the next start means the load crashed.

  /** Saved before returning, so the mark survives a crash right after. */
  fun beginNativeLoad(path: String) {
    prefs.edit().putString(KEY_LOADING, path).putInt(KEY_LOADING_PID, Process.myPid()).commit()
  }

  fun endNativeLoad() {
    prefs.edit().remove(KEY_LOADING).remove(KEY_LOADING_PID).commit()
  }

  /**
   * The model whose load didn't finish last time, and why, or null. When the load itself may be to blame (a crash, a
   * freeze, no memory left, no reason kept) it's un-chosen, so it isn't loaded again by itself.
   */
  fun takeInterruptedLoad(): InterruptedLoad? {
    val path = prefs.getString(KEY_LOADING, null) ?: return null
    val stop = howLoadEnded(prefs.getInt(KEY_LOADING_PID, 0))
    endNativeLoad()
    if (stop.blocksAutoLoad) {
      blocked += path
      if (selectedPath == path) selectedPath = null
    }
    return InterruptedLoad(path, stop)
  }

  fun beginSpeechLoad() {
    prefs.edit().putBoolean(KEY_LOADING_SPEECH, true).putInt(KEY_LOADING_SPEECH_PID, Process.myPid()).commit()
  }

  fun endSpeechLoad() {
    prefs.edit().remove(KEY_LOADING_SPEECH).remove(KEY_LOADING_SPEECH_PID).commit()
  }

  /** Why loading the speech models didn't finish last time, or null if it did. */
  fun takeSpeechLoadStop(): LoadStop? {
    if (!prefs.getBoolean(KEY_LOADING_SPEECH, false)) return null
    val stop = howLoadEnded(prefs.getInt(KEY_LOADING_SPEECH_PID, 0))
    endSpeechLoad()
    return stop
  }

  // pid 0 (a marker from before the pid was kept) asks for the app's latest exit of any process.
  private fun howLoadEnded(pid: Int): LoadStop {
    val exit = activityManager.getHistoricalProcessExitReasons(packageName, pid, 1).firstOrNull()
    val stop = LoadStops.classify(exit?.reason, exit?.status ?: 0)
    Log.i(TAG, "A load didn't finish last time: process $pid ended with reason ${exit?.reason} (${exit?.description}): $stop")
    return stop
  }

  private companion object {
    const val KEY_SELECTED = "selected_path"
    const val KEY_BLOCKED = "blocked_paths"
    const val KEY_LOADING = "loading_path"
    const val KEY_LOADING_PID = "loading_pid"
    const val KEY_LOADING_SPEECH = "loading_speech"
    const val KEY_LOADING_SPEECH_PID = "loading_speech_pid"
    const val TAG = "Companion"
  }
}
