package io.github.rdilipkumar.companion.ui.panel

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.rdilipkumar.companion.CompanionApp
import io.github.rdilipkumar.companion.MainActivity
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import io.github.rdilipkumar.companion.ui.HarnessTheme
import io.github.rdilipkumar.companion.ui.TextSizeChoice
import io.github.rdilipkumar.companion.ui.ThemeChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "Companion"

class FloatingPanel(private val app: CompanionApp) {
  private var service: ScreenService? = null
  private var view: ComposeView? = null
  private var owner: OverlayOwner? = null
  private var wanted = false
  private var appInFront = false
  private var bubbleY = 0

  private val _expanded = MutableStateFlow(false)
  val expanded: StateFlow<Boolean> = _expanded.asStateFlow()

  private val _typing = MutableStateFlow(false)
  val typing: StateFlow<Boolean> = _typing.asStateFlow()

  private val params = WindowManager.LayoutParams(
    WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
    PixelFormat.TRANSLUCENT,
  )

  private val lockWatcher = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      when (intent.action) {
        Intent.ACTION_SCREEN_OFF -> hide()
        Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> showIfWanted()
      }
    }
  }

  init {
    val filter = IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_SCREEN_ON)
      addAction(Intent.ACTION_USER_PRESENT)
    }
    ContextCompat.registerReceiver(app, lockWatcher, filter, ContextCompat.RECEIVER_EXPORTED)
  }

  /** Opens the panel for a waiting question; false when the panel isn't on screen to show it. */
  fun showQuestion(): Boolean {
    if (view == null) return false
    if (!_expanded.value) expand()
    return true
  }

  fun attach(newService: ScreenService?) {
    if (newService === service) return
    service?.let { old ->
      hide()
      old.onGesture = null
    }
    service = newService
    if (newService == null) return
    newService.onGesture = { running -> setFlag(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, running) }
    bubbleY = newService.resources.displayMetrics.heightPixels / 3
    showIfWanted()
  }

  fun setWanted(on: Boolean) {
    wanted = on
    if (on) showIfWanted() else hide()
  }

  /** The app's own screen is open: the bubble would only cover it, so it waits until the user leaves. */
  fun setAppInFront(inFront: Boolean) {
    appInFront = inFront
    if (inFront) hide() else showIfWanted()
  }

  fun expand() {
    app.conversation.wake()
    _expanded.value = true
    params.width = WindowManager.LayoutParams.MATCH_PARENT
    params.gravity = Gravity.TOP
    params.x = 0
    params.y = dp(EXPANDED_TOP_DP)
    update()
  }

  fun collapse() {
    setTyping(false)
    _expanded.value = false
    placeBubble()
    update()
  }

  fun setTyping(on: Boolean) {
    _typing.value = on
    setFlag(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, !on)
  }

  fun moveBubbleBy(pixels: Float) {
    if (_expanded.value) return
    val screenHeight = service?.resources?.displayMetrics?.heightPixels ?: return
    bubbleY = (bubbleY + pixels.toInt()).coerceIn(0, screenHeight - dp(BUBBLE_SIZE_DP * 2))
    params.y = bubbleY
    update()
  }

  fun openApp() {
    val context = service ?: return
    context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    collapse()
  }

  private fun showIfWanted() {
    val context = service ?: return
    if (!wanted || appInFront || view != null) return
    if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
    val newOwner = OverlayOwner().also { it.start() }
    val newView = ComposeView(context).apply {
      setViewTreeLifecycleOwner(newOwner)
      setViewTreeSavedStateRegistryOwner(newOwner)
      setContent {
        val themeId by app.settings.themeId.collectAsState()
        val textSizeId by app.settings.textSizeId.collectAsState()
        HarnessTheme(ThemeChoice.byId(themeId), TextSizeChoice.byId(textSizeId)) { PanelContent(app, this@FloatingPanel) }
      }
    }
    _expanded.value = false
    _typing.value = false
    params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
    params.token = null
    placeBubble()
    try {
      context.getSystemService(WindowManager::class.java).addView(newView, params)
      view = newView
      owner = newOwner
    } catch (e: WindowManager.BadTokenException) {
      Log.e(TAG, "The floating panel could not be shown", e)
      newOwner.stop()
    }
  }

  private fun hide() {
    val shown = view ?: return
    try {
      service?.getSystemService(WindowManager::class.java)?.removeViewImmediate(shown)
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "The floating panel was already gone", e)
    }
    view = null
    owner?.stop()
    owner = null
  }

  private fun placeBubble() {
    params.width = WindowManager.LayoutParams.WRAP_CONTENT
    params.gravity = Gravity.TOP or Gravity.END
    params.x = dp(BUBBLE_MARGIN_DP)
    params.y = bubbleY
  }

  private fun setFlag(flag: Int, on: Boolean) {
    params.flags = if (on) params.flags or flag else params.flags and flag.inv()
    update()
  }

  private fun update() {
    val shown = view ?: return
    service?.getSystemService(WindowManager::class.java)?.updateViewLayout(shown, params)
  }

  private fun dp(value: Int): Int = ((service?.resources?.displayMetrics?.density ?: 1f) * value).toInt()

  private companion object {
    const val EXPANDED_TOP_DP = 40
    const val BUBBLE_MARGIN_DP = 6
    const val BUBBLE_SIZE_DP = 52
  }
}

internal class OverlayOwner : SavedStateRegistryOwner {
  private val lifecycleRegistry = LifecycleRegistry(this)
  private val savedStateController = SavedStateRegistryController.create(this)

  override val lifecycle: Lifecycle get() = lifecycleRegistry
  override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

  fun start() {
    savedStateController.performRestore(null)
    lifecycleRegistry.currentState = Lifecycle.State.RESUMED
  }

  fun stop() {
    lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
  }
}
