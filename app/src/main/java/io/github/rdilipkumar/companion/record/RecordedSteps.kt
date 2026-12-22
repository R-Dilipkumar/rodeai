package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.connectors.screen.WindowKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One thing the user did, in the order they did it. */
@Serializable
sealed interface RecordedStep

@Serializable
@SerialName("open")
data class OpenApp(val app: String) : RecordedStep

@Serializable
@SerialName("tap")
data class Tap(val spot: Spot, val hold: Boolean = false) : RecordedStep

@Serializable
@SerialName("type")
data class Type(val field: Spot, val text: String) : RecordedStep

/** The keyboard's own Search, Go or Enter key. */
@Serializable
@SerialName("enter")
data class Enter(val app: String) : RecordedStep

/** A password field: what went in was never read, so the user types it themselves each time. */
@Serializable
@SerialName("password")
data class Secret(val app: String) : RecordedStep

/** A tap nothing could name. It's shown and asked about, never guessed. */
@Serializable
@SerialName("unknown")
data class UnknownTap(val app: String, val maybe: Spot? = null) : RecordedStep

/** Puts touches, clicks, typing and screen changes together by time into the steps a person would list. */
class RecordedSteps(private val ownPackage: String, private val homePackages: Set<String>) {
  private class Timed(val atMs: Long, val step: RecordedStep)

  fun of(seen: List<Seen>): List<RecordedStep> {
    val inOrder = seen.sortedBy { it.atMs }
    val screens = inOrder.filterIsInstance<Showed>()
    val done = (taps(inOrder) + typing(inOrder) + enters(inOrder)).sortedBy { it.atMs }
    return withoutFieldTaps(withoutFlips(withOpens(withoutDetours(done, screens, backs(inOrder)), screens)))
  }

  /** Without the press on Stop in the notification shade. */
  fun withoutLastPress(seen: List<Seen>): List<Seen> {
    val last = seen.filter { it is Touched && it.under.window !in setOf(WindowKind.APP, WindowKind.KEYBOARD) || it is Clicked && it.spot.app == SHADE }.maxByOrNull { it.atMs } ?: return seen
    val pressAtMs = seen.filterIsInstance<Touched>().filter { it.atMs <= last.atMs }.maxOfOrNull { it.atMs }?.takeIf { last.atMs - it < CLICK_WAIT_MS } ?: last.atMs
    return seen.filterNot { (it is Touched || it is Clicked) && it.atMs >= pressAtMs }
  }

  /** When the user last did something that's part of the job, null when they did nothing. */
  fun lastAtMs(seen: List<Seen>): Long? = (taps(seen) + typing(seen) + enters(seen)).maxOfOrNull { it.atMs }

  private fun taps(seen: List<Seen>): List<Timed> {
    val clicks = seen.filterIsInstance<Clicked>().filter { it.spot.app != ownPackage }
    val touches = seen.filterIsInstance<Touched>()
    val used = mutableSetOf<Clicked>()
    val fromTouches = touches.mapIndexedNotNull { index, touch ->
      val until = minOf(touches.getOrNull(index + 1)?.atMs ?: Long.MAX_VALUE, touch.atMs + CLICK_WAIT_MS + (touch.heldMs ?: 0))
      val mine = clicks.filter { it.atMs in touch.atMs - CLOCK_SLACK_MS until until }
      used += mine
      val scrolled = seen.any { it is Scrolled && it.atMs in touch.atMs until minOf(until, touch.atMs + SCROLL_WAIT_MS) }
      val typedNext = seen.any { it is Typed && it.atMs in touch.atMs until minOf(until, touch.atMs + KEY_WAIT_MS) }
      tapOf(touch, mine, scrolled, typedNext)?.let { Timed(touch.atMs, it) }
    }
    val withoutTouch = clicks.filter { it !in used }
      .fold(listOf<Clicked>()) { kept, click -> if (kept.isNotEmpty() && click.atMs - kept.last().atMs < SAME_CLICK_MS) kept else kept + click }
      .map { Timed(it.atMs, Tap(it.spot, it.held)) }
    return fromTouches + withoutTouch
  }

  /** [typedNext]: text appeared right after, so a touch whose place isn't known was on the keyboard. */
  private fun tapOf(touch: Touched, clicks: List<Clicked>, scrolled: Boolean, typedNext: Boolean): RecordedStep? {
    val under = touch.under
    if (under.window == WindowKind.KEYBOARD || under.window == WindowKind.OVERLAY || under.app == ownPackage) return null
    if (under.password) return Secret(under.app)
    if (under.spot?.viewId in navigationButtons) return null
    if (clicks.isNotEmpty()) return Tap(bestOf(clicks, under.spot, touch.steady), clicks.any { it.held })
    if (under.window == null && typedNext) return null
    if (touch.movedPx != null && touch.movedPx > SWIPE_PX || touch.movedPx == null && scrolled) return null
    val spot = under.spot?.takeIf { it.label.isNotEmpty() || it.viewId.isNotEmpty() || it.beside.isNotEmpty() }
    return if (spot != null && touch.steady) Tap(spot, (touch.heldMs ?: 0) >= HOLD_MS) else UnknownTap(under.app, spot)
  }

  /** The click's own button, filled in from the screen copy when the event came without it. */
  private fun bestOf(clicks: List<Clicked>, copied: Spot?, steady: Boolean): Spot {
    val whole = clicks.firstOrNull { it.spot.viewId.isNotEmpty() || it.spot.kind.isNotEmpty() }?.spot
    if (copied == null) return whole ?: clicks.first().spot
    // All such a click says is what the button reads now: a switch just turned on says only ON.
    if (whole == null && steady && copied.label.isNotEmpty()) return copied
    val click = whole ?: clicks.first().spot
    val same = click.viewId.isNotEmpty() && click.viewId == copied.viewId || click.label.isEmpty() || copied.label.isEmpty() || click.label in copied.label || copied.label in click.label
    return if (same) copied.copy(label = copied.label.ifEmpty { click.label }) else click
  }

  /** Each stretch of typing in one field as one step with what was there at the end. */
  private fun typing(seen: List<Seen>): List<Timed> {
    val runs = mutableListOf<MutableList<Typed>>()
    var moved = false
    for (event in seen) {
      when (event) {
        is Showed -> moved = true
        is Touched -> if (event.under.window == WindowKind.APP && event.under.app != ownPackage) moved = true
        is Clicked -> if (event.spot.app != ownPackage) moved = true
        is Typed -> {
          if (event.field.app == ownPackage) continue
          val last = runs.lastOrNull()
          val lastField = last?.last()?.field
          val same = lastField != null && sameField(lastField, event.field) && !(moved && lastField.viewId.isEmpty())
          if (same) last += event else runs += mutableListOf(event)
          moved = false
        }
        is Scrolled -> Unit
      }
    }
    return runs.mapNotNull { run ->
      val text = run.last().text.ifBlank { run.lastOrNull { it.text.isNotBlank() }?.text }?.trim() ?: return@mapNotNull null
      Timed(run.first().atMs, Type(run.first().field, text))
    }
  }

  /** The last key after typing that typed nothing and brought something up was Enter, whatever the keyboard calls it. */
  private fun enters(seen: List<Seen>): List<Timed> {
    val typed = seen.filterIsInstance<Typed>().filter { it.field.app != ownPackage }
    val keys = seen.filterIsInstance<Touched>().filter { it.under.window == WindowKind.KEYBOARD }
    return keys.mapIndexedNotNull { index, key ->
      val before = typed.lastOrNull { it.atMs <= key.atMs } ?: return@mapIndexedNotNull null
      val typedIt = typed.any { it.atMs in key.atMs..key.atMs + KEY_WAIT_MS + (key.heldMs ?: 0) }
      val another = keys.getOrNull(index + 1)?.let { it.atMs - key.atMs < ENTER_WAIT_MS } ?: false
      val broughtUp = seen.any { (it is Showed || it is Scrolled) && it.atMs in key.atMs..key.atMs + ENTER_WAIT_MS }
      if (typedIt || another || !broughtUp) null else Timed(key.atMs, Enter(before.field.app))
    }
  }

  private fun sameField(a: Spot, b: Spot): Boolean = a.app == b.app && a.viewId == b.viewId && a.kind == b.kind

  /** When the user went back, by a swipe from the edge or the back button. */
  private fun backs(seen: List<Seen>): List<Long> = seen.filterIsInstance<Touched>()
    .filter { it.fromEdge && (it.movedPx ?: 0) > SWIPE_PX || it.under.spot?.viewId == BACK_BUTTON }.map { it.atMs }

  /** Drops what led away from a screen the user then went back to. */
  private fun withoutDetours(steps: List<Timed>, screens: List<Showed>, backs: List<Long>): List<Timed> {
    val kept = steps.toMutableList()
    for (backAtMs in backs) {
      val left = screens.lastOrNull { it.atMs <= backAtMs } ?: continue
      val shown = screens.firstOrNull { it.atMs in backAtMs..backAtMs + BACK_WAIT_MS } ?: continue
      if (shown.app == left.app && shown.name == left.name) continue
      val earlier = screens.lastOrNull { it.atMs < left.atMs && it.app == shown.app && it.name == shown.name } ?: continue
      kept.removeAll { it.atMs in earlier.atMs..backAtMs }
    }
    return kept
  }

  /** Finding an app on the home screen becomes opening that app, wherever its icon is next time. */
  private fun withOpens(steps: List<Timed>, screens: List<Showed>): List<RecordedStep> {
    val result = mutableListOf<RecordedStep>()
    var inApp: String? = null
    steps.forEachIndexed { index, timed ->
      val app = appOf(timed.step)
      if (app in homePackages) {
        if (steps.drop(index + 1).none { appOf(it.step) !in homePackages }) {
          screens.lastOrNull { it.atMs > timed.atMs && it.app !in homePackages && it.app != ownPackage }?.let { if (it.app != inApp) result += OpenApp(it.app); inApp = it.app }
        }
        return@forEachIndexed
      }
      if (inApp == null || steps.getOrNull(index - 1)?.let { appOf(it.step) in homePackages } == true && app != inApp) result += OpenApp(app)
      inApp = app
      result += timed.step
    }
    return result
  }

  /** A switch flipped back and forth counts for where it ended up: once, or not at all. */
  private fun withoutFlips(steps: List<RecordedStep>): List<RecordedStep> {
    val kept = mutableListOf<RecordedStep>()
    for (step in steps) {
      val last = kept.lastOrNull()
      val flipsBack = step is Tap && last is Tap && step.spot.toggle && last.spot.toggle && step.spot.app == last.spot.app && step.spot.label == last.spot.label
      if (flipsBack) kept.removeAt(kept.lastIndex) else kept += step
    }
    return kept
  }

  /** Tapping into a field and then typing in it is one step, unless there are more fields: then the tap says which one. */
  private fun withoutFieldTaps(steps: List<RecordedStep>): List<RecordedStep> {
    if (steps.filterIsInstance<Type>().map { it.field.app to it.field.viewId }.distinct().size > 1) return steps
    return steps.filterIndexed { index, step ->
      val next = steps.getOrNull(index + 1)
      !(step is Tap && next is Type && step.spot.viewId.isNotEmpty() && step.spot.viewId == next.field.viewId)
    }
  }

  private fun appOf(step: RecordedStep): String = when (step) {
    is OpenApp -> step.app
    is Tap -> step.spot.app
    is Type -> step.field.app
    is UnknownTap -> step.app
    is Secret -> step.app
    is Enter -> step.app
  }

  private companion object {
    const val SHADE = "com.android.systemui"
    const val CLICK_WAIT_MS = 1500L
    const val CLOCK_SLACK_MS = 40L
    const val SAME_CLICK_MS = 60L
    const val SCROLL_WAIT_MS = 700L
    const val KEY_WAIT_MS = 700L
    const val ENTER_WAIT_MS = 3000L
    const val HOLD_MS = 450L
    const val SWIPE_PX = 40
    const val BACK_WAIT_MS = 1500L
    const val BACK_BUTTON = "com.android.systemui:id/back"
    val navigationButtons = setOf(BACK_BUTTON, "com.android.systemui:id/home", "com.android.systemui:id/recent_apps", "com.android.systemui:id/home_handle")
  }
}
