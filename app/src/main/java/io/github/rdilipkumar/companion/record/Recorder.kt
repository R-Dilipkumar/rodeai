package io.github.rdilipkumar.companion.record

import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import io.github.rdilipkumar.companion.connectors.screen.ScreenWindow
import io.github.rdilipkumar.companion.connectors.screen.WindowKind
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private const val TAG = "Companion"

/**
 * Watches what the user does from [start] to [stop]: every tap with what was under it, what apps say was pressed, what
 * was typed (never in a password field) and which screens came up. Hands each thing to [onSeen] as it happens.
 */
class Recorder(
  private val service: ScreenService,
  private val withTouches: Boolean,
  private val onSeen: (Seen) -> Unit,
  /** Taps can't be read any more: from here on, one that its app doesn't report comes out as unknown. */
  private val onTouchesLost: (reason: String) -> Unit = {},
  private val onIncomingCall: () -> Unit = {},
) {
  private class Copy(val atMs: Long, val windows: List<ScreenWindow>)
  private class Pending(val under: UnderFinger, @Volatile var steady: Boolean, val fromEdge: Boolean = false)

  private val copier = Executors.newSingleThreadScheduledExecutor { job -> Thread(job, "record-copy") }
  private val audio = service.getSystemService(AudioManager::class.java)
  private val touches = RawTouches(service, ::fingerDown, ::fingerUp) { reason ->
    service.mainExecutor.execute {
      if (stopped) return@execute
      touchTimes.start()
      onTouchesLost(reason)
    }
  }
  private val touchTimes = TouchTimes(service) { atMs -> onSeen(Touched(atMs, UnderFinger(null, appInFront(), null), steady = false)) }
  /** The newest copies, newest first. */
  @Volatile private var copies: List<Copy> = emptyList()
  private val screen: Copy? get() = copies.firstOrNull()
  private var lastTyping: Pair<Spot, String>? = null
  @Volatile private var copyPlanned = false
  @Volatile private var stopped = false
  @Volatile private var down: Pending? = null

  private val callWatcher = AudioManager.OnModeChangedListener { mode ->
    when (mode) {
      AudioManager.MODE_IN_CALL -> onSeen(CallBegan(SystemClock.uptimeMillis()))
      AudioManager.MODE_RINGTONE -> onIncomingCall()
    }
  }

  fun start() {
    service.watch(::onEvent)
    audio.addOnModeChangedListener(service.mainExecutor, callWatcher)
    planCopy(0)
    if (withTouches) touches.start() else touchTimes.start()
  }

  fun stop() {
    stopped = true
    service.watch(null)
    audio.removeOnModeChangedListener(callWatcher)
    touches.stop()
    touchTimes.stop()
    copier.shutdown()
  }

  private fun onEvent(event: AccessibilityEvent) {
    val app = event.packageName?.toString().orEmpty()
    when (event.eventType) {
      AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
        // An action is set when an accessibility service pressed it, not a finger.
        if (event.action == 0 && !event.isPassword) {
          onSeen(Clicked(event.eventTime, asItWas(event) ?: spotOf(event, app), event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED))
        }
      }
      AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ->
        if (!event.isPassword && event.source?.isPassword != true) {
          onSeen(Typed(event.eventTime, spotOf(event, app).copy(label = "", beside = emptyList()), event.text.joinToString(" ")))
        }
      AccessibilityEvent.TYPE_VIEW_SCROLLED -> onSeen(Scrolled(event.eventTime, app))
      AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> event.className?.toString()?.takeIf(::isScreen)?.let { onSeen(Showed(event.eventTime, app, it)) }
    }
    planCopy(COPY_GAP_MS)
  }

  /** A dialog or a screen of the app's own, not a list or a menu inside one. */
  private fun isScreen(className: String): Boolean = !className.startsWith("android.widget.") && !className.startsWith("android.view.") &&
    !className.startsWith("android.inputmethodservice.") && !className.startsWith("androidx.") && !className.startsWith("android.support.")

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
    val path = generateSequence(source, AccessibilityNodeInfo::getParent).take(MAX_PARENTS).mapNotNull(service::copyOf).toList().asReversed()
    if (path.isEmpty()) return Spot(app, said, source.viewIdResourceName.orEmpty(), source.className.toString().substringAfterLast('.'))
    return Spots.spot(app, path).let { if (it.label.isEmpty()) it.copy(label = said) else it }
  }

  private fun planCopy(waitMs: Long) {
    if (copyPlanned || stopped) return
    copyPlanned = true
    onCopier(waitMs) {
      copyPlanned = false
      copyScreen()
    }
  }

  private fun onCopier(waitMs: Long, job: () -> Unit) {
    try {
      copier.schedule(job, waitMs, TimeUnit.MILLISECONDS)
    } catch (_: RejectedExecutionException) {
      // Stopped between the check and here: nothing left to copy for.
    }
  }

  private fun copyScreen(): Copy? = try {
    Copy(SystemClock.uptimeMillis(), service.copyWindows()).also { copy ->
      copies = (listOf(copy) + copies).take(COPIES_KEPT)
      noteTyping(copy)
    }
  } catch (e: RuntimeException) {
    // A window can close while it's being read; the next event copies again.
    Log.w(TAG, "The screen couldn't be copied", e)
    null
  }

  /** Some apps that were open before the recording, like browsers, never report typing: their field shows it. */
  private fun noteTyping(copy: Copy) {
    val typing = Spots.typing(copy.windows)
    val before = lastTyping
    lastTyping = typing
    if (typing != null && before != null && typing.first == before.first && typing.second != before.second) {
      onSeen(Typed(copy.atMs, typing.first, typing.second))
    }
  }

  private fun fingerDown(screen: TouchScreen, atMs: Long, x: Int?, y: Int?) {
    val before = this.screen
    if (x == null || y == null || before == null) {
      down = Pending(UnderFinger(null, "", null), steady = false)
      return
    }
    val (xPx, yPx) = pixel(screen, x, y)
    val pending = Pending(Spots.at(before.windows, xPx, yPx), steady = true, atBackEdge(xPx))
    down = pending
    onCopier(0) { copyScreen()?.let { pending.steady = Spots.at(it.windows, xPx, yPx) == pending.under } }
  }

  private fun fingerUp(screen: TouchScreen, press: Press) {
    val pending = down ?: return
    down = null
    val movedPx = bounds().let { TouchReader.movedPx(screen, press, it.width(), it.height(), quarterTurns()) }
    // After the copy made at the touch, so its answer is in.
    onCopier(0) { onSeen(Touched(press.downAtMs, pending.under, pending.steady, movedPx, press.heldMs, pending.fromEdge)) }
  }

  private fun atBackEdge(xPx: Int): Boolean {
    val metrics = service.getSystemService(WindowManager::class.java).maximumWindowMetrics
    val edges = metrics.windowInsets.getInsets(WindowInsets.Type.systemGestures())
    return xPx < edges.left || xPx >= metrics.bounds.width() - edges.right
  }

  private fun appInFront(): String = screen?.windows?.firstOrNull { it.kind == WindowKind.APP }?.packageName.orEmpty()

  private fun pixel(screen: TouchScreen, x: Int, y: Int): Pair<Int, Int> =
    bounds().let { TouchReader.toPixel(screen, x, y, it.width(), it.height(), quarterTurns()) }

  private fun quarterTurns(): Int = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).rotation

  private fun bounds() = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

  private companion object {
    const val COPY_GAP_MS = 120L
    const val COPIES_KEPT = 4
    const val MAX_PARENTS = 4
  }
}
