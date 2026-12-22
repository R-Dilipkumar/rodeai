package io.github.rdilipkumar.companion.record

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The touch screen as `getevent -pl` lists it. [maxX] and [maxY] are its own units, not pixels. */
data class TouchScreen(val path: String, val maxX: Int, val maxY: Int) {
  companion object {
    /** The one marked as a screen you touch directly, else the first that reports fingers. */
    fun find(listing: String): TouchScreen? {
      val found = listing.split(Regex("(?=add device )")).mapNotNull { block ->
        fun number(axis: String) = Regex("$axis .*?max (\\d+)").find(block)?.groupValues?.get(1)?.toInt()
        val path = Regex("add device \\d+: (\\S+)").find(block)?.groupValues?.get(1)
        val x = number("ABS_MT_POSITION_X")
        val y = number("ABS_MT_POSITION_Y")
        if (path == null || x == null || y == null) null else ("INPUT_PROP_DIRECT" in block) to TouchScreen(path, x, y)
      }
      return (found.firstOrNull { it.first } ?: found.firstOrNull())?.second
    }
  }
}

/** One finger down and up again; [movedX] and [movedY] are in the touch screen's own units. */
data class Press(val downAtMs: Long, val heldMs: Long, val movedX: Int, val movedY: Int)

/** Follows the first finger through the kernel's touch events (multi-touch protocol B). */
class TouchReader(private val onDown: (atMs: Long, x: Int?, y: Int?) -> Unit, private val onPress: (Press) -> Unit) {
  // Kept between touches: the screen sends a position only when it differs from the last one.
  private var x: Int? = null
  private var y: Int? = null
  private var slot = 0
  private var downAtMs: Long? = null
  private var start: Pair<Int?, Int?>? = null
  private var lifted = false

  fun add(atMs: Long, type: Int, code: Int, value: Int) {
    if (type == EV_SYN && code == 0) return endOfReport(atMs)
    if (type != EV_ABS) return
    if (code == ABS_MT_SLOT) slot = value
    if (slot != 0) return
    when (code) {
      ABS_MT_POSITION_X -> x = value
      ABS_MT_POSITION_Y -> y = value
      ABS_MT_TRACKING_ID -> if (value >= 0) downAtMs = atMs else lifted = true
    }
  }

  private fun endOfReport(atMs: Long) {
    val down = downAtMs ?: run {
      // A finger that was already down when reading began: its lift must not end the next touch.
      lifted = false
      return
    }
    if (start == null) {
      start = x to y
      onDown(down, x, y)
    }
    if (!lifted) return
    val (fromX, fromY) = start ?: (x to y)
    onPress(Press(down, atMs - down, distance(fromX, x), distance(fromY, y)))
    downAtMs = null
    start = null
    lifted = false
  }

  private fun distance(from: Int?, to: Int?): Int = if (from == null || to == null) 0 else abs(to - from)

  companion object {
    /** How far the finger went, in pixels, on a screen that's [widthPx] by [heightPx] as it's turned now. */
    fun movedPx(screen: TouchScreen, press: Press, widthPx: Int, heightPx: Int, quarterTurns: Int): Int {
      val (acrossPx, downPx) = if (quarterTurns % 2 == 0) widthPx to heightPx else heightPx to widthPx
      return max(press.movedX.toLong() * acrossPx / (screen.maxX + 1), press.movedY.toLong() * downPx / (screen.maxY + 1)).toInt()
    }

    const val EV_SYN = 0
    const val EV_ABS = 3
    const val ABS_MT_SLOT = 0x2f
    const val ABS_MT_POSITION_X = 0x35
    const val ABS_MT_POSITION_Y = 0x36
    const val ABS_MT_TRACKING_ID = 0x39

    /**
     * A point in the touch screen's units as a pixel of the screen as it's turned now. The touch screen never turns;
     * [widthPx] and [heightPx] do. [quarterTurns] is Display.getRotation.
     */
    fun toPixel(screen: TouchScreen, x: Int, y: Int, widthPx: Int, heightPx: Int, quarterTurns: Int): Pair<Int, Int> {
      val across = x.toDouble() / (screen.maxX + 1)
      val down = y.toDouble() / (screen.maxY + 1)
      val (shareX, shareY) = when (quarterTurns) {
        1 -> down to 1 - across
        2 -> 1 - across to 1 - down
        3 -> 1 - down to across
        else -> across to down
      }
      return (shareX * widthPx).roundToInt().coerceIn(0, widthPx - 1) to (shareY * heightPx).roundToInt().coerceIn(0, heightPx - 1)
    }
  }
}
