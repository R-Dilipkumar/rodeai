package io.github.rdilipkumar.companion.connectors.people

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.util.Log
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val TAG = "Companion"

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

  fun words(text: String): Set<String> = text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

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
  private var known: Map<String, Pick> = load()

  /** An unreadable file is put aside, so the app still starts and only asks again who is meant. */
  private fun load(): Map<String, Pick> = try {
    if (file.exists()) json.decodeFromString(file.readText()) else emptyMap()
  } catch (e: SerializationException) {
    val kept = File(file.parentFile, "${file.name}.unreadable")
    Log.e(TAG, "The remembered contacts can't be read, so they're put aside as ${kept.name} (moved: ${file.renameTo(kept)})", e)
    emptyMap()
  } catch (e: IOException) {
    Log.e(TAG, "The remembered contacts can't be read now", e)
    emptyMap()
  }

  /** The person remembered for [said], as they are in [people] now; null when none is, or they're gone. */
  @Synchronized
  fun find(said: String, people: List<Person>): Pair<Person, String>? {
    val wanted = PeopleMatcher.words(said)
    val names = known.filterKeys { it.isNotEmpty() }
    val pick = names[key(said)] ?: names[(wanted - fillers).joinToString(" ")]
      // Words that name someone else, like "Raj Sharma office" after "Raj" was picked, mustn't end at the one picked.
      ?: names.entries.takeIf { PeopleMatcher.matching(said, people).isEmpty() }
        ?.filter { wanted.containsAll(PeopleMatcher.words(it.key)) }?.map { it.value }?.distinct()?.singleOrNull()
      ?: return null
    val person = people.firstOrNull { it.lookupKey == pick.lookupKey } ?: people.firstOrNull { it.id == pick.id } ?: return null
    return person to (person.numbers.firstOrNull { PeopleMatcher.sameNumber(it, pick.number) } ?: return null)
  }

  /** Returns who [said] meant before, for [putBack]. A name without letters, like an emoji, can't be said, so it isn't kept. */
  @Synchronized
  fun remember(said: String, person: Person, number: String): Pick? {
    val before = known[key(said)]
    if (key(said).isNotEmpty()) write(known + (key(said) to Pick(person.id, person.lookupKey, number)))
    return before
  }

  /** Makes [said] mean [before] again, or nobody. */
  @Synchronized
  fun putBack(said: String, before: Pick?) = write(if (before == null) known - key(said) else known + (key(said) to before))

  private val fillers get() = setOf("my", "the", "a", "an", "please")

  private fun key(said: String) = PeopleMatcher.words(said).joinToString(" ")

  private fun write(picks: Map<String, Pick>) {
    val part = File(file.parentFile, "${file.name}.part")
    part.writeText(json.encodeToString(picks))
    java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    known = picks
  }
}
