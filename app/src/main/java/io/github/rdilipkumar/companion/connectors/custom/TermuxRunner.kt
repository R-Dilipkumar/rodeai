package io.github.rdilipkumar.companion.connectors.custom

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

/** Runs one bash command in the Termux app through its RUN_COMMAND service and waits for what it printed. */
class TermuxRunner(private val context: Context) {
  private val nextId = AtomicInteger()

  fun isInstalled(): Boolean = try {
    context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
    true
  } catch (e: PackageManager.NameNotFoundException) {
    false
  }

  fun isAllowed(): Boolean = ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

  suspend fun run(command: String): String {
    if (!isInstalled()) throw ToolFailure("This action needs the Termux app, which isn't installed.")
    if (!isAllowed()) throw ToolFailure("Rodeai isn't allowed to run Termux commands yet. The user can allow it in the Tools tab, under Termux.")
    val id = nextId.incrementAndGet()
    val action = "${context.packageName}.TERMUX_RESULT_$id"
    val reply = PendingIntent.getBroadcast(
      context,
      id,
      Intent(action).setPackage(context.packageName),
      PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val start = Intent(RUN_COMMAND)
      .setComponent(ComponentName(TERMUX_PACKAGE, "$TERMUX_PACKAGE.app.RunCommandService"))
      .putExtra("$TERMUX_PACKAGE.RUN_COMMAND_PATH", BASH)
      .putExtra("$TERMUX_PACKAGE.RUN_COMMAND_ARGUMENTS", arrayOf("-c", command))
      .putExtra("$TERMUX_PACKAGE.RUN_COMMAND_BACKGROUND", true)
      .putExtra("$TERMUX_PACKAGE.RUN_COMMAND_PENDING_INTENT", reply)
    val result = try {
      withTimeout(TIMEOUT_MS) {
        suspendCancellableCoroutine<Bundle> { waiting ->
          val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
              context.unregisterReceiver(this)
              if (waiting.isActive) waiting.resume(intent.getBundleExtra("result") ?: Bundle())
            }
          }
          ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
          waiting.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
          try {
            context.startForegroundService(start)
          } catch (e: IllegalStateException) {
            waiting.cancel(e)
          } catch (e: SecurityException) {
            waiting.cancel(e)
          }
        }
      }
    } catch (e: TimeoutCancellationException) {
      throw ToolFailure("Termux didn't answer within ${TIMEOUT_MS / 1000} s. Is it set up to take commands from other apps (allow-external-apps)?")
    } catch (e: CancellationException) {
      throw e  // a kind of IllegalStateException, and not a failure
    } catch (e: SecurityException) {
      throw ToolFailure("Termux refused the command: ${e.message}")
    } catch (e: IllegalStateException) {
      throw ToolFailure("Termux couldn't be started from here: ${e.message}")
    }
    return describe(result)
  }

  private fun describe(result: Bundle): String {
    val errorMessage = result.getString("errmsg").orEmpty().trim()
    if (result.getInt("err", -1) > 0 && errorMessage.isNotEmpty()) {
      throw ToolFailure("Termux couldn't run it: ${errorMessage.take(MAX_OUTPUT_CHARS)}")
    }
    val out = result.getString("stdout").orEmpty().trim()
    val err = result.getString("stderr").orEmpty().trim()
    val code = result.getInt("exitCode", 0)
    return buildString {
      append(if (code == 0) "Done in Termux." else "Termux exited with code $code.")
      if (out.isNotEmpty()) append("\nOutput:\n").append(out.take(MAX_OUTPUT_CHARS))
      if (err.isNotEmpty()) append("\nErrors:\n").append(err.take(MAX_OUTPUT_CHARS))
    }
  }

  companion object {
    const val TERMUX_PACKAGE = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val RUN_COMMAND = "com.termux.RUN_COMMAND"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val TIMEOUT_MS = 30_000L
    private const val MAX_OUTPUT_CHARS = 1500
  }
}
