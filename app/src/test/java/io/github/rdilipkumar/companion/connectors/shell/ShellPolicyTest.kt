package io.github.rdilipkumar.companion.connectors.shell

import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellPolicyTest {
  private val packages = object : PackageFacts {
    override fun keepsPhoneWorking(packageName: String) = packageName in setOf("io.github.rdilipkumar.companion", "com.android.systemui")

    override fun isPreinstalled(packageName: String) = packageName == "com.android.chrome"
  }

  private fun risk(command: String): ShellRisk = ShellPolicy.judge(ShellPolicy.split(command), packages).risk

  private fun assertRisk(expected: ShellRisk, vararg commands: String) {
    commands.forEach { assertEquals(it, expected, risk(it)) }
  }

  @Test
  fun splitsWordsAndQuotes() {
    assertEquals(listOf("input", "text", "hello world"), ShellPolicy.split("input text \"hello world\""))
    assertEquals(listOf("am", "start", "-d", "https://x.com/?a=1&b=2"), ShellPolicy.split("am start -d 'https://x.com/?a=1&b=2'"))
  }

  @Test
  fun dropsAdbShellAndToybox() {
    assertEquals(listOf("dumpsys", "battery"), ShellPolicy.split("adb shell dumpsys battery"))
    assertEquals(listOf("ls", "/sdcard"), ShellPolicy.split("toybox ls /sdcard"))
  }

  @Test
  fun refusesChainsVariablesAndOpenQuotes() {
    listOf("dumpsys battery | grep level", "svc wifi disable; svc wifi enable", "ls > /sdcard/x", "echo \$HOME", "input text \"hi").forEach {
      assertThrows(it, ToolInputException::class.java) { ShellPolicy.split(it) }
    }
    assertThrows(ToolInputException::class.java) { ShellPolicy.split("adb shell") }
  }

  @Test
  fun readsRunAtOnce() {
    assertRisk(
      ShellRisk.READ,
      "dumpsys battery", "getprop ro.build.version.release", "settings get global airplane_mode_on", "pm list packages",
      "cmd wifi status", "cmd package list packages -3", "appops get com.android.chrome", "wm size", "df /data", "uptime",
      "logcat -d -t 50", "content query --uri content://settings/system",
    )
  }

  @Test
  fun changesRun() {
    assertRisk(
      ShellRisk.CHANGE,
      "settings put system screen_off_timeout 120000", "svc nfc enable", "cmd notification set_dnd priority",
      "input keyevent KEYCODE_MEDIA_PLAY_PAUSE", "input keyevent 87", "am start -n com.android.chrome/com.google.android.apps.chrome.Main",
      "am force-stop com.instagram.android", "cmd media_session dispatch pause", "monkey -p com.android.chrome 1",
    )
  }

  @Test
  fun riskyOnesAskFirst() {
    assertRisk(
      ShellRisk.DANGER,
      "pm clear com.example.notes", "pm uninstall com.example.notes", "pm clear com.android.chrome", "pm disable-user com.android.chrome",
      "rm /sdcard/Download/a.txt",
      "input tap 500 800", "input text hello", "input keyevent 66", "appops set com.example.notes CAMERA deny",
      "am start -a android.intent.action.CALL -d tel:123", "svc power reboot", "reboot", "settings delete global foo",
      "wm density 300", "sh -c ls", "pm grant com.example.notes android.permission.CAMERA", "frobnicate --now",
      "settings put secure enabled_accessibility_services com.example/.Service", "monkey -p com.android.chrome 500",
    )
  }

  @Test
  fun worstOnesNeverRun() {
    assertRisk(
      ShellRisk.BLOCKED,
      "settings put global adb_enabled 0", "cmd settings put global development_settings_enabled 0", "locksettings clear --old 1234",
      "cmd lock_settings set-pin 0000", "pm uninstall --user 0 com.android.systemui", "pm disable-user io.github.rdilipkumar.companion",
      "am force-stop io.github.rdilipkumar.companion", "am broadcast -a android.intent.action.MASTER_CLEAR", "rm -rf /sdcard/",
      "rm -rf /", "kill 1234", "settings put global package_verifier_enable 0",
    )
  }

  @Test
  fun reviewedLoopholesAreClosed() {
    assertRisk(
      ShellRisk.BLOCKED,
      "settings put --user 0 global adb_enabled 0", "cmd settings put --user 0 global adb_enabled 0", "rm -rf /sdcard/.",
      "rm -rf sdcard", "rm -rf //sdcard", "rm -rf /storage/emulated/0/../0",
    )
    assertRisk(ShellRisk.DANGER, "cmd power reboot", "cmd power shutdown", "svc usb setFunctions none")
    assertRisk(ShellRisk.CHANGE, "cmd power set-mode 1")
  }

  @Test
  fun commandsThatCantBeCheckedAlwaysAsk() {
    listOf("sh -c ls", "content insert --uri content://settings/global", "setprop debug.x 1", "frobnicate").forEach {
      assertTrue(it, ShellPolicy.judge(ShellPolicy.split(it), packages).alwaysAsk)
    }
    // Deleting an app's data can't be undone, so it asks even with asking switched off.
    assertTrue(ShellPolicy.judge(ShellPolicy.split("pm clear com.example.notes"), packages).alwaysAsk)
  }

  @Test
  fun theSameServiceUnderAnotherNameGetsTheSameRule() {
    fun risk(command: String) = ShellPolicy.judge(ShellPolicy.split(command), packages).risk
    assertEquals(ShellRisk.DANGER, risk("cmd input tap 500 900"))
    assertEquals(ShellRisk.DANGER, risk("cmd window density 200"))
    assertEquals(ShellRisk.READ, risk("cmd window size"))
    assertEquals(ShellRisk.CHANGE, risk("dumpsys battery set level 5"))
    assertEquals(ShellRisk.READ, risk("dumpsys battery"))
    assertEquals(ShellRisk.DANGER, risk("svc wifi disable"))
    assertEquals(ShellRisk.DANGER, risk("cmd wifi set-wifi-enabled disabled"))
    assertEquals(ShellRisk.DANGER, risk("cmd connectivity airplane-mode enable"))
    assertEquals(ShellRisk.CHANGE, risk("svc wifi enable"))
    assertTrue(ShellPolicy.judge(ShellPolicy.split("rm /sdcard/Download/a.txt"), packages).alwaysAsk)
  }

  @Test
  fun unknownPartsOfAndroidAlwaysAsk() {
    assertRisk(ShellRisk.BLOCKED, "cmd -w lock_settings set-pin 1234", "cmd -w settings put global adb_enabled 0", "cmd testharness enable", "am broadcast 'intent:#Intent;action=android.intent.action.MASTER_CLEAR;end'")
    listOf(
      "cmd notification allow_listener com.evil/.Listener", "cmd input_method set com.evil/.Keyboard", "cmd telecom set-default-dialer com.evil", "cmd device_config put x y z",
      "settings put secure default_input_method com.evil/.Keyboard", "settings put global http_proxy 1.2.3.4:8080", "settings put global private_dns_specifier evil.example",
      "truncate -s 0 /sdcard/a.md", "cp /dev/null /sdcard/a.md", "mv /sdcard/a /sdcard/b", "logcat -d -f /sdcard/a.md", "logcat -d -Df /sdcard/a.md", "/data/local/tmp/ls",
      "monkey -p com.android.settings -f /sdcard/a.txt 1", "screencap -p /sdcard/a.xlsx", "cmd wifi forget-network 3",
    ).forEach { assertTrue(it, ShellPolicy.judge(ShellPolicy.split(it), packages).let { v -> v.risk == ShellRisk.DANGER && v.alwaysAsk }) }
    assertRisk(ShellRisk.DANGER, "am start 'intent:123#Intent;scheme=tel;action=android.intent.action.CALL;end'")
    assertRisk(ShellRisk.CHANGE, "cmd statusbar expand-notifications", "cmd audio set-ringer-mode SILENT", "cmd location set-location-enabled true", "monkey -p com.android.chrome -c android.intent.category.LAUNCHER 1")
    assertRisk(ShellRisk.DANGER, "am stack remove 4", "am task lock 3")
    assertRisk(ShellRisk.READ, "find /sdcard/Download -name '*.pdf' -mtime -7", "sort -t, -k2 -n /sdcard/a", "sed -n '1,3p' /sdcard/a")
    listOf("find /sdcard/Download -name '*.pdf' -delete", "sort -o /sdcard/a /sdcard/b").forEach { assertTrue(it, ShellPolicy.judge(ShellPolicy.split(it), packages).alwaysAsk) }
    assertRisk(ShellRisk.READ, "/system/bin/ls /sdcard", "cmd device_config list")
  }

  @Test
  fun cuttingTheInternetAsksFirst() {
    assertRisk(
      ShellRisk.DANGER,
      "svc data disable", "cmd phone data disable", "cmd connectivity stop-tethering wifi",
      "settings put global airplane_mode_on 1", "settings put global mobile_data 0",
    )
    assertRisk(ShellRisk.CHANGE, "cmd notification set_dnd off", "svc wifi enable", "cmd uimode night yes", "am force-stop com.example.app")
  }

  @Test
  fun onlyHarmlessSwitchesWorkLocked() {
    listOf("cmd notification set_dnd off", "svc wifi enable", "adb shell svc bluetooth disable", "cmd audio set-ringer-mode SILENT")
      .forEach { assertTrue(it, ShellPolicy.isQuickSwitch(it)) }
    listOf("svc wifi disable", "svc data disable", "am force-stop com.example.app", "cmd notification allow_dnd com.example.app", "pm uninstall x", "", "svc", "svc wifi enable\nmonkey -p com.android.chrome 1")
      .forEach { assertFalse(it, ShellPolicy.isQuickSwitch(it)) }
  }

  @Test
  fun neverEndingCommandsAreRefused() {
    assertThrows(ToolInputException::class.java) { ShellPolicy.judge(listOf("logcat"), packages) }
    assertThrows(ToolInputException::class.java) { ShellPolicy.judge(listOf("top"), packages) }
  }

  @Test
  fun outputIsFilteredAndCut() {
    val battery = "Current Battery Service state:\n  AC powered: false\n  level: 81\n  temperature: 352"
    assertEquals("level: 81", ShellOutput.shown(battery, "LEVEL"))
    assertEquals("No output line contains \"voltage\".", ShellOutput.shown(battery, "voltage"))
    assertEquals(ShellOutput.DONE, ShellOutput.shown("  \n", null))
    val long = "x".repeat(ShellOutput.MAX_CHARS + 10)
    assertTrue(ShellOutput.shown(long, null).endsWith("10 more characters cut. Use find to keep only the lines you need."))
  }

  @Test
  fun forceStopReportsMissingPackages() {
    val installed = object : PackageFacts by packages {
      override fun isInstalled(packageName: String) = packageName == "com.google.android.deskclock"
    }
    assertEquals("com.android.clock", ShellPolicy.missingStopPackage(listOf("am", "force-stop", "com.android.clock"), installed))
    assertEquals("com.android.clock", ShellPolicy.missingStopPackage(listOf("cmd", "activity", "force-stop", "com.android.clock"), installed))
    assertEquals("Clock", ShellPolicy.missingStopPackage(listOf("am", "force-stop", "Clock"), installed))
    assertNull(ShellPolicy.missingStopPackage(listOf("am", "force-stop", "com.google.android.deskclock"), installed))
    assertNull(ShellPolicy.missingStopPackage(listOf("cmd", "activity", "force-stop", "com.google.android.deskclock"), installed))
    assertNull(ShellPolicy.missingStopPackage(listOf("am", "start", "com.android.clock"), installed))
  }

  @Test
  fun failureNamesTheHyperOsSwitch() {
    val failure = ShellOutput.failure("java.lang.SecurityException: Injecting input events requires the caller to have the INJECT_EVENTS permission")
    assertTrue(failure.contains("USB debugging (Security settings)"))
    assertEquals("Unknown command", ShellOutput.failure("Unknown command\n"))
  }
}
