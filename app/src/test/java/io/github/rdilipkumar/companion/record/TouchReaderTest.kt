package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.record.TouchReader.Companion.ABS_MT_POSITION_X
import io.github.rdilipkumar.companion.record.TouchReader.Companion.ABS_MT_POSITION_Y
import io.github.rdilipkumar.companion.record.TouchReader.Companion.ABS_MT_SLOT
import io.github.rdilipkumar.companion.record.TouchReader.Companion.ABS_MT_TRACKING_ID
import io.github.rdilipkumar.companion.record.TouchReader.Companion.EV_ABS
import io.github.rdilipkumar.companion.record.TouchReader.Companion.EV_SYN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchReaderTest {
  private val downs = mutableListOf<Triple<Long, Int?, Int?>>()
  private val presses = mutableListOf<Press>()
  private val reader = TouchReader({ atMs, x, y -> downs += Triple(atMs, x, y) }, { presses += it })
  private val phone = TouchScreen("/dev/input/event3", 121999, 271199)

  private fun report(atMs: Long, vararg events: Pair<Int, Int>) {
    events.forEach { (code, value) -> reader.add(atMs, EV_ABS, code, value) }
    reader.add(atMs, EV_SYN, 0, 0)
  }

  @Test
  fun `a tap, with a position that did not change not sent again`() {
    report(1000, ABS_MT_TRACKING_ID to 7, ABS_MT_POSITION_X to 500, ABS_MT_POSITION_Y to 900)
    report(1080, ABS_MT_TRACKING_ID to -1)
    report(2000, ABS_MT_TRACKING_ID to 8, ABS_MT_POSITION_X to 700)
    report(2050, ABS_MT_TRACKING_ID to -1)
    assertEquals(listOf(Triple(1000L, 500, 900), Triple(2000L, 700, 900)), downs)
    assertEquals(listOf(Press(1000, 80, 0, 0), Press(2000, 50, 0, 0)), presses)
  }

  @Test
  fun `a position the screen never sent is unknown, not zero`() {
    report(1000, ABS_MT_TRACKING_ID to 7, ABS_MT_POSITION_X to 500)
    assertEquals(Triple(1000L, 500, null), downs.single())
  }

  @Test
  fun `a second finger does not disturb the first`() {
    report(1000, ABS_MT_TRACKING_ID to 7, ABS_MT_POSITION_X to 500, ABS_MT_POSITION_Y to 900)
    report(1020, ABS_MT_SLOT to 1, ABS_MT_TRACKING_ID to 8, ABS_MT_POSITION_X to 90000, ABS_MT_POSITION_Y to 10)
    report(1040, ABS_MT_TRACKING_ID to -1)
    report(1100, ABS_MT_SLOT to 0, ABS_MT_TRACKING_ID to -1)
    assertEquals(1, downs.size)
    assertEquals(listOf(Press(1000, 100, 0, 0)), presses)
  }

  @Test
  fun `a swipe says how far it went`() {
    report(1000, ABS_MT_TRACKING_ID to 7, ABS_MT_POSITION_X to 60000, ABS_MT_POSITION_Y to 200000)
    report(1100, ABS_MT_POSITION_Y to 100000)
    report(1200, ABS_MT_TRACKING_ID to -1)
    assertEquals(1000, TouchReader.movedPx(phone, presses.single(), 1220, 2712, 0))
    assertEquals(1000, TouchReader.movedPx(phone, presses.single(), 2712, 1220, 1))
  }

  @Test
  fun `a point follows the screen as it turns`() {
    fun at(width: Int, height: Int, turns: Int) = TouchReader.toPixel(phone, 10000, 20000, width, height, turns)
    assertEquals(100 to 200, at(1220, 2712, 0))
    assertEquals(200 to 1120, at(2712, 1220, 1))
    assertEquals(1120 to 2512, at(1220, 2712, 2))
    assertEquals(2512 to 100, at(2712, 1220, 3))
  }

  @Test
  fun `the touch screen is the device marked as one`() {
    val listing = """
      |add device 1: /dev/input/event1
      |  name:     "pen"
      |    ABS (0003): ABS_MT_POSITION_X     : value 0, min 0, max 100, fuzz 0, flat 0, resolution 0
      |                ABS_MT_POSITION_Y     : value 0, min 0, max 200, fuzz 0, flat 0, resolution 0
      |  input props:
      |    <none>
      |add device 2: /dev/input/event3
      |  name:     "touch"
      |    ABS (0003): ABS_MT_POSITION_X     : value 0, min 0, max 121999, fuzz 0, flat 0, resolution 0
      |                ABS_MT_POSITION_Y     : value 0, min 0, max 271199, fuzz 0, flat 0, resolution 0
      |  input props:
      |    INPUT_PROP_DIRECT
    """.trimMargin()
    assertEquals(phone, TouchScreen.find(listing))
    assertNull(TouchScreen.find("add device 1: /dev/input/event0\n  name: \"buttons\""))
  }
}
