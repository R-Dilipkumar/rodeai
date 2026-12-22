package io.github.rdilipkumar.companion.connectors.screen

import android.graphics.Rect
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** Copies what's on the screen out of Android, for screen control and for the recorder in the shell. */
object NodeCopy {
  const val MAX_NODES = 800
  const val MAX_DEPTH = 40

  /** Every window on the screen with what's in it, the topmost first. The keyboard's keys are left out. */
  fun windows(windows: List<AccessibilityWindowInfo>): List<ScreenWindow> = windows.sortedByDescending { it.layer }.map { window ->
    val root = window.root
    ScreenWindow(
      packageName = root?.packageName?.toString(),
      title = window.title?.toString(),
      kind = when (window.type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> WindowKind.APP
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowKind.KEYBOARD
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> WindowKind.OVERLAY
        else -> WindowKind.SYSTEM
      },
      bounds = Rect().also(window::getBoundsInScreen).toBox(),
      root = root?.takeIf { window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { of(it) },
    )
  }

  /** Also when the eye icon shows it: then only the field's own type still says it's a password. */
  fun isPassword(node: AccessibilityNodeInfo): Boolean {
    val kind = node.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
    return node.isPassword || kind in passwordKinds
  }

  private val passwordKinds = setOf(
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
  )

  fun of(node: AccessibilityNodeInfo): ScreenNode? = copy(node, 0, intArrayOf(MAX_NODES))

  @Suppress("DEPRECATION")
  private fun copy(node: AccessibilityNodeInfo, depth: Int, budget: IntArray): ScreenNode? {
    if (!node.isVisibleToUser || depth > MAX_DEPTH || budget[0]-- <= 0) return null
    val children = (0 until node.childCount).mapNotNull { index -> node.getChild(index)?.let { copy(it, depth + 1, budget) } }
    return ScreenNode(
      text = node.text?.toString()?.takeUnless { node.isShowingHintText },
      description = node.contentDescription?.toString(),
      hint = node.hintText?.toString(),
      viewId = node.viewIdResourceName,
      className = node.className?.toString(),
      clickable = node.isClickable,
      longClickable = node.isLongClickable,
      editable = node.isEditable,
      checkable = node.isCheckable,
      checked = node.isChecked,
      scrollable = node.isScrollable,
      enabled = node.isEnabled,
      selected = node.isSelected,
      password = isPassword(node),
      focused = node.isFocused,
      bounds = Rect().also(node::getBoundsInScreen).toBox(),
      children = children,
      handle = node,
    )
  }

  private fun Rect.toBox() = Box(left, top, right, bottom)
}
