package io.github.rdilipkumar.companion.connectors.people

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PicksTest {
  @get:Rule val folder = TemporaryFolder()

  private val rajKumar = Person(1, "a", "Raj Kumar", listOf("9000000001"))
  private val rajSharma = Person(2, "b", "Raj Sharma", listOf("9000000002"))
  private val amma = Person(3, "c", "Amma", listOf("9000000003"))
  private val friendsMom = Person(4, "d", "My friend's mom", listOf("9000000004"))
  private val people = listOf(rajKumar, rajSharma, amma, friendsMom)

  @Test
  fun `a picked short name never stands for someone else's full name`() {
    val picks = Picks(File(folder.root, "picks.json"))
    picks.remember("raj", rajKumar, "9000000001")
    assertEquals(rajKumar, picks.find("Raj", people)?.first)
    listOf("Raj Sharma", "my Raj Sharma", "Raj Sharma office").forEach { assertNull(it, picks.find(it, people)) }
  }

  @Test
  fun `a contact without letters in its name is never remembered as anyone`() {
    val picks = Picks(File(folder.root, "picks.json"))
    picks.remember("\u2764\uFE0F", Person(5, "e", "\u2764\uFE0F", listOf("9000000005")), "9000000005")
    assertNull(picks.find("dad mobile", people))
  }

  @Test
  fun `throwing a recording away brings back who was meant before`() {
    val picks = Picks(File(folder.root, "picks.json"))
    picks.remember("mom", amma, "9000000003")
    val before = picks.remember("mom", rajKumar, "9000000001")
    picks.putBack("mom", before)
    assertEquals(amma, picks.find("mom", people)?.first)
    picks.putBack("mom", null)
    assertNull(picks.find("mom now", listOf(amma)))
  }

  @Test
  fun `small words around a picked name don't matter`() {
    val picks = Picks(File(folder.root, "picks.json"))
    picks.remember("mom", amma, "9000000003")
    assertEquals(amma, picks.find("my mom", people)?.first)
    assertEquals(amma, picks.find("mom now", people)?.first)
  }
}
