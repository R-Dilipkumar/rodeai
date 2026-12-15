package io.github.rdilipkumar.companion.ui.panel

import android.graphics.PixelFormat
import android.util.Log
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.rdilipkumar.companion.CompanionApp
import io.github.rdilipkumar.companion.connectors.screen.ScreenService
import io.github.rdilipkumar.companion.ui.HarnessTheme
import io.github.rdilipkumar.companion.ui.TextSizeChoice
import io.github.rdilipkumar.companion.ui.ThemeChoice

private const val TAG = "Companion"

/** A small piece of this app over every other app, through screen control. */
class Overlay(private val app: CompanionApp, private val service: ScreenService, gravity: Int, fillWidth: Boolean = false) {
  private var view: ComposeView? = null
  private var owner: OverlayOwner? = null
  private val params = WindowManager.LayoutParams(
    if (fillWidth) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
    PixelFormat.TRANSLUCENT,
  ).also { it.gravity = gravity }

  /** Returns false when it couldn't be put up. */
  fun show(yPx: Int, content: @Composable () -> Unit): Boolean {
    hide()
    params.y = yPx
    val newOwner = OverlayOwner().also { it.start() }
    val newView = ComposeView(service).apply {
      setViewTreeLifecycleOwner(newOwner)
      setViewTreeSavedStateRegistryOwner(newOwner)
      setContent {
        val themeId by app.settings.themeId.collectAsState()
        val textSizeId by app.settings.textSizeId.collectAsState()
        HarnessTheme(ThemeChoice.byId(themeId), TextSizeChoice.byId(textSizeId), content)
      }
    }
    return try {
      service.getSystemService(WindowManager::class.java).addView(newView, params)
      view = newView
      owner = newOwner
      true
    } catch (e: WindowManager.BadTokenException) {
      Log.e(TAG, "An overlay could not be shown", e)
      newOwner.stop()
      false
    }
  }

  fun moveBy(yPx: Int) {
    val shown = view ?: return
    params.y = (params.y + yPx).coerceAtLeast(0)
    service.getSystemService(WindowManager::class.java).updateViewLayout(shown, params)
  }

  fun hide() {
    val shown = view ?: return
    try {
      service.getSystemService(WindowManager::class.java).removeViewImmediate(shown)
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "An overlay was already gone", e)
    }
    view = null
    owner?.stop()
    owner = null
  }
}
