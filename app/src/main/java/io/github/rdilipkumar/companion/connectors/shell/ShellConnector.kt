package io.github.rdilipkumar.companion.connectors.shell

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import io.github.rdilipkumar.companion.agent.Approvals
import io.github.rdilipkumar.companion.agent.LogPlace
import io.github.rdilipkumar.companion.agent.tools.Connector
import io.github.rdilipkumar.companion.agent.tools.Tool
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.connectors.phone.ShellResult
import io.github.rdilipkumar.companion.connectors.phone.ShizukuShell
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import java.io.File
import kotlinx.coroutines.currentCoroutineContext

private const val TAG = "Companion"

class ShellConnector(private val runner: ShellRunner) : Connector {
  override val id = "shell"
  override val title = "Shell (Shizuku)"
  override val description =
    "Runs Android shell commands through Shizuku, with the same access as adb, to switch settings and close apps in one " +
      "step. Needs Shizuku set up. Reading runs at once and changes are listed under the reply. Deleting, uninstalling, " +
      "raw taps, calls, unknown commands and scripts that can't be checked ask you first. Turning off USB debugging, lock screen changes and factory " +
      "reset never run."
  override val onByDefault = true

  override suspend fun promptAddition(): String = ShellTools.GUIDE

  override val tools = listOf(
    Tool(ShellTools.run) { runner.run(it.text("command"), it.textOrNull("find")) },
  )
}

/** Runs shell commands and scripts through Shizuku under [ShellPolicy]: the Shell tool and the user's own shell tools share it. */
class ShellRunner(private val context: Context, private val approvals: Approvals) {
  private val packages = InstalledPackages(context)

  fun verdict(command: List<String>): ShellVerdict = ShellPolicy.judge(command, packages)

  suspend fun run(text: String, find: String?): String {
    if (!ShellScript.isScript(text)) return run(ShellPolicy.split(text), find)
    allow(text, ShellScript.judge(text, packages), stepAside = false)
    return output(text, ShizukuShell.script(context, text), find)
  }

  suspend fun run(command: List<String>, find: String?): String {
    val shown = command.joinToString(" ")
    allow(shown, verdict(command), stepAside = command.first() == "input")
    ShellPolicy.missingStopPackage(command, packages)?.let { pkg ->
      val hint = suggestInstalled(pkg)
      val tail = if (hint != null) " Did you mean $hint?" else " Call find_app first to get the exact package name."
      throw ToolFailure("No app with package \"$pkg\" is installed.$tail")
    }
    markRawTap(command)
    return output(shown, ShizukuShell.run(context, *command.toTypedArray()), find)
  }

  private suspend fun allow(shown: String, verdict: ShellVerdict, stepAside: Boolean) {
    // Text the model read from outside may be steering it, so a risky command then asks even with asking off.
    val steered = currentCoroutineContext()[LogPlace]?.outsideTextSeen == true
    Log.i(TAG, "Shell \"$shown\": ${verdict.risk}, ${verdict.reason}")
    when (verdict.risk) {
      ShellRisk.BLOCKED -> throw ToolFailure("\"$shown\" never runs from the companion: ${verdict.reason}. The user can run it themselves in a shell app.")
      ShellRisk.DANGER -> {
        if (!approvals.ask("Run \"$shown\"? ${verdict.warning}", always = verdict.alwaysAsk || steered, stepAside = stepAside)) {
          throw ToolFailure("The user said no or didn't answer, so \"$shown\" didn't run.")
        }
        if (stepAside) ScreenService.current.value?.waitForOtherAppInFront()
      }
      ShellRisk.READ, ShellRisk.CHANGE -> Unit
    }
  }

  private fun output(shown: String, result: ShellResult, find: String?): String {
    if (result.exitCode != 0) throw ToolFailure("\"$shown\" ${ShellOutput.FAILED} ${result.exitCode}): ${ShellOutput.failure(result.output)}")
    return ShellOutput.shown(result.output, find)
  }

  private fun suggestInstalled(missingPkg: String): String? {
    val tail = missingPkg.substringAfterLast('.').lowercase().takeIf { it.length >= 3 } ?: return null
    val pm = context.packageManager
    val match = pm.getInstalledApplications(0).firstOrNull { app ->
      val label = pm.getApplicationLabel(app).toString().lowercase()
      app.packageName.substringAfterLast('.').lowercase() == tail || label == tail || tail in label
    } ?: return null
    return "${pm.getApplicationLabel(match)} (${match.packageName})"
  }

  private fun markRawTap(command: List<String>) {
    val at = command.indexOfFirst { it.equals("tap", ignoreCase = true) }
    if (command.first() != "input" || at < 0) return
    val xPx = command.getOrNull(at + 1)?.toFloatOrNull() ?: return
    val yPx = command.getOrNull(at + 2)?.toFloatOrNull() ?: return
    ScreenService.current.value?.markTouch(xPx, yPx)
  }
}

private class InstalledPackages(private val context: Context) : PackageFacts {
  private val core: Set<String> by lazy { CORE_PACKAGES + setOfNotNull(context.packageName, ShizukuShell.SHIZUKU_PACKAGE, homePackage()) }

  override fun keepsPhoneWorking(packageName: String): Boolean = packageName in core

  override fun isPreinstalled(packageName: String): Boolean = try {
    context.packageManager.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
  } catch (_: PackageManager.NameNotFoundException) {
    false
  }

  override fun isInstalled(packageName: String): Boolean = try {
    context.packageManager.getPackageInfo(packageName, 0)
    true
  } catch (_: PackageManager.NameNotFoundException) {
    false
  }

  override fun isProgram(name: String): Boolean = PROGRAM_FOLDERS.any { File(it, name).exists() }

  private fun homePackage(): String? = context.packageManager
    .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
    ?.activityInfo?.packageName

  private companion object {
    val PROGRAM_FOLDERS = listOf("/system/bin", "/system/xbin", "/vendor/bin", "/product/bin", "/system_ext/bin", "/odm/bin", "/apex/com.android.runtime/bin", "/apex/com.android.art/bin")
    val CORE_PACKAGES = setOf(
      "android", "com.android.systemui", "com.android.phone", "com.android.settings", "com.android.providers.settings",
      "com.android.shell", "com.android.permissioncontroller", "com.google.android.permissioncontroller",
      "com.android.packageinstaller", "com.google.android.packageinstaller", "com.android.server.telecom",
      "com.android.providers.telephony", "com.miui.securitycenter",
    )
  }
}
