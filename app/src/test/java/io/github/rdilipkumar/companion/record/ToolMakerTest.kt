package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.connectors.custom.WorkflowStep
import io.github.rdilipkumar.companion.connectors.people.PeopleMatcher
import io.github.rdilipkumar.companion.connectors.people.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

  @Test
  fun `a recorded call becomes one direct call, with the name as the blank and the right mom`() {
    val draft = ToolMaker.draft("call my mom", byHand, calledSomeone = true, people = people, takenNames = setOf("call"))
    assertEquals("call_name", draft.tool?.name)
    assertEquals(listOf(WorkflowStep("call", mapOf("who" to "{name}"))), draft.tool?.steps)
    assertEquals(Called("mom", myMom, "+15550100002"), draft.called)
    assertEquals(mapOf("name" to "mom"), draft.example)
  }

  @Test
  fun `two contacts that can't be told apart are asked about, not guessed`() {
    val noNumbers = listOf(OpenApp("dialer"), Type(Spot("dialer"), "mom"), tap("Mom"), tap("Call", "Mom"))
    val draft = ToolMaker.draft("call my mom", noNumbers, calledSomeone = true, people = people, takenNames = emptySet())
    assertNull(draft.tool)
    assertEquals(listOf(friendsMom, myMom), draft.whoWasIt.map { it.person })
  }

  @Test
  fun `a name that doesn't say who keeps the person fixed`() {
    val draft = ToolMaker.draft("ring home", byHand, calledSomeone = true, people = people, takenNames = emptySet())
    assertEquals("ring_home", draft.tool?.name)
    assertEquals(listOf(WorkflowStep("call", mapOf("who" to "Mom"))), draft.tool?.steps)
    assertTrue(draft.tool!!.params.isEmpty())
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
