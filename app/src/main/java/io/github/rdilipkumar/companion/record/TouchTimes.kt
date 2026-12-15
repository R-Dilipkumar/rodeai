package io.github.rdilipkumar.companion.record

import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import io.github.rdilipkumar.companion.connectors.screen.ScreenService

private const val TAG = "Companion"

/**
 * Without Shizuku: says when the screen was touched, never where, because Android hides that from other apps. Enough
 * to notice a tap its app didn't report, and ask about it.
 */
class TouchTimes(private val service: ScreenService, private val onTouch: (atMs: Long) -> Unit) {
  private var view: View? = null

  @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
  fun start() {
    if (view != null) return
    val dot = View(service)
    dot.setOnTouchListener { _, event ->
      if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) onTouch(event.eventTime)
      false
    }
    val params = WindowManager.LayoutParams(
      1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
      PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.LEFT }
    try {
      service.getSystemService(WindowManager::class.java).addView(dot, params)
      view = dot
    } catch (e: WindowManager.BadTokenException) {
      Log.w(TAG, "Touch times can't be read", e)
    }
  }

  fun stop() {
    view?.let { service.getSystemService(WindowManager::class.java).removeViewImmediate(it) }
    view = null
  }
}
