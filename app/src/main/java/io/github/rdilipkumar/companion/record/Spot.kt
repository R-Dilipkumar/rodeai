package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.connectors.screen.RiskyActions
import io.github.rdilipkumar.companion.connectors.screen.ScreenItems
import io.github.rdilipkumar.companion.connectors.screen.ScreenNode
import io.github.rdilipkumar.companion.connectors.screen.ScreenWindow
import io.github.rdilipkumar.companion.connectors.screen.WindowKind
import kotlin.math.abs
import kotlinx.serialization.Serializable

/** One button, row or field, described by what a person sees so it can be found again on another day. */
@Serializable
data class Spot(
  val app: String = "",
  val label: String = "",
  val viewId: String = "",
  /** The last part of its class name, like ImageButton. */
  val kind: String = "",
  /** The words in the same row, for an icon that has none of its own. */
  val beside: List<String> = emptyList(),
  /** A switch or checkbox: pressing it twice puts it back. */
  val toggle: Boolean = false,
)

/** The app in front and the words on its screen. */
@Serializable
data class FrontScreen(val app: String, val words: List<String>)

/** What a finger was on: the kind of window, and the button in it when one could be told. */
@Serializable
data class UnderFinger(val window: WindowKind?, val app: String, val spot: Spot?, val password: Boolean = false)

object Spots {
  private const val MAX_BESIDE = 4
  private const val SAME_WORDS = 40
  private const val SOME_WORDS = 15
  private const val SAME_ID = 12
  private const val AROUND = 4
  private const val SAME_KIND = 2
  private const val PART_LETTERS = 4

  /** [windows] are topmost first, as the screen was just before the touch. */
  fun at(windows: List<ScreenWindow>, xPx: Int, yPx: Int): UnderFinger {
    val window = windows.firstOrNull { it.bounds.holds(xPx, yPx) } ?: return UnderFinger(null, "", null)
    val app = window.packageName.orEmpty()
    val path = window.root?.let { pathTo(it, xPx, yPx) }.orEmpty()
    val target = path.lastOrNull() ?: return UnderFinger(window.kind, app, null)
    return UnderFinger(window.kind, app, if (target.password) null else spot(app, path), target.password)
  }

  /** The field being typed in and its text, when the keyboard is up; null for a password field. */
  fun typing(windows: List<ScreenWindow>): Pair<Spot, String>? {
    if (windows.none { it.kind == WindowKind.KEYBOARD }) return null
    for (window in windows.filter { it.kind == WindowKind.APP }) {
      val path = window.root?.let { pathOf(it) { node -> node.editable && node.focused } } ?: continue
      val field = path.last()
      return if (field.password) null else spot(window.packageName.orEmpty(), path).copy(label = "", beside = emptyList()) to plain(field.text.orEmpty())
    }
    return null
  }

  private fun pathOf(node: ScreenNode, test: (ScreenNode) -> Boolean): List<ScreenNode>? =
    if (test(node)) listOf(node) else node.children.firstNotNullOfOrNull { pathOf(it, test) }?.let { listOf(node) + it }

  fun spot(app: String, path: List<ScreenNode>): Spot {
    val target = path.last()
    val label = plain(ScreenItems.of(listOf(target)).firstOrNull()?.label.orEmpty())
    val beside = path.dropLast(1).asReversed().map { row -> words(row).filter { it != label && it !in label } }.firstOrNull { it.isNotEmpty() }
    // A switch's own text is only its state, ON or OFF; its row says what it's for.
    val name = if (!target.checkable) label else target.description?.let(::plain)?.ifEmpty { null } ?: beside?.firstOrNull() ?: label
    return Spot(app, name, target.viewId.orEmpty(), target.className.orEmpty().substringAfterLast('.'), beside.orEmpty().filter { it != name }.take(MAX_BESIDE), target.checkable)
  }

  /** From the window down to the smallest thing at the point that can be pressed, else the smallest with words. */
  private fun pathTo(root: ScreenNode, xPx: Int, yPx: Int): List<ScreenNode> {
    val paths = mutableListOf<List<ScreenNode>>()
    fun walk(node: ScreenNode, above: List<ScreenNode>) {
      val path = above + node
      if (node.bounds?.holds(xPx, yPx) == true) paths += path
      node.children.forEach { walk(it, path) }
    }
    walk(root, emptyList())
    fun smallest(test: (ScreenNode) -> Boolean) =
      paths.filter { test(it.last()) }.minWithOrNull(compareBy({ it.last().bounds?.area }, { -it.size }))
    return smallest(::canPress) ?: smallest { !it.text.isNullOrBlank() || !it.description.isNullOrBlank() }.orEmpty()
  }

  /**
   * The thing on the screen now that [wanted] describes: its words first, then its ID, with the words around it and
   * [near] (where it was) telling two alike apart. Null when nothing has its words or its ID.
   */
  fun find(windows: List<ScreenWindow>, wanted: Spot, near: Pair<Int, Int>? = null): ScreenNode? {
    val label = wanted.label.lowercase()
    fun score(path: List<ScreenNode>, app: String): Int {
      val spot = spot(app, path)
      val own = words(path.last()).map(String::lowercase) + spot.label.lowercase()
      val words = when {
        label.isEmpty() -> 0
        label in own -> SAME_WORDS
        own.any { it.isNotEmpty() && (label in it || it in label && it.length >= PART_LETTERS) } -> SOME_WORDS
        else -> 0
      }
      val id = if (wanted.viewId.isNotEmpty() && wanted.viewId == spot.viewId) SAME_ID else 0
      if (words == 0 && id == 0) return 0
      return words + id + (if (wanted.kind.isNotEmpty() && wanted.kind == spot.kind) SAME_KIND else 0) + wanted.beside.count { it in spot.beside } * AROUND
    }
    val found = windows.filter { it.kind != WindowKind.KEYBOARD && it.kind != WindowKind.OVERLAY }.flatMap { window ->
      val app = window.packageName.orEmpty()
      window.root?.let { pressable(it, emptyList()) }.orEmpty().map { path -> path.last() to score(path, app) }
    }.filter { it.second > 0 }
    val best = found.maxOfOrNull { it.second } ?: return null
    return found.filter { it.second == best }.map { it.first }.minByOrNull { node ->
      val box = node.bounds
      if (near == null || box == null) 0 else abs((box.left + box.right) / 2 - near.first) + abs((box.top + box.bottom) / 2 - near.second)
    }
  }

  /** What a person would call [node]. */
  fun nameOf(node: ScreenNode): String = plain(ScreenItems.of(listOf(node)).firstOrNull()?.label.orEmpty())

  /**
   * Whether pressing [found] does more than the script's [wanted] words say: every dialog's OK button has the same ID, so
   * "OK" can turn out to be Delete, which the user was never asked about. A row that has the wanted words is the right
   * one, whatever else it says, like a chat's last message.
   */
  fun isRiskier(found: ScreenNode, wanted: String): Boolean {
    if (words(found).any { it.equals(wanted, ignoreCase = true) }) return false
    val name = nameOf(found)
    return RiskyActions.asksFirst(name) && !RiskyActions.asksFirst(wanted) || RiskyActions.isPermanent(name) && !RiskyActions.isPermanent(wanted)
  }

  private fun pressable(node: ScreenNode, above: List<ScreenNode>): List<List<ScreenNode>> {
    val path = above + node
    return (if (canPress(node)) listOf(path) else emptyList()) + node.children.flatMap { pressable(it, path) }
  }

  fun canPress(node: ScreenNode): Boolean = node.clickable || node.longClickable || node.checkable || node.editable

  /** Everything written in [node] and inside it, top to bottom, never from a password field. */
  fun words(node: ScreenNode): List<String> =
    if (node.password) emptyList()
    else (listOfNotNull(node.text?.let(::plain)?.ifEmpty { null } ?: node.description?.let(::plain)?.ifEmpty { null }) + node.children.flatMap(::words)).distinct()

  /** Without the invisible marks apps put around phone numbers to keep them left to right. */
  fun plain(text: String): String = text.filter { it.category != CharCategory.FORMAT }.trim()
}
