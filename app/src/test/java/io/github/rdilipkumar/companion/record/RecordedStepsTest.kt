package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.connectors.screen.Box
import io.github.rdilipkumar.companion.connectors.screen.ScreenNode
import io.github.rdilipkumar.companion.connectors.screen.ScreenWindow
import io.github.rdilipkumar.companion.connectors.screen.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordedStepsTest {
  private val home = "com.example.home"
  private val dialer = "com.example.dialer"
  private val own = "com.example.rodeai"
  private val steps = RecordedSteps(own, setOf(home))

  private fun spot(label: String, app: String = dialer, id: String = "") = Spot(app, label, id, "TextView")

  private fun touch(atMs: Long, spot: Spot?, window: WindowKind = WindowKind.APP, steady: Boolean = true, movedPx: Int? = 0, password: Boolean = false) =
    Touched(atMs, UnderFinger(window, spot?.app ?: dialer, spot, password), steady, movedPx)

  @Test
  fun `a switch is named by what it switches, not by ON`() {
    val switch = spot("Dark theme", id = "$dialer:id/switch")
    assertEquals(Tap(switch), steps.of(listOf(touch(1000, switch), Clicked(1300, Spot(dialer, "ON")))).last())
  }

  @Test
  fun `stopping in the notification shade isn't part of the job`() {
    val shade = "com.android.systemui"
    val job = listOf(touch(1000, spot("Dark theme")), Clicked(1060, spot("Dark theme")))
    val stop = listOf(touch(5000, spot("Stop", shade), WindowKind.SYSTEM), Clicked(5040, spot("Stop", shade)))
    assertEquals(job, steps.withoutLastPress(job + stop))
    assertEquals(job, steps.withoutLastPress(job))
  }

  @Test
  fun `calling someone by hand reads as the steps a person would list`() {
    val search = spot("Search contacts", id = "$dialer:id/search")
    val field = spot("Search contacts", id = "$dialer:id/field")
    val seen = listOf(
      Showed(0, home, "Home"),
      touch(1000, spot("Phone", home)),
      Showed(1300, dialer, "Main"),
      touch(3000, search),
      Clicked(3060, search),
      touch(4000, null, WindowKind.KEYBOARD),
      Typed(4050, field, "m"),
      touch(4200, null, WindowKind.KEYBOARD),
      Typed(4250, field, "mo"),
      touch(4400, null, WindowKind.KEYBOARD),
      Typed(4450, field, "mom"),
      touch(6000, spot("Mom / Mobile +1 555 010 0002")),
      Showed(6300, dialer, "Contact"),
      touch(8000, spot("Call Mom")),
    )
    assertEquals(
      listOf(OpenApp(dialer), Tap(search), Type(field, "mom"), Tap(spot("Mom / Mobile +1 555 010 0002")), Tap(spot("Call Mom"))),
      steps.of(seen),
    )
  }

  @Test
  fun `keyboard and own button touches leave no step, a password only says there was one`() {
    val seen = listOf(
      touch(1000, null, WindowKind.KEYBOARD),
      touch(2000, spot("Stop", own), WindowKind.OVERLAY),
      touch(3000, null, password = true),
      touch(3500, null, WindowKind.KEYBOARD),
    )
    assertEquals(listOf(OpenApp(dialer), Secret(dialer)), steps.of(seen))
  }

  @Test
  fun `a tap nothing can name is unknown, not guessed`() {
    val onMovingList = touch(1000, spot("Mom"), steady = false)
    val onNothing = touch(3000, null)
    assertEquals(listOf(OpenApp(dialer), UnknownTap(dialer, spot("Mom")), UnknownTap(dialer)), steps.of(listOf(onMovingList, onNothing)))
  }

  @Test
  fun `a click names the tap even when the list was moving`() {
    val seen = listOf(touch(1000, spot("Dad"), steady = false), Clicked(1080, spot("Mom", id = "$dialer:id/row")))
    assertEquals(listOf(OpenApp(dialer), Tap(spot("Mom", id = "$dialer:id/row"))), steps.of(seen))
  }

  @Test
  fun `a click with no button of its own takes it from the screen copy`() {
    val row = spot("Wi-Fi / Off", id = "$dialer:id/row")
    val seen = listOf(touch(1000, row), Clicked(1080, Spot(dialer, "Wi-Fi")))
    assertEquals(listOf(OpenApp(dialer), Tap(row)), steps.of(seen))
  }

  @Test
  fun `swipes are not taps`() {
    val seen = listOf(touch(1000, spot("Mom"), movedPx = 600), touch(2000, spot("Mom"), movedPx = null), Scrolled(2200, dialer))
    assertEquals(emptyList<RecordedStep>(), steps.of(seen))
  }

  @Test
  fun `opening the wrong person and going back is dropped`() {
    val seen = listOf(
      Showed(0, dialer, "Main"),
      touch(1000, spot("Mom / friend")),
      Showed(1300, dialer, "Contact"),
      Touched(2700, UnderFinger(WindowKind.APP, dialer, spot("Mom / friend")), movedPx = 400, fromEdge = true),
      Showed(3000, dialer, "Main"),
      touch(4000, spot("Mom / mine")),
      Showed(4300, dialer, "Contact"),
      touch(5000, spot("Call")),
    )
    assertEquals(listOf(OpenApp(dialer), Tap(spot("Mom / mine")), Tap(spot("Call"))), steps.of(seen))
  }

  @Test
  fun `a screen that closes by itself after saving keeps its steps`() {
    val seen = listOf(
      Showed(0, dialer, "List"),
      touch(1000, spot("Add")),
      Showed(1300, dialer, "Editor"),
      touch(2000, spot("Save")),
      Showed(2200, dialer, "Saving"),
      Showed(3500, dialer, "List"),
    )
    assertEquals(listOf(OpenApp(dialer), Tap(spot("Add")), Tap(spot("Save"))), steps.of(seen))
  }

  @Test
  fun `without places, a touch that typed was the keyboard and any other is unknown`() {
    fun somewhere(atMs: Long) = Touched(atMs, UnderFinger(null, dialer, null), steady = false)
    val field = spot("", id = "$dialer:id/field")
    val seen = listOf(somewhere(1000), Typed(1100, field, "mom"), somewhere(3000), somewhere(5000), Clicked(5100, spot("Call")))
    assertEquals(listOf(OpenApp(dialer), Type(field, "mom"), UnknownTap(dialer), Tap(spot("Call"))), steps.of(seen))
  }

  @Test
  fun `a switch flipped back and forth counts once, a button pressed three times counts three times`() {
    val switch = spot("Dark theme").copy(toggle = true)
    val more = spot("Add 1 minute")
    fun presses(of: Spot, times: Int) = steps.of((1..times).map { touch(it * 1000L, of) })
    assertEquals(listOf(OpenApp(dialer), Tap(switch)), presses(switch, 3))
    assertEquals(listOf(OpenApp(dialer)), presses(switch, 2))
    assertEquals(listOf(OpenApp(dialer), Tap(more), Tap(more), Tap(more)), presses(more, 3))
  }

  @Test
  fun `a switch is named by its row, not by ON or OFF`() {
    val switch = ScreenNode(text = "ON", checkable = true, clickable = true, className = "android.widget.Switch", bounds = Box(900, 0, 1000, 100))
    val row = ScreenNode(bounds = Box(0, 0, 1000, 100), children = listOf(ScreenNode(text = "Use location", bounds = Box(0, 0, 800, 100)), switch))
    val spot = Spots.at(listOf(ScreenWindow(dialer, null, WindowKind.APP, Box(0, 0, 1000, 2000), row)), 950, 50).spot
    assertEquals(Spot(dialer, "Use location", kind = "Switch", toggle = true), spot)
  }

  @Test
  fun `the key that typed nothing and brought up a page was Enter`() {
    val bar = spot("", id = "$dialer:id/url")
    fun key(atMs: Long) = touch(atMs, null, WindowKind.KEYBOARD)
    val typed = listOf(key(1000), Typed(1050, bar, "a"), key(1400), Typed(1450, bar, "ab"))
    assertEquals(listOf(OpenApp(dialer), Type(bar, "ab"), Enter(dialer)), steps.of(typed + key(3000) + Showed(3600, dialer, "Page")))
    assertEquals(listOf(OpenApp(dialer), Type(bar, "ab")), steps.of(typed + key(3000)))
  }

  @Test
  fun `clicks alone still make steps when no touches could be read`() {
    val seen = listOf(Clicked(1000, spot("Search")), Clicked(1020, spot("Search row")), Clicked(3000, spot("Mom")))
    assertEquals(listOf(OpenApp(dialer), Tap(spot("Search")), Tap(spot("Mom"))), steps.of(seen))
  }

  @Test
  fun `the smallest thing that can be pressed is what was under the finger`() {
    val call = ScreenNode(description = "Call Mom", clickable = true, className = "android.widget.ImageButton", bounds = Box(900, 100, 1000, 200))
    val name = ScreenNode(text = "Mom", bounds = Box(0, 100, 800, 150))
    val number = ScreenNode(text = "+1 555 010 0002", bounds = Box(0, 150, 800, 200))
    val row = ScreenNode(clickable = true, className = "android.view.ViewGroup", bounds = Box(0, 100, 1000, 200), children = listOf(name, number, call))
    val windows = listOf(ScreenWindow(dialer, null, WindowKind.APP, Box(0, 0, 1000, 2000), ScreenNode(bounds = Box(0, 0, 1000, 2000), children = listOf(row))))
    assertEquals("Call Mom", Spots.at(windows, 950, 150).spot?.label)
    assertEquals("Mom / +1 555 010 0002", Spots.at(windows, 400, 170).spot?.label)
    assertTrue("+1 555 010 0002" in Spots.at(windows, 950, 150).spot?.beside.orEmpty())
  }

  @Test
  fun `a button that changes its words when pressed keeps the ones it had`() {
    val seen = listOf(touch(1000, spot("Start", id = "$dialer:id/fab")), Clicked(1080, spot("Pause", id = "$dialer:id/fab")))
    assertEquals(listOf(OpenApp(dialer), Tap(spot("Start", id = "$dialer:id/fab"))), steps.of(seen))
  }

  @Test
  fun `typing is read from the field when the app reports none, never from a password field`() {
    fun screen(text: String, password: Boolean) = listOf(
      ScreenWindow("keyboard", null, WindowKind.KEYBOARD, Box(0, 1200, 1000, 2000), null),
      ScreenWindow(dialer, null, WindowKind.APP, Box(0, 0, 1000, 2000), ScreenNode(children = listOf(
        ScreenNode(text = text, viewId = "name", className = "android.widget.EditText", editable = true, focused = true, password = password),
      ))),
    )
    assertEquals(Spot(dialer, viewId = "name", kind = "EditText") to "mom", Spots.typing(screen("mom", password = false)))
    assertNull(Spots.typing(screen("hunter2", password = true)))
    assertNull(Spots.typing(screen("mom", password = false).drop(1)))
  }

  @Test
  fun `a password field gives no words`() {
    val field = ScreenNode(text = "hunter2", editable = true, password = true, bounds = Box(0, 0, 100, 100))
    val under = Spots.at(listOf(ScreenWindow(dialer, null, WindowKind.APP, Box(0, 0, 100, 100), field)), 50, 50)
    assertTrue(under.password)
    assertNull(under.spot)
  }

  @Test
  fun `with two named fields the taps stay, so each text goes into its own`() {
    val to = spot("To", id = "$dialer:id/to")
    val message = spot("Message", id = "$dialer:id/message")
    val seen = listOf(touch(1000, to), Clicked(1050, to), Typed(1200, to, "98765"), touch(3000, message), Clicked(3050, message), Typed(3200, message, "on my way"))
    assertEquals(listOf(OpenApp(dialer), Tap(to), Type(to, "98765"), Tap(message), Type(message, "on my way")), steps.of(seen))
  }

  @Test
  fun `a button that turned out riskier than the script says isn't pressed`() {
    fun button(vararg words: String) = ScreenNode(clickable = true, children = words.map { ScreenNode(text = it) })
    assertTrue(Spots.isRiskier(button("Delete"), "OK"))
    assertTrue(Spots.isRiskier(button("Delete"), "Send"))
    listOf("OK" to "OK", "Send" to "Send", "Call Mom" to "Call", "Dark theme" to "Dark theme").forEach { (found, wanted) -> assertFalse(found, Spots.isRiskier(button(found), wanted)) }
    assertFalse(Spots.isRiskier(button("Mom", "10:41", "Please call me when you land"), "Mom"))
  }

  @Test
  fun `typing in two unnamed fields with a tap between stays two steps`() {
    val unnamed = Spot(dialer, "", "", "EditText")
    val first = spot("First name")
    val phone = spot("Phone")
    val seen = listOf(
      touch(1000, first),
      Clicked(1050, first),
      Typed(1200, unnamed, "Sur"),
      Typed(1400, unnamed, "Suresh"),
      touch(2000, phone),
      Clicked(2050, phone),
      Typed(2200, unnamed, "555"),
      Typed(2400, unnamed, "5550100009"),
    )
    assertEquals(listOf(OpenApp(dialer), Tap(first), Type(unnamed, "Suresh"), Tap(phone), Type(unnamed, "5550100009")), steps.of(seen))
  }
}
