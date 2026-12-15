package io.github.rdilipkumar.companion.connectors.people

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A contact with a number. [lookupKey] finds them again after a sync gave them a new [id]. */
data class Person(val id: Long, val lookupKey: String, val name: String, val numbers: List<String>)

/** Who the user meant by a word like "mom", as they showed or answered once. */
@Serializable
data class Pick(val id: Long, val lookupKey: String, val number: String)

object PeopleMatcher {
  /** National numbers differ only before this many last digits: +91 98765 43210 and 098765 43210 are one number. */
  private const val SAME_LAST_DIGITS = 9
  private const val MIN_DIGITS = 6
  private val numberIn = Regex("\\+?[0-9][0-9 ()\\-.]{4,}[0-9]")

  fun words(text: String): Set<String> = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

  /** The people [said] could mean, the closest kind of match only: the same name, then a name inside it, then part of a name. */
  fun matching(said: String, people: List<Person>): List<Person> {
    val wanted = words(said)
    if (wanted.isEmpty()) return emptyList()
    return listOf<(Set<String>) -> Boolean>({ it == wanted }, { it.isNotEmpty() && wanted.containsAll(it) }, { it.containsAll(wanted) })
      .firstNotNullOfOrNull { test -> people.filter { test(words(it.name)) }.ifEmpty { null } }.orEmpty()
  }

  fun sameNumber(a: String, b: String): Boolean {
    val (one, other) = a.filter(Char::isDigit) to b.filter(Char::isDigit)
    if (one.length < MIN_DIGITS || other.length < MIN_DIGITS) return one == other && one.isNotEmpty()
    return one.takeLast(SAME_LAST_DIGITS) == other.takeLast(SAME_LAST_DIGITS)
  }

  fun numbersIn(text: String): List<String> = numberIn.findAll(text).map { it.value }.toList()
}

class People(private val context: Context) {
  fun all(): List<Person> {
    val columns = arrayOf(Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.DISPLAY_NAME, Phone.NUMBER)
    val rows: List<Person> = try {
      context.contentResolver.query(Phone.CONTENT_URI, columns, null, null, "${Phone.DISPLAY_NAME} ASC, ${Phone.IS_SUPER_PRIMARY} DESC")?.use { cursor ->
        buildList<Person> {
          while (cursor.moveToNext()) {
            add(Person(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty(), listOf(cursor.getString(3).orEmpty())))
          }
        }
      }
    } catch (e: SecurityException) {
      throw ToolFailure("Contacts access is off. The user can allow it in the Tools tab under What it can reach.", e)
    } ?: throw ToolFailure("The phone's contacts didn't answer.")
    return rows.groupBy { it.id }.values.map { same ->
      same.first().copy(numbers = distinctNumbers(same.flatMap { it.numbers }))
    }
  }
}

private fun distinctNumbers(numbers: List<String>): List<String> =
  numbers.filterIndexed { index, number -> numbers.take(index).none { PeopleMatcher.sameNumber(it, number) } }

/** Remembers who each word means, in [file] in the app's private storage. */
class Picks(private val file: File) {
  private val json = Json { ignoreUnknownKeys = true }
  private var known: Map<String, Pick> = try {
    if (file.exists()) json.decodeFromString(file.readText()) else emptyMap()
  } catch (e: SerializationException) {
    throw IOException("The file of remembered contacts can't be read: ${file.path}", e)
  }

  /** The person remembered for [said], as they are in [people] now; null when none is, or they're gone. */
  @Synchronized
  fun find(said: String, people: List<Person>): Pair<Person, String>? {
    val wanted = PeopleMatcher.words(said)
    val pick = known[key(said)] ?: known.entries.filter { wanted.containsAll(PeopleMatcher.words(it.key)) }.map { it.value }.distinct().singleOrNull() ?: return null
    val person = people.firstOrNull { it.lookupKey == pick.lookupKey } ?: people.firstOrNull { it.id == pick.id } ?: return null
    return person to (person.numbers.firstOrNull { PeopleMatcher.sameNumber(it, pick.number) } ?: return null)
  }

  @Synchronized
  fun remember(said: String, person: Person, number: String) = write(known + (key(said) to Pick(person.id, person.lookupKey, number)))

  @Synchronized
  fun forget(said: String) = write(known - key(said))

  private fun key(said: String) = PeopleMatcher.words(said).joinToString(" ")

  private fun write(picks: Map<String, Pick>) {
    val part = File(file.parentFile, "${file.name}.part")
    part.writeText(json.encodeToString(picks))
    java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    known = picks
  }
}
