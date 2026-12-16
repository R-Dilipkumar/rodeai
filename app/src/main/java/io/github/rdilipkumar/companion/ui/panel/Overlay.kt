package io.github.rdilipkumar.companion.ui.panel

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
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

/** A small piece of this app over other apps, except the few that hide such pieces, like Settings: through "display over other apps", else through screen control. */
class Overlay(private val app: CompanionApp, gravity: Int, fillWidth: Boolean = false) {
  private val context: Context = if (canDraw(app)) app else ScreenService.current.value ?: app
  private val windows = context.getSystemService(WindowManager::class.java)
  private var view: ComposeView? = null
  private var owner: OverlayOwner? = null
  private val params = WindowManager.LayoutParams(
    if (fillWidth) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.WRAP_CONTENT,
    if (canDraw(app)) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
    PixelFormat.TRANSLUCENT,
  ).also { it.gravity = gravity }

  /** Returns false when it couldn't be put up. */
  fun show(yPx: Int, content: @Composable () -> Unit): Boolean {
    hide()
    if (!possible(app)) return false
    params.y = yPx
    val newOwner = OverlayOwner().also { it.start() }
    val newView = ComposeView(context).apply {
      setViewTreeLifecycleOwner(newOwner)
      setViewTreeSavedStateRegistryOwner(newOwner)
      setContent {
        val themeId by app.settings.themeId.collectAsState()
        val textSizeId by app.settings.textSizeId.collectAsState()
        HarnessTheme(ThemeChoice.byId(themeId), TextSizeChoice.byId(textSizeId), content)
      }
    }
    return try {
      windows.addView(newView, params)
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
    windows.updateViewLayout(shown, params)
  }

  fun hide() {
    val shown = view ?: return
    try {
      windows.removeViewImmediate(shown)
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "An overlay was already gone", e)
    }
    view = null
    owner?.stop()
    owner = null
  }

  companion object {
    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun possible(context: Context): Boolean = canDraw(context) || ScreenService.current.value != null
  }
}
