package io.github.rdilipkumar.companion.connectors.apps

import io.github.rdilipkumar.companion.agent.tools.ToolArguments
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DoorsTest {
  @Test
  fun shortActionWordsBecomeAndroidActionsAndCallOnlyDials() {
    assertEquals(Doors.VIEW, Doors.actionName("open"))
    assertEquals(Doors.VIEW, Doors.actionName(" View "))
    assertEquals(Doors.SEND, Doors.actionName("share"))
    assertEquals(Doors.DIAL, Doors.actionName("call"))
    assertEquals("android.intent.action.SET_ALARM", Doors.actionName("set alarm"))
    assertEquals("com.example.ACTION_NOTE", Doors.actionName("com.example.ACTION_NOTE"))
    assertEquals(Doors.WEB_SEARCH, Doors.actionName("web_search"))
    assertEquals(Doors.NO_WEB_SEARCH, Doors.webSearch(Doors.actionName("web_search"), null, appNamed = false))
    assertEquals(Doors.NO_WEB_SEARCH, Doors.webSearch(Doors.SEARCH, null, appNamed = false))
    assertEquals(Doors.NO_WEB_SEARCH, Doors.webSearch(Doors.VIEW, "https://duckduckgo.com/?q=weather", appNamed = false))
    assertNull(Doors.webSearch(Doors.SEARCH, null, appNamed = true))
    assertNull(Doors.webSearch(Doors.VIEW, "https://en.m.wikipedia.org/wiki/Chennai", appNamed = false))
    listOf("https://wa.me/911234567890?text=hello", "https://example.com/?p=123", "https://www.google.com/maps/search/?api=1&query=airport")
      .forEach { assertNull(it, Doors.webSearch(Doors.VIEW, it, appNamed = false)) }
    listOf("https://search.yahoo.com/search?p=weather", "https://yandex.com/search/?lr=1&text=weather", "https://www.google.com/search?q=weather")
      .forEach { assertEquals(it, Doors.NO_WEB_SEARCH, Doors.webSearch(Doors.VIEW, it, appNamed = false)) }
  }

  @Test
  fun `a call is only ever dialed here, however the action is written`() {
    listOf("call", "CALL", "android.intent.action.CALL", "android.intent.action.CALL_PRIVILEGED", "android.intent.action.call")
      .forEach { assertEquals(it, Doors.DIAL, Doors.actionName(it)) }
    assertEquals("android.intent.action.VIEW", Doors.actionName("android.intent.action.VIEW"))
    assertNull(Doors.actionName(" "))
    assertThrows(ToolInputException::class.java) { Doors.actionName("dial;rm") }
    assertEquals("dial", Doors.shortAction(Doors.DIAL))
  }

  @Test
  fun extrasTakeNumbersYesNoAndShortNames() {
    assertEquals(
      mapOf("android.intent.extra.alarm.LENGTH" to 300, "android.intent.extra.alarm.SKIP_UI" to true, "android.intent.extra.TEXT" to "a=b"),
      Doors.extras(listOf("android.intent.extra.alarm.LENGTH=300", "android.intent.extra.alarm.SKIP_UI=true", "text=a=b")),
    )
    assertThrows(ToolInputException::class.java) { Doors.extras(listOf("novalue")) }
  }

  @Test
  fun addressesAreToldApartFromAppNames() {
    assertTrue(Doors.isAddress("tel:+919876543210"))
    assertTrue(Doors.isAddress("https://example.com"))
    assertTrue(Doors.isAddress("content://com.android.contacts/data"))
    assertFalse(Doors.isAddress("com.android.contacts"))
    assertFalse(Doors.isAddress("Keep: notes"))
    assertTrue(Doors.isAddress("geo:0,0?q=Chennai airport"))
    assertTrue(Doors.isAddress("tel:+91 98765 43210"))
    assertFalse(Doors.isAddress("settings:wifi"))
    assertTrue(Doors.isWebLink("HTTPS://x.com"))
    assertFalse(Doors.isWebLink("tel:1"))
  }

  @Test
  fun privateAddressesAreBlocked() {
    assertNotNull(Doors.blocked("file:///sdcard/secret.txt"))
    assertNotNull(Doors.blocked("javascript:alert(1)"))
    assertTrue(Doors.blocked("intent:#Intent;action=x;end")!!.contains("fields"))
    assertNull(Doors.blocked("tel:123"))
    assertNull(Doors.blocked("WhatsApp"))
  }

  @Test
  fun commonMixUpsSayTheRightWay() {
    assertTrue(Doors.mixUp(Doors.SEND, "tel:+919811111111")!!.contains("smsto:"))
    assertTrue(Doors.mixUp(Doors.SENDTO, "tel:1")!!.contains("smsto:"))
    assertTrue(Doors.mixUp(Doors.DIAL, "smsto:1")!!.contains("tel:"))
    assertNull(Doors.mixUp(Doors.SENDTO, "smsto:+919811111111"))
    assertNull(Doors.mixUp(Doors.SEND, null))
    assertNull(Doors.mixUp(Doors.DIAL, "tel:1"))
  }

  @Test
  fun settingsWrittenAsAnActionStillOpen() {
    assertEquals("wifi", Doors.settingsPageFor("wifi", "settings"))
    assertEquals("bluetooth", Doors.settingsPageFor("Bluetooth", "open_settings"))
    assertEquals("wifi", Doors.settingsPageFor("Wi-Fi settings", "settings"))
    assertEquals("wifi", Doors.settingsPageFor("settings:wifi", null))
    assertNull(Doors.settingsPageFor("wifi", "view"))
    assertNull(Doors.settingsPageFor("tel:1", "settings"))
  }

  @Test
  fun aSettingsPageNamedInASearchOpensDirectly() {
    assertEquals("wifi", Doors.settingsPageNamed("com.android.settings", "wifi"))
    assertEquals("bluetooth", Doors.settingsPageNamed("Settings", "Bluetooth settings"))
    assertEquals("do_not_disturb", Doors.settingsPageNamed("Settings", "Do Not Disturb"))
    assertEquals("do_not_disturb", Doors.settingsPage("settings:dnd"))
    assertNull(Doors.settingsPageNamed("Settings", "font size"))
    assertNull(Doors.settingsPageNamed("Keep", "wifi"))
    assertNull(Doors.settingsPageNamed("Settings", null))
  }

  @Test
  fun onlyTheMusicPointerWorksLocked() {
    val worksLocked = AppsTools.doIt.worksLocked
    assertTrue(worksLocked(mapOf("action" to "play", "app" to "Spotify")))
    assertFalse(worksLocked(mapOf("action" to "play", "target" to "https://example.com/song")))
    assertFalse(worksLocked(mapOf("target" to "Chrome")))
    assertFalse(worksLocked(mapOf("action" to "send", "text" to "hi")))
  }

  @Test
  fun musicGoesToThePhoneTool() {
    assertEquals("do can't work the music. Call phone with action=media, value=play, app=Spotify.", Doors.musicHint("Play", "Spotify"))
    assertEquals("do can't work the music. Call phone with action=media, value=pause.", Doors.musicHint("pause", null))
    listOf("open", "view", "android.intent.action.SEND", null).forEach { assertNull(it.orEmpty(), Doors.musicHint(it, "Spotify")) }
  }

  @Test
  fun closingIsAskedForInSeveralWords() {
    listOf("close", "Close app", "force stop", "kill").forEach { assertTrue(it, Doors.asksToClose(it)) }
    listOf("open", "view", null).forEach { assertFalse(it.orEmpty(), Doors.asksToClose(it)) }
  }

  @Test
  fun theQuestionSaysWhatWillHappen() {
    assertEquals("dial tel:123.", Doors.describe(mapOf("action" to "dial", "target" to "tel:123")))
    assertEquals("open Keep.", Doors.describe(mapOf("target" to "Keep")))
    assertEquals("send in WhatsApp with \"hi\".", Doors.describe(mapOf("action" to "send", "app" to "WhatsApp", "text" to "hi")))
  }

  @Test
  fun anAppsDoorsAreListedUsefulFirstWithWhatTheyTake() {
    val doors = listOf(
      Door("android.intent.action.MAIN"),
      Door("android.intent.action.SEARCH"),
      Door(Doors.VIEW, schemes = setOf("https", "http"), hosts = setOf("maps.google.com", "*")),
      Door(Doors.DIAL, schemes = setOf("tel")),
      Door(Doors.DIAL),
      Door(Doors.SEND, mimeTypes = setOf("text/plain")),
      Door("com.example.SECRET_THING"),
    )
    assertEquals(
      listOf("- dial: tel:", "- view: web links on maps.google.com", "- send: text/plain", "- search", "- com.example.SECRET_THING"),
      AppDoors.summarize(doors),
    )
    assertEquals("do action=dial target=tel:123 app=com.android.contacts", AppDoors.example("com.android.contacts", doors))
    assertEquals("do action=send type=text/plain app=x.y", AppDoors.example("x.y", listOf(Door(Doors.SEND, mimeTypes = setOf("text/plain")))))
    assertNull(AppDoors.example("x.y", listOf(Door("android.intent.action.MAIN"))))
  }

  @Test
  fun manyDoorsAreCut() {
    val doors = (1..20).map { Door("com.example.ACTION_$it") }
    val lines = AppDoors.summarize(doors)
    assertEquals(AppDoors.MAX_DOORS + 1, lines.size)
    assertEquals("- and 6 more", lines.last())
  }

  @Test
  fun timerAndAlarmExtrasGetTheirRealNames() {
    val length = "android.intent.extra.alarm.LENGTH"
    val hour = "android.intent.extra.alarm.HOUR"
    val minutes = "android.intent.extra.alarm.MINUTES"
    val skipUi = "android.intent.extra.alarm.SKIP_UI"
    assertEquals(mapOf(length to 300, skipUi to true), Doors.extras(listOf("length=300"), Doors.SET_TIMER))
    assertEquals(mapOf(length to 180, skipUi to true), Doors.extras(listOf("android.intent.extra.COUNT=180"), Doors.SET_TIMER))
    assertEquals(mapOf(length to 60, skipUi to false), Doors.extras(listOf("seconds=60", "skip_ui=false"), Doors.SET_TIMER))
    assertEquals(mapOf(hour to 7, minutes to 30, skipUi to true), Doors.extras(listOf("hour=7", "minutes=30"), Doors.SET_ALARM))
    assertEquals(mapOf("length" to 300), Doors.extras(listOf("length=300"), Doors.SEND))
    assertEquals(mapOf(hour to 5, skipUi to true), Doors.extras(listOf("time=5"), Doors.SET_ALARM))
    val fromMap = ToolArguments(mapOf("extras" to mapOf("length" to 120L))).textListOrEmpty("extras")
    assertEquals(mapOf(length to 120, skipUi to true), Doors.extras(fromMap, Doors.SET_TIMER))
  }

  @Test
  fun timerLengthsAndAlarmTimesSaidLikePeopleSayThem() {
    val length = "android.intent.extra.alarm.LENGTH"
    assertEquals(300, Doors.extras(listOf("length=5m"), Doors.SET_TIMER)[length])
    assertEquals(300, Doors.extras(listOf("length=5 minutes"), Doors.SET_TIMER)[length])
    assertEquals(5400, Doors.extras(listOf("duration=1h30m"), Doors.SET_TIMER)[length])
    assertEquals(90, Doors.extras(listOf("seconds=90s"), Doors.SET_TIMER)[length])
    assertEquals(600, Doors.extras(listOf("length=10min"), Doors.SET_TIMER)[length])
    assertEquals("soon", Doors.extras(listOf("length=soon"), Doors.SET_TIMER)[length])
    assertNull(Doors.seconds("5 apples"))
    assertEquals(7 to 30, Doors.clockTime("7:30"))
    assertEquals(19 to 30, Doors.clockTime("7:30 pm"))
    assertEquals(19 to 0, Doors.clockTime("7pm"))
    assertEquals(0 to 15, Doors.clockTime("12:15 am"))
    assertEquals(12 to 0, Doors.clockTime("12 PM"))
    assertEquals(19 to 5, Doors.clockTime("19.05"))
    assertNull(Doors.clockTime("7"))
    assertNull(Doors.clockTime("25:00"))
    val alarm = Doors.extras(listOf("time=6:45 am", "label=gym"), Doors.SET_ALARM)
    assertEquals(6, alarm["android.intent.extra.alarm.HOUR"])
    assertEquals(45, alarm["android.intent.extra.alarm.MINUTES"])
    assertEquals("gym", alarm["android.intent.extra.alarm.MESSAGE"])
  }

  @Test
  fun aTimerWithoutALengthFailsInsteadOfPassingAsDone() {
    assertNotNull(Doors.missingClockValue(Doors.SET_TIMER, Doors.extras(listOf("android.intent.extra.foo=1"), Doors.SET_TIMER)))
    assertNull(Doors.missingClockValue(Doors.SET_TIMER, Doors.extras(listOf("length=300"), Doors.SET_TIMER)))
    assertNotNull(Doors.missingClockValue(Doors.SET_ALARM, emptyMap()))
    assertNull(Doors.missingClockValue(Doors.SET_ALARM, Doors.extras(listOf("hour=7"), Doors.SET_ALARM)))
    assertNull(Doors.missingClockValue(Doors.VIEW, emptyMap()))
  }
}
