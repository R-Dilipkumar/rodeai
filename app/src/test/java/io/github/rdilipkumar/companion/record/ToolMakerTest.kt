package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import io.github.rdilipkumar.companion.connectors.custom.CustomTools
import io.github.rdilipkumar.companion.connectors.custom.WorkflowStep
import io.github.rdilipkumar.companion.connectors.people.PeopleMatcher
import io.github.rdilipkumar.companion.connectors.people.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolMakerTest {
  private val friendsMom = Person(1, "a", "Mom", listOf("+15550100001"))
  private val myMom = Person(2, "b", "Mom", listOf("+15550100002"))
  private val jagadish = Person(3, "c", "Jagadish", listOf("+15550100003"))
  private val office = Person(4, "d", "Jagadish Office", listOf("+15550100004"))
  private val people = listOf(friendsMom, myMom, jagadish, office)

  private fun tap(label: String, vararg beside: String) = Tap(Spot("dialer", label, beside = beside.toList()))

  private val byHand = listOf(
    OpenApp("dialer"),
    tap("Search contacts"),
    Type(Spot("dialer"), "mom"),
    tap("Mom / Mobile +15550100002"),
    tap("Call", "Mom", "Mobile +15550100002"),
  )

  private fun story(title: String, steps: List<RecordedStep> = byHand, vararg changes: Change) =
    Story(title, steps, changes.toList(), "x/.Y", listOf("Timer", "Start"), emptyMap())

  private fun draftCall(title: String, number: String = "+15550100002", among: List<Person> = people) = ToolMaker.draftCall(title, byHand, number, among, setOf("call"))

  @Test
  fun `the phone's call history says who was called`() {
    val calls = listOf(Change("setting system x", "1", "2"), Change("phone call #16", null, "number=+15550100002, name=Mom, type=2"))
    assertEquals("+15550100002", ToolMaker.calledNumber(calls))
    assertNull(ToolMaker.calledNumber(listOf(Change("phone call #17", null, "number=+15550100002, name=Mom, type=3"))))
  }

  @Test
  fun `a recorded call becomes one direct call, with the name as the blank and the right mom`() {
    val draft = draftCall("call my mom")
    assertEquals("call_name", draft.tool?.name)
    assertEquals(listOf(WorkflowStep("call", mapOf("who" to "{name}"))), draft.tool?.steps)
    assertEquals(Called("mom", myMom, "+15550100002"), draft.called)
    assertEquals(mapOf("name" to "mom"), draft.example)
  }

  @Test
  fun `one number shared by two contacts is asked about, not guessed`() {
    val draft = draftCall("call my mom", among = listOf(myMom, Person(9, "z", "Home", myMom.numbers)))
    assertNull(draft.tool)
    assertEquals(listOf("Mom", "Home"), draft.whoWasIt.map { it.person.name })
  }

  @Test
  fun `a name that doesn't say who keeps the person fixed, and an unknown number stays a number`() {
    assertEquals(listOf(WorkflowStep("call", mapOf("who" to "Mom"))), draftCall("ring home").tool?.steps)
    assertEquals(listOf(WorkflowStep("call", mapOf("who" to "+15550109999"))), draftCall("ring the shop", "+15550109999").tool?.steps)
  }

  @Test
  fun `minutes in the name become a blank, and fill in as seconds`() {
    val line = "am start -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH 300 --ez android.intent.extra.alarm.SKIP_UI true"
    for (title in listOf("set a 5 minute timer", "five minutes timer")) {
      val tool = ToolMaker.script(story(title, emptyList()), listOf(line), emptySet()).tool!!
      assertTrue(tool.template, "LENGTH {minutes*60} " in tool.template)
      assertEquals(listOf(line), CustomTools.script(tool, mapOf("minutes" to "5")))
      assertTrue("LENGTH 600 " in CustomTools.script(tool, mapOf("minutes" to "10")).single())
      assertEquals(emptyList<String>(), CustomTools.problems(tool, emptySet()))
    }
  }

  @Test
  fun `a timer read a little off means the time in its name, or the whole minute next to it`() {
    fun meant(title: String, seconds: Int) = ToolMaker.meant(title, listOf(Change("clock asked to be woken for TIMER_EXPIRED", null, "in about $seconds seconds"))).single().after
    assertEquals("in about 300 seconds", meant("set a 5 minute timer", 310))
    assertEquals("in about 300 seconds", meant("start my tea timer", 295))
    assertEquals("in about 90 seconds", meant("start my egg timer", 90))
    assertEquals("in about 600 seconds", meant("set a 5 minute timer", 600))
  }

  @Test
  fun `what a job did reads like a sentence`() {
    val said = PlainWords.changes(
      listOf(
        Change("clock asked to be woken for TIMER_EXPIRED", null, "in about 5400 seconds"),
        Change(Commands.NEXT_ALARM, "", "Wed 6:05 PM"),
        Change("setting global wifi_on", "1", "0"),
        Change("dark mode", "no", "yes"),
        Change("setting secure ui_night_mode", "1", "2"),
        Change("setting system font_scale", "1.0", "1.3"),
        Change("setting secure show_notification_snooze", null, "1"),
        Change("contact #12", null, "display_name=Ravi, data1=+15550100009"),
      ),
    )
    assertEquals(
      listOf(
        "Starts a timer for 1 hour 30 minutes.", "Sets an alarm for 6:05 PM.", "Turns Wi-Fi off.", "Turns dark mode on.",
        "Sets font scale to 1.3.", "Turns show notification snooze on.", "Adds a contact: Ravi.",
      ),
      said,
    )
  }

  @Test
  fun `a value can't break out of its place in a script`() {
    val tool = ToolMaker.script(story("note milk", listOf(Type(Spot("notes"), "milk"))), listOf("open com.example.notes", "type \"milk\""), emptySet()).tool!!
    assertEquals("open com.example.notes\ntype \"{text}\"", tool.template)
    assertEquals("type \"two eggs\"", CustomTools.script(tool, mapOf("text" to "two eggs")).last())
    for (fine in listOf("Guns N' Roses", "rock & roll")) assertEquals("type \"$fine\"", CustomTools.script(tool, mapOf("text" to fine)).last())
    for (bad in listOf("x\"; reboot", "$(reboot)", "a\nreboot", "`id`")) assertThrows(ToolInputException::class.java) { CustomTools.script(tool, mapOf("text" to bad)) }
  }

  @Test
  fun `the closest kind of name wins`() {
    assertEquals(listOf(jagadish), PeopleMatcher.matching("jagadish", people))
    assertEquals(listOf(office), PeopleMatcher.matching("Jagadish office", people))
    assertEquals(listOf(friendsMom, myMom), PeopleMatcher.matching("my mom", people))
    assertEquals(emptyList<Person>(), PeopleMatcher.matching("Suresh", people))
  }

  @Test
  fun `a number is the same with and without its country code`() {
    assertTrue(PeopleMatcher.sameNumber("+91 98765 43210", "098765 43210"))
    assertEquals(listOf("+15550100002"), PeopleMatcher.numbersIn("Mobile +15550100002"))
  }
}
