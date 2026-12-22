package io.github.rdilipkumar.companion.connectors.screen

import io.github.rdilipkumar.companion.agent.tools.ToolResults
import java.util.Collections
import java.util.IdentityHashMap

enum class ItemRole(val word: String) {
  BUTTON("button"),
  FIELD("field"),
  SWITCH("switch"),
  CHECKBOX("checkbox"),
  TEXT("text"),
  LIST("list"),
}

/** A rectangle on the screen, in pixels. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
  val area: Long get() = (right - left).toLong().coerceAtLeast(0) * (bottom - top).coerceAtLeast(0)

  fun holds(xPx: Int, yPx: Int): Boolean = xPx in left until right && yPx in top until bottom
}

enum class WindowKind { APP, SYSTEM, KEYBOARD, OVERLAY }

data class ScreenWindow(val packageName: String?, val title: String?, val kind: WindowKind, val bounds: Box, val root: ScreenNode?)

data class ScreenNode(
  val text: String? = null,
  val description: String? = null,
  val hint: String? = null,
  val viewId: String? = null,
  val className: String? = null,
  val clickable: Boolean = false,
  val longClickable: Boolean = false,
  val editable: Boolean = false,
  val checkable: Boolean = false,
  val checked: Boolean = false,
  val scrollable: Boolean = false,
  val enabled: Boolean = true,
  val selected: Boolean = false,
  val password: Boolean = false,
  val focused: Boolean = false,
  val bounds: Box? = null,
  val children: List<ScreenNode> = emptyList(),
  val handle: Any? = null,
)

data class ScreenItem(val role: ItemRole, val label: String, val state: String? = null, val handle: Any? = null) {
  fun describe(): String = if (label.isEmpty()) role.word else "${role.word} \"$label\""
}

data class ScreenList(val items: List<ScreenItem>, val notShown: Int)

object ScreenItems {
  const val MAX_ITEMS = 40
  const val MAX_LABEL_CHARS = 60
  private const val MAX_LABEL_PARTS = 3

  fun of(roots: List<ScreenNode>): List<ScreenItem> {
    val items = mutableListOf<ScreenItem>()
    val used = Collections.newSetFromMap(IdentityHashMap<ScreenNode, Boolean>())
    roots.forEach { collect(it, items, used) }
    return items.filterIndexed { index, item ->
      index == 0 || item.role != ItemRole.TEXT || items[index - 1].label != item.label
    }
  }

  fun limit(items: List<ScreenItem>, maxItems: Int = MAX_ITEMS): ScreenList {
    if (items.size <= maxItems) return ScreenList(items, 0)
    val byIndex = items.withIndex()
    val actionable = byIndex.filter { it.value.role != ItemRole.TEXT }.take(maxItems)
    val texts = byIndex.filter { it.value.role == ItemRole.TEXT }.take(maxItems - actionable.size)
    val kept = (actionable + texts).sortedBy { it.index }.map { it.value }
    return ScreenList(kept, items.size - kept.size)
  }

  fun render(appName: String?, list: ScreenList): String = buildString {
    append(ToolResults.SCREEN_START)
    appName?.let { append(": $it") }
    if (list.items.isEmpty()) {
      append(" (nothing to read or tap)")
      return@buildString
    }
    list.items.forEachIndexed { index, item ->
      append("\n${index + 1}. ${item.describe()}")
      item.state?.let { append(" $it") }
    }
    if (list.notShown > 0) append("\n(${list.notShown} more not shown; scroll to see them)")
    else if (list.items.any { it.role == ItemRole.LIST }) append("\n(there may be more; scroll if what you need isn't here)")
  }

  private fun collect(node: ScreenNode, out: MutableList<ScreenItem>, used: MutableSet<ScreenNode>) {
    if (node in used) return
    when {
      node.editable -> {
        out += field(node)
        return
      }
      node.clickable || node.longClickable || node.checkable -> {
        val item = actionable(node, used)
        val hasInnerActions = node.children.any { containsAction(it) }
        if (item.label.isNotEmpty() || item.role != ItemRole.BUTTON || !hasInnerActions) out += item
        node.children.forEach { collectActionsOnly(it, out, used) }
        return
      }
      node.scrollable -> out += ScreenItem(ItemRole.LIST, ownLabel(node) ?: "", "scrolls", node.handle)
      else -> ownLabel(node)?.let { out += ScreenItem(ItemRole.TEXT, it, null, node.handle) }
    }
    node.children.forEach { collect(it, out, used) }
  }

  private fun collectActionsOnly(node: ScreenNode, out: MutableList<ScreenItem>, used: MutableSet<ScreenNode>) {
    if (isAction(node) || node.scrollable) collect(node, out, used) else node.children.forEach { collectActionsOnly(it, out, used) }
  }

  private fun field(node: ScreenNode): ScreenItem {
    val label = clean(node.hint) ?: clean(node.description) ?: idWords(node.viewId) ?: "text box"
    val content = clean(node.text)
    val state = when {
      node.password -> if (content == null) "empty" else "has hidden text"
      content == null || content == label -> "empty"
      else -> "says \"$content\""
    }
    return ScreenItem(ItemRole.FIELD, label, withEnabled(state, node), node.handle)
  }

  private fun actionable(node: ScreenNode, used: MutableSet<ScreenNode>): ScreenItem {
    val toggle = if (node.checkable) node else innerToggle(node)
    if (toggle != null && toggle !== node) used += toggle
    val label = ownLabel(node) ?: textsBelow(node).takeIf { it.isNotEmpty() }?.let { joinParts(it) } ?: idWords(node.viewId) ?: ""
    val role = when {
      toggle == null -> ItemRole.BUTTON
      toggle.className.orEmpty().let { "Switch" in it || "Toggle" in it } -> ItemRole.SWITCH
      else -> ItemRole.CHECKBOX
    }
    val state = when {
      toggle != null -> if (toggle.checked) "on" else "off"
      node.selected -> "selected"
      else -> null
    }
    return ScreenItem(role, label, withEnabled(state, node), node.handle)
  }

  private fun innerToggle(node: ScreenNode): ScreenNode? {
    val toggles = mutableListOf<ScreenNode>()
    fun walk(child: ScreenNode) {
      if (child.checkable) {
        toggles += child
        return
      }
      if (child.clickable || child.editable) return
      child.children.forEach(::walk)
    }
    node.children.forEach(::walk)
    return toggles.singleOrNull()?.takeIf { ownLabel(it) == null }
  }

  private fun textsBelow(node: ScreenNode): List<String> {
    val parts = mutableListOf<String>()
    fun walk(child: ScreenNode) {
      if (isAction(child) || parts.size >= MAX_LABEL_PARTS) return
      ownLabel(child)?.let { if (it !in parts) parts += it }
      child.children.forEach(::walk)
    }
    node.children.forEach(::walk)
    return parts
  }

  private fun isAction(node: ScreenNode): Boolean = node.clickable || node.longClickable || node.editable || node.checkable

  private fun containsAction(node: ScreenNode): Boolean = isAction(node) || node.children.any(::containsAction)

  private fun withEnabled(state: String?, node: ScreenNode): String? =
    if (node.enabled) state else listOfNotNull(state, "disabled").joinToString(", ")

  private fun ownLabel(node: ScreenNode): String? = clean(node.text) ?: clean(node.description)

  private fun joinParts(parts: List<String>): String = cut(parts.joinToString(" / "))

  private fun idWords(viewId: String?): String? {
    val name = viewId?.substringAfter(":id/", "")?.takeIf { it.isNotEmpty() } ?: return null
    if (!name.all { it.isLetter() || it == '_' }) return null
    // sendButton says Send as much as send_button does.
    return name.replace('_', ' ').replace(Regex("(?<=\\p{Ll})(?=\\p{Lu})"), " ").trim().ifEmpty { null }
  }

  private fun clean(text: String?): String? {
    val flat = text?.replace("<|", "<")?.replace("|>", ">")?.replace(Regex("\\s+"), " ")?.trim()
    if (flat.isNullOrEmpty()) return null
    return cut(flat)
  }

  private fun cut(text: String): String = if (text.length <= MAX_LABEL_CHARS) text else text.take(MAX_LABEL_CHARS - 1).trimEnd() + "…"
}
