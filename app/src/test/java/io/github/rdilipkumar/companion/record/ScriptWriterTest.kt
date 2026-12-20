package io.github.rdilipkumar.companion.record

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptWriterTest {
  private val timeout = Change("setting system screen_off_timeout", "60000", "300000")
  private val story = Story("keep the screen on", listOf(OpenApp("com.example.settings"), Tap(Spot("com.example.settings", "5 minutes"))), listOf(timeout), "x/.Y", listOf("Screen timeout"), emptyMap())

  /** A phone with one setting, which only the right command changes. */
  private class Phone : ScriptRunner {
    var value = "60000"
    val ran = mutableListOf<String>()

    override suspend fun run(line: String): String {
      ran += line
      if (line == "settings put system screen_off_timeout 300000") value = "300000" else return "Error: unknown command"
      return ""
    }

    override suspend fun state() = PhoneState.read("#setting system\nscreen_off_timeout=$value\n#front\na/.B")

    override suspend fun words() = listOf("Home")
  }

  @Test
  fun `the phone decides, and the model hears what went wrong`() = runBlocking {
    val phone = Phone()
    val asked = mutableListOf<String>()
    val answers = ArrayDeque(listOf("```bash\nsettings put system screen_off_timeout 300000\n```"))
    val written = ScriptWriter({ asked += it; answers.removeFirst() }, phone).write(story, first = listOf("settings set screen 5"))
    assertTrue(written.works)
    assertEquals(2, written.tries)
    assertEquals(listOf("settings set screen 5", "settings put system screen_off_timeout 300000"), phone.ran)
    assertTrue("Error: unknown command" in asked.single() && "should be 300000, but it did not change" in asked.single())
  }

  @Test
  fun `a script that never does it is reported as not working`() = runBlocking {
    val written = ScriptWriter({ "echo done, it worked" }, Phone()).write(story, first = listOf("echo done"))
    assertFalse(written.works)
    assertEquals(3, written.tries)
  }

  @Test
  fun `a timer that's already running hides a new one, so it's not tried again`() = runBlocking {
    val timer = story.copy(changes = listOf(Change("clock asked to be woken for TIMER", null, "in about 300 seconds")))
    val phone = object : ScriptRunner {
      var says = "Starting: Intent"
      var runs = 0
      override suspend fun run(line: String) = says.also { runs++ }
      override suspend fun state() = PhoneState.read("#alarms\nAlarm{1 type 2 clock}\ntag=x:TIMER\nwhenElapsed=+4m10s\n#front\na/.B")
      override suspend fun words() = emptyList<String>()
    }
    val written = ScriptWriter({ error("not asked") }, phone).write(timer, first = listOf("am start -a SET_TIMER"))
    assertEquals(listOf(true, false), listOf(written.works, written.sure))
    assertEquals(1, phone.runs)
    phone.says = "Error: unable to resolve Intent"
    assertFalse(ScriptWriter({ "" }, phone).write(timer, first = listOf("am start -a SET_TIMER")).works)
  }

  @Test
  fun `a job that only opened a page is done when its words are there`() {
    val page = story.copy(changes = emptyList(), lastWords = listOf("Hotspot", "USB tethering", "Bluetooth tethering", "Off"))
    assertEquals(emptyList<String>(), ScriptWriter.stillWrong(page, emptyList(), "a/.B", listOf("Hotspot", "USB tethering", "On")))
    assertEquals(1, ScriptWriter.stillWrong(page, emptyList(), "a/.B", listOf("Settings", "Off")).size)
  }

  @Test
  fun `a switch Android has a command for needs no model, and can be put back`() = runBlocking {
    val dark = Change("dark mode", "no", "yes")
    fun script(vararg changes: Change) = Commands.certain(story.copy(changes = changes.toList()))
    assertEquals(listOf("cmd uimode night yes"), script(Change("setting secure ui_night_mode", "1", "2"), dark))
    assertEquals(listOf("svc wifi disable"), script(Change("setting global wifi_on", "1", "0")))
    assertEquals(listOf("settings put system screen_off_timeout 300000"), script(timeout))
    assertEquals(null, script(Change("phone call #4", null, "number=+15550100002, type=2")))
    assertEquals("cmd uimode night no", Commands.undo(dark))
    val phone = Phone()
    assertTrue(ScriptWriter({ error("no model needed") }, phone).write(story).works)
  }

  @Test
  fun `values the phone gave are filled in, and an alarm's own note is never set`() {
    val takes = mapOf("com.example.clock" to listOf("android.intent.action.SET_ALARM", "android.intent.action.SET_TIMER"))
    fun offered(change: Change) = Commands.fitting(story.copy(changes = listOf(change), actions = takes))
    val alarm = offered(Change("setting system next_alarm_formatted", "", "Wed 6:05 PM"))
    assertTrue(alarm.any { "HOUR 18 --ei android.intent.extra.alarm.MINUTES 5 " in it })
    assertTrue(alarm.none { "next_alarm_formatted" in it })
    val set = story.copy(changes = listOf(Change("setting system next_alarm_formatted", "", "Wed 6:05 PM")))
    assertEquals(null, Commands.certain(set))
    assertTrue("SET_ALARM" in Commands.certain(set.copy(actions = takes))!!.single())
    assertTrue(offered(Change("com.example.clock asked to be woken for TIMER_EXPIRED", null, "in about 300 seconds")).any { "LENGTH 300 " in it })
  }

  @Test
  fun `the story is short and names what was pressed`() {
    assertEquals(
      "The job is called: keep the screen on\n\nWhat the user did:\n1. opened the app com.example.settings\n2. pressed \"5 minutes\"\n\n" +
        "What changed on the phone:\n- setting system screen_off_timeout: 60000 -> 300000\n\n" +
        "Commands that could fit:\nsettings put system screen_off_timeout 300000\nopen com.example.settings\npress \"5 minutes\"",
      story.tell(),
    )
val names = listOf("INTERNAL_STORAGE_SETTINGS", "TETHER_PROVISIONING_UI", "TETHER_SETTINGS", "MOBILE_NETWORK_LIST", "SOUND_SETTINGS")
    assertEquals("TETHER_SETTINGS", Story.fitting(names, "pressed Network & internet, Mobile", "Press Hotspot & tethering").first())
  }

  @Test
  fun `checking stops after a step that could not find its button`() = runBlocking {
    val ran = mutableListOf<String>()
    val phone = object : ScriptRunner {
      override suspend fun run(line: String): String {
        ran += line
        return if (line.startsWith("press")) "Not on the screen: Create contact." else "Opened."
      }
      override suspend fun state() = PhoneState.read("#front\na/.B")
      override suspend fun words() = listOf("Other")
    }
    val checked = ScriptWriter({ "" }, phone).check(story, listOf("open com.example.app", "press \"Create contact\"", "type \"Kiran\"", "press \"Save\""))
    assertEquals(listOf("open com.example.app", "press \"Create contact\""), ran)
    assertTrue(checked.wrong.isNotEmpty())
  }

  @Test
  fun `settings that move along with a switch aren't part of the job`() {
    val wifi = Change("setting global wifi_on", "0", "1")
    val alongside = Change("setting global mobile_data_always_on", "1", "0")
    assertEquals(listOf(wifi), Commands.withoutSideEffects(listOf(wifi, alongside)))
    assertEquals(listOf(alongside), Commands.withoutSideEffects(listOf(alongside)))
  }
}
