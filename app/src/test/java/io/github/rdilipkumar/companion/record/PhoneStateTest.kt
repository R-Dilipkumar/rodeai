package io.github.rdilipkumar.companion.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneStateTest {
  private val clock = "com.example.clock"

  private fun state(settings: String = "", alarms: String = "", calls: String = "", more: String = "") = PhoneState.read(
    "#setting system\n$settings\n#alarms\n$alarms\n#phone call\n$calls\n$more\n#front\n  topResumedActivity=ActivityRecord{1 u0 $clock/.Main t5}",
  )

  private fun alarm(app: String, tag: String, time: String) = "RTC #1: Alarm{18e type 2 origWhen 3 whenElapsed 3 $app}\n  tag=*walarm*:$tag\n  whenElapsed=+$time maxWhenElapsed=+9s"

  @Test
  fun `a changed setting and a new call are the result, counters and other apps are not`() {
    val before = state("screen_off_timeout=60000\nsome_count=4", alarm("com.other", "X", "5m0s"), "Row: 0 number=+15550100001, name=Mom, type=2, _id=3")
    val after = state(
      "screen_off_timeout=300000\nsome_count=5", alarm("com.other", "Y", "5m0s"),
      "Row: 0 number=+15550100002, name=Mom, type=2, _id=4\nRow: 1 number=+15550100001, name=Mom, type=2, _id=3",
    )
    assertEquals(
      listOf("setting system screen_off_timeout: 60000 -> 300000", "new phone call: number=+15550100002, name=Mom, type=2"),
      after.since(before, setOf(clock)).map { it.toString() },
    )
    assertEquals("$clock/.Main", after.front)
  }

  @Test
  fun `a timer is seen by when its app wants to be woken`() {
    val changes = state(alarms = alarm(clock, "com.example.TIMER_EXPIRED", "4m41s137ms")).since(state(), setOf(clock), doneAgoS = 18)
    assertEquals("new $clock asked to be woken for TIMER_EXPIRED: in about 300 seconds", changes.single().toString())
    assertTrue(PhoneState.same("in about 300 seconds", "in about 290 seconds"))
    assertFalse(PhoneState.same("in about 300 seconds", "in about 600 seconds"))
    assertTrue(PhoneState.same("Wed 6:00 AM", "Thu 6:00 AM"))
    assertFalse(PhoneState.same("Wed 6:00 AM", "Wed 6:00 PM"))
  }

  @Test
  fun `an app's own chores don't count when something firmer changed`() {
    val after = state("ui_night_mode=2", alarm(clock, "PERIODIC_JOB", "3m0s"))
    assertEquals(listOf("setting system ui_night_mode: 1 -> 2"), after.since(state("ui_night_mode=1"), setOf(clock)).map { it.toString() })
  }

  @Test
  fun `airplane mode's side effects and a player that plays nothing don't count`() {
    fun phone(settings: String, music: String) = PhoneState.read("#setting global\n$settings\n#music\n$music\n#front\na/.B")
    val before = phone("airplane_mode_on=0\nwifi_on=1\ncell_on=1", "")
    val after = phone("airplane_mode_on=1\nwifi_on=3\ncell_on=2", "package=com.example.music\nstate=PlaybackState {state=PAUSED(2), position=0}\nmetadata: size=1, description=null, null, null")
    assertEquals(listOf("setting global airplane_mode_on: 0 -> 1"), after.since(before, setOf("com.example.music")).map { it.toString() })
    val playing = phone("", "package=com.example.music\nstate=PlaybackState {state=PLAYING(3), position=9}\nmetadata: size=4, description=Song, Singer, Album")
    assertEquals(listOf("music: not playing -> playing in com.example.music", "new music title: Song, Singer, Album"), playing.since(phone("", ""), emptySet()).map { it.toString() })
  }

  @Test
  fun `an alarm that only came closer didn't change`() {
    val before = state(alarms = alarm(clock, "ALARM", "2h10m5s"))
    assertEquals(emptyList<Change>(), state(alarms = alarm(clock, "ALARM", "2h9m20s")).since(before, setOf(clock)))
  }
}
