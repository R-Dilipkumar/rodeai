package io.github.rdilipkumar.companion.connectors.phone

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import io.github.rdilipkumar.companion.agent.LogPlace
import io.github.rdilipkumar.companion.connectors.shell.ShellPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess

/** [tellUser]: what the model passes on when a command can't run, and how the user fixes it. */
enum class ShizukuState(val tellUser: String?) {
  NOT_INSTALLED(
    "Not done: this needs Shizuku, and it isn't installed. Tell the user you can't switch phone settings or close apps " +
      "without it, and that they can install the free Shizuku app and start it to unlock this.",
  ),
  NOT_RUNNING(
    "Not done: Shizuku is installed but isn't running. Tell the user you can't do this until they open the Shizuku app " +
      "and start it, then ask you again.",
  ),
  NEEDS_ALLOW(
    "Not done: Shizuku is running, but the user hasn't allowed Rodeai in it yet. Tell them to open Rodeai's Settings and " +
      "tap Allow Rodeai under Shizuku, then ask you again.",
  ),
  READY(null),
}

/** [output] is what to show: the errors when it failed. [printed] is what it said itself, whatever came with it as errors. */
data class ShellResult(val exitCode: Int, val output: String, val printed: String = output)

object ShizukuShell {
  const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
  private const val TAG = "Companion"
  private const val REQUEST_CODE = 4107
  private const val RUN_TIMEOUT_S = 15L
  private const val SCRIPT_TIMEOUT_S = 60L
  private const val READER_JOIN_MS = 2000L
  private const val WAIT_STEP_MS = 200L
  private const val PART_CHARS = 8192
  private const val MAX_OUTPUT_CHARS = 2_000_000

  private val newProcess by lazy {
    Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
      .apply { isAccessible = true }
  }

  // Binder first: Sui and Shizuku forks serve the same API without the official app's package installed.
  fun state(context: Context): ShizukuState = when {
    isRunning() -> if (isAllowed()) ShizukuState.READY else ShizukuState.NEEDS_ALLOW
    isInstalled(context) -> ShizukuState.NOT_RUNNING
    else -> ShizukuState.NOT_INSTALLED
  }

  fun requestAllow(onDone: (granted: Boolean) -> Unit) {
    val blocked = try {
      !isRunning() || Shizuku.shouldShowRequestPermissionRationale()
    } catch (e: RuntimeException) {
      Log.w(TAG, "Shizuku stopped answering", e)
      true
    }
    if (blocked) {
      onDone(false)
      return
    }
    val listener = object : Shizuku.OnRequestPermissionResultListener {
      override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
        if (requestCode != REQUEST_CODE) return
        Shizuku.removeRequestPermissionResultListener(this)
        onDone(grantResult == PackageManager.PERMISSION_GRANTED)
      }
    }
    try {
      Shizuku.addRequestPermissionResultListener(listener)
      Shizuku.requestPermission(REQUEST_CODE)
    } catch (e: RuntimeException) {
      Log.w(TAG, "Shizuku stopped answering", e)
      Shizuku.removeRequestPermissionResultListener(listener)
      onDone(false)
    }
  }

  /** Told about every command that may change something, and every setting's value before and after. */
  @Volatile
  var recorder: ShellRecorder? = null

  suspend fun run(context: Context, vararg command: String): ShellResult {
    val words = command.toList()
    val place = currentCoroutineContext()[LogPlace]
    val setting = SettingWrite.of(words)
    if (setting == null) {
      val result = runOnce(context, *command)
      if (ShellReads.isRead(words)) return result
      recorder?.command(words.joinToString(" "), result, place)
      return result
    }
    val before = runOnce(context, "settings", "get", setting.namespace, setting.key).output.trim()
    val result = runOnce(context, *command)
    val after = runOnce(context, "settings", "get", setting.namespace, setting.key).output.trim()
    recorder?.setting(words.joinToString(" "), setting, before, after, result, place)
    return result
  }

  /** Runs [script] in Android's own sh. Check it with ShellScript first. */
  suspend fun script(context: Context, script: String): ShellResult {
    val result = runOnce(context, "sh", "-c", script, timeoutS = SCRIPT_TIMEOUT_S)
    recorder?.command(script, result, currentCoroutineContext()[LogPlace])
    return result
  }

  /** Runs one of this app's own fixed scripts that only look at the phone, so the log doesn't fill up with them. */
  suspend fun quietly(context: Context, script: String): ShellResult = runOnce(context, "sh", "-c", "$script\n", timeoutS = SCRIPT_TIMEOUT_S)

  /** Starts a command that keeps writing until it's destroyed, like a log. The caller reads and destroys it. */
  fun open(context: Context, vararg command: String): ShizukuRemoteProcess {
    state(context).tellUser?.let { throw ToolFailure(it) }
    return start(arrayOf(*command))
  }

  private suspend fun runOnce(context: Context, vararg command: String, timeoutS: Long = RUN_TIMEOUT_S): ShellResult = withContext(Dispatchers.IO) {
    state(context).tellUser?.let { throw ToolFailure(it) }
    val words = command.joinToString(" ")
    val process = start(arrayOf(*command))
    try {
      val out = StringBuilder()
      val err = StringBuilder()
      val outReader = readInBackground("shell-out", out) { process.inputStream }
      val errReader = readInBackground("shell-err", err) { process.errorStream }
      val giveUpAt = System.currentTimeMillis() + timeoutS * 1000
      while (!process.waitForTimeout(WAIT_STEP_MS, TimeUnit.MILLISECONDS)) {
        ensureActive()
        if (System.currentTimeMillis() > giveUpAt) throw ToolFailure("$words took longer than $timeoutS s, so it was stopped.")
      }
      outReader.join(READER_JOIN_MS)
      errReader.join(READER_JOIN_MS)
      if (outReader.isAlive || errReader.isAlive) throw ToolFailure("The output of $words couldn't be read in time.")
      val code = process.exitValue()
      if (code != 0) Log.w(TAG, "$words exited $code: ${err.ifBlank { out }.take(200)}")
      ShellResult(code, if (code == 0) out.toString() else err.toString().ifBlank { out.toString() }, printed = out.toString())
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeException) {
      throw ToolFailure("Shizuku stopped while running $words: ${e.message}", e)
    } finally {
      try {
        process.destroy()
      } catch (e: RuntimeException) {
        Log.w(TAG, "Shizuku couldn't stop $words", e)
      }
    }
  }

  private fun readInBackground(name: String, into: StringBuilder, stream: () -> InputStream): Thread = thread(name = name) {
    try {
      // The rest is still read, so the command can end, but a film or an endless file must not fill the app's memory.
      stream().bufferedReader().use { reader ->
        val part = CharArray(PART_CHARS)
        while (true) {
          val count = reader.read(part)
          if (count < 0) break
          synchronized(into) { if (into.length < MAX_OUTPUT_CHARS) into.append(part, 0, count) }
        }
      }
    } catch (e: IOException) {
      Log.w(TAG, "Reading $name failed", e)
    } catch (e: RuntimeException) {
      Log.w(TAG, "Reading $name failed", e)
    }
  }

  private fun isAllowed(): Boolean = try {
    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
  } catch (e: RuntimeException) {
    Log.w(TAG, "Shizuku stopped answering", e)
    false
  }

  private fun start(command: Array<String>): ShizukuRemoteProcess = try {
    newProcess.invoke(null, command, null, null) as ShizukuRemoteProcess
  } catch (e: InvocationTargetException) {
    throw ToolFailure("Shizuku couldn't run ${command.first()}: ${e.targetException.message}", e.targetException)
  } catch (e: ReflectiveOperationException) {
    throw ToolFailure("This Shizuku version can't run commands (${e.javaClass.simpleName}).", e)
  }

  private fun isInstalled(context: Context): Boolean = try {
    context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
    true
  } catch (_: PackageManager.NameNotFoundException) {
    false
  }

  private fun isRunning(): Boolean = try {
    Shizuku.pingBinder() && !Shizuku.isPreV11()
  } catch (e: RuntimeException) {
    Log.w(TAG, "Shizuku didn't answer", e)
    false
  }
}

interface ShellRecorder {
  /** [place] is the tool call it ran for, if any. */
  fun command(words: String, result: ShellResult, place: LogPlace?)

  fun setting(words: String, write: SettingWrite, before: String, after: String, result: ShellResult, place: LogPlace?)
}

/** A `settings put` or `settings delete` command. */
data class SettingWrite(val namespace: String, val key: String, val value: String?) {
  companion object {
    fun of(words: List<String>): SettingWrite? {
      if (words.firstOrNull() != "settings") return null
      val rest = mutableListOf<String>()
      var i = 1
      while (i < words.size) {
        if (words[i] == "--user") i += 2 else rest += words[i++]
      }
      return when (rest.getOrNull(0)) {
        "put" -> if (rest.size >= 4) SettingWrite(rest[1], rest[2], rest.drop(3).joinToString(" ")) else null
        "delete" -> if (rest.size >= 3) SettingWrite(rest[1], rest[2], null) else null
        else -> null
      }
    }

  }
}

/** Commands that only read, so the log doesn't fill up with them. */
object ShellReads {
  private val readFirstWords = setOf("dumpsys", "getprop", "cat", "ls", "id", "whoami", "uptime", "date", "df", "ps", "top")

  fun isRead(words: List<String>): Boolean {
    val first = words.firstOrNull() ?: return true
    return when (first) {
      "settings" -> words.getOrNull(1) in setOf("get", "list")
      "pm" -> words.getOrNull(1) in setOf("list", "path", "dump")
      "cmd" -> words.getOrNull(2) in setOf("get", "list", "status")
      "wm" -> words.size <= 2
      "dumpsys" -> words.none { it.lowercase() in ShellPolicy.dumpsysChangeWords }
      else -> first in readFirstWords
    }
  }
}
