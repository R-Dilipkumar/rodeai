package io.github.rdilipkumar.companion.connectors.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import io.github.rdilipkumar.companion.agent.tools.ToolFailure
import io.github.rdilipkumar.companion.agent.tools.ToolInputException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val TAG = "Companion"

class ScreenService : AccessibilityService() {
  @Volatile private var lastEventAtMs = 0L
  @Volatile private var latest: List<ScreenItem> = emptyList()
  @Volatile private var latestReadAtMs = 0L
  @Volatile private var lastWindowChangeAtMs = 0L
  @Volatile var onGesture: ((running: Boolean) -> Unit)? = null
  @Volatile var showTouches: () -> Boolean = { true }
  @Volatile private var marks: TouchMarks? = null
  @Volatile private var watcher: ((AccessibilityEvent) -> Unit)? = null

  override fun onServiceConnected() {
    super.onServiceConnected()
    Log.i(TAG, "Screen control connected (${System.identityHashCode(this)})")
    marks = TouchMarks(this).also(TouchMarks::attach)
    _current.value = this
  }

  fun markTouch(xPx: Float, yPx: Float) {
    if (showTouches()) marks?.show(xPx, yPx)
  }

  private fun markNode(node: AccessibilityNodeInfo) {
    val bounds = Rect().also(node::getBoundsInScreen)
    if (!bounds.isEmpty) markTouch(bounds.exactCenterX(), bounds.exactCenterY())
  }

  fun otherAppInFront(): Boolean = topAppPackage().let { it != null && it != packageName }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event != null) watcher?.invoke(event)
    val now = SystemClock.uptimeMillis()
    lastEventAtMs = now
    val type = event?.eventType
    val changesList = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_VIEW_SCROLLED
    if (changesList && event?.packageName?.toString() != packageName) lastWindowChangeAtMs = now
  }

  override fun onInterrupt() = Unit

  override fun onUnbind(intent: Intent?): Boolean {
    Log.i(TAG, "Screen control unbound (${System.identityHashCode(this)})")
    if (_current.value === this) _current.value = null
    marks?.detach()
    marks = null
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    Log.i(TAG, "Screen control stopped (${System.identityHashCode(this)})")
    if (_current.value === this) _current.value = null
    marks?.detach()
    marks = null
    super.onDestroy()
  }

  suspend fun read(): String = withContext(Dispatchers.Default) {
    latestReadAtMs = SystemClock.uptimeMillis()
    val roots = appWindowRoots()
    val trees = roots.mapNotNull { copy(it, 0, intArrayOf(MAX_NODES)) }
    val list = ScreenItems.limit(ScreenItems.of(trees))
    latest = list.items
    ScreenItems.render(roots.firstOrNull()?.packageName?.toString()?.let(::appLabel), list)
  }

  fun listIsOutdated(): Boolean = latest.isEmpty() || lastWindowChangeAtMs > latestReadAtMs

  fun forgetList() {
    latest = emptyList()
  }

  fun onlySafeField(): ScreenItem? = latest.singleOrNull { it.role == ItemRole.FIELD }
    ?.takeIf { it.state?.startsWith("empty") == true || RiskyActions.isSearchField(it.label) }

  fun item(number: Long): ScreenItem {
    val items = latest
    if (number !in 1..items.size) throw ToolInputException("number must be from 1 to ${items.size}, got $number")
    return items[(number - 1).toInt()]
  }

  suspend fun stillShows(item: ScreenItem): Boolean = withContext(Dispatchers.Default) {
    val node = item.handle as? AccessibilityNodeInfo ?: return@withContext false
    if (!node.refresh() || !node.isVisibleToUser) return@withContext false
    val snapshot = copy(node, 0, intArrayOf(MAX_NODES)) ?: return@withContext false
    ScreenItems.of(listOf(snapshot)).firstOrNull()?.label == item.label
  }

  suspend fun waitForApp(appPackage: String): Boolean = waitFor { topAppPackage() == appPackage }

  suspend fun waitForOtherAppInFront(): Boolean = waitFor { topAppPackage().let { it != null && it != packageName } }

  private suspend fun waitFor(test: () -> Boolean): Boolean = withContext(Dispatchers.Default) {
    val giveUpAt = SystemClock.uptimeMillis() + APP_WAIT_MS
    while (SystemClock.uptimeMillis() < giveUpAt) {
      if (test()) return@withContext true
      delay(POLL_MS)
    }
    false
  }

  private fun topAppPackage(): String? =
    windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }?.root?.packageName?.toString()

  suspend fun tap(item: ScreenItem, hold: Boolean): String = withContext(Dispatchers.Default) {
    val node = fresh(item)
    markNode(node)
    val action = if (hold) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
    val target = selfOrParent(node) { if (hold) it.isLongClickable else it.isClickable }
    val done = target?.performAction(action) == true || tapAt(node, hold)
    if (!done) throw ToolFailure("Tapping ${item.describe()} didn't work.")
    settle()
    "${if (hold) "Pressed and held" else "Tapped"} ${item.describe()}.\n${read()}"
  }

  suspend fun type(
    item: ScreenItem,
    text: String,
    enter: Boolean,
    beforeEnter: suspend (fieldLabel: String) -> Unit,
  ): String = withContext(Dispatchers.Default) {
    if (item.role == ItemRole.TEXT || item.role == ItemRole.LIST) {
      val fields = latest.withIndex().filter { it.value.role == ItemRole.FIELD }.map { "${it.index + 1} (${it.value.describe()})" }
      val hint = if (fields.isEmpty()) "There is no field on this screen, so a button may need tapping first." else "Fields on this screen: ${fields.joinToString()}."
      throw ToolInputException("${item.describe()} is not something to type into. $hint")
    }
    var node = fresh(item)
    markNode(node)
    var field = item.describe()
    var fieldLabel = item.label
    if (!node.isEditable) {
      val opened = selfOrParent(node) { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || tapAt(node, false)
      if (!opened) throw ToolFailure("${item.describe()} isn't a text field, and tapping it didn't work.")
      settle()
      node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
        ?: throw ToolFailure("${item.describe()} isn't a text field, and tapping it didn't open one.")
      fieldLabel = labelOf(node) ?: item.label
      field = "field \"$fieldLabel\""
    }
    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
    if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) throw ToolFailure("Typing into $field didn't work.")
    val typed = "Typed \"$text\" into $field"
    if (!enter) {
      settle()
      return@withContext "$typed.\n${read()}"
    }
    beforeEnter(fieldLabel)
    settle()
    val before = read()
    val pressed = pressEnter(node)
    settle()
    val after = read()
    val result = when {
      !pressed -> ", but this field has no Enter key, so tap its search or send button instead"
      after == before -> " and pressed Enter, but nothing on the screen changed, so Enter may not have worked"
      else -> " and pressed Enter"
    }
    "$typed$result.\n$after"
  }

  suspend fun scroll(direction: String, item: ScreenItem?): String = withContext(Dispatchers.Default) {
    val before = read()
    val target = item?.let { listItem -> selfOrParent(fresh(listItem)) { it.isScrollable } } ?: bestScrollable(direction)
    val done = (target != null && scrollNode(target, direction)) || swipe(direction)
    if (!done) throw ToolFailure("Scrolling $direction didn't work.")
    settle()
    val after = read()
    if (after == before) "Tried to scroll $direction, but nothing moved, so this may be the end.\n$after" else "Scrolled $direction.\n$after"
  }

  suspend fun press(name: String): String = withContext(Dispatchers.Default) {
    val button = name.trim().lowercase().replace(' ', '_')
    val action = when (button) {
      "back" -> GLOBAL_ACTION_BACK
      "home" -> GLOBAL_ACTION_HOME
      "recent_apps" -> GLOBAL_ACTION_RECENTS
      "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
      "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
      "lock_screen" -> GLOBAL_ACTION_LOCK_SCREEN
      "screenshot" -> GLOBAL_ACTION_TAKE_SCREENSHOT
      else -> throw ToolInputException("button must be one of ${ScreenTools.buttons.joinToString()}, got \"$button\"")
    }
    if (!performGlobalAction(action)) throw ToolFailure("Pressing ${button.replace('_', ' ')} didn't work.")
    settle()
    "Pressed ${button.replace('_', ' ')}.\n${read()}"
  }

  private fun pressEnter(node: AccessibilityNodeInfo): Boolean {
    if (pressKeyboardAction(node.packageName?.toString())) return true
    node.refresh()
    val enterId = AccessibilityAction.ACTION_IME_ENTER.id
    return node.actionList.any { it.id == enterId } && node.performAction(enterId)
  }

  private fun pressKeyboardAction(fieldPackage: String?): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    val method = inputMethod ?: return false
    val editor = method.currentInputEditorInfo ?: return false
    if (!method.currentInputStarted || editor.packageName != fieldPackage) return false
    val connection = method.currentInputConnection ?: return false
    val action = editor.imeOptions and EditorInfo.IME_MASK_ACTION
    if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
      connection.performEditorAction(action)
    } else {
      connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
      connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    }
    return true
  }

  /** Hands every event to [listener], presses and typing included, until called with null. */
  fun watch(listener: ((AccessibilityEvent) -> Unit)?) {
    watcher = listener
    serviceInfo = serviceInfo.apply {
      eventTypes = if (listener == null) eventTypes and WATCHED_TYPES.inv() else eventTypes or WATCHED_TYPES
      notificationTimeout = if (listener == null) QUIET_EVENTS_MS else 0
    }
  }

  fun copyOf(node: AccessibilityNodeInfo): ScreenNode? = copy(node, 0, intArrayOf(MAX_NODES))

  /** Every window on the screen with what's in it, the topmost first. */
  fun copyWindows(): List<ScreenWindow> = windows.sortedByDescending { it.layer }.map { window ->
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
      root = root?.takeIf { window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { copy(it, 0, intArrayOf(MAX_NODES)) },
    )
  }

  private fun Rect.toBox() = Box(left, top, right, bottom)

  private fun appWindowRoots(): List<AccessibilityNodeInfo> {
    val screenHeight = screenBounds().height()
    return windows.filter { window ->
      when (window.type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> true
        AccessibilityWindowInfo.TYPE_SYSTEM -> Rect().also(window::getBoundsInScreen).height() > screenHeight * BIG_SYSTEM_WINDOW_SHARE
        else -> false
      }
    }.mapNotNull { it.root }.filter { it.packageName?.toString() != packageName }
  }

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
      password = node.isPassword,
      focused = node.isFocused,
      bounds = Rect().also(node::getBoundsInScreen).toBox(),
      children = children,
      handle = node,
    )
  }

  private fun fresh(item: ScreenItem): AccessibilityNodeInfo {
    val node = item.handle as? AccessibilityNodeInfo ?: throw ToolFailure("${item.describe()} can't be touched.")
    if (!node.refresh() || !node.isVisibleToUser) {
      throw ToolFailure("The screen changed since it was read, so nothing was done. Read the screen again.")
    }
    return node
  }

  private fun selfOrParent(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
    var current: AccessibilityNodeInfo? = node
    repeat(MAX_PARENT_STEPS) {
      val candidate = current ?: return null
      if (test(candidate)) return candidate
      current = candidate.parent
    }
    return null
  }

  private fun bestScrollable(direction: String): AccessibilityNodeInfo? {
    var best: AccessibilityNodeInfo? = null
    var bestArea = 0
    var bestDepth = -1
    val budget = intArrayOf(MAX_NODES)
    fun walk(node: AccessibilityNodeInfo, depth: Int) {
      if (!node.isVisibleToUser || depth > MAX_DEPTH || budget[0]-- <= 0) return
      if (node.isScrollable && canScroll(node, direction)) {
        val bounds = Rect().also(node::getBoundsInScreen)
        val area = bounds.width() * bounds.height()
        if (area > bestArea || (area == bestArea && depth > bestDepth)) {
          best = node
          bestArea = area
          bestDepth = depth
        }
      }
      for (index in 0 until node.childCount) node.getChild(index)?.let { walk(it, depth + 1) }
    }
    appWindowRoots().forEach { walk(it, 0) }
    return best
  }

  private fun exactScroll(direction: String): AccessibilityAction = when (direction) {
    "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
    "up" -> AccessibilityAction.ACTION_SCROLL_UP
    "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
    "right" -> AccessibilityAction.ACTION_SCROLL_RIGHT
    else -> throw ToolInputException("direction must be one of ${ScreenTools.directions.joinToString()}, got \"$direction\"")
  }

  private fun canScroll(node: AccessibilityNodeInfo, direction: String): Boolean =
    node.actionList.any { it.id == exactScroll(direction).id } || ((direction == "down" || direction == "up") && scrollsVertically(node))

  private fun scrollsVertically(node: AccessibilityNodeInfo): Boolean {
    val collection = node.collectionInfo ?: return false
    return collection.columnCount <= 1 && collection.rowCount != 1
  }

  private fun scrollNode(node: AccessibilityNodeInfo, direction: String): Boolean {
    val exact = exactScroll(direction)
    if (node.actionList.any { it.id == exact.id }) return node.performAction(exact.id)
    if (!scrollsVertically(node)) return false
    return when (direction) {
      "down" -> node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
      "up" -> node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
      else -> false
    }
  }

  private fun labelOf(node: AccessibilityNodeInfo): String? {
    val snapshot = copy(node, 0, intArrayOf(MAX_NODES)) ?: return null
    return ScreenItems.of(listOf(snapshot)).firstOrNull()?.label?.takeIf { it.isNotEmpty() }
  }

  private suspend fun swipe(direction: String): Boolean {
    val screen = screenBounds()
    val width = screen.width().toFloat()
    val height = screen.height().toFloat()
    val (from, to) = when (direction) {
      "down" -> PointF(width / 2, height * 0.7f) to PointF(width / 2, height * 0.3f)
      "up" -> PointF(width / 2, height * 0.3f) to PointF(width / 2, height * 0.7f)
      "right" -> PointF(width * 0.8f, height / 2) to PointF(width * 0.2f, height / 2)
      else -> PointF(width * 0.2f, height / 2) to PointF(width * 0.8f, height / 2)
    }
    return gesture(Path().apply { moveTo(from.x, from.y); lineTo(to.x, to.y) }, SWIPE_MS)
  }

  private suspend fun tapAt(node: AccessibilityNodeInfo, hold: Boolean): Boolean {
    val bounds = Rect().also(node::getBoundsInScreen)
    if (bounds.isEmpty) return false
    val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
    return gesture(path, if (hold) HOLD_MS else TAP_MS)
  }

  private suspend fun gesture(path: Path, durationMs: Long): Boolean = withContext(Dispatchers.Main) {
    val listener = onGesture
    try {
      listener?.invoke(true)
      if (listener != null) delay(PASS_THROUGH_WAIT_MS)
      suspendCancellableCoroutine { continuation ->
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val callback = object : GestureResultCallback() {
          override fun onCompleted(gestureDescription: GestureDescription?) {
            if (continuation.isActive) continuation.resume(true)
          }

          override fun onCancelled(gestureDescription: GestureDescription?) {
            if (continuation.isActive) continuation.resume(false)
          }
        }
        if (!dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), callback, null)) continuation.resume(false)
      }
    } finally {
      listener?.invoke(false)
    }
  }

  private suspend fun settle() {
    delay(SETTLE_FIRST_MS)
    val giveUpAt = SystemClock.uptimeMillis() + SETTLE_MAX_MS
    while (SystemClock.uptimeMillis() < giveUpAt && SystemClock.uptimeMillis() - lastEventAtMs < QUIET_MS) delay(POLL_MS)
  }

  private fun screenBounds(): Rect = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

  private fun appLabel(packageName: String): String = try {
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
  } catch (_: PackageManager.NameNotFoundException) {
    packageName
  }

  companion object {
    private val _current = MutableStateFlow<ScreenService?>(null)
    val current: StateFlow<ScreenService?> = _current.asStateFlow()

    /** Only while [watch] has a listener: the rest of the time the service doesn't see presses or typing. */
    private const val WATCHED_TYPES = AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_LONG_CLICKED or
      AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
    /** The same as notificationTimeout in screen_service.xml. */
    private const val QUIET_EVENTS_MS = 100L
    private const val MAX_NODES = 800
    private const val MAX_DEPTH = 40
    private const val MAX_PARENT_STEPS = 6
    private const val BIG_SYSTEM_WINDOW_SHARE = 0.3
    private const val TAP_MS = 60L
    private const val HOLD_MS = 800L
    private const val SWIPE_MS = 350L
    private const val SETTLE_FIRST_MS = 400L
    private const val SETTLE_MAX_MS = 2500L
    private const val QUIET_MS = 500L
    private const val POLL_MS = 100L
    private const val APP_WAIT_MS = 3000L
    private const val PASS_THROUGH_WAIT_MS = 80L
  }
}
