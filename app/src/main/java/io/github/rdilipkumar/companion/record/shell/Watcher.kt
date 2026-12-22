package io.github.rdilipkumar.companion.record.shell

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.rdilipkumar.companion.connectors.screen.NodeCopy
import io.github.rdilipkumar.companion.connectors.screen.ScreenWindow
import io.github.rdilipkumar.companion.record.Clicked
import io.github.rdilipkumar.companion.record.Press
import io.github.rdilipkumar.companion.record.Scrolled
import io.github.rdilipkumar.companion.record.Seen
import io.github.rdilipkumar.companion.record.Showed
import io.github.rdilipkumar.companion.record.Spot
import io.github.rdilipkumar.companion.record.Spots
import io.github.rdilipkumar.companion.record.Touched
import io.github.rdilipkumar.companion.record.TouchReader
import io.github.rdilipkumar.companion.record.TouchScreen
import io.github.rdilipkumar.companion.record.Typed
import io.github.rdilipkumar.companion.record.UnderFinger
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Watches what the user does, in the shell, until its process is stopped: every tap with what was under it, what apps
 * say was pressed, what was typed (never in a password field) and which screens came up.
 */
class Watcher(private val eyes: ShellEyes, private val onSeen: (Seen) -> Unit) {
  private class Copy(val atMs: Long, val windows: List<ScreenWindow>)
  private class Pending(val under: UnderFinger, @Volatile var steady: Boolean, val fromEdge: Boolean = false)

  private val copier = Executors.newSingleThreadScheduledExecutor { job -> Thread(job, "record-copy") }

  /** The newest copies of the screen, newest first. */
  @Volatile private var copies: List<Copy> = emptyList()
  @Volatile private var copyPlanned = false
  @Volatile private var down: Pending? = null
  private var lastTyping: Pair<Spot, String>? = null

  /** Returns only when the touch screen can't be read any more. */
  fun run() {
    eyes.watch(::onEvent)
    planCopy(0)
    val listing = ProcessBuilder("getevent", "-pl").start().inputStream.bufferedReader().readText()
    val screen = TouchScreen.find(listing)
    if (screen == null) {
      // Apps still say what was pressed, so keep going with that.
      Thread.sleep(Long.MAX_VALUE)
      return
    }
    FileInputStream(screen.path).use { read(it, TouchReader({ _, x, y -> fingerDown(screen, x, y) }, { fingerUp(screen, it) })) }
  }

  private fun onEvent(event: AccessibilityEvent) {
    val app = event.packageName?.toString().orEmpty()
    when (event.eventType) {
      AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
        // An action is set when a service pressed it, not a finger.
        if (event.action == 0 && !event.isPassword) {
          onSeen(Clicked(event.eventTime, asItWas(event) ?: spotOf(event, app), event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED))
        }
      }
      AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ->
        if (!event.isPassword && event.source?.let(NodeCopy::isPassword) != true) {
          onSeen(Typed(event.eventTime, spotOf(event, app).copy(label = "", beside = emptyList()), event.text.joinToString(" ")))
        }
      AccessibilityEvent.TYPE_VIEW_SCROLLED -> onSeen(Scrolled(event.eventTime, app))
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> event.className?.toString()?.takeIf(::isScreen)?.let { onSeen(Showed(event.eventTime, app, it)) }
    }
    planCopy(COPY_GAP_MS)
  }

  /** A dialog or a screen of the app's own, not a list or a menu inside one. */
  private fun isScreen(className: String): Boolean = listOf("android.widget.", "android.view.", "android.inputmethodservice.", "androidx.", "android.support.")
    .none(className::startsWith)

  /** The pressed button as it read before the press: by the time the event comes, Start may already say Pause. */
  private fun asItWas(event: AccessibilityEvent): Spot? {
    val source = event.source ?: return null
    val before = copies.firstOrNull { it.atMs < event.eventTime } ?: return null
    val bounds = Rect().also(source::getBoundsInScreen)
    val spot = Spots.at(before.windows, bounds.centerX(), bounds.centerY()).spot ?: return null
    return spot.takeIf { it.viewId == source.viewIdResourceName.orEmpty() && it.kind == source.className?.toString().orEmpty().substringAfterLast('.') }
  }

  private fun spotOf(event: AccessibilityEvent, app: String): Spot {
    val said = event.text.filter { !it.isNullOrBlank() }.joinToString(" / ").ifEmpty { event.contentDescription?.toString().orEmpty() }
    val source = event.source ?: return Spot(app, said)
    val path = generateSequence(source, AccessibilityNodeInfo::getParent).take(MAX_PARENTS).mapNotNull(NodeCopy::of).toList().asReversed()
    if (path.isEmpty()) return Spot(app, said, source.viewIdResourceName.orEmpty(), source.className?.toString().orEmpty().substringAfterLast('.'))
    return Spots.spot(app, path).let { if (it.label.isEmpty()) it.copy(label = said) else it }
  }

  private fun planCopy(waitMs: Long) {
    if (copyPlanned) return
    copyPlanned = true
    copier.schedule({ copyPlanned = false; copyScreen() }, waitMs, TimeUnit.MILLISECONDS)
  }

  private fun copyScreen(): Copy? = try {
    Copy(SystemClock.uptimeMillis(), eyes.windows()).also { copy ->
      copies = (listOf(copy) + copies).take(COPIES_KEPT)
      noteTyping(copy)
    }
  } catch (e: RuntimeException) {
    // A window can close while it's being read; the next event copies again.
    System.err.println("The screen couldn't be copied: $e")
    null
  }

  /** Some apps that were open before the recording, like browsers, never report typing: their field shows it. */
  private fun noteTyping(copy: Copy) {
    val typing = Spots.typing(copy.windows)
    val before = lastTyping
    lastTyping = typing
    if (typing != null && before != null && typing.first == before.first && typing.second != before.second) onSeen(Typed(copy.atMs, typing.first, typing.second))
  }

  private fun fingerDown(screen: TouchScreen, x: Int?, y: Int?) {
    val before = copies.firstOrNull()
    if (x == null || y == null || before == null) {
      down = Pending(UnderFinger(null, "", null), steady = false)
      return
    }
    val shape = eyes.shape()
    val (xPx, yPx) = TouchReader.toPixel(screen, x, y, shape.widthPx, shape.heightPx, shape.quarterTurns)
    val pending = Pending(Spots.at(before.windows, xPx, yPx), steady = true, xPx < shape.edgePx || xPx >= shape.widthPx - shape.edgePx)
    down = pending
    copier.execute { copyScreen()?.let { pending.steady = Spots.at(it.windows, xPx, yPx) == pending.under } }
  }

  private fun fingerUp(screen: TouchScreen, press: Press) {
    val pending = down ?: return
    down = null
    val movedPx = eyes.shape().let { TouchReader.movedPx(screen, press, it.widthPx, it.heightPx, it.quarterTurns) }
    // After the copy made at the touch, so its answer is in.
    copier.execute { onSeen(Touched(press.downAtMs, pending.under, pending.steady, movedPx, press.heldMs, pending.fromEdge)) }
  }

  private fun read(stream: InputStream, reader: TouchReader) {
    val buffer = ByteArray(EVENT_BYTES * 64)
    var kept = 0
    while (true) {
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
    const val COPY_GAP_MS = 120L
    const val COPIES_KEPT = 4
    const val MAX_PARENTS = 4

    /** struct input_event on a 64-bit phone: two longs of time, two shorts, one int. */
    const val EVENT_BYTES = 24
  }
}
