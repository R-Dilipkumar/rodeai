package io.github.rdilipkumar.companion.record

import io.github.rdilipkumar.companion.connectors.screen.ScreenItems
import io.github.rdilipkumar.companion.connectors.screen.ScreenNode
import io.github.rdilipkumar.companion.connectors.screen.ScreenWindow
import io.github.rdilipkumar.companion.connectors.screen.WindowKind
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
)

/** What a finger was on: the kind of window, and the button in it when one could be told. */
@Serializable
data class UnderFinger(val window: WindowKind?, val app: String, val spot: Spot?, val password: Boolean = false)

object Spots {
  private const val MAX_BESIDE = 4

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
    return Spot(app, label, target.viewId.orEmpty(), target.className.orEmpty().substringAfterLast('.'), beside.orEmpty().take(MAX_BESIDE))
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

  fun canPress(node: ScreenNode): Boolean = node.clickable || node.longClickable || node.checkable || node.editable

  private fun words(node: ScreenNode): List<String> =
    if (node.password) emptyList()
    else (listOfNotNull(node.text?.let(::plain)?.ifEmpty { null } ?: node.description?.let(::plain)?.ifEmpty { null }) + node.children.flatMap(::words)).distinct()

  /** Without the invisible marks apps put around phone numbers to keep them left to right. */
  fun plain(text: String): String = text.filter { it.category != CharCategory.FORMAT }.trim()
}
