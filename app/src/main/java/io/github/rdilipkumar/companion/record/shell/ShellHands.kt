package io.github.rdilipkumar.companion.record.shell

import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import io.github.rdilipkumar.companion.connectors.screen.ScreenNode
import io.github.rdilipkumar.companion.connectors.screen.ScreenWindow
import io.github.rdilipkumar.companion.connectors.screen.WindowKind
import io.github.rdilipkumar.companion.record.FrontScreen
import io.github.rdilipkumar.companion.record.Seen
import io.github.rdilipkumar.companion.record.Spot
import io.github.rdilipkumar.companion.record.Spots
import kotlin.system.exitProcess
import kotlinx.serialization.json.Json

/**
 * The part of this app that runs in the shell, started through Shizuku with the app's own APK:
 * `CLASSPATH=<apk> app_process / …ShellHands watch | screen | press <words or spot> [x y] | type <text> | enter`.
 * Prints its answer, and ends with 1 when it couldn't do what was asked.
 */
object ShellHands {
  private const val FIND_MS = 6000L
  private const val LOOK_AGAIN_MS = 250L
  private const val SCROLLS = 6
  private const val AFTER_SCROLL_MS = 700L
  private const val MAX_WORDS = 40
  private const val SCREEN_WAIT_MS = 1500L
  private const val SCREEN_POLL_MS = 100L

  @JvmStatic
  fun main(arguments: Array<String>) {
    val done = try {
      run(arguments.toList())
    } catch (e: ReflectiveOperationException) {
      println("This phone doesn't let the shell read the screen: ${(e.cause ?: e).message}")
      false
    }
    System.out.flush()
    exitProcess(if (done) 0 else 1)
  }

  private fun run(arguments: List<String>): Boolean {
    val eyes = ShellEyes()
    return when (arguments.firstOrNull()) {
      "watch" -> {
        Watcher(eyes) { seen -> synchronized(System.out) { println(Json.encodeToString(Seen.serializer(), seen)) } }.run()
        true
      }
      "screen" -> {
        println(Json.encodeToString(FrontScreen.serializer(), frontWhenReady(eyes)))
        true
      }
      "press" -> press(eyes, arguments.drop(1))
      "type" -> type(eyes, arguments.drop(1).joinToString(" "))
      "enter" -> enter(eyes)
      else -> {
        println("Unknown: ${arguments.joinToString(" ")}")
        false
      }
    }
  }

  /** Right after UiAutomation connects, Android may briefly report no windows; poll briefly before returning empty. */
  private fun frontWhenReady(eyes: ShellEyes): FrontScreen {
    val giveUpAt = SystemClock.uptimeMillis() + SCREEN_WAIT_MS
    var now = front(eyes.windows())
    while (now.app.isEmpty() && now.words.isEmpty() && SystemClock.uptimeMillis() < giveUpAt) {
      Thread.sleep(SCREEN_POLL_MS)
      now = front(eyes.windows())
    }
    return now
  }

  private fun front(windows: List<ScreenWindow>): FrontScreen {
    val window = windows.firstOrNull { it.kind == WindowKind.APP }
    return FrontScreen(window?.packageName.orEmpty(), window?.root?.let(Spots::words).orEmpty().take(MAX_WORDS))
  }

  private fun press(eyes: ShellEyes, arguments: List<String>): Boolean {
    val said = arguments.firstOrNull().orEmpty()
    val wanted = if (said.startsWith("{")) Json.decodeFromString(Spot.serializer(), said) else Spot(label = said)
    val at = arguments.getOrNull(1)?.toIntOrNull()?.let { x -> arguments.getOrNull(2)?.toIntOrNull()?.let { y -> x to y } }
    var scrolls = 0
    val giveUpAt = SystemClock.uptimeMillis() + FIND_MS
    while (true) {
      val windows = eyes.windows()
      Spots.find(windows, wanted, at)?.let { found ->
        if (!Spots.isRiskier(found, wanted.label)) return pressNode(eyes, found, wanted)
        println("Not on the screen: ${wanted.label.ifEmpty { wanted.viewId }}. In its place is ${Spots.nameOf(found)}, which wasn't pressed.")
        return false
      }
      if (SystemClock.uptimeMillis() < giveUpAt - (SCROLLS - scrolls) * AFTER_SCROLL_MS) {
        Thread.sleep(LOOK_AGAIN_MS)
        continue
      }
      if (scrolls++ >= SCROLLS || !scroll(windows)) {
        println("Not on the screen: ${wanted.label.ifEmpty { wanted.viewId }}. It shows: ${front(windows).words.take(12).joinToString()}")
        return false
      }
      Thread.sleep(AFTER_SCROLL_MS)
    }
  }

  private fun pressNode(eyes: ShellEyes, found: ScreenNode, wanted: Spot): Boolean {
    val node = found.handle as AccessibilityNodeInfo
    val name = wanted.label.ifEmpty { wanted.viewId }
    val box = found.bounds
    val pressed = node.performAction(AccessibilityNodeInfo.ACTION_CLICK) || (box != null && eyes.tap((box.left + box.right) / 2, (box.top + box.bottom) / 2))
    println(if (pressed) "Pressed $name." else "Pressing $name didn't work.")
    return pressed
  }

  private fun scroll(windows: List<ScreenWindow>): Boolean {
    fun lists(node: ScreenNode): List<ScreenNode> = (if (node.scrollable) listOf(node) else emptyList()) + node.children.flatMap(::lists)
    val list = windows.filter { it.kind == WindowKind.APP }.mapNotNull { it.root }.flatMap(::lists).maxByOrNull { it.bounds?.area ?: 0 } ?: return false
    return (list.handle as AccessibilityNodeInfo).performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
  }

  /** The keyboard's Search, Go or Enter, on the field being typed in. */
  private fun enter(eyes: ShellEyes): Boolean {
    val field = eyes.windows().filter { it.kind == WindowKind.APP }.mapNotNull { it.root }.flatMap(::fields).let { all -> all.firstOrNull { it.focused } ?: all.singleOrNull() }
    val pressed = field != null && (field.handle as AccessibilityNodeInfo).performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    println(if (pressed) "Pressed Enter." else "Enter didn't work here.")
    return pressed
  }

  private fun type(eyes: ShellEyes, text: String): Boolean {
    val giveUpAt = SystemClock.uptimeMillis() + FIND_MS
    while (SystemClock.uptimeMillis() < giveUpAt) {
      val windows = eyes.windows().filter { it.kind == WindowKind.APP }
      val fields = windows.mapNotNull { it.root }.flatMap(::fields)
      val field = fields.firstOrNull { it.focused } ?: fields.singleOrNull()
      if (field != null && field.password) {
        println("That's a password field, so nothing was typed.")
        return false
      }
      if (field != null) {
        val value = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val typed = (field.handle as AccessibilityNodeInfo).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)
        println(if (typed) "Typed $text." else "Typing didn't work.")
        return typed
      }
      Thread.sleep(LOOK_AGAIN_MS)
    }
    println("There's no field to type in.")
    return false
  }

  private fun fields(node: ScreenNode): List<ScreenNode> = (if (node.editable) listOf(node) else emptyList()) + node.children.flatMap(::fields)
}
