package io.github.rdilipkumar.companion.record.shell

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Point
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import io.github.rdilipkumar.companion.connectors.screen.NodeCopy
import io.github.rdilipkumar.companion.connectors.screen.ScreenWindow

/** The screen's size as it's turned now. [quarterTurns] is Display.getRotation, [edgePx] how wide the back-swipe edge is. */
data class ScreenShape(val widthPx: Int, val heightPx: Int, val quarterTurns: Int, val edgePx: Int)

/**
 * Sees and presses with the shell's rights, the way Android's own uiautomator does. Only works in a process Shizuku or
 * adb started, never in the app itself, and needs no accessibility setting.
 */
class ShellEyes {
  private val automation: UiAutomation

  init {
    // The classes behind uiautomator aren't public, so they're reached by name; a shell process may use them.
    if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
    val thread = HandlerThread("shell-eyes").also { it.start() }
    val link = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance()
    automation = UiAutomation::class.java.getDeclaredConstructor(Looper::class.java, Class.forName("android.app.IUiAutomationConnection"))
      .newInstance(thread.looper, link) as UiAutomation
    // Without the flag, every accessibility service the user has on stops while this runs.
    UiAutomation::class.java.getDeclaredMethod("connect", Int::class.javaPrimitiveType).invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    automation.serviceInfo = automation.serviceInfo.apply {
      flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
      notificationTimeout = 0
    }
  }

  fun watch(listener: (AccessibilityEvent) -> Unit) = automation.setOnAccessibilityEventListener(listener)

  fun windows(): List<ScreenWindow> = NodeCopy.windows(automation.windows)

  fun shape(): ScreenShape {
    val displays = Class.forName("android.hardware.display.DisplayManagerGlobal")
    val display = displays.getDeclaredMethod("getRealDisplay", Int::class.javaPrimitiveType)
      .invoke(displays.getDeclaredMethod("getInstance").invoke(null), Display.DEFAULT_DISPLAY) as Display
    @Suppress("DEPRECATION")
    val size = Point().also(display::getRealSize)
    @Suppress("DEPRECATION")
    val density = DisplayMetrics().also(display::getRealMetrics).density
    return ScreenShape(size.x, size.y, display.rotation, (BACK_EDGE_DP * density).toInt())
  }

  /** A finger tap. HyperOS refuses it until USB debugging (Security settings) is on; then this returns false. */
  fun tap(xPx: Int, yPx: Int): Boolean {
    val downAtMs = SystemClock.uptimeMillis()
    fun send(action: Int, atMs: Long): Boolean {
      val event = MotionEvent.obtain(downAtMs, atMs, action, xPx.toFloat(), yPx.toFloat(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
      return try {
        automation.injectInputEvent(event, true)
      } finally {
        event.recycle()
      }
    }
    return send(MotionEvent.ACTION_DOWN, downAtMs) && send(MotionEvent.ACTION_UP, downAtMs + TAP_MS)
  }

  private companion object {
    const val BACK_EDGE_DP = 30
    const val TAP_MS = 60L
  }
}
