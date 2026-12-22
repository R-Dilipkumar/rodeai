package io.github.rdilipkumar.companion.connectors.data

import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryToolsTest {
  @Test
  fun oneValueAloneSoAWorkflowCanPassItOn() {
    assertEquals("+919876543210", QueryTools.render(listOf("data1"), listOf(listOf("+919876543210"))))
    assertEquals(
      "display_name=Mom; data1=+91 98765 43210\ndisplay_name=Mom Work; data1=044 1234",
      QueryTools.render(listOf("display_name", "data1"), listOf(listOf("Mom", "+91 98765 43210"), listOf("Mom Work", "044 1234"))),
    )
  }

  @Test
  fun oneMatchGivesItsLastColumnOrNamesTheMatches() {
    assertEquals("+919876543210", QueryTools.single(listOf(listOf("Mom", "+919876543210"), listOf("mom ", "98765 43210"))))
    val several = assertThrows(ToolFailure::class.java) {
      QueryTools.single(listOf(listOf("Mom", "1"), listOf("Mom Office", "2")))
    }
    assertTrue(several.message!!, "Mom, Mom Office" in several.message!!)
    assertThrows(ToolFailure::class.java) { QueryTools.single(listOf(listOf("Mom", ""))) }
  }

  @Test
  fun theContactNamedExactlyWinsAndNamesakesAreNeverMixedUp() {
    val mom = listOf("Mom", "+91 98765 43210", "1")
    val office = listOf("Mom Office", "044 1234567", "2")
    assertEquals("+91 98765 43210", QueryTools.contactNumber("mom", listOf(mom, office)))
    assertEquals("+91 98765 43210", QueryTools.contactNumber("mom", listOf(mom, listOf("Mom", "044 7654321", "1"), listOf("Mom", "9876543210", "7"))))
    val namesakes = assertThrows(ToolFailure::class.java) { QueryTools.contactNumber("kumar", listOf(listOf("Kumar", "9000000001", "3"), listOf("Kumar", "9000000002", "4"))) }
    assertTrue(namesakes.message!!, "9000000001" in namesakes.message!! && "9000000002" in namesakes.message!!)
    assertThrows(ToolFailure::class.java) { QueryTools.contactNumber("mo", listOf(mom, office)) }
  }

  @Test
  fun allDayEventsKeepTheirDayInEveryTimeZone() {
    val usual = java.util.TimeZone.getDefault()
    try {
      listOf("America/New_York", "Asia/Kolkata").forEach { zone ->
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone))
        assertEquals("Fri 25 Dec (all day)", QueryTools.eventTime(1_798_156_800_000, allDay = true, java.util.Locale.ENGLISH))
      }
    } finally {
      java.util.TimeZone.setDefault(usual)
    }
  }

  @Test
  fun contactsAreListedOncePerPersonAndNumber() {
    assertEquals(
      "Mom: +91 98765 43210\nDad: 044 1234",
      QueryTools.contactLines(listOf(listOf("Mom", "+91 98765 43210"), listOf("Mom", "+919876543210"), listOf("Dad", "044 1234"))),
    )
  }

  @Test
  fun whatIsAKnownKindOrAnAddress() {
    assertEquals("contacts", QueryTools.kind("Contacts")!!.what)
    assertEquals("contacts", QueryTools.kind("people")!!.what)
    assertEquals("calendar", QueryTools.kind("calendar")!!.what)
    assertEquals(null, QueryTools.kind("content://com.example.notes/items"))
    assertThrows(ToolInputException::class.java) { QueryTools.kind("photos") }
  }
}
